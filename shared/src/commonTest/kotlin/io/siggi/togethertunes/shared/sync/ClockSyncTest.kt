package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.time.VirtualClock
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The web's clocksync unit tests (../src/test/resources/web-tests/clocksync.test.mjs), ported: a
 * virtual client clock, server clock = client + serverOffset, and a network with per-exchange delays.
 */
class ClockSyncTest {
    private class World(var serverOffset: Double) {
        val clock = VirtualClock(1_000_000.0)
        val sent = mutableListOf<Double>()
        var connected = true

        /** Delays (up, down) for the next exchanges; default 10/10. null = the reply is lost. */
        val delays = ArrayDeque<Pair<Double, Double>?>()
        var wall = 42.0
        lateinit var sync: ClockSync

        init {
            sync = ClockSync(send = ::send, scheduler = clock, now = { clock.now }, wallClock = { wall })
        }

        private fun send(t0: Double): Boolean {
            if (!connected) return false
            sent += t0
            val d = if (delays.isEmpty()) 10.0 to 10.0 else delays.removeFirst()
            if (d == null) return true
            val (up, down) = d
            val ts = clock.now + up + serverOffset
            clock.schedule(up + down) { sync.reply(t0, ts, clock.now) }
            return true
        }

        fun advance(ms: Double) = clock.advanceBy(ms)

        fun setDelays(n: Int, up: Double, down: Double) {
            delays.clear()
            repeat(n) { delays.addLast(up to down) }
        }
    }

    private fun close(expected: Double, actual: Double?, eps: Double = 1e-9) =
        assertTrue(actual != null && abs(expected - actual) <= eps, "$actual != $expected")

    @Test
    fun sampleGivesRttAndOffset() {
        val s = clockSample(100.0, 5060.0, 120.0)
        assertEquals(20.0, s.rtt)
        assertEquals(5060.0 - 110, s.offset)
    }

    @Test
    fun aRoundIsEightSequentialExchangesAndKeepsTheLowestRtt() {
        val w = World(5000.0)
        // Asymmetric delays bias the offset; the 4/4 exchange is symmetric and has the lowest RTT.
        listOf(30 to 5, 5 to 40, 20 to 20, 4 to 4, 50 to 10, 10 to 60, 25 to 5, 5 to 25)
            .forEach { (u, d) -> w.delays.addLast(u.toDouble() to d.toDouble()) }
        w.sync.start()
        assertEquals(1, w.sent.size, "one exchange at a time")
        w.advance(1000.0)
        assertEquals(8, w.sent.size)
        close(5000.0, w.sync.offsetMs)
        assertEquals(8.0, w.sync.rttMs)
        close(w.clock.now + 5000, w.sync.serverNow())
        w.advance(20_000.0)
        assertEquals(8, w.sent.size, "no more exchanges until the next round")
    }

    @Test
    fun roundsRepeatEvery30sAndAreSmoothedWithAnEma() {
        val w = World(5000.0)
        val updates = mutableListOf<Pair<Double, Double>>()
        w.sync.onUpdate = { o, r -> updates += o to r }
        w.sync.start()
        w.advance(29_999.0)
        assertEquals(8, w.sent.size)
        close(5000.0, w.sync.offsetMs)
        w.serverOffset = 5010.0 // the server clock drifted by 10 ms
        w.advance(1.0)
        assertEquals(9, w.sent.size, "second round starts 30 s after the first")
        w.advance(29_999.0)
        assertEquals(16, w.sent.size)
        close(5000 + 0.3 * 10, w.sync.offsetMs)
        w.advance(30_000.0)
        close(5003 + 0.3 * 7, w.sync.offsetMs)
        assertEquals(3, updates.size)
        assertEquals(ClockEstimate(w.sync.offsetMs!!, 20.0), w.sync.estimate.value)
    }

    @Test
    fun aRoundWhoseBestRttIsAboveTwiceTheMinimumIsIgnored() {
        val w = World(5000.0)
        w.setDelays(8, 10.0, 10.0) // min RTT 20
        w.sync.start()
        w.advance(1000.0) // checks happen 1 s into each 30 s period, after that period's round
        close(5000.0, w.sync.offsetMs)
        // Round 2: congested, best RTT 60 (> 40) and biased by 20 ms: ignored.
        w.setDelays(8, 50.0, 10.0)
        w.advance(30_000.0)
        close(5000.0, w.sync.offsetMs)
        assertEquals(20.0, w.sync.rttMs)
        // Round 3: RTT 30 (<= 40) passes and is averaged in.
        w.serverOffset = 5010.0
        w.setDelays(8, 15.0, 15.0)
        w.advance(30_000.0)
        close(5003.0, w.sync.offsetMs)
        assertEquals(30.0, w.sync.rttMs)
    }

    @Test
    fun theMinimumRttIsTakenOverRecentRoundsSoASlowerNetworkIsAcceptedEventually() {
        val w = World(5000.0)
        w.sync.start() // RTT 20
        w.advance(1000.0)
        w.advance(30_000.0)
        w.serverOffset = 5100.0
        repeat(9) {
            w.setDelays(8, 40.0, 40.0) // RTT 80 > 2 × 20
            w.advance(30_000.0)
            close(5000.0, w.sync.offsetMs, 1e-6)
        }
        // The RTT-20 round has left the 10-round window: RTT 80 is now the minimum.
        w.setDelays(8, 40.0, 40.0)
        w.advance(30_000.0)
        close(5000 + 0.3 * 100, w.sync.offsetMs)
        assertEquals(10, w.sync.state().recentRttsMs.size)
    }

    @Test
    fun tinyRttsAreNotFilteredForSubMillisecondJitter() {
        val w = World(5000.0)
        w.setDelays(8, 0.1, 0.1)
        w.sync.start()
        w.advance(1000.0)
        w.serverOffset = 5001.0
        w.setDelays(8, 0.5, 0.5) // 1 ms: above 2 × 0.2 ms, within the 5 ms slack
        w.advance(30_000.0)
        close(5000 + 0.3, w.sync.offsetMs, 1e-6)
    }

    @Test
    fun aLargeJumpReplacesTheOffsetInsteadOfEasingTowardsIt() {
        val w = World(5000.0)
        w.sync.start()
        w.advance(1000.0)
        w.serverOffset = 65_000.0 // the client slept and its monotonic clock fell behind
        w.advance(30_000.0)
        close(65_000.0, w.sync.offsetMs)
    }

    @Test
    fun aLostReplyTimesOutAfter2sAndALateReplyIsIgnored() {
        val w = World(5000.0)
        w.delays.addLast(null) // lost
        w.delays.addLast(3000.0 to 3000.0) // arrives after the timeout
        w.sync.start()
        w.advance(1999.0)
        assertEquals(1, w.sent.size)
        w.advance(1.0)
        assertEquals(2, w.sent.size, "next exchange after the reply timeout")
        w.advance(2000.0)
        assertEquals(3, w.sent.size)
        w.advance(10_000.0)
        assertEquals(8, w.sent.size)
        close(5000.0, w.sync.offsetMs)
        assertEquals(20.0, w.sync.rttMs, "the 6 s reply wasn't used")
    }

    @Test
    fun noOffsetBeforeTheFirstRoundMeansTheWallClock() {
        val w = World(5000.0)
        assertNull(w.sync.offsetMs)
        assertNull(w.sync.estimate.value)
        assertEquals(42.0, w.sync.serverNow())
        // The real defaults: the monotonic clock and the wall clock.
        val real = ClockSync(send = { false }, scheduler = w.clock)
        val before = io.siggi.togethertunes.shared.time.wallClockMs()
        val t = real.serverNow()
        assertTrue(t >= before && t <= io.siggi.togethertunes.shared.time.wallClockMs())
    }

    @Test
    fun disconnectedEndsTheRoundKeepsTheOffsetAndTheNextConnectMeasuresAgain() {
        val w = World(5000.0)
        w.sync.start()
        w.advance(1000.0)
        w.sync.stop()
        w.connected = false
        w.advance(120_000.0)
        assertEquals(8, w.sent.size, "stopped: no rounds")
        assertEquals(0, w.clock.pendingTimers)
        close(5000.0, w.sync.offsetMs)
        w.sync.start() // send fails: round ends without a sample
        assertEquals(8, w.sent.size)
        close(5000.0, w.sync.offsetMs)
        w.sync.stop()
        w.connected = true
        w.serverOffset = 5010.0
        w.sync.start()
        w.advance(1000.0)
        assertEquals(16, w.sent.size)
        close(5003.0, w.sync.offsetMs)
    }

    @Test
    fun syncNowMeasuresAtOnceBetweenRoundsButNotDuringOneOrWhenStopped() {
        val w = World(5000.0)
        w.sync.syncNow()
        assertEquals(0, w.sent.size, "not started")
        w.sync.start()
        w.sync.syncNow()
        assertEquals(1, w.sent.size, "a round is running")
        w.advance(10_000.0)
        w.sync.syncNow()
        assertEquals(9, w.sent.size)
        w.advance(1000.0)
        assertEquals(16, w.sent.size)
        w.advance(28_999.0)
        assertEquals(16, w.sent.size, "the 30 s timer restarted with the new round")
        w.advance(1.0)
        assertEquals(17, w.sent.size)
    }

    @Test
    fun comingToTheForegroundMeasuresAgain() = runTest {
        val w = World(5000.0)
        w.sync.start()
        w.advance(10_000.0)
        assertEquals(8, w.sent.size)
        val foreground = MutableSharedFlow<Boolean>()
        val job = launch { w.sync.syncOnForeground(foreground) }
        runCurrent()
        foreground.emit(true) // the first value is where we are, not a change
        runCurrent()
        assertEquals(8, w.sent.size)
        foreground.emit(false)
        runCurrent()
        assertEquals(8, w.sent.size, "going to the background doesn't measure")
        foreground.emit(true)
        runCurrent()
        assertEquals(9, w.sent.size, "back in the foreground: a new round")
        foreground.emit(true)
        runCurrent()
        assertEquals(9, w.sent.size)
        job.cancel()
    }
}
