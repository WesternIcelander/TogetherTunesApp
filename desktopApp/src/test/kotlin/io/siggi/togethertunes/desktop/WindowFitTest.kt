package io.siggi.togethertunes.desktop

import io.siggi.togethertunes.desktop.WindowFit.Area
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WindowFitTest {
    @Test
    fun theFirstWindowFitsASmallScreenWithItsTaskbar() {
        // 1024×768 with a 40 px taskbar at the bottom (the Windows VM).
        assertEquals(Area(0, 0, 1024, 728), WindowFit.fit(1280, 820, Area(0, 0, 1024, 728)))
    }

    @Test
    fun aLargeScreenCentresTheDefaultSize() {
        assertEquals(Area(320, 130, 1280, 820), WindowFit.fit(1280, 820, Area(0, 0, 1920, 1080)))
        // A menu bar at the top and a second screen's origin.
        assertEquals(Area(2240, 142, 1280, 820), WindowFit.fit(1280, 820, Area(1920, 25, 1920, 1055)))
    }

    @Test
    fun aRestoredPlaceStaysInside() {
        assertEquals(Area(100, 50, 1280, 820), WindowFit.fit(1280, 820, Area(0, 0, 1920, 1080), x = 100, y = 50))
        // Off to the right and below: moved back in.
        assertEquals(Area(640, 260, 1280, 820), WindowFit.fit(1280, 820, Area(0, 0, 1920, 1080), x = 1800, y = 900))
        // Off to the left and above (a screen that's gone): at the area's corner.
        assertEquals(Area(0, 25, 1000, 700), WindowFit.fit(1000, 700, Area(0, 25, 1440, 875), x = -3000, y = -40))
    }

    @Test
    fun neverBelowTheMinimumNorWithoutAScreen() {
        assertEquals(Area(0, 0, 640, 480), WindowFit.fit(1280, 820, Area(0, 0, 600, 400)))
        assertNull(WindowFit.fit(1280, 820, null))
    }
}
