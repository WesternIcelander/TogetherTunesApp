package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.PlannedNext
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.ServerMessage
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayer
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerModel
import io.siggi.togethertunes.shared.player.FakePlayerOp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.key
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The planned next entry (`timeline.next`, rooms.md#planned-next; the web's `effectiveState` in
 * `listensync.ts` and its `listenplayer` test): the engine starts it on time by itself, the server's
 * state then confirms it without a seek or reload, another entry or anchor is followed like a skip, a
 * plan that changes before the commit preloads the new entry, and without a plan (older servers) the
 * switch waits for the server as before.
 */
class PlannedNextTest {
    private class Env(model: FakePlayerModel) {
        val clock = VirtualClock(0.0)
        val library = FakeMediaLibrary()
        val factory = FakePlayerFactory(clock, model, library)
        val serverOffsetMs = 1_800_000_000_000.0
        val engine = SyncEngine(
            players = factory,
            sources = SourceResolver { _, item, choice ->
                val chosen = chooseSource(item, { true }, choice.avoidOriginal, choice.audioOnly) ?: return@SourceResolver null
                item.durationMs?.let { library.durations[chosen.url] = it.toDouble() }
                PlaySource(MediaSource.Url(chosen.url, hasVideo = chosen.video), chosen.gainDb, chosen.original)
            },
            serverNow = { serverOffsetMs + clock.now },
            now = { clock.now },
            scheduler = clock,
        )
        var state: RoomState? = null
        var version = 1L

        fun s(ms: Double): Long = (serverOffsetMs + ms).toLong()

        fun update(st: RoomState) {
            state = st
            engine.update(st)
        }

        /** The player that has [itemId]'s file loaded (null: none). */
        fun playerOf(itemId: String): FakePlayer? = factory.players.firstOrNull { it.source?.key == url(itemId) }

        /** Where the timeline the player follows is now: the planned next entry once it is due. */
        fun timelineNow(): Timeline = effectiveState(state!!, serverOffsetMs + clock.now).timeline

        fun runTo(t: Double, sample: (Double) -> Unit = {}) {
            while (clock.now + 5 <= t) {
                clock.advanceBy(5.0)
                sample(clock.now)
            }
            clock.advanceTo(t)
        }
    }

    /** AVPlayer: exact scheduled starts. */
    private val scheduled = FakePlayerModel(loadMs = 300.0, seekMs = 120.0, scheduledStart = true, startLatencyMs = 300.0, rateChangeLossMs = 30.0)

    /** ExoPlayer / libmpv: a seek and play. */
    private val seeking = FakePlayerModel(loadMs = 300.0, seekMs = 40.0)

    private fun item(id: String, durationMs: Long = 120_000) =
        RoomItem(id = id, kind = "audio", status = "ready", durationMs = durationMs, title = id, audioUrl = url(id))

    private fun waiting(entryId: String, item: RoomItem) = WaitingEntry(entryId = entryId, item = item)

    /** e1 (item a1, 120 s) playing from [anchorServerMs]; then the [queue]; [next] the plan. */
    private fun Env.playing(anchorServerMs: Long, queue: List<WaitingEntry>, next: PlannedNext?, current: Pair<String, RoomItem> = "e1" to item("a1")) =
        RoomState(
            version = version++,
            room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
            timeline = Timeline(TimelineState.PLAYING, current.first, anchorServerMs, 0, next),
            current = CurrentEntry(entryId = current.first, item = current.second),
            queue = queue,
        )

    private fun FakePlayer.count(kind: (FakePlayerOp) -> Boolean) = ops.count(kind)

    private fun FakePlayer.seeksAndStarts() = count { it is FakePlayerOp.Seek || it is FakePlayerOp.StartAt }

    private fun FakePlayer.loads() = count { it is FakePlayerOp.Load }

    /**
     * The worst heard drift of the player that plays [itemId] against the followed timeline, while that
     * timeline is on [itemId]'s entry and the player plays (from [from] on, if given).
     */
    private fun Env.worstDrift(itemId: String, until: Double, from: Double = 0.0): Double {
        var worst = 0.0
        runTo(until) { now ->
            val p = playerOf(itemId) ?: return@runTo
            val t = timelineNow()
            val cur = effectiveState(state!!, serverOffsetMs + now).current
            if (now < from || cur?.item?.id != itemId) return@runTo
            if (p.paused || p.seeking || p.readyState != ReadyState.READY) return@runTo
            worst = maxOf(worst, abs(p.heardPositionMs - positionAt(t, serverOffsetMs + clock.now)))
        }
        return worst
    }

    // e1 started 110 s ago: it ends at 10 s on the test clock, when e2 is planned (gap 0).
    private val endAt = 10_000.0

    @Test
    fun thePlannedNextStartsOnTimeWithoutTheServersMessageAndTheStateConfirmsIt() {
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        val plan = PlannedNext("e2", env.s(endAt), committed = false)
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2), waiting("e3", item("a3"))), plan))
        env.runTo(5000.0)
        val next = env.playerOf("a2")!!
        assertTrue(next.paused, "preloaded, paused")
        assertEquals(0.0, next.gain, "silent while preloaded")
        // Committed 5 s before the end (a timeline message with only that change).
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2), waiting("e3", item("a3"))), plan.copy(committed = true)))
        env.runTo(endAt - 1)
        assertEquals(1, next.count { it is FakePlayerOp.StartAt }, "handed its start ahead: ${next.ops}")
        val start = next.ops.filterIsInstance<FakePlayerOp.StartAt>().single()
        assertTrue(start.inMs in 1.0..PLANNED_START_ARM_MS, "armed ${start.inMs} ms ahead")
        assertEquals(0.0, next.heardPositionMs, "still silent at 0 before its time")
        // Its time: no message from the server, and it plays on the timeline from 0:00.
        val worst = env.worstDrift("a2", endAt + 2000)
        assertTrue(worst < 1.0, "on time: worst drift $worst")
        assertEquals("e2", env.engine.debug().entryId)
        assertNull(env.playerOf("a1"), "the ended entry was emptied")
        assertEquals(1.0, next.gain)
        // The server's state arrives late and confirms it: same entry and anchor. Nothing changes.
        val opsBefore = next.ops.size
        env.update(env.playing(env.s(endAt), listOf(waiting("e3", item("a3"))), PlannedNext("e3", env.s(endAt + 120_000), false), current = "e2" to a2))
        val after = env.worstDrift("a2", endAt + 8000)
        assertTrue(after < 1.0, "still on time: $after")
        val newOps = next.ops.drop(opsBefore)
        assertTrue(newOps.none { it is FakePlayerOp.Seek || it is FakePlayerOp.StartAt || it is FakePlayerOp.Load || it is FakePlayerOp.Pause }, "no seek, no reload: $newOps")
        assertTrue(newOps.none { it is FakePlayerOp.Rate }, "no nudge: $newOps")
    }

    @Test
    fun aPlayerWithoutScheduledStartsStartsAtThePlannedTimeByItself() {
        // ExoPlayer and libmpv: a timer ticks at the planned start; the preloaded player seeks and plays then.
        val env = Env(seeking)
        env.engine.start()
        val a2 = item("a2")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2)), PlannedNext("e2", env.s(endAt), true)))
        env.runTo(endAt - 1)
        val next = env.playerOf("a2")!!
        assertTrue(next.paused)
        env.runTo(endAt + 1)
        assertTrue(!next.paused, "started at its time without the server's message: ${next.ops}")
        assertEquals("e2", env.engine.debug().entryId)
        assertEquals(1, next.loads(), "the preloaded file, not a new load")
        // Lands within a seek's time and settles; the server's confirmation changes nothing.
        env.runTo(endAt + 4000)
        val opsBefore = next.ops.size
        env.update(env.playing(env.s(endAt), emptyList(), null, current = "e2" to a2))
        env.runTo(endAt + 6000)
        assertTrue(next.ops.drop(opsBefore).none { it is FakePlayerOp.Seek || it is FakePlayerOp.Load }, "no seek or load: ${next.ops.drop(opsBefore)}")
        val t = env.timelineNow()
        assertTrue(abs(next.heardPositionMs - positionAt(t, env.serverOffsetMs + env.clock.now)) < 50, "in sync")
    }

    @Test
    fun theServerNamingAnotherEntryIsFollowedLikeASkip() {
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        val a3 = item("a3")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2), waiting("e3", a3)), PlannedNext("e2", env.s(endAt), true)))
        env.runTo(endAt + 300)
        assertEquals("e2", env.engine.debug().entryId, "started the plan by itself")
        // A moderator moved e3 up at the last moment: the server's advance plays e3 (a delayed start).
        env.update(env.playing(env.s(endAt + 1000), listOf(waiting("e2", a2)), null, current = "e3" to a3))
        env.runTo(endAt + 1500)
        assertEquals("e3", env.engine.debug().entryId)
        val a2Player = env.playerOf("a2")
        assertTrue(a2Player == null || (a2Player.paused && a2Player.gain == 0.0), "the planned one stopped (kept only as a preload)")
        val worst = env.worstDrift("a3", endAt + 6000)
        assertTrue(worst < 1.0, "e3 on its timeline: $worst")
    }

    @Test
    fun theServerNamingAnotherAnchorIsFollowed() {
        // The advance ran more than 2 s late: the server anchored e2 at its own now, not the planned start.
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2)), PlannedNext("e2", env.s(endAt), true)))
        env.runTo(endAt + 2600)
        val next = env.playerOf("a2")!!
        env.update(env.playing(env.s(endAt + 2500), emptyList(), null, current = "e2" to a2))
        env.runTo(endAt + 4000)
        assertTrue(next.count { it is FakePlayerOp.StartAt } >= 2, "moved to the new anchor: ${next.ops}")
        val after = env.worstDrift("a2", endAt + 10_000)
        assertTrue(after < 1.0, "on the server's anchor: $after")
        assertSame(next, env.playerOf("a2"), "the same player, no reload")
        assertEquals(1, next.loads())
    }

    @Test
    fun aPlanThatChangesBeforeTheCommitPreloadsAndStartsTheNewEntry() {
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        val a3 = item("a3")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2), waiting("e3", a3)), PlannedNext("e2", env.s(endAt), false)))
        env.runTo(2000.0)
        assertTrue(env.playerOf("a2") != null, "e2 preloaded")
        // Votes moved e3 ahead (before the commit): the plan names e3.
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e3", a3), waiting("e2", a2)), PlannedNext("e3", env.s(endAt), false)))
        env.runTo(3000.0)
        assertNull(env.playerOf("a2"), "the old plan was let go")
        assertTrue(env.playerOf("a3") != null, "the new plan preloaded")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e3", a3), waiting("e2", a2)), PlannedNext("e3", env.s(endAt), true)))
        val worst = env.worstDrift("a3", endAt + 3000)
        assertEquals("e3", env.engine.debug().entryId)
        assertTrue(worst < 1.0, "e3 on time: $worst")
    }

    @Test
    fun anArmedStartIsCancelledWhenThePlanMovesAtTheLastMoment() {
        // Someone seeks the current entry back 30 s within the last second: the plan moves 30 s later.
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2)), PlannedNext("e2", env.s(endAt), true)))
        env.runTo(endAt - 500)
        val next = env.playerOf("a2")!!
        assertEquals(1, next.count { it is FakePlayerOp.StartAt }, "armed")
        env.update(env.playing(env.s(-80_000.0), listOf(waiting("e2", a2)), PlannedNext("e2", env.s(endAt + 30_000), false)))
        env.runTo(endAt + 1000)
        assertEquals("e1", env.engine.debug().entryId, "still the current entry")
        assertTrue(next.paused, "the armed start was cancelled")
        assertEquals(0.0, next.heardPositionMs, "never played")
        val worst = env.worstDrift("a2", endAt + 33_000)
        assertEquals("e2", env.engine.debug().entryId)
        assertTrue(worst < 1.0, "started at the new time: $worst")
    }

    @Test
    fun aGapsDelayedStartKeepsTheArmedStart() {
        // A 2 s transition gap: the server makes e2 current at e1's end, its start 2 s later; the armed
        // start stays as it is (same anchor), so it starts exactly then.
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        val startsAt = endAt + 2000
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2)), PlannedNext("e2", env.s(startsAt), true)))
        env.runTo(endAt + 50)
        env.update(env.playing(env.s(startsAt), emptyList(), null, current = "e2" to a2))
        env.runTo(startsAt - 1)
        val next = env.playerOf("a2")!!
        assertEquals(0.0, next.heardPositionMs, "silent in the gap")
        val worst = env.worstDrift("a2", startsAt + 3000)
        assertTrue(worst < 1.0, "on time after the gap: $worst")
        assertEquals(1, next.count { it is FakePlayerOp.StartAt }, "one start: ${next.ops}")
        assertEquals(1, next.loads())
    }

    @Test
    fun withoutAPlanTheSwitchWaitsForTheServerAsBefore() {
        // An older server: no timeline.next. The first ready queue entry is preloaded and plays once the
        // server says it is current.
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2)), null))
        env.runTo(endAt + 300)
        val next = env.playerOf("a2")!!
        assertTrue(next.paused, "not started without the server")
        assertEquals("e1", env.engine.debug().entryId)
        env.update(env.playing(env.s(endAt + 300), emptyList(), null, current = "e2" to a2))
        val worst = env.worstDrift("a2", endAt + 5000, from = endAt + 800)
        assertEquals("e2", env.engine.debug().entryId)
        assertEquals(1, next.loads(), "the preloaded file")
        assertTrue(worst < 1.0, "in sync: $worst")
    }

    @Test
    fun aTimelineMessageCarriesThePlan() {
        val msg = ServerMessage.parse(
            """{"type":"timeline","version":5,"timeline":{"state":"playing","entryId":"e1","anchorServerMs":1000,""" +
                """"anchorPositionMs":0,"next":{"entryId":"e2","startsAtServerMs":121000,"committed":true}}}""",
        )
        assertEquals(PlannedNext("e2", 121_000, true), (msg as ServerMessage.Timeline).timeline.next)
        val older = ServerMessage.parse("""{"type":"timeline","version":5,"timeline":{"state":"playing","entryId":"e1","anchorServerMs":1000,"anchorPositionMs":0}}""")
        assertNull((older as ServerMessage.Timeline).timeline.next)
    }

    @Test
    fun aPausedRoomStartsNothingByItself() {
        val env = Env(scheduled)
        env.engine.start()
        val a2 = item("a2")
        env.update(env.playing(env.s(-110_000.0), listOf(waiting("e2", a2)), PlannedNext("e2", env.s(endAt), true)))
        env.runTo(endAt - 3000)
        val st = env.playing(env.s(-110_000.0), listOf(waiting("e2", a2)), null)
        env.update(st.copy(timeline = Timeline(TimelineState.PAUSED, "e1", env.s(endAt - 3000), 117_000)))
        env.runTo(endAt + 2000)
        assertEquals("e1", env.engine.debug().entryId)
        assertTrue(env.factory.players.all { it.paused }, "nothing plays")
    }
}

private fun url(itemId: String) = "/media/$itemId/v/1/audio.m4a"
