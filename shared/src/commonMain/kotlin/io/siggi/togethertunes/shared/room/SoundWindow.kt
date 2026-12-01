package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.auth.secureRandomBytes
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly

// One window with sound per person (ui.md#alone-and-in-rooms "One window with sound per person";
// apps.md "Rooms in the app"), ported from the web's soundwindow.ts and roomclient.ts's
// `soundWindowId`: the rules for which window loads the media and what the video area says.
//
// The app joins rooms with a `windowId` (stable per install, one per app window), so it is one of the
// person's windows: claiming the sound in the app silences the person's web windows and vice versa.
// A window is in one of three states:
// - HERE: this window plays (loads the media, owns the system media controls);
// - ELSEWHERE: another window of the same person plays; this one loads no media at all and the video
//   area shows the item's cover with "Move player here", which takes the player over (`sound.claim`);
// - UNKNOWN: the room socket hasn't said yet (between the join's state and its `sound` message);
//   nothing is loaded meanwhile, so a window that turns out not to have the sound makes no media
//   request. Connections without a window id never take part: always HERE.

/** Where the person's sound plays, as this window knows it (with the web's names). */
enum class SoundHolder(val wire: String) {
    UNKNOWN("unknown"),
    HERE("here"),
    ELSEWHERE("elsewhere");

    companion object {
        fun of(wire: String): SoundHolder = entries.first { it.wire == wire }
    }
}

const val MOVE_PLAYER_TEXT = "Move player here"

/** Browser only (autoplay blocking); kept for parity with the web's overlay rules. */
const val ENABLE_SOUND_TEXT = "Click to enable sound"

/** Browser only (a silent Web Audio path); kept for parity with the web's overlay rules. */
const val RESTORE_SOUND_TEXT = "Tap to restore sound"

/** Before the room socket has said anything: wait for its `sound` message, unless there is no window id. */
fun initialSoundHolder(windowId: String?): SoundHolder = if (windowId == null) SoundHolder.HERE else SoundHolder.UNKNOWN

/**
 * The socket's identity (sent before every join's state). An anonymous socket gets no `sound` messages
 * and always plays; a user keeps what it knew (its `sound` message follows).
 */
fun soundHolderOnIdentity(holder: SoundHolder, anonymous: Boolean): SoundHolder = if (anonymous) SoundHolder.HERE else holder

/** A `sound {holder}` message (`holder` false also for `sound.released`). */
fun soundHolderOnMessage(holder: Boolean): SoundHolder = if (holder) SoundHolder.HERE else SoundHolder.ELSEWHERE

/** Whether the player may load media (load sources, preload) in this state. */
fun loadsMedia(holder: SoundHolder): Boolean = holder == SoundHolder.HERE

/**
 * Whether this window loads media at all: only in listen mode (requests-only mode loads none, only
 * covers) and while it holds the person's sound ([SyncEngine][io.siggi.togethertunes.shared.sync.SyncEngine]`.loadsMedia`).
 */
fun loadsMedia(mode: RoomMode, holder: SoundHolder): Boolean = mode == RoomMode.LISTEN && loadsMedia(holder)

/** What the player knows when it draws the overlay over the video area. */
data class OverlayInput(
    val holder: SoundHolder,
    /** The room has a current entry that is ready to play (whatever the timeline's state). */
    val hasEntry: Boolean,
    /** A player plays the current entry and the timeline plays. */
    val playing: Boolean,
    /** Browser only: sound is blocked (autoplay). Always false in the app. */
    val locked: Boolean = false,
    /** Browser only: the Web Audio path went silent. Always false in the app. */
    val needsRestore: Boolean = false,
)

/** Whether the overlay shows, and its button's text. */
data class OverlayPlan(val shown: Boolean, val text: String)

/**
 * The overlay over the video area. Another window plays: "Move player here" whenever there is something
 * to play. This window plays: the web's sound buttons while the entry plays and sound is locked (never in
 * the app). Unknown: nothing.
 */
fun overlayPlan(i: OverlayInput): OverlayPlan = when (i.holder) {
    SoundHolder.ELSEWHERE -> OverlayPlan(i.hasEntry, MOVE_PLAYER_TEXT)
    SoundHolder.UNKNOWN -> OverlayPlan(false, ENABLE_SOUND_TEXT)
    SoundHolder.HERE -> OverlayPlan(i.playing && (i.locked || i.needsRestore), if (i.needsRestore) RESTORE_SOUND_TEXT else ENABLE_SOUND_TEXT)
}

/** What the overlay's click does, in this order. */
data class ClickPlan(
    /** Send `sound.claim` and take the player over (this window becomes HERE at once). */
    val claim: Boolean,
    /** Then: the web's rebuild without Web Audio ([RESTORE]) or the usual start ([UNLOCK]). */
    val then: String,
) {
    companion object {
        const val RESTORE = "restore"
        const val UNLOCK = "unlock"
    }
}

fun overlayClickPlan(holder: SoundHolder, needsRestore: Boolean = false): ClickPlan =
    ClickPlan(claim = holder == SoundHolder.ELSEWHERE, then = if (needsRestore) ClickPlan.RESTORE else ClickPlan.UNLOCK)

/**
 * The holder's listener mute, told to the person's other windows (`sound.muted`, api.md; the web's
 * `HolderMuteReport`): sent right after this window becomes the holder (every `sound {holder: true}`, also
 * after a reconnect) and on every change while it holds the sound; never by a window that doesn't hold it.
 * Each call returns the value to send now, or null.
 */
class HolderMuteReport {
    /** The server said this window holds the sound (its last `sound` / `sound.released`). */
    private var holder = false

    /** What was last sent while holding; null: nothing yet. */
    private var sent: Boolean? = null

    /** A `sound` message ([holder] false also for `sound.released`), with the listener's mute now. */
    fun sound(holder: Boolean, muted: Boolean): Boolean? {
        this.holder = holder
        sent = null
        return muted(muted)
    }

    /** The listener's mute now (call on every change; repeats send nothing). */
    fun muted(muted: Boolean): Boolean? {
        if (!holder || sent == muted) return null
        sent = muted
        return muted
    }
}

private val WINDOW_ID = Regex("^[A-Za-z0-9_-]{8,64}$")

/** Whether [id] is a window id the server takes (8 to 64 of `A-Z a-z 0-9 _ -`). */
fun isValidWindowId(id: String?): Boolean = id != null && WINDOW_ID.matches(id)

/** A new random window id: 32 hex digits, like the web's. */
fun newWindowId(): String = secureRandomBytes(16).joinToString("") { ((it.toInt() and 0xff) + 256).toString(16).substring(1) }

/** The storage key of the main window's id (the web's sessionStorage key). */
const val WINDOW_ID_KEY = "tt.windowId"

/**
 * The window ids of this app instance ("one window with sound per person"): one per app window, kept in
 * [store] so it stays the same across restarts (the main window's is the install's id), and kept in
 * memory when the store fails (the web's `soundWindowId`). A stored id that isn't valid is replaced.
 *
 * Used from one thread (the UI's).
 */
class WindowIds(private val store: KeyValueStore?) {
    private val known = mutableMapOf<String, String>()

    /** The id of the window [windowKey] (the platform's own stable name for a window; [MAIN] for the only one). */
    fun forWindow(windowKey: String = MAIN): String {
        known[windowKey]?.let { return it }
        val key = keyFor(windowKey)
        val have = store?.getOrNull(key)
        val id = if (isValidWindowId(have)) have!! else newWindowId().also { store?.setQuietly(key, it) }
        known[windowKey] = id
        return id
    }

    companion object {
        const val MAIN = "main"

        fun keyFor(windowKey: String): String = if (windowKey == MAIN) WINDOW_ID_KEY else "$WINDOW_ID_KEY.$windowKey"
    }
}
