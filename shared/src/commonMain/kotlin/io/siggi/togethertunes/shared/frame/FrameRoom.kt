package io.siggi.togethertunes.shared.frame

import io.siggi.togethertunes.shared.alone.AloneCopy
import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.alone.LocalPlay
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.room.RoomLink
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

// What the frame (FrameViewModel) needs from the room playing here and from the server, as small
// interfaces: the apps use ListenFrameRoom and SessionFrameApi, the tests fakes.

/**
 * The room the frame follows: open here (the room view shown, or playing in the background while other
 * screens are shown), like the web frame's `ShellRoom`. Local alone mode is one too (its state says
 * `room.alone`). Everything is the server's word; actions are sent and the server decides.
 */
interface FrameRoom {
    /** What was opened (the route's slug or id). */
    val ref: String

    /** The room state (null until the first one arrives, and after a kick). */
    val state: StateFlow<RoomState?>

    /** Why the room stopped for good (kicked, the room gone), null while it runs. */
    val stopped: StateFlow<String?>

    /**
     * Whether the room follows the server or plays its read-only fork while the connection is lost (PLAN.md A10):
     * [state] is then the fork's, and every action is refused with [OFFLINE_ACTION]. Local alone mode: always live.
     */
    val link: StateFlow<RoomLink> get() = LIVE

    /**
     * "Switch to alone mode" while the fork plays: its current song at its position and the rest of its queue; null
     * while the room is live (and for local alone mode).
     */
    fun forkCopy(): AloneCopy? = null

    /** The effective mode: listen, or requests-only (chosen, or forced by the room). */
    val mode: StateFlow<RoomMode>

    /** Whether the room forces requests-only mode (the menu's toggle is disabled then). */
    val forcedRequestsOnly: StateFlow<Boolean>

    /** The listener's video / audio-only choice. */
    val audioOnly: StateFlow<Boolean>

    /** How the player bar's menu shows Audio Only (hidden in an audio-only room). */
    val audioOnlyToggle: StateFlow<AudioOnlyToggle>

    /** Whether this window loads media (listen mode, holding the person's sound). */
    val loadsMedia: StateFlow<Boolean>

    /**
     * Where the person's sound plays (one window with sound per person, `soundwindow.ts`): here, in another window of
     * the same account (the web, another device: this one loads nothing), or not known yet. Local alone mode: always
     * here.
     */
    val soundHolder: StateFlow<SoundHolder> get() = SOUND_HERE

    /**
     * The listener mute of the person's window that holds the sound, while it is another window (`sound {holder: false,
     * muted}`, PLAN.md A9 remote mute); null while unknown, while this window holds it, and for local alone mode.
     */
    val holderMuted: StateFlow<Boolean?> get() = NO_HOLDER_MUTE

    /** `sound.mute` from another window of the person: this window, holding the sound, is to mute (`true`) or unmute. */
    val remoteMutes: Flow<Boolean> get() = emptyFlow()

    /**
     * The person's devices as this window sees them (`devices`, play on several devices); null before the socket said,
     * and for local alone mode (no socket: the devices button doesn't show).
     */
    val devices: StateFlow<io.siggi.togethertunes.shared.room.DeviceList?> get() = NO_DEVICES

    /** The app came to the foreground or its window got focus: `sound.focus` (local alone mode: nothing). */
    fun focusWindow() {}

    /** Who the socket is (`identity`); null while anonymous, and for local alone mode. */
    val actor: StateFlow<Actor?> get() = NO_ACTOR

    /** The last `ingest` message's items, by item id: what the not-ready entries' ingest is doing. */
    val ingest: StateFlow<Map<String, IngestStatus>> get() = NO_INGEST

    /** Local autoplay and the device's play history (local alone mode only; rooms use the server's). */
    val localAutoplay: LocalAutoplay? get() = null

    /** The server's clock as clock sync estimates it (ms). */
    fun serverNow(): Double

    /** Sends a room action (`play`, `pause`, `seek`, …) without waiting; false when not connected. */
    suspend fun send(msg: JsonObject): Boolean

    /**
     * Sends a room action (`queue.add`, `queue.addPlaylist`, …) and waits for the server's `ack`; throws the
     * refusal as an [io.siggi.togethertunes.shared.api.ApiException].
     */
    suspend fun request(msg: JsonObject): JsonObject

    /**
     * [request] with [progress] getting the request's `request.progress` stages (`stage`, `text`), e.g. a link's
     * lookup; rooms that send none just answer.
     */
    suspend fun request(msg: JsonObject, progress: ((stage: String, text: String) -> Unit)?): JsonObject = request(msg)

    /**
     * Adds [item] to the queue: a request ([DoubleClickAction.REQUEST], [DoubleClickAction.QUEUE]) or alone Play
     * now ([requestQueueItem]). Local alone mode (A6) adds to its own queue instead.
     */
    suspend fun queueItem(item: ItemSummary, how: DoubleClickAction): QueueOutcome = requestQueueItem(this, item.id, how)

    /** Add All of the user's playlist [playlistId] ([requestAddPlaylist]); local alone mode (A6) adds [items] itself. */
    suspend fun addPlaylist(playlistId: String, items: List<ItemSummary>, shuffle: Boolean): AddAllOutcome =
        requestAddPlaylist(this, playlistId, shuffle)

    fun setAudioOnly(on: Boolean)

    /** Requests-only mode on (nothing plays here) or off (listen here). */
    fun setRequestsOnly(on: Boolean)

    /** The listener's volume (linear gain 0..1) and mute; the room keeps running in sync. */
    fun setVolume(gain: Double, muted: Boolean)

    /**
     * The listener's own mute now (call on every change): while this window holds the person's sound, the room tells
     * the person's other windows (`sound.muted`). Local alone mode: nothing.
     */
    fun reportMuted(muted: Boolean) {}

    /** "Move player here": this window takes the person's sound (`sound.claim`; the current entry loads at once). */
    fun moveSoundHere() {}

    /**
     * The output went away and this window is to stop sounding while the server is asked to take the sound from it
     * (`sound.deactivate`): it loads no media from now until the sound leaves this window, the mode is switched or the
     * sound is moved here again. Local alone mode: nothing.
     */
    fun holdSound() {}

    /**
     * The app came back (to the foreground, from sleep, onto another network): check the socket (a dead one is
     * replaced, a waiting reconnect happens now), measure the clock again and redo the sync.
     */
    fun onForeground()

    /** What the player is doing, for Send diagnostics (debug mode): plain lines, never a token or an address. */
    fun diagnostics(): List<String> = emptyList()

    /** Stops playing and leaves the room. */
    fun close()
}

/** What an action in a room says while the connection is lost (the fork is read-only). */
const val OFFLINE_ACTION = "You're offline."

private val LIVE: StateFlow<RoomLink> = MutableStateFlow(RoomLink.LIVE)
private val SOUND_HERE: StateFlow<SoundHolder> = MutableStateFlow(SoundHolder.HERE)
private val NO_HOLDER_MUTE: StateFlow<Boolean?> = MutableStateFlow(null)
private val NO_ACTOR: StateFlow<Actor?> = MutableStateFlow(null)
private val NO_DEVICES: StateFlow<io.siggi.togethertunes.shared.room.DeviceList?> = MutableStateFlow(null)
private val NO_INGEST: StateFlow<Map<String, IngestStatus>> = MutableStateFlow(emptyMap())

/**
 * Local alone mode's autoplay and play history (PLAN.md A6; CLAUDE.md "Alone mode is local"): the sidebar's dots
 * pick the [playlists] local autoplay draws from, the frame loads their songs into [setSongs], and Recents shows
 * the device's own [plays] while the server's history can't be read.
 */
interface LocalAutoplay {
    /** The playlists picked for local autoplay. */
    val playlists: StateFlow<Set<String>>

    /** The device's own finished plays, latest first. */
    val plays: StateFlow<List<LocalPlay>>

    fun setPlaylists(ids: Set<String>)

    /** The songs of the picked playlist [playlistId] (ignored when it isn't picked). */
    fun setSongs(playlistId: String, items: List<RoomItem>)
}

/** Opens the room [ref] (slug or id) for the frame. */
fun interface FrameRoomOpener {
    fun open(ref: String): FrameRoom
}

/** The server calls the frame makes (one signed-in account). */
interface FrameApi {
    /** `GET /api/me`. */
    suspend fun me(): Me

    /** The user's playlists, Liked Songs among them (`GET /api/playlists?limit=200`). */
    suspend fun playlists(): List<Playlist>

    /** How many of the user's library items are uncategorized (`GET /api/library/uncategorized?limit=1`'s `total`). */
    suspend fun uncategorizedCount(): Int

    /** The rooms the user can see (`GET /api/rooms`). */
    suspend fun rooms(): List<Room>

    /** Whether the user likes [itemId] (`GET /api/me/likes/{id}`). */
    suspend fun liked(itemId: String): Boolean

    /** Likes (`PUT`) or unlikes (`DELETE /api/me/likes/{id}`) [itemId]. */
    suspend fun setLiked(itemId: String, liked: Boolean)

    /** The absolute URL of a server path (covers). */
    fun absoluteUrl(path: String): String

    /** The headers a picture of this server needs (the bearer header; empty where URLs are signed). */
    suspend fun imageHeaders(): Map<String, String>
}
