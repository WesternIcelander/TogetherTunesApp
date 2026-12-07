package io.siggi.togethertunes.shared.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The jump a rate change makes in a player's position ([RateStep], PLAN.md A12) and how the rate nudge counts it in
 * ([DriftController.decide] with a step); with a step of 0 the decisions are the web's (ListenSyncTest, the traces).
 */
class RateStepTest {
    @Test
    fun learnsTheJumpFromTheTickAfterAChange() {
        val s = RateStep()
        // iPad: to 1.03 at 1000 ms with the position at 5000; 250 ms later it is at 5000 + 257.5 - 47.
        s.changed(1000.0, 5000.0, 1.03)
        assertFalse(s.observe(1100.0, 5103.0 - 47, 1.03), "too soon: the jump isn't complete")
        assertTrue(s.observe(1250.0, 5000.0 + 257.5 - 47, 1.03))
        assertEquals(-47.0, s.ms, 0.01)
        // Back to 1.0: -39.
        s.changed(4000.0, 8000.0, 1.0)
        assertTrue(s.observe(4251.0, 8251.0 - 39, 1.0))
        assertEquals(-43.0, s.ms, 0.01, "the median of what was measured")
        assertEquals(2, s.count)
    }

    @Test
    fun ignoresWhatIsntARateChangesJump() {
        val s = RateStep()
        // Moved meanwhile.
        s.changed(0.0, 1000.0, 1.03)
        s.cancel()
        assertFalse(s.observe(300.0, 1309.0 - 40, 1.03))
        // Measured too late, or a jump far too big for a rate change (a stall).
        s.changed(1000.0, 2000.0, 1.0)
        assertFalse(s.observe(3000.0, 4000.0 - 40, 1.0))
        s.changed(5000.0, 6000.0, 1.0)
        assertFalse(s.observe(5250.0, 6250.0 - 400, 1.0))
        assertEquals(0.0, s.ms)
        // A player without a jump: noise of a few ms is 0.
        for (i in 0 until 5) {
            s.changed(10_000.0 + i * 1000, 20_000.0, 1.03)
            s.observe(10_250.0 + i * 1000, 20_000.0 + 257.5 + (if (i % 2 == 0) 3 else -2), 1.03)
        }
        assertEquals(0.0, s.ms)
    }

    @Test
    fun aPlayerWhoseClockRunsFastHasNoStep() {
        // The web trace's fast element clock (2 % fast, no jump): its speed is learnt between changes, so a change
        // measures no step and the decisions stay the web's.
        val s = RateStep()
        var t = 0.0
        var pos = 0.0
        repeat(8) {
            t += 250
            pos += 250 * 1.02
            s.observe(t, pos, 1.0)
        }
        assertEquals(1.02, s.speed, 0.001)
        s.changed(t, pos, 0.97)
        t += 250
        pos += 250 * 1.02 * 0.97
        assertTrue(s.observe(t, pos, 0.97))
        assertEquals(0.0, s.ms)
    }

    @Test
    fun aNudgeCountsTheStepInAndEndsOnTheTimeline() {
        val step = -43.0
        // Behind by 45: speed up, and keep at it until the change back lands within 10 ms (drift ≥ 33).
        val c = DriftController()
        assertEquals(SyncAction.Rate(1 + RATE_STEP), c.decide(0.0, -45.0, step))
        assertEquals(SyncAction.Rate(1 + RATE_STEP), c.decide(250.0, -80.0, step))
        assertEquals(SyncAction.Rate(1 + RATE_STEP), c.decide(3000.0, 20.0, step), "-10 isn't the end any more: the jump comes")
        assertEquals(SyncAction.Rate(1.0), c.decide(3500.0, 34.0, step))
        // Ahead by 45: the two jumps alone (-86) overshoot, so it speeds up a little instead of slowing down.
        val ahead = DriftController()
        assertEquals(SyncAction.Rate(1 + RATE_STEP), ahead.decide(0.0, 45.0, step))
        // Far ahead: slows down, and stops when the change back lands within 10 ms.
        val far = DriftController()
        assertEquals(SyncAction.Rate(1 - RATE_STEP), far.decide(0.0, 200.0, step))
        assertEquals(SyncAction.Rate(1 - RATE_STEP), far.decide(2000.0, 60.0, step))
        assertEquals(SyncAction.Rate(1.0), far.decide(2250.0, 52.0, step))
        // Without a step: the web's rule.
        val web = DriftController()
        assertEquals(SyncAction.Rate(1 - RATE_STEP), web.decide(0.0, 45.0))
        assertEquals(SyncAction.Rate(1.0), web.decide(500.0, 10.0))
    }
}
