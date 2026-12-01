package io.siggi.togethertunes.desktop.media

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import io.siggi.togethertunes.shared.viewmodel.MediaSessionTarget
import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import java.io.File

/**
 * The C API of the Windows media-controls helper (`desktopApp/native/windows-smtc/`, `tt_smtc.h`): Windows' System
 * Media Transport Controls (the media flyout, media keys, the lock screen) for the app's window.
 */
interface SmtcLibrary : Library {
    /** The buttons pressed in the flyout or on the keyboard: [BUTTON_PLAY], [BUTTON_PAUSE], [BUTTON_NEXT]. */
    fun interface ButtonCallback : Callback {
        fun invoke(button: Int)
    }

    /** The controls of the window [hwnd]; null when Windows has none for it. [callback] runs on a Windows thread. */
    fun tt_smtc_create(hwnd: Pointer?, callback: ButtonCallback): Pointer?

    /** Shows the song ([title] null: clears and hides the controls). [artworkUrl] null: no artwork. */
    fun tt_smtc_set_metadata(handle: Pointer, title: WString?, artist: WString?, album: WString?, artworkUrl: WString?): Int

    /** [state]: [STATE_CLOSED], [STATE_PLAYING], [STATE_PAUSED]; [buttons]: a mask of [ENABLE_PLAY], [ENABLE_PAUSE], [ENABLE_NEXT]. */
    fun tt_smtc_set_state(handle: Pointer, state: Int, buttons: Int): Int

    /** The progress bar; a negative [durationMs] hides it. */
    fun tt_smtc_set_timeline(handle: Pointer, durationMs: Long, positionMs: Long): Int

    fun tt_smtc_destroy(handle: Pointer)

    companion object {
        const val BUTTON_PLAY = 0
        const val BUTTON_PAUSE = 1
        const val BUTTON_NEXT = 2

        const val STATE_CLOSED = 0
        const val STATE_PLAYING = 1
        const val STATE_PAUSED = 2

        const val ENABLE_PLAY = 1
        const val ENABLE_PAUSE = 2
        const val ENABLE_NEXT = 4

        const val FILE_NAME = "tt_smtc.dll"

        /**
         * Where the helper is: `-Dtogethertunes.smtc` or `TOGETHERTUNES_SMTC` (a file or folder), the packaged app's
         * resources (`compose.application.resources.dir`, where packaging puts the build output), then the helper's
         * own build output (`native/windows-smtc/out/`, for `:desktopApp:run` and local builds).
         */
        fun candidates(
            property: (String) -> String? = System::getProperty,
            env: (String) -> String? = System::getenv,
        ): List<File> {
            val out = mutableListOf<File>()
            fun add(path: String?) {
                if (path.isNullOrEmpty()) return
                val f = File(path)
                out += if (f.isDirectory) File(f, FILE_NAME) else f
            }
            add(property("togethertunes.smtc")) // not-ui
            add(env("TOGETHERTUNES_SMTC")) // not-ui
            property("compose.application.resources.dir")?.takeIf { it.isNotEmpty() }?.let { out += File(it, FILE_NAME) } // not-ui
            val dir = property("user.dir") // not-ui
            if (dir != null) {
                out += File(dir, "native/windows-smtc/out/$FILE_NAME") // not-ui
                out += File(dir, "desktopApp/native/windows-smtc/out/$FILE_NAME") // not-ui
            }
            return out
        }

        /** Loads the helper; null when it isn't there (not built yet) or doesn't load. */
        fun load(): SmtcLibrary? {
            val file = candidates().firstOrNull { it.isFile }
            if (file == null) {
                System.err.println("Media controls: $FILE_NAME not found (build desktopApp/native/windows-smtc)") // not-ui
                return null
            }
            return try {
                Native.load(file.absolutePath, SmtcLibrary::class.java)
            } catch (e: UnsatisfiedLinkError) {
                System.err.println("Media controls: $FILE_NAME not loaded: ${e.message}") // not-ui
                null
            }
        }
    }
}

/**
 * The Windows media controls through the helper ([SmtcLibrary]), on the plans of `MediaSessionRules`: title, artist,
 * album (else the room's name), artwork and the progress bar while the player is heard; Play / Pause (the listener's
 * mute) and Next by the plan; previous and seeking never. Hidden while nothing shows.
 *
 * The controls belong to a window, so nothing shows until [attach] gives it one; what was set before is shown then.
 * [onAction] is called on a Windows thread, only for actions the current plan offers.
 */
class SmtcMediaControls(
    private val lib: SmtcLibrary,
    private val onAction: (SessionAction) -> Unit,
) : MediaSessionTarget, AutoCloseable {
    private var handle: Pointer? = null
    private var metadata: SessionMetadata? = null
    private var state = SessionPlaybackState.NONE
    private var actions: List<SessionAction> = emptyList()
    private var position: SessionPosition? = null

    @Volatile private var offered: Set<SessionAction> = emptySet()

    // Kept here: JNA only holds the callback weakly, and Windows calls it for as long as the controls exist.
    private val callback = SmtcLibrary.ButtonCallback { button ->
        val action = when (button) {
            SmtcLibrary.BUTTON_PLAY -> SessionAction.PLAY
            SmtcLibrary.BUTTON_PAUSE -> SessionAction.PAUSE
            SmtcLibrary.BUTTON_NEXT -> SessionAction.NEXT
            else -> null
        }
        if (action != null && action in offered) onAction(action)
    }

    /** Makes the controls for the window [hwnd] (once) and shows what is set. False when Windows has none. */
    fun attach(hwnd: Pointer?): Boolean {
        if (handle != null) return true
        handle = lib.tt_smtc_create(hwnd, callback) ?: return false
        pushMetadata()
        pushState()
        pushPosition()
        return true
    }

    override fun showMetadata(metadata: SessionMetadata?) {
        this.metadata = metadata
        pushMetadata()
        // Without a song the buttons are off too.
        pushState()
    }

    override fun showPlaybackState(state: SessionPlaybackState) {
        this.state = state
        pushState()
    }

    override fun showActions(actions: List<SessionAction>) {
        this.actions = actions
        pushState()
    }

    override fun showPosition(position: SessionPosition?) {
        this.position = position
        pushPosition()
    }

    private fun pushMetadata() {
        val h = handle ?: return
        val m = metadata
        if (m == null) {
            lib.tt_smtc_set_metadata(h, null, null, null, null)
        } else {
            lib.tt_smtc_set_metadata(h, WString(m.title), WString(m.artist), WString(m.album), m.artworkUrl?.let(::WString))
        }
    }

    private fun pushState() {
        val shown = metadata != null
        offered = if (shown) actions.toSet() else emptySet()
        val h = handle ?: return
        val s = when {
            !shown || state == SessionPlaybackState.NONE -> SmtcLibrary.STATE_CLOSED
            state == SessionPlaybackState.PLAYING -> SmtcLibrary.STATE_PLAYING
            else -> SmtcLibrary.STATE_PAUSED
        }
        var buttons = 0
        if (SessionAction.PLAY in offered) buttons = buttons or SmtcLibrary.ENABLE_PLAY
        if (SessionAction.PAUSE in offered) buttons = buttons or SmtcLibrary.ENABLE_PAUSE
        if (SessionAction.NEXT in offered) buttons = buttons or SmtcLibrary.ENABLE_NEXT
        lib.tt_smtc_set_state(h, s, buttons)
    }

    private fun pushPosition() {
        val h = handle ?: return
        val p = position
        if (p == null) lib.tt_smtc_set_timeline(h, -1, 0) else lib.tt_smtc_set_timeline(h, p.durationMs.toLong(), p.positionMs.toLong())
    }

    override fun close() {
        val h = handle ?: return
        handle = null
        lib.tt_smtc_destroy(h)
    }
}
