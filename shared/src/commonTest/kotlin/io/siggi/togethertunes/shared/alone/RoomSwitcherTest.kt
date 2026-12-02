package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.room.RoomKick
import io.siggi.togethertunes.shared.room.RoomMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [RoomSwitcher] with a fake room socket: join sets the local state aside, leave forks or restores, New Room moves it in. */
class RoomSwitcherTest {
    /** A room that answers `queue.add`, `next`, `seek` and `pause` like an empty owner-mode room. */
    private class FakeRoom(val room: String, val mode: RoomMode, val windowId: String, initial: RoomState?) : JoinedRoom {
        override val state = MutableStateFlow(initial)
        override val kicked: StateFlow<RoomKick?> = MutableStateFlow(null)
        val sent = mutableListOf<JsonObject>()
        var connected = false
        var closed = false
        var serverClock = 50_000.0
        private var n = 0

        override fun connect() {
            connected = true
            if (state.value == null) state.value = empty()
        }

        override suspend fun request(msg: JsonObject): JsonObject {
            sent += msg
            val s = state.value!!
            when (msg["type"]!!.jsonPrimitive.content) {
                "queue.add" -> {
                    val id = "e${++n}"
                    val item = song(msg["itemId"]!!.jsonPrimitive.content)
                    state.value = if (s.current == null) {
                        s.copy(version = s.version + 1, current = CurrentEntry(id, item = item),
                            timeline = Timeline(TimelineState.PLAYING, id, serverClock.toLong(), 0))
                    } else {
                        s.copy(version = s.version + 1, queue = s.queue + WaitingEntry(id, item = item))
                    }
                    return buildJsonObject { put("entryId", id); put("itemId", item.id) }
                }
                "pause" -> state.value = s.copy(version = s.version + 1, timeline = s.timeline.copy(state = TimelineState.PAUSED))
                "seek" -> state.value = s.copy(version = s.version + 1, timeline = s.timeline.copy(anchorPositionMs = msg["positionMs"]!!.jsonPrimitive.long))
            }
            return buildJsonObject { }
        }

        override fun serverNow(): Double = serverClock

        override fun close() {
            closed = true
        }

        fun empty() = RoomState(1, RoomInfo(id = "id-$room", name = "Lounge", controlMode = "owner"), Timeline(TimelineState.IDLE))
    }

    private class Rig {
        val f = AloneFixture()
        val store = MemoryKeyValueStore()
        val opened = mutableListOf<FakeRoom>()
        var nextState: RoomState? = null
        val switcher = RoomSwitcher(f.session, store, { room, mode, windowId ->
            FakeRoom(room, mode, windowId, nextState).also { opened += it }
        }, windowId = "0123456789abcdef0123456789abcdef")
    }

    @Test
    fun joiningSetsTheLocalStateAsideAndRestoreBringsItBack() {
        val r = Rig()
        r.f.session.add(listOf(song("a"), song("b")))
        r.f.advance(4_000.0)
        val room = r.switcher.join("lounge", "Lounge", RoomMode.REMOTE) as FakeRoom
        assertTrue(room.connected)
        assertEquals("lounge", room.room)
        assertEquals(RoomMode.REMOTE, room.mode)
        assertEquals("0123456789abcdef0123456789abcdef", room.windowId, "the install's window id")
        assertEquals(AwayInRoom("lounge", "Lounge", resumePlaying = true), r.switcher.away.value)
        assertEquals(TimelineState.PAUSED, r.f.session.currentTimeline.state)
        assertEquals(4_000, r.f.finished.single().playedMs, "the play ends when the room is joined")
        assertTrue(room.sent.isEmpty(), "joining sends nothing but the socket's join")
        // another room: the old socket closes, the saved state stays as it is
        val second = r.switcher.join("other", "Other") as FakeRoom
        assertTrue(room.closed)
        assertEquals(true, r.switcher.away.value?.resumePlaying)
        r.f.advance(60_000.0)
        r.switcher.leave(LeaveChoice.RESTORE)
        assertTrue(second.closed)
        assertNull(r.switcher.away.value)
        assertNull(r.switcher.room.value)
        assertEquals("a", r.f.session.currentId)
        assertEquals(TimelineState.PLAYING, r.f.session.currentTimeline.state, "it played when the room was joined")
        assertEquals(4_000.0, r.f.session.positionMs())
        assertEquals(listOf("b"), r.f.session.waitingIds)
        r.switcher.leave(LeaveChoice.FORK) // not in a room: nothing
        assertEquals("a", r.f.session.currentId)
    }

    @Test
    fun switchingToAloneModeOfflineLeavesTheRoomForGoodWithTheForksSongAndQueue() {
        val r = Rig()
        r.f.session.add(listOf(song("mine")))
        val room = r.switcher.join("lounge", "Lounge") as FakeRoom
        // The connection is lost; "Switch to alone mode" with the fork's song at its position and both sections.
        r.switcher.leaveWith(AloneCopy(song("b"), positionMs = 12_000, playing = true, queue = listOf(song("c"), song("auto"))))
        assertTrue(room.closed, "the socket closed: not rejoined once the connection is back")
        assertNull(r.switcher.away.value)
        assertNull(r.switcher.room.value)
        assertNull(r.store.getOrNull(RoomSwitcher.KEY_AWAY), "not rejoined at the next start either")
        assertEquals("b", r.f.session.currentId)
        assertEquals(12_000.0, r.f.session.positionMs())
        assertEquals(TimelineState.PLAYING, r.f.session.currentTimeline.state)
        assertEquals(listOf("c", "auto"), r.f.session.waitingIds)
        // Not in a room: nothing.
        r.switcher.leaveWith(AloneCopy.EMPTY)
        assertEquals("b", r.f.session.currentId)
    }

    @Test
    fun forkTakesTheRoomsSongPositionAndManualQueue() {
        val r = Rig()
        r.f.session.add(listOf(song("mine")))
        r.nextState = RoomState(
            version = 7,
            room = RoomInfo(id = "r1", name = "Lounge", controlMode = "vote"),
            timeline = Timeline(TimelineState.PLAYING, "c1", anchorServerMs = 40_000, anchorPositionMs = 1_000),
            current = CurrentEntry("c1", item = song("roomsong", durationMs = 200_000)),
            queue = listOf(
                WaitingEntry("w1", item = song("req1")),
                WaitingEntry("w2", item = song("fromplaylist"), section = "autoplay"),
                WaitingEntry("w3", item = song("req2")),
            ),
        )
        val room = r.switcher.join("lounge") as FakeRoom
        room.serverClock = 52_000.0
        r.switcher.leave(LeaveChoice.FORK)
        assertTrue(room.closed)
        assertEquals("roomsong", r.f.session.currentId)
        assertEquals(13_000.0, r.f.session.positionMs(), "the room's position when it was left")
        assertEquals(TimelineState.PLAYING, r.f.session.currentTimeline.state)
        assertEquals(listOf("req1", "req2"), r.f.session.waitingIds, "the manually added section only")
        assertTrue(r.f.session.state.value.history.isEmpty(), "the old local entries aren't in any history")
        assertNull(r.store.get(RoomSwitcher.KEY_AWAY))
    }

    @Test
    fun newRoomMovesTheLocalSongAndQueueIntoTheRoom() = runTest {
        val r = Rig()
        r.f.session.add(listOf(song("a"), song("b"), song("c")))
        r.f.advance(12_000.0)
        r.f.session.pause()
        val result = r.switcher.newRoom("new-room", "New")
        val room = r.opened.single()
        assertEquals(listOf("queue.add", "queue.add", "queue.add", "pause", "seek"), room.sent.map { it["type"]!!.jsonPrimitive.content })
        assertEquals(listOf("a", "b", "c"), room.sent.take(3).map { it["itemId"]!!.jsonPrimitive.content })
        assertEquals(12_000, room.sent.last()["positionMs"]!!.jsonPrimitive.long)
        assertEquals(listOf("e1", "e2", "e3"), result.entryIds)
        val s = room.state.value!!
        assertEquals("a", s.current?.item?.id)
        assertEquals(TimelineState.PAUSED, s.timeline.state)
        assertEquals(12_000, s.timeline.anchorPositionMs)
        // the local state is empty now; restore brings back nothing
        assertNull(r.f.session.currentId)
        assertTrue(r.f.session.waiting.isEmpty())
        assertEquals(AwayInRoom("new-room", "New", false), r.switcher.away.value)
        r.switcher.leave(LeaveChoice.RESTORE)
        assertNull(r.f.session.currentId)
    }

    @Test
    fun aPlayingSongMovesPlaying() = runTest {
        val r = Rig()
        r.f.session.add(listOf(song("a")))
        r.f.advance(3_000.0)
        r.switcher.newRoom("n")
        val room = r.opened.single()
        assertEquals(listOf("queue.add", "seek"), room.sent.map { it["type"]!!.jsonPrimitive.content })
        assertEquals(TimelineState.PLAYING, room.state.value!!.timeline.state)
        // nothing local: nothing is sent
        val q = Rig()
        q.switcher.newRoom("m")
        assertTrue(q.opened.single().sent.isEmpty())
    }

    @Test
    fun theAwayStateSurvivesARestartAndTheQuestionsTexts() {
        val r = Rig()
        r.switcher.join("lounge", "Lounge")
        val again = RoomSwitcher(r.f.session, r.store, { _, _, _ -> error("not opened") }, "0123456789abcdef0123456789abcdef")
        assertEquals(AwayInRoom("lounge", "Lounge", false), again.away.value)
        val leaving = leaveOffer("Lounge", deleted = false)
        assertTrue(leaving.question.contains("Leave “Lounge”"))
        assertTrue(leaving.cancellable)
        assertTrue(leaving.fork != leaving.restore)
        val deleted = leaveOffer("Lounge", deleted = true)
        assertTrue(deleted.question.contains("was deleted"))
        assertFalse(deleted.cancellable)
        assertTrue(leaveOffer("  ", deleted = false).question.contains("the room"))
    }
}
