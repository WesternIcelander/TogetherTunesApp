package io.siggi.togethertunes.android.player

import android.media.AudioManager
import io.siggi.togethertunes.shared.viewmodel.AudioRouteChange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Becoming noisy (the headphones went away) reaches the shared frame as the output gone; other broadcasts don't. */
class NoisySignalTest {
    @Test
    fun becomingNoisyIsTheOutputGone() {
        assertEquals(AudioRouteChange.OUTPUT_GONE, AudioInterruptions.routeChangeOf(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        assertEquals(AudioRouteChange.OUTPUT_GONE, AudioInterruptions.routeChangeOf("android.media.AUDIO_BECOMING_NOISY"))
    }

    @Test
    fun otherBroadcastsAreNothing() {
        assertNull(AudioInterruptions.routeChangeOf(AudioManager.ACTION_HEADSET_PLUG))
        assertNull(AudioInterruptions.routeChangeOf(null))
    }
}
