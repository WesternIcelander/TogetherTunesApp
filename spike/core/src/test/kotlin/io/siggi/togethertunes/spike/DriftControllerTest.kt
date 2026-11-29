package io.siggi.togethertunes.spike

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DriftControllerTest {
    @Test
    fun nudgesAndStops() {
        val c = DriftController()
        assertFalse(c.decide(30.0)); assertEquals(1.0, c.rate)
        assertFalse(c.decide(60.0)); assertEquals(0.97, c.rate)
        assertFalse(c.decide(20.0)); assertEquals(0.97, c.rate)
        assertFalse(c.decide(9.0)); assertEquals(1.0, c.rate)
        assertFalse(c.decide(-400.0)); assertEquals(1.05, c.rate)
        assertTrue(c.decide(-800.0)); assertEquals(1.0, c.rate)
    }

    @Test
    fun timelinePosition() {
        val t = TimelineSnap("playing", "e", 1000.0, 500.0, null)
        assertEquals(1500.0, t.positionAt(2000.0))
        assertEquals(500.0, t.copy(state = "paused").positionAt(2000.0))
    }
}
