package io.siggi.togethertunes.shared.time

import kotlin.test.Test
import kotlin.test.assertEquals

class WakeDetectorTest {
    /** The virtual clock is the timers' clock; [wall] is the wall clock, which goes on while "asleep". */
    private class Env {
        val clock = VirtualClock(0.0)
        var sleptMs = 0.0
        var wakes = 0
        val detector = WakeDetector(clock, wallNow = { 1_700_000_000_000.0 + clock.now + sleptMs }) { wakes++ }

        /** The computer sleeps for [ms]: the timers stand still, the wall clock doesn't. */
        fun sleep(ms: Double) {
            sleptMs += ms
        }
    }

    @Test
    fun nothingWhileAwake() {
        val e = Env()
        e.detector.start()
        e.clock.advanceBy(10 * 60_000.0)
        assertEquals(0, e.wakes)
    }

    @Test
    fun aSleepIsNoticedOnTheNextTick() {
        val e = Env()
        e.detector.start()
        e.clock.advanceBy(7_000.0)
        e.sleep(30 * 60_000.0)
        e.clock.advanceBy(2_999.0)
        assertEquals(0, e.wakes, "not before the next tick")
        e.clock.advanceBy(1.0)
        assertEquals(1, e.wakes)
        e.clock.advanceBy(60_000.0)
        assertEquals(1, e.wakes, "once")
        e.sleep(60_000.0)
        e.clock.advanceBy(5_000.0)
        assertEquals(2, e.wakes, "and again after the next sleep")
    }

    @Test
    fun aShortStallIsNotASleep() {
        val e = Env()
        e.detector.start()
        e.clock.advanceBy(5_000.0)
        e.sleep(WakeDetector.TOLERANCE_MS) // exactly the tolerance: not yet
        e.clock.advanceBy(5_000.0)
        assertEquals(0, e.wakes)
        e.sleep(WakeDetector.TOLERANCE_MS + 1.0)
        e.clock.advanceBy(5_000.0)
        assertEquals(1, e.wakes)
    }

    @Test
    fun stopEndsTheTimer() {
        val e = Env()
        e.detector.start()
        e.detector.stop()
        assertEquals(0, e.clock.pendingTimers)
        e.sleep(60_000.0)
        e.clock.advanceBy(10_000.0)
        assertEquals(0, e.wakes)
        // Started again: measures from then, not from before the stop.
        e.detector.start()
        e.clock.advanceBy(5_000.0)
        assertEquals(0, e.wakes)
    }
}
