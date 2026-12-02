package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.SkipVotes
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [RoomFork], the read-only local timeline of a room while the connection is lost: the current entry continues, the
 * queue follows in its last order with the room's gap, entries without a local copy (or not ready) are skipped, a
 * pending lookup waits, no autoplay (it runs out), nothing is allowed, and only the songs the fork started count as
 * offline plays.
 */
class RoomForkTest {
    private fun song(id: String, durationMs: Long? = 60_000, status: String = EntryStatus.READY) =
        RoomItem(id = id, kind = "audio", status = status, title = id, durationMs = durationMs, audioUrl = "/media/$id/v/1/audio.m4a")

    private fun entry(item: RoomItem, section: String = QueueSection.MANUAL, status: String = EntryStatus.READY) =
        WaitingEntry(entryId = "e-${item.id}", item = item, section = section, status = status)

    private fun state(
        current: RoomItem?,
        queue: List<WaitingEntry>,
        anchorServerMs: Long = 1_000_000,
        anchorPositionMs: Long = 0,
        playing: Boolean = true,
        gapMs: Long = 0,
    ) = RoomState(
        version = 7,
        room = RoomInfo(
            id = "room-1", name = "Room", controlMode = "open", settings = RoomSettings(gapMs = gapMs),
            you = RoomStateYou(role = "member", identified = true, canVote = true, canRequest = true, canRequestLibrary = true, canSkip = true, canModerate = true),
        ),
        timeline = if (current == null) {
            Timeline(TimelineState.IDLE)
        } else {
            Timeline(if (playing) TimelineState.PLAYING else TimelineState.PAUSED, "e-${current.id}", anchorServerMs, anchorPositionMs)
        },
        current = current?.let { CurrentEntry(entryId = "e-${it.id}", item = it) },
        queue = queue,
        skipVotes = SkipVotes(entryId = "e-a", votes = 1, needed = 2),
    )

    @Test
    fun theCurrentEntryContinuesThenTheQueueInItsOrderWithTheGapSkippingWhatIsNotLocal() {
        val a = song("a")
        val b = song("b", durationMs = 30_000)
        val c = song("c")
        val d = song("d", durationMs = 20_000)
        val local = setOf("a", "b", "d")
        // The room was 40 s into a (60 s) when the connection went.
        val fork = RoomFork(
            state(a, listOf(entry(b), entry(c), entry(d, QueueSection.AUTOPLAY)), anchorServerMs = 1_000_000, anchorPositionMs = 40_000, gapMs = 2_000),
        ) { _, item -> item.id in local }

        // Read-only: nothing allowed, no skip votes; the role stays.
        val you = fork.state.room.you
        assertFalse(you.canVote || you.canRequest || you.canRequestLibrary || you.canSkip || you.canModerate)
        assertEquals("member", you.role)
        assertNull(fork.state.skipVotes)

        assertEquals(1_020_000.0, fork.nextChangeAt())
        assertEquals(emptyList(), fork.advance(1_010_000.0))
        assertEquals("e-a", fork.state.current?.entryId, "a continues mid-song")
        assertEquals(listOf("e-b", "e-d"), fork.state.queue.map { it.entryId }, "c has no local copy: skipped")

        // a ends at 1 020 000: b starts after the 2 s gap (a delayed start), a wasn't the fork's (not an offline play).
        assertEquals(emptyList(), fork.advance(1_020_000.0))
        assertEquals("e-b", fork.state.current?.entryId)
        assertEquals(Timeline(TimelineState.PLAYING, "e-b", 1_022_000, 0), fork.state.timeline)
        assertEquals(listOf("e-d"), fork.state.queue.map { it.entryId })
        assertEquals("e-a", fork.state.history.first().entryId)
        assertEquals(1_052_000.0, fork.nextChangeAt())

        // b ends: d (From Playlist) follows. b was the fork's: an offline play.
        assertEquals(listOf(ForkPlay("b", 1_022_000, 30_000)), fork.advance(1_052_000.0))
        assertEquals("e-d", fork.state.current?.entryId)
        assertEquals(QueueSection.AUTOPLAY, fork.state.current?.section)
        assertEquals(Timeline(TimelineState.PLAYING, "e-d", 1_054_000, 0), fork.state.timeline)
        assertEquals(emptyList(), fork.state.queue)
        assertFalse(fork.ranOut)

        // d ends: nothing left and no autoplay, the fork has run out.
        assertEquals(listOf(ForkPlay("d", 1_054_000, 20_000)), fork.advance(1_074_500.0))
        assertTrue(fork.ranOut)
        assertNull(fork.state.current)
        assertEquals(TimelineState.IDLE, fork.state.timeline.state)
        assertNull(fork.nextChangeAt())
        assertEquals(listOf("e-d", "e-b", "e-a"), fork.state.history.take(3).map { it.entryId })
        assertEquals(emptyList(), fork.advance(2_000_000.0))
    }

    @Test
    fun severalEntriesThatEndedMeanwhileAreCaughtUpInOneAdvance() {
        val fork = RoomFork(state(song("a"), listOf(entry(song("b", 10_000)), entry(song("c", 10_000))), anchorPositionMs = 55_000)) { _, _ -> true }
        // a ends at +5 s, b at +15 s, c at +25 s.
        val plays = fork.advance(1_017_000.0)
        assertEquals(listOf(ForkPlay("b", 1_005_000, 10_000)), plays)
        assertEquals("e-c", fork.state.current?.entryId)
        assertEquals(1_015_000L, fork.state.timeline.anchorServerMs)
    }

    @Test
    fun aPausedRoomStaysPausedAndAnIdleOneHasRunOut() {
        val paused = RoomFork(state(song("a"), listOf(entry(song("b"))), anchorPositionMs = 10_000, playing = false)) { _, _ -> true }
        assertNull(paused.nextChangeAt())
        assertEquals(emptyList(), paused.advance(5_000_000.0))
        assertEquals("e-a", paused.state.current?.entryId)
        assertEquals(TimelineState.PAUSED, paused.state.timeline.state)
        assertFalse(paused.ranOut)

        val idle = RoomFork(state(null, emptyList())) { _, _ -> true }
        assertTrue(idle.ranOut)
    }

    @Test
    fun aPendingLookupWaitsAndEntriesNotReadyAreSkipped() {
        val b = song("b")
        val c = song("c")
        var pending = true
        val fork = RoomFork(
            state(song("a"), listOf(entry(song("p", status = EntryStatus.PROCESSING)), entry(b, status = EntryStatus.FAILED), entry(c)), anchorPositionMs = 59_000),
        ) { _, item -> if (item.id == "c" && pending) null else true }

        assertEquals(emptyList(), fork.advance(1_001_000.0))
        // The entries not ready are skipped; c is still being looked up: the fork waits (a stays as it ended).
        assertEquals("e-a", fork.state.current?.entryId)
        assertEquals(listOf("e-c"), fork.state.queue.map { it.entryId })
        assertNull(fork.nextChangeAt())

        pending = false
        fork.advance(1_003_000.0)
        assertEquals("e-c", fork.state.current?.entryId)
        assertEquals(1_001_000L, fork.state.timeline.anchorServerMs, "from when a ended")
    }

    @Test
    fun aCurrentEntryThatCantPlayHereIsSkippedAtOnce() {
        val fork = RoomFork(state(song("a"), listOf(entry(song("x")), entry(song("b")))), ) { _, item -> item.id != "x" }
        assertEquals(emptyList(), fork.skipCurrent(1_030_000.0))
        assertEquals("e-b", fork.state.current?.entryId)
        assertEquals(1_030_000L, fork.state.timeline.anchorServerMs)
        // b fails too: nothing left.
        fork.skipCurrent(1_031_000.0)
        assertTrue(fork.ranOut)
    }
}
