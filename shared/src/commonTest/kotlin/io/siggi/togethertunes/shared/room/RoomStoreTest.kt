package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayStopped
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.Presence
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.ServerMessage
import io.siggi.togethertunes.shared.api.model.SkipVotes
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RoomStoreTest {
    private fun item(id: String, durationMs: Long? = 180_000) = RoomItem(id = id, title = "Song $id", durationMs = durationMs)

    private fun waiting(id: String, section: String = "manual") = WaitingEntry(entryId = id, item = item("i$id"), section = section)

    private fun state(
        version: Long = 1,
        timeline: Timeline = Timeline(state = "playing", entryId = "c", anchorServerMs = 10_000, anchorPositionMs = 0),
        current: CurrentEntry? = CurrentEntry(entryId = "c", item = item("ic")),
        queue: List<WaitingEntry> = emptyList(),
        you: RoomStateYou = RoomStateYou(identified = true, canVote = true, canRequest = true),
        suggestions: List<WaitingEntry> = emptyList(),
        skipVotes: SkipVotes? = null,
        presence: Presence = Presence(),
        outputs: List<OutputView> = emptyList(),
        autoplayStopped: AutoplayStopped? = null,
    ) = RoomState(
        version = version,
        room = RoomInfo(id = "r1", slug = "testroom", name = "Test room", controlMode = "vote", you = you, autoplayStopped = autoplayStopped),
        timeline = timeline,
        current = current,
        queue = queue,
        suggestions = suggestions,
        history = listOf(RoomHistoryEntry(entryId = "h1", state = "played", item = item("ih"), playedAt = 5_000)),
        skipVotes = skipVotes,
        presence = presence,
        outputs = outputs,
    )

    // --- panels.test.mjs ----------------------------------------------------------------------------

    @Test
    fun theQueueSplitsIntoRequestsAndFromPlaylistInOrder() {
        val q = listOf(waiting("a"), waiting("b", "autoplay"), waiting("c", "something-newer"), waiting("d", "autoplay"))
        val s = QueueSections.of(q)
        assertEquals(listOf("a", "c"), s.requests.map { it.entryId })
        assertEquals(listOf("b", "d"), s.fromPlaylist.map { it.entryId })
        assertEquals(listOf("a", "b", "c", "d"), s.all.map { it.entryId })
        assertTrue(QueueSections.of(emptyList()).isEmpty)
    }

    @Test
    fun aMissingSectionIsARequest() {
        // The web's entries may lack `section` (older servers): the model's default is `manual`.
        val parsed = ServerMessage.parse(
            """{"type":"state","version":1,"room":{"id":"r","name":"R","controlMode":"open"},"timeline":{"state":"idle"},""" +
                """"queue":[{"entryId":"a","item":{"id":"i"}},{"entryId":"b","item":{"id":"j"},"section":"autoplay"}]}""",
        ) as ServerMessage.State
        val s = QueueSections.of(parsed.state.queue)
        assertEquals(listOf("a"), s.requests.map { it.entryId })
        assertEquals(listOf("b"), s.fromPlaylist.map { it.entryId })
    }

    // --- listensync.test.mjs "delayed start" ---------------------------------------------------------

    @Test
    fun delayedStartIsSilentUntilTheEntryStartsThenZero() {
        val t = Timeline(state = "playing", anchorServerMs = 10_000, anchorPositionMs = 0)
        assertEquals(2500.0, msUntilStart(t, 7_500.0))
        assertEquals(0.0, msUntilStart(t, 10_000.0))
        assertEquals(0.0, msUntilStart(t, 12_000.0))
        // an ordinary anchor (now, position ≥ 0) has started
        assertEquals(0.0, msUntilStart(Timeline(state = "playing", anchorServerMs = 10_000, anchorPositionMs = 3000), 9_000.0))
        // paused and idle timelines never wait to start
        assertEquals(0.0, msUntilStart(Timeline(state = "paused", anchorServerMs = 10_000, anchorPositionMs = 0), 7_500.0))
        assertEquals(0.0, msUntilStart(Timeline(state = "idle", anchorServerMs = 0, anchorPositionMs = 0), 7_500.0))
    }

    // --- positions ----------------------------------------------------------------------------------

    @Test
    fun aSkipsStartUpTo4sAheadShowsTheEntryAtZeroUntilItStarts() {
        // The server anchors a skip's next entry up to 4 s in the future (rooms.md#room-state).
        val v = RoomView.of(state(timeline = Timeline("playing", "c", anchorServerMs = 14_000, anchorPositionMs = 0)))
        val before = v.position(10_000.0)
        assertEquals("c", before.entryId)
        assertTrue(before.playing)
        assertTrue(before.starting)
        assertEquals(4000.0, before.msUntilStart)
        assertEquals(0.0, before.positionMs)
        assertEquals(0.0, before.shownMs)
        val at = v.position(14_000.0)
        assertFalse(at.starting)
        assertEquals(0.0, at.positionMs)
        assertEquals(1500.0, v.position(15_500.0).positionMs)
    }

    @Test
    fun aGapWithTheTransitionCardIsADelayedStartOfTheNextEntry() {
        // gapMs 5000 after a natural end: the next entry is current at once, starting 5 s later; the
        // server may also express it as a negative position anchored now.
        val v = RoomView.of(state(timeline = Timeline("playing", "c", anchorServerMs = 20_000, anchorPositionMs = -5000)))
        assertEquals(5000.0, v.position(20_000.0).msUntilStart)
        assertEquals(0.0, v.position(20_000.0).shownMs)
        assertEquals(1000.0, v.position(24_000.0).msUntilStart)
        assertEquals(0.0, v.position(25_000.0).msUntilStart)
        assertEquals(250.0, v.position(25_250.0).positionMs)
    }

    @Test
    fun pausedAndUnknownStatesFreezeAndTheBarClampsToTheDuration() {
        val paused = RoomView.of(state(timeline = Timeline("paused", "c", 10_000, 42_000)))
        assertEquals(42_000.0, paused.position(99_000.0).positionMs)
        assertFalse(paused.position(99_000.0).playing)
        val unknown = RoomView.of(state(timeline = Timeline("buffering", "c", 10_000, 1_000)))
        assertEquals(1_000.0, unknown.position(99_000.0).positionMs)
        assertEquals(0.0, unknown.position(0.0).msUntilStart)
        val over = RoomView.of(state(timeline = Timeline("playing", "c", 10_000, 179_000)))
        assertEquals(181_000.0, over.position(12_000.0).positionMs)
        assertEquals(180_000.0, over.position(12_000.0).shownMs)
        val noLength = RoomView.of(state(current = CurrentEntry(entryId = "c", item = item("ic", durationMs = null))))
        assertEquals(5_000.0, noLength.position(15_000.0).shownMs)
        val idle = RoomView.of(state(timeline = Timeline("idle"), current = null))
        assertTrue(idle.position(1.0).idle)
        assertNull(idle.position(1.0).entryId)
    }

    // --- the store ----------------------------------------------------------------------------------

    @Test
    fun theStoreExposesEveryPartAndClearsThemAgain() {
        var now = 11_000.0
        val store = RoomStore { now }
        assertNull(store.view.value)
        assertNull(store.position())
        val alice = Actor(kind = "user", id = "u1", name = "Alice")
        val s = state(
            queue = listOf(waiting("a"), waiting("b", "autoplay")),
            suggestions = listOf(waiting("s")),
            you = RoomStateYou(identified = true, canVote = true, restriction = RoomRestriction(kind = "timeout", until = 99)),
            skipVotes = SkipVotes("c", 1, 3),
            presence = Presence(listening = 2, remote = 1, people = listOf(PresentPerson(alice, "remote"))),
            outputs = listOf(OutputView(kind = "hls", status = "ready", estimatedDelayMs = 9000)),
            autoplayStopped = AutoplayStopped(at = 5, reason = "nobody", minutes = 45),
        )
        store.update(s)
        val v = assertNotNull(store.view.value)
        assertEquals(1, v.version)
        assertEquals("Test room", store.room.value?.name)
        assertEquals("timeout", store.you.value?.restriction?.kind)
        assertEquals(true, store.you.value?.canVote)
        assertEquals("c", store.current.value?.entryId)
        assertEquals("playing", store.timeline.value?.state)
        assertEquals(listOf("a"), store.queue.value.requests.map { it.entryId })
        assertEquals(listOf("b"), store.queue.value.fromPlaylist.map { it.entryId })
        assertEquals(listOf("s"), store.suggestions.value.map { it.entryId })
        assertEquals(listOf("h1"), store.history.value.map { it.entryId })
        assertEquals(SkipVotes("c", 1, 3), store.skipVotes.value)
        assertEquals(listOf("Alice"), store.presence.value.people.map { it.actor.name })
        assertEquals(9000L, store.outputs.value.single().estimatedDelayMs)
        assertEquals(45, v.autoplayStopped?.minutes)
        assertEquals(1000.0, store.position()?.positionMs)
        now = 12_500.0
        assertEquals(2500.0, store.position()?.positionMs)
        assertEquals(12_500.0, store.serverNowMs())
        assertEquals(500.0, store.position(10_500.0)?.positionMs)

        store.update(null)
        assertNull(store.view.value)
        assertNull(store.room.value)
        assertNull(store.you.value)
        assertNull(store.current.value)
        assertNull(store.timeline.value)
        assertTrue(store.queue.value.isEmpty)
        assertTrue(store.suggestions.value.isEmpty())
        assertTrue(store.history.value.isEmpty())
        assertNull(store.skipVotes.value)
        assertEquals(Presence(), store.presence.value)
        assertTrue(store.outputs.value.isEmpty())
        assertNull(store.position())
    }

    @Test
    fun aPartFlowKeepsItsValueWhenOnlyAnotherPartChanged() {
        val store = RoomStore { 0.0 }
        val s1 = state(queue = listOf(waiting("a")))
        store.update(s1)
        val queue = store.queue.value
        val current = store.current.value
        // A presence delta: a new version, the queue and current unchanged.
        store.update(s1.copy(version = 2, presence = Presence(listening = 3)))
        assertSame(queue, store.queue.value)
        assertSame(current, store.current.value)
        assertEquals(3, store.presence.value.listening)
        assertEquals(2, store.view.value?.version)
    }

    @Test
    fun positionsTickWhilePlayingAndOnceWhilePaused() = runTest {
        val store = RoomStore { testScheduler.currentTime.toDouble() }
        // Starts 600 ms ahead: the first ticks are at 0, then one lands exactly on the start.
        store.update(state(timeline = Timeline("playing", "c", anchorServerMs = 600, anchorPositionMs = 0)))
        val seen = ArrayList<RoomPosition?>()
        val job = launch { store.positions(250).take(6).toList(seen) }
        runCurrent()
        advanceTimeBy(1_100)
        runCurrent()
        job.join()
        assertEquals(listOf(600.0, 350.0, 100.0, 0.0, 0.0, 0.0), seen.map { it!!.msUntilStart })
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 250.0, 500.0), seen.map { it!!.positionMs })

        // Paused: one value, then the next on a state change (no ticks in between).
        val paused = ArrayList<RoomPosition?>()
        store.update(state(timeline = Timeline("paused", "c", 0, 7_000)))
        val job2 = launch { store.positions(250).toList(paused) }
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(7_000.0), paused.map { it!!.positionMs })
        store.update(null)
        runCurrent()
        assertEquals(2, paused.size)
        assertNull(paused.last())
        job2.cancel()
    }
}
