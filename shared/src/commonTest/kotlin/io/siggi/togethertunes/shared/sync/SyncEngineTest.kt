package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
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
import io.siggi.togethertunes.shared.player.TimeRange
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [SyncEngine] on [FakePlayer]s and a virtual clock: the loop's own ticks, the corrections in both
 * modes, the end guard, stuck seeks, paused timelines, the delayed start, preloading, output-latency
 * compensation and the native players' quirks the sync spike measured. (The tick-by-tick comparison
 * with the web is [SyncEngineTraceTest].)
 */
class SyncEngineTest {
    private class Env(
        model: FakePlayerModel = FakePlayerModel(),
        mode: SyncMode = SyncMode.RATE,
        val serverOffsetMs: Double = 1_800_000_000_000.0,
    ) {
        val clock = VirtualClock(0.0)
        val library = FakeMediaLibrary()
        val factory = FakePlayerFactory(clock, model, library)
        val engine = SyncEngine(
            players = factory,
            // The files are as long as the items say.
            sources = SourceResolver { _, item, choice ->
                SyncEngineTraceTest.webSource(item, choice)?.also { src ->
                    item.durationMs?.let { library.durations[(src.media as MediaSource.Url).url] = it.toDouble() }
                }
            },
            serverNow = { serverNow() },
            now = { clock.now },
            scheduler = clock,
            mode = mode,
        )
        var state: RoomState? = null

        fun serverNow() = serverOffsetMs + clock.now

        /** The server time `ms` from the start of the test. */
        fun s(ms: Double): Long = (serverOffsetMs + ms).toLong()

        fun update(state: RoomState?) {
            this.state = state
            engine.update(state)
        }

        fun timelineMs(): Double = positionAt(state!!.timeline, serverNow())

        fun player(i: Int): FakePlayer = factory.players[i]

        /** The heard drift of player [i]: what the listener hears minus where the timeline is. */
        fun heardDrift(i: Int = 0): Double = player(i).heardPositionMs - timelineMs()

        /** Runs the clock to [t], collecting the heard drift every [every] ms. */
        fun runTo(t: Double, every: Double = 50.0, sample: (Double) -> Unit = {}) {
            while (clock.now + every <= t) {
                clock.advanceBy(every)
                sample(clock.now)
            }
            clock.advanceTo(t)
        }
    }

    private fun audio(id: String, durationMs: Long = 120_000) =
        RoomItem(id = id, kind = "audio", status = "ready", durationMs = durationMs, title = id, audioUrl = "/m/$id/audio.m4a")

    private fun video(id: String, durationMs: Long = 120_000) = RoomItem(
        id = id, kind = "video", status = "ready", durationMs = durationMs, title = id,
        audioUrl = "/m/$id/audio.m4a", videoUrl = "/m/$id/mezz.mp4",
    )

    private fun state(
        current: RoomItem?,
        anchorServerMs: Long,
        anchorPositionMs: Long,
        timelineState: String = TimelineState.PLAYING,
        entryId: String = "e1",
        next: Pair<String, RoomItem>? = null,
    ) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
        timeline = if (current == null) {
            Timeline(TimelineState.IDLE, null, anchorServerMs, 0)
        } else {
            Timeline(timelineState, entryId, anchorServerMs, anchorPositionMs)
        },
        current = current?.let { CurrentEntry(entryId = entryId, item = it) },
        queue = listOfNotNull(next?.let { WaitingEntry(entryId = it.first, item = it.second) }),
    )

    private fun FakePlayer.seeks() = ops.filterIsInstance<FakePlayerOp.Seek>()
    private fun FakePlayer.rates() = ops.filterIsInstance<FakePlayerOp.Rate>()

    @Test
    fun theLoopTicksByItselfAndHoldsTheTimeline() {
        val env = Env(FakePlayerModel(loadMs = 300.0, seekMs = 180.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        var worst = 0.0
        env.runTo(20_000.0) { if (it >= 6000) worst = maxOf(worst, abs(env.heardDrift())) }
        assertTrue(worst <= STEADY_MS, "worst drift after 6 s: $worst")
        val d = env.engine.debug()
        assertEquals(1.0, d.rate)
        assertEquals("/m/a1/audio.m4a", (d.source!!.media as MediaSource.Url).url)
        assertTrue(abs(d.player!!.leadMs - 180) <= 1, "lead ${d.player.leadMs}") // learnt: the seek's latency
        assertTrue(d.player.leadSamples >= 1)
        assertFalse(d.player.settling)
        assertEquals(1, env.factory.players.size)
    }

    @Test
    fun withoutLoadingMediaNothingIsAskedForAndThePlayersAreEmptied() {
        // Requests-only mode, or the sound held elsewhere (or not known yet): no source, no player.
        val clock = VirtualClock(0.0)
        val library = FakeMediaLibrary()
        val factory = FakePlayerFactory(clock, FakePlayerModel(), library)
        var asked = 0
        val engine = SyncEngine(
            players = factory,
            sources = SourceResolver { _, item, choice ->
                asked++
                SyncEngineTraceTest.webSource(item, choice)?.also { src ->
                    item.durationMs?.let { library.durations[(src.media as MediaSource.Url).url] = it.toDouble() }
                }
            },
            serverNow = { 1_800_000_000_000.0 + clock.now },
            now = { clock.now },
            scheduler = clock,
        )
        engine.loadsMedia = false
        engine.start()
        engine.update(state(video("v1"), 1_800_000_000_000, 0, next = "e2" to audio("a2", 10_000)))
        clock.advanceBy(2000.0)
        assertEquals(0, asked, "no source is asked for")
        assertTrue(factory.players.isEmpty(), "no player is made")
        assertNull(engine.debug().source)

        // Allowed: the current entry loads and starts as on joining.
        engine.loadsMedia = true
        clock.advanceBy(1000.0)
        val p = factory.players.single()
        assertFalse(p.paused)
        assertTrue(abs(p.positionMs - 3000) <= STEADY_MS + 40, "at ${p.positionMs}")

        // Taken away again (another window claimed the sound, or requests-only mode): stopped and emptied at once.
        val before = asked
        engine.loadsMedia = false
        assertTrue(p.paused)
        assertNull(p.source)
        assertEquals(0.0, p.gain)
        clock.advanceBy(2000.0)
        assertEquals(before, asked)
        assertTrue(factory.players.all { it.source == null })
        engine.release()
    }

    @Test
    fun stopAndStartTheLoop() {
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), 0))
        env.runTo(2000.0)
        assertFalse(env.player(0).paused)
        env.engine.stop()
        assertTrue(env.player(0).paused)
        assertNull(env.player(0).source)
        val opsAfterStop = env.factory.opLog.size
        env.clock.advanceBy(1000.0)
        assertEquals(opsAfterStop, env.factory.opLog.size, "no ticks after stop()")
        env.engine.update(state(audio("a1"), env.s(0.0), 0)) // an update plays again, the loop needs start()
        env.engine.start()
        env.runTo(6000.0)
        assertFalse(env.player(0).paused)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS)
        env.engine.release()
        assertTrue(env.player(0).released)
        env.engine.tick() // a no-op after release
    }

    @Test
    fun aFastPlayerClockIsCorrectedWithRateNudges() {
        val env = Env(FakePlayerModel(skewPpm = 25_000.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), 0))
        var worst = 0.0
        env.runTo(60_000.0) { if (it >= 3000) worst = maxOf(worst, abs(env.heardDrift())) }
        assertTrue(worst <= STEADY_MS + 15, "worst $worst")
        val rates = env.player(0).rates().map { it.rate }.toSet()
        assertTrue(rates.all { it == 0.97 || it == 1.0 }, "$rates")
        assertEquals(1, env.player(0).seeks().size, "only the start seek")
    }

    @Test
    fun seekModeIsAvailableBehindTheFlagAndNeverChangesTheRate() {
        val env = Env(FakePlayerModel(seekMs = 120.0, freezeMs = 300.0, skewPpm = 8000.0), mode = SyncMode.SEEK)
        assertEquals(SyncMode.SEEK, env.engine.mode)
        env.engine.start()
        env.update(state(video("v1"), env.s(-20_000.0), 0))
        var worst = 0.0
        env.runTo(60_000.0) {
            // Right after a seek the position stands still (freezeMs) until the landing has settled.
            val p = env.engine.debug().player!!
            if (it >= 10_000 && !p.settling && !p.seeking) worst = maxOf(worst, abs(env.heardDrift()))
        }
        assertTrue(env.player(0).rates().isEmpty(), "${env.player(0).rates()}")
        assertTrue(env.player(0).seeks().size >= 3, "corrected by seeks")
        // The band, plus what the 8000 ppm clock gains during a cooldown.
        assertTrue(worst <= SEEK_MODE_CONVERGED_MS + 30, "worst $worst")
    }

    @Test
    fun aRoomSeekIsAHardSeekAndTheLeadAimsAhead() {
        val env = Env(FakePlayerModel(seekMs = 200.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), 0))
        env.runTo(5000.0)
        val before = env.player(0).seeks().size
        env.update(state(audio("a1"), env.s(5000.0), 60_000))
        env.runTo(5050.0)
        val seek = env.player(0).seeks().drop(before).single()
        val lead = env.engine.debug().player!!.leadMs
        assertTrue(lead > 150, "lead $lead")
        assertEquals(60_000.0 + lead, seek.toMs, 1.0)
        env.runTo(8000.0)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS, "drift ${env.heardDrift()}")
    }

    @Test
    fun outputLatencyIsCompensated() {
        val env = Env(FakePlayerModel(outputLatencyMs = 150.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-10_000.0), 0))
        env.runTo(6000.0)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS, "heard drift ${env.heardDrift()}")
        assertTrue(env.player(0).truePositionMs - env.timelineMs() > 100, "the player runs ahead by the latency")
        assertEquals(150.0, env.engine.debug().outputLatencyMs)
        // Another output route (Bluetooth): the latency grows and the player catches up.
        env.player(0).outputLatencyMs = 400.0
        env.runTo(20_000.0)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS, "heard drift ${env.heardDrift()}")
        assertTrue(abs(env.engine.debug().driftMs!!) <= STEADY_MS)
    }

    @Test
    fun aSeekStuckFor5sReloadsThePlayer() {
        val env = Env(FakePlayerModel(seekMs = Double.POSITIVE_INFINITY))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        env.runTo(1000.0)
        val p = env.player(0)
        assertTrue(p.seeking)
        p.model = FakePlayerModel() // the reloaded pipeline seeks normally
        env.runTo(5000.0)
        assertEquals(0, env.engine.debug().player!!.reloads)
        env.runTo(6000.0)
        assertEquals(1, env.engine.debug().player!!.reloads)
        assertEquals(2, p.ops.count { it is FakePlayerOp.Load })
        env.runTo(10_000.0)
        assertFalse(p.seeking)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS, "drift ${env.heardDrift()}")
    }

    @Test
    fun aSeekThatStaysStuckReloadsLessAndLessOften() {
        // A fresh item whose bytes don't come (PLAN.md A12): reloading every 5 s started the file over each time
        // and kept it silent for minutes. The wait doubles per reload of the entry (5, 10, 20, 20 s).
        val env = Env(FakePlayerModel(seekMs = Double.POSITIVE_INFINITY))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        val reloadsAt = ArrayList<Double>()
        var last = 0
        env.runTo(60_000.0, every = 250.0) {
            val n = env.engine.debug().player!!.reloads
            if (n != last) {
                reloadsAt += it
                last = n
            }
        }
        assertEquals(4, reloadsAt.size, "reloads at $reloadsAt")
        val gaps = reloadsAt.zipWithNext { a, b -> b - a }
        assertTrue(abs(gaps[0] - 10_000) <= 500 && abs(gaps[1] - 20_000) <= 500 && abs(gaps[2] - 20_000) <= 500, "gaps $gaps")
    }

    @Test
    fun aSeekWhoseDataStillArrivesIsNotReloaded() {
        // The player's buffered data grows while the seek waits: its bytes are on their way, so it isn't stuck.
        val env = Env(FakePlayerModel(seekMs = Double.POSITIVE_INFINITY))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-30_000.0), 0))
        env.runTo(500.0)
        val p = env.player(0)
        assertTrue(p.seeking)
        var end = 0.0
        env.runTo(12_000.0, every = 1000.0) {
            end += 300.0
            p.bufferedRanges = listOf(TimeRange(0.0, end))
        }
        assertEquals(0, env.engine.debug().player!!.reloads)
        // Nothing more arrives: 5 s after the last growth it reloads.
        env.runTo(16_500.0)
        assertEquals(0, env.engine.debug().player!!.reloads)
        env.runTo(17_500.0)
        assertEquals(1, env.engine.debug().player!!.reloads)
    }

    @Test
    fun aPausedPlayerAtTheEndIsNotSeekedToWhereItIs() {
        // Past the item's end the timeline counts as paused, at a position the file can't reach (a seek is clamped
        // to 50 ms before its end). The engine kept seeking the ended player to where it already was: on AVPlayer
        // each seek completed at once and ran the loop again (25 seeks a millisecond at every track's end).
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1", 60_000), env.s(0.0), 57_000))
        env.runTo(2500.0)
        val p = env.player(0)
        val seeks = p.seeks().size
        env.runTo(8000.0)
        assertTrue(p.paused)
        assertEquals(seeks, p.seeks().size, "seeks after the end: ${p.seeks().drop(seeks)}")
    }

    @Test
    fun noSeeksInTheLastSecondThePlayerPlaysOut() {
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1", 60_000), env.s(0.0), 58_000))
        env.runTo(500.0)
        val p = env.player(0)
        val seeks = p.seeks().size
        assertFalse(p.paused)
        // Something pushes the player 900 ms off inside the guard: no hard seek there.
        env.runTo(1100.0)
        p.seek(p.positionMs - 900)
        env.runTo(1950.0)
        assertEquals(seeks + 1, p.seeks().size, "only the push")
        assertEquals("ending", env.engine.debug().player!!.lastAction)
        // (Past the item's end the timeline counts as paused there, as on the web, until the server moves on.)
    }

    @Test
    fun aPausedTimelineKeepsThePlayerPausedAtItsPosition() {
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), 0))
        env.runTo(3000.0)
        env.update(state(audio("a1"), env.s(3100.0), 3100, TimelineState.PAUSED))
        env.runTo(5000.0)
        val p = env.player(0)
        assertTrue(p.paused)
        assertEquals(1.0, p.rate)
        assertTrue(abs(p.positionMs - 3100) <= PAUSED_SEEK_MS)
        // Someone seeks while paused: the paused player moves there.
        env.update(state(audio("a1"), env.s(5100.0), 20_000, TimelineState.PAUSED))
        env.runTo(6000.0)
        assertEquals(20_000.0, p.positionMs, 0.001)
        assertTrue(p.paused)
        env.update(state(audio("a1"), env.s(6100.0), 20_000))
        env.runTo(9000.0)
        assertFalse(p.paused)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS, "drift ${env.heardDrift()}")
    }

    @Test
    fun aDelayedStartIsSilentAtZeroAndStartsOnTheDot() {
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), -1630)) // starts at 1630 ms, between two ticks
        env.runTo(1600.0)
        val p = env.player(0)
        assertTrue(p.paused)
        assertEquals(0.0, p.positionMs)
        val playsBefore = p.ops.count { it == FakePlayerOp.Play }
        assertEquals(0, playsBefore)
        env.clock.advanceTo(1630.0)
        assertEquals(1, p.ops.count { it == FakePlayerOp.Play }, "the start timer ticks right on the start")
        env.runTo(4000.0)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS)
    }

    @Test
    fun theNextEntryIsPreloadedSilently10sBeforeTheEndAndTakesOver() {
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1", 30_000), env.s(0.0), 0, next = "e2" to video("v2", 60_000)))
        env.runTo(19_900.0)
        assertEquals(1, env.factory.players.size, "nothing preloaded yet")
        env.runTo(20_100.0)
        assertEquals(2, env.factory.players.size)
        val next = env.player(1)
        assertEquals("/m/v2/mezz.mp4", (next.source as MediaSource.Url).url)
        assertTrue(next.source!!.hasVideo)
        env.runTo(29_000.0)
        assertTrue(next.paused)
        assertEquals(0.0, next.gain)
        assertEquals(ReadyState.READY, next.readyState)
        assertEquals(listOf("/m/v2/mezz.mp4"), env.engine.debug().preloaded.map { (it.media as MediaSource.Url).url })
        // The server moves on: e2 starts on the preloaded player, the first one is emptied.
        env.update(state(video("v2", 60_000), env.s(30_050.0), 0, entryId = "e2"))
        env.runTo(33_000.0)
        assertEquals(2, env.factory.players.size)
        assertEquals(1, next.ops.count { it is FakePlayerOp.Load }, "no second load")
        assertFalse(next.paused)
        assertEquals(1.0, next.gain)
        assertNull(env.player(0).source)
        assertTrue(abs(env.heardDrift(1)) <= STEADY_MS, "drift ${env.heardDrift(1)}")
        assertEquals("e2", env.engine.debug().entryId)
    }

    @Test
    fun theListenersGainMultipliesTheEntrysGain() {
        val env = Env()
        env.update(state(audio("a1"), env.s(0.0), 0))
        env.clock.advanceBy(500.0)
        assertEquals(1.0, env.player(0).gain)
        env.engine.listenerGain = 0.25
        assertEquals(0.25, env.player(0).gain)
        env.engine.listenerGain = 1.0
        assertEquals(1.0, env.player(0).gain)
    }

    @Test
    fun anIdleRoomEmptiesThePlayers() {
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), 0))
        env.runTo(1500.0)
        env.update(state(null, env.s(1600.0), 0))
        assertNull(env.player(0).source)
        assertNull(env.engine.debug().player)
        env.runTo(3000.0)
        assertNull(env.player(0).source)
    }

    @Test
    fun bufferingMakesNoCorrectionsAndALongStallEndsInAHardSeek() {
        val env = Env()
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), 0))
        env.runTo(3000.0)
        val p = env.player(0)
        val seeks = p.seeks().size
        p.setBuffering(true)
        env.runTo(5000.0)
        assertEquals("buffering", env.engine.debug().player!!.lastAction)
        assertEquals(seeks, p.seeks().size)
        assertTrue(p.rates().isEmpty())
        p.setBuffering(false)
        env.runTo(5300.0)
        assertEquals(seeks + 1, p.seeks().size, "2 s behind: a hard seek")
        env.runTo(9000.0)
        assertTrue(abs(env.heardDrift()) <= STEADY_MS)
    }

    @Test
    fun nativeQuirksAStartThatLagsAndRateChangesThatLoseTimeStillConverge() {
        // The sync spike: an un-prerolled AVPlayer starts ~300 ms late; each rate change loses ~30 ms.
        val env = Env(FakePlayerModel(seekMs = 60.0, startLatencyMs = 300.0, rateChangeLossMs = 30.0, skewPpm = 2000.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(-10_000.0), 0))
        var worst = 0.0
        env.runTo(60_000.0) { if (it >= 10_000) worst = maxOf(worst, abs(env.heardDrift())) }
        assertTrue(worst <= STEADY_MS + 30, "worst $worst")
        val d = env.engine.debug()
        assertNotNull(d.player)
        assertTrue(d.player.seeks <= 4, "seeks ${d.player.seeks}")
    }

    @Test
    fun aNoisyPositionDoesntMakeTheRateWobble() {
        // The emulator's ExoPlayer: the reported position saws ±15 ms around the real one.
        val env = Env(FakePlayerModel(positionNoise = { t -> ((t % 400.0) / 400.0 - 0.5) * 30.0 }))
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0), 0))
        env.runTo(60_000.0)
        assertTrue(env.player(0).rates().size <= 2, "${env.player(0).rates()}")
        assertTrue(abs(env.heardDrift()) <= STEADY_MS)
    }
}
