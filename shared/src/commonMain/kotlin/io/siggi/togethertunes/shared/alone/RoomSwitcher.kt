package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.room.RoomKick
import io.siggi.togethertunes.shared.room.RoomMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A room the app is in over the room socket ([io.siggi.togethertunes.shared.room.RoomClient] implements
 * it): its state, whether it threw the socket out, its actions, and the server clock.
 */
interface JoinedRoom : AutoCloseable {
    /** The room state; null until the first after a join, and after a kick. */
    val state: StateFlow<RoomState?>

    /** Set when the connection stopped for good (e.g. `room_deleted`). */
    val kicked: StateFlow<RoomKick?>

    /** Opens the socket and joins. */
    fun connect()

    /** Sends a room action and returns its `ack`; throws the server's error as an [ApiException]. */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun request(msg: JsonObject): JsonObject

    /** Now on the server clock, as clock sync estimates it. */
    fun serverNow(): Double

    /** Leaves the room (closes the socket). */
    override fun close()
}

/** Opens a room socket: `join {room, mode, windowId}` and nothing else. */
fun interface JoinedRoomFactory {
    fun open(room: String, mode: RoomMode, windowId: String): JoinedRoom
}

/** The fork / restore choice when leaving a room (`alone.ts` `LeaveChoice`). */
enum class LeaveChoice {
    /** The room's current song, position and queue become the local alone state. */
    FORK,

    /** The saved local alone state comes back. */
    RESTORE,
}

/** The texts of the fork / restore question (`alone.ts` `LeaveOffer`). */
data class LeaveOffer(val question: String, val fork: String, val restore: String, val cancellable: Boolean)

/** The fork / restore question when leaving [roomName], or after it was [deleted] (the web's `leaveOffer`). */
fun leaveOffer(roomName: String, deleted: Boolean): LeaveOffer {
    val name = if (roomName.isBlank()) "the room" else "“$roomName”"
    return LeaveOffer(
        question = if (deleted) {
            "The room $name was deleted. What do you want to play now?"
        } else {
            "Leave $name and play on your own. What do you want to play?"
        },
        fork = if (deleted) "Keep playing its song and queue" else "Take its song and queue with me",
        restore = "Go back to what I was playing before",
        cancellable = !deleted,
    )
}

/** Where the user is while a room is open: which room, and whether the set-aside alone state was playing. */
@Serializable
data class AwayInRoom(
    val room: String,
    val name: String = "",
    /** The local alone state played when the room was joined (restore plays it again). */
    val resumePlaying: Boolean = false,
)

/** What [RoomSwitcher.newRoom] moved into the room. */
data class MoveResult(
    /** The room's entry ids of the moved songs, the current one first (when there was one). */
    val entryIds: List<String>,
    /** Songs the room refused (with the server's error codes). */
    val refused: List<String>,
)

/**
 * Joining and leaving rooms from local alone mode (CLAUDE.md "Alone mode is local"; server answer of
 * 2026-11-29, `../plan/docs/apps.md` "Rooms in the app"). Only the room socket is used: `join {room, mode,
 * windowId}` and closing it. **`/api/me/play-session*` is never called**, so the user's server alone room
 * and their web tabs stay where they are; fork and restore are the device's own business.
 *
 * - [join] sets the local alone state aside (paused where it is, saved, the open play reported) and joins.
 *   Another room while in one: the old socket closes, the saved state stays as it is.
 * - [leave] closes the socket, then **fork** (the room's current song, position, play state and manual
 *   queue as of the last state become the local state) or **restore** (the saved state, playing again if
 *   it played when the room was joined). A room deleted while the user was in it is left the same way
 *   ([leaveOffer] with `deleted`: not cancellable).
 * - [newRoom] joins a room just made (`POST /api/rooms` without `moveAloneSession`) and moves the local
 *   current song and queue into it through the normal messages: `queue.add` for each song (the first one
 *   starts the empty room), `next` if something else is playing there, then `seek` to the position and
 *   `pause` if it was paused. The local state is then empty, as the server leaves its alone room.
 *
 * [away] is saved in [store], so after a restart the app knows it was in a room (and rejoins it or not;
 * the frame decides). Call from one thread (the main thread), like the session.
 */
class RoomSwitcher(
    private val session: AloneSession,
    private val store: KeyValueStore,
    private val rooms: JoinedRoomFactory,
    /** This install's window id (`WindowIds.forWindow()`), so the app takes part in "one window with sound per person". */
    private val windowId: String,
) {
    private val mutableAway = MutableStateFlow(loadAway())
    private val mutableRoom = MutableStateFlow<JoinedRoom?>(null)

    /** The room the user is in (null: alone). */
    val away: StateFlow<AwayInRoom?> = mutableAway.asStateFlow()

    /** The open room socket, while in a room. */
    val room: StateFlow<JoinedRoom?> = mutableRoom.asStateFlow()

    /**
     * Joins [room] (id or slug; [name] for the leave question) in [mode]. From local alone mode the state
     * is set aside first; from another room that room is left and the saved state stays.
     */
    fun join(room: String, name: String = "", mode: RoomMode = RoomMode.LISTEN): JoinedRoom {
        val previous = mutableAway.value
        mutableRoom.value?.close()
        val resume = if (previous == null) session.setAside() else previous.resumePlaying
        setAway(AwayInRoom(room, name, resume))
        val joined = rooms.open(room, mode, windowId)
        mutableRoom.value = joined
        joined.connect()
        return joined
    }

    /**
     * Leaves the room with [choice]. A fork copies the last state the socket had (taken before it closes,
     * at the server clock then). Nothing happens when not in a room.
     */
    fun leave(choice: LeaveChoice) {
        val away = mutableAway.value ?: return
        val joined = mutableRoom.value
        val copy = joined?.state?.value?.let { s -> AloneCopy.ofRoom(s.current, s.timeline, s.queue, joined.serverNow()) }
        joined?.close()
        mutableRoom.value = null
        setAway(null)
        when (choice) {
            LeaveChoice.FORK -> session.load(copy ?: AloneCopy.EMPTY)
            LeaveChoice.RESTORE -> session.resume(away.resumePlaying)
        }
    }

    /**
     * Leaves the room for local alone mode starting with [copy] (PLAN.md A10: "Switch to alone mode" while the
     * connection is lost, the fork's current song and the rest of its queue). The socket closes, so the room isn't
     * rejoined once the connection is back. Nothing happens when not in a room.
     */
    fun leaveWith(copy: AloneCopy) {
        if (mutableAway.value == null) return
        mutableRoom.value?.close()
        mutableRoom.value = null
        setAway(null)
        session.load(copy)
    }

    /**
     * New Room: joins [room] (just created, so empty) and moves the local current song (at its position,
     * playing or paused as it is) and its manual queue into it. The local state is empty afterwards (the
     * moved songs are the room's now), and leaving with restore later brings back nothing. Songs the
     * room refuses are left out ([MoveResult.refused]).
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun newRoom(room: String, name: String = "", mode: RoomMode = RoomMode.LISTEN, timeoutMs: Long = 15_000): MoveResult {
        val copy = session.copy()
        val joined = join(room, name, mode)
        // From now on the songs are the room's: the local state is left empty, as the server leaves its alone room.
        session.load(AloneCopy.EMPTY)
        setAway(AwayInRoom(room, name, resumePlaying = false))
        withTimeoutOrNull(timeoutMs) { joined.state.filterNotNull().first() }
            ?: throw io.siggi.togethertunes.shared.api.NetworkException("The room didn't answer")
        val entryIds = ArrayList<String>()
        val refused = ArrayList<String>()
        var firstId: String? = null
        val songs = listOfNotNull(copy.current) + copy.queue
        for ((i, item) in songs.withIndex()) {
            try {
                val ack = joined.request(buildJsonObject { put("type", "queue.add"); put("itemId", item.id) })
                val id = ack["entryId"]?.jsonPrimitive?.contentOrNull
                if (id != null) entryIds += id
                if (i == 0 && copy.current != null) firstId = id
            } catch (e: ApiException) {
                refused += e.code
            }
        }
        val first = firstId ?: return MoveResult(entryIds, refused)
        // The first add starts the empty room; should something else be playing there, skip to it.
        var s = withTimeoutOrNull(timeoutMs) {
            joined.state.filterNotNull().first { st -> st.current?.entryId == first || st.queue.any { it.entryId == first } }
        }
        if (s != null && s.current?.entryId != first && s.current != null && s.queue.firstOrNull()?.entryId == first) {
            joined.request(buildJsonObject { put("type", "next") })
            s = withTimeoutOrNull(timeoutMs) { joined.state.filterNotNull().first { it.current?.entryId == first } }
        }
        if (s?.current?.entryId == first) {
            if (!copy.playing) joined.request(buildJsonObject { put("type", "pause") })
            if (copy.positionMs > 0) joined.request(buildJsonObject { put("type", "seek"); put("positionMs", copy.positionMs) })
        }
        return MoveResult(entryIds, refused)
    }

    private fun setAway(a: AwayInRoom?) {
        mutableAway.value = a
        store.setQuietly(KEY_AWAY, a?.let { ApiJson.encodeToString(AwayInRoom.serializer(), it) })
    }

    private fun loadAway(): AwayInRoom? {
        val text = store.getOrNull(KEY_AWAY) ?: return null
        return try {
            ApiJson.decodeFromString(AwayInRoom.serializer(), text)
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        const val KEY_AWAY = "alone.away"
    }
}
