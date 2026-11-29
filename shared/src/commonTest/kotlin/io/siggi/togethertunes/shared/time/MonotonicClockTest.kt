package io.siggi.togethertunes.shared.time

import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MonotonicClockTest {
    @Test
    fun startsNearTheWallClockAndNeverGoesBack() {
        val first = MonotonicClock.nowMs()
        assertTrue(abs(first - wallClockMs()) < 60_000, "near the wall clock: $first vs ${wallClockMs()}")
        var last = first
        repeat(10_000) {
            val t = MonotonicClock.nowMs()
            assertTrue(t >= last, "went back from $last to $t")
            last = t
        }
    }

    @Test
    fun advancesWithRealTime() {
        val start = MonotonicClock.nowMs()
        val nanos = monotonicNanos()
        var spins = 0L
        while (MonotonicClock.nowMs() - start < 20) spins++
        val elapsedNanos = monotonicNanos() - nanos
        assertTrue(elapsedNanos >= 19_000_000, "the platform clock advanced ${elapsedNanos / 1e6} ms")
    }

    @Test
    fun virtualClockRunsTimersInOrder() {
        val clock = VirtualClock(100.0)
        val ran = mutableListOf<String>()
        clock.schedule(10.0) { ran += "b" }
        clock.schedule(5.0) { ran += "a"; clock.schedule(0.0) { ran += "a2" } }
        val c = clock.schedule(5.0) { ran += "never" }
        clock.schedule(-1.0) { ran += "now" }
        c.cancel()
        assertEquals(100.0, clock.nextDue())
        clock.advanceTo(200.0)
        assertEquals(listOf("now", "a", "a2", "b"), ran)
        assertEquals(200.0, clock.now)
        assertEquals(0, clock.pendingTimers)
    }

    @Test
    fun coroutineSchedulerRunsAndCancels() = runTest {
        val scheduler = CoroutineScheduler(this)
        val ran = mutableListOf<Int>()
        scheduler.schedule(30.0) { ran += 3 }
        scheduler.schedule(10.0) { ran += 1 }
        scheduler.schedule(20.0) { ran += 2 }.cancel()
        scheduler.schedule(0.0) { ran += 0 }
        assertEquals(emptyList(), ran, "never synchronously")
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(0, 1, 3), ran)
    }
}
