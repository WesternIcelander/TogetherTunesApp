package io.siggi.togethertunes.shared.frame

import io.siggi.togethertunes.shared.alone.AloneCopy
import io.siggi.togethertunes.shared.alone.AloneSession
import io.siggi.togethertunes.shared.alone.AwayInRoom
import io.siggi.togethertunes.shared.alone.JoinedRoom
import io.siggi.togethertunes.shared.alone.LeaveChoice
import io.siggi.togethertunes.shared.alone.MoveResult
import io.siggi.togethertunes.shared.alone.RoomSwitcher
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.room.RoomKick
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * Local alone mode and switching rooms for the frame (CLAUDE.md "Alone mode is local"; PLAN.md A2 and A6):
 * the frame plays [alone] whenever it isn't in a room, [join]s a room (the local state is set aside), and
 * [leave]s it with the fork / restore choice; [newRoom] joins a room just made and moves the local current
 * song and queue into it. Only the room socket is used; `/api/me/play-session*` never.
 *
 * Each call gives the [FrameRoom] the frame shows next. The frame closes the room it showed before calling
 * (so local playback stops first) and calls one at a time.
 */
interface FrameRooms {
    /** The room the user was in when the app last ran (rejoined at start), or null: alone. */
    val away: AwayInRoom?

    /** Local alone mode, playing (or paused) where it was. */
    suspend fun alone(): FrameRoom

    /** Joins [ref] (slug or id; [name] for the leave question); from alone the local state is set aside. */
    suspend fun join(ref: String, name: String = ""): FrameRoom

    /** Leaves the room with [choice] and gives local alone mode back (forked from the room, or restored). */
    suspend fun leave(choice: LeaveChoice): FrameRoom

    /**
     * "Switch to alone mode" while the connection is lost (PLAN.md A10): leaves the room and gives local alone mode,
     * starting with [copy], the offline fork's current song and the rest of its queue ([FrameRoom.forkCopy], taken
     * before the room was closed). The room isn't rejoined once the connection is back.
     */
    suspend fun switchToAlone(copy: AloneCopy): FrameRoom = leave(LeaveChoice.FORK)

    /**
     * Joins [ref] (just created) and moves the local current song and queue into it. [opened] gets the room
     * as soon as it is joined (before the songs are moved; called on the session's thread).
     */
    suspend fun newRoom(ref: String, name: String, opened: (FrameRoom) -> Unit): MoveResult
}

/**
 * [FrameRooms] on the device: an [AloneSession] (saved in [store]), a [RoomSwitcher] joining through [opener]
 * (the room socket with this install's window id), and [aloneRoom] making local alone mode's frame room. The
 * session is used only on [dispatcher] (the players' thread; null: the caller's), where the playback uses it.
 */
class LocalFrameRooms(
    val session: AloneSession,
    store: KeyValueStore,
    private val opener: FrameRoomOpener,
    windowId: String,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher? = null,
    private val aloneRoom: (AloneSession) -> FrameRoom,
) : FrameRooms {
    private var onOpened: ((FrameRoom) -> Unit)? = null
    private val switcher = RoomSwitcher(
        session,
        store,
        { room, _, _ -> SwitchedRoom(opener.open(room), scope).also { r -> onOpened?.invoke(r.frame) } },
        windowId,
    )

    override val away: AwayInRoom? get() = switcher.away.value

    override suspend fun alone(): FrameRoom = aloneRoom(session)

    override suspend fun join(ref: String, name: String): FrameRoom = onSession {
        switcher.join(ref, name)
        (switcher.room.value as SwitchedRoom).frame
    }

    override suspend fun leave(choice: LeaveChoice): FrameRoom {
        onSession { switcher.leave(choice) }
        return aloneRoom(session)
    }

    override suspend fun switchToAlone(copy: AloneCopy): FrameRoom {
        onSession { switcher.leaveWith(copy) }
        return aloneRoom(session)
    }

    override suspend fun newRoom(ref: String, name: String, opened: (FrameRoom) -> Unit): MoveResult = onSession {
        onOpened = opened
        try {
            switcher.newRoom(ref, name)
        } finally {
            onOpened = null
        }
    }

    private suspend fun <T> onSession(block: suspend () -> T): T =
        if (dispatcher == null) block() else withContext(dispatcher) { block() }
}

/**
 * A frame room as the [RoomSwitcher]'s [JoinedRoom]. It keeps the last state the room had, so a fork after
 * the room threw the socket out (deleted) still copies its song and queue.
 */
private class SwitchedRoom(val frame: FrameRoom, scope: CoroutineScope) : JoinedRoom {
    private val last = MutableStateFlow(frame.state.value)
    private val watch: Job = scope.launch { frame.state.collect { s -> if (s != null) last.value = s } }

    override val state: StateFlow<RoomState?> = last
    override val kicked: StateFlow<RoomKick?> = MutableStateFlow(null)

    /** The frame room connects by itself. */
    override fun connect() = Unit

    override suspend fun request(msg: JsonObject): JsonObject = frame.request(msg)

    override fun serverNow(): Double = frame.serverNow()

    override fun close() {
        watch.cancel()
        frame.close()
    }
}
