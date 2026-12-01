package io.siggi.togethertunes.android.device

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DefaultNetworkTrackerTest {
    @Test
    fun theFirstNetworkIsTheStartingPoint() {
        val t = DefaultNetworkTracker<String>()
        assertFalse(t.available("wifi"))
        assertFalse(t.available("wifi"), "the same network again")
    }

    @Test
    fun wifiToMobileDataAndBack() {
        val t = DefaultNetworkTracker<String>()
        t.available("wifi")
        // Leaving the Wi-Fi: mobile data becomes the default (often before the Wi-Fi is reported lost).
        assertTrue(t.available("mobile"))
        t.lost("wifi")
        assertTrue(t.available("wifi"))
    }

    @Test
    fun backOnlineCountsEvenOnTheSameNetwork() {
        val t = DefaultNetworkTracker<String>()
        t.available("wifi")
        t.lost("wifi")
        assertTrue(t.available("wifi"))
    }

    @Test
    fun offlineAtStartThenOnline() {
        val t = DefaultNetworkTracker<String>()
        t.lost("x") // nothing yet; a later network is a change
        assertTrue(t.available("mobile"))
    }
}
