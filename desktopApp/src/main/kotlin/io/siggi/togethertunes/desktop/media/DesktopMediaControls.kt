package io.siggi.togethertunes.desktop.media

import com.sun.jna.Native
import io.siggi.togethertunes.shared.viewmodel.AppScreen
import io.siggi.togethertunes.shared.viewmodel.AppViewModel
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.MediaSessionSync
import io.siggi.togethertunes.shared.viewmodel.MediaSessionTarget
import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlan
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.awt.Window
import java.util.Locale
import javax.swing.SwingUtilities

/**
 * The desktop's system media controls (open question 6), by `mediasession.ts`'s rules through the frame's
 * [FrameViewModel.mediaSession] like the Apple and Android apps: MPRIS on Linux, the System Media Transport Controls
 * (the native helper) on Windows, and a tray icon with Play / Pause and Next on both. Play / Pause are the listener's
 * own mute, Next skips only for people who may skip, no previous or seeking. While another device of the person has
 * the sound they mirror the room with no audio here (PLAN.md A9, [SessionPlan.soundElsewhere]): its state, Play / Pause
 * pausing the room for people who may. Empty otherwise (requests-only mode, nothing plays).
 *
 * The buttons reach [FrameViewModel.sessionAction] on the Swing thread, which checks the plan again.
 */
class DesktopMediaControls internal constructor(
    private val targets: List<MediaSessionTarget>,
    private val tray: ((SessionPlan) -> Unit)?,
    private val closers: List<AutoCloseable>,
    private val windows: SmtcMediaControls?,
) {
    private val sync = MediaSessionSync(Targets(targets))

    @Volatile private var frame: FrameViewModel? = null

    /** Follows the frame shown in [app] (also while the window is in the background). */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun follow(scope: CoroutineScope, app: AppViewModel): Job = scope.launch {
        plans(app.screen.map { (it as? AppScreen.Frame)?.frame }).collect { (f, plan) -> show(f, plan) }
    }

    /** Shows [plan] of [f] (null: no frame, nothing shows). On the UI thread. */
    internal fun show(f: FrameViewModel?, plan: SessionPlan) {
        frame = f
        val p = if (f == null) SessionPlan.EMPTY else plan
        sync.apply(p)
        tray?.invoke(p)
    }

    /** A button of the system controls or the tray: to the frame on the Swing thread. */
    internal fun act(action: SessionAction) {
        SwingUtilities.invokeLater { frame?.sessionAction(action) }
    }

    /** Gives the Windows controls their window (they belong to one). */
    fun attachWindow(window: Window) {
        val w = windows ?: return
        if (!window.isDisplayable) {
            // No native window yet: once it is open.
            window.addWindowListener(object : java.awt.event.WindowAdapter() {
                override fun windowOpened(e: java.awt.event.WindowEvent?) {
                    window.removeWindowListener(this)
                    attachWindow(window)
                }
            })
            return
        }
        try {
            if (!w.attach(Native.getWindowPointer(window))) System.err.println("Media controls: Windows has none for this window") // not-ui
        } catch (e: Throwable) {
            System.err.println("Media controls: not attached: ${e.message}") // not-ui
        }
    }

    fun close() {
        frame = null
        for (c in closers) {
            try {
                c.close()
            } catch (_: Exception) {
            }
        }
    }

    /** Sends each call to every target. */
    private class Targets(private val all: List<MediaSessionTarget>) : MediaSessionTarget {
        override fun showMetadata(metadata: SessionMetadata?) = all.forEach { it.showMetadata(metadata) }

        override fun showPlaybackState(state: SessionPlaybackState) = all.forEach { it.showPlaybackState(state) }

        override fun showActions(actions: List<SessionAction>) = all.forEach { it.showActions(actions) }

        override fun showPosition(position: SessionPosition?) = all.forEach { it.showPosition(position) }
    }

    companion object {
        /** The frame shown and its plans, a new pair on every plan and on every frame change. */
        @OptIn(ExperimentalCoroutinesApi::class)
        internal fun plans(frames: Flow<FrameViewModel?>): Flow<Pair<FrameViewModel?, SessionPlan>> =
            frames.distinctUntilChanged().flatMapLatest { f -> f?.mediaSession?.map { f to it } ?: flowOf(null to SessionPlan.EMPTY) }

        /** Which platform's controls to start, from `os.name`. */
        enum class Platform { WINDOWS, LINUX, OTHER }

        fun platform(osName: String = System.getProperty("os.name").orEmpty()): Platform { // not-ui
            val os = osName.lowercase(Locale.ROOT)
            return when {
                os.startsWith("windows") -> Platform.WINDOWS // not-ui
                os.startsWith("linux") || os.contains("bsd") -> Platform.LINUX // not-ui
                else -> Platform.OTHER
            }
        }

        /**
         * Starts the controls of this platform: MPRIS and the tray on Linux, the helper and the tray on Windows,
         * nothing elsewhere (the Mac app is the SwiftUI one). What can't start (no session bus, no helper, no tray) is
         * left out and logged.
         */
        fun start(platform: Platform = platform()): DesktopMediaControls {
            lateinit var controls: DesktopMediaControls
            val act: (SessionAction) -> Unit = { controls.act(it) }
            val targets = mutableListOf<MediaSessionTarget>()
            val closers = mutableListOf<AutoCloseable>()
            var windows: SmtcMediaControls? = null
            var tray: TrayMediaControls? = null
            when (platform) {
                Platform.LINUX -> {
                    MprisMediaControls.start(act)?.let { targets += it; closers += it }
                    tray = TrayMediaControls.start(act)
                }
                Platform.WINDOWS -> {
                    SmtcLibrary.load()?.let { lib -> windows = SmtcMediaControls(lib, act).also { targets += it; closers += it } }
                    tray = TrayMediaControls.start(act)
                }
                Platform.OTHER -> Unit
            }
            tray?.let { closers += it }
            controls = DesktopMediaControls(targets, tray?.let { t -> t::show }, closers, windows)
            return controls
        }
    }
}
