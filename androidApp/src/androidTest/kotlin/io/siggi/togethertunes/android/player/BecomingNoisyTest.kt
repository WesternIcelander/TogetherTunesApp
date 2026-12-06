package io.siggi.togethertunes.android.player

import android.media.AudioManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.siggi.togethertunes.shared.viewmodel.AudioRouteChange
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The system's "becoming noisy" broadcast (protected: `adb shell am broadcast` can't send it, so the factory's test
 * hook delivers it as the receiver would) is reported to the shared frame once and no longer pauses the players by
 * itself: no lasting interruption is left behind, so a later start isn't blocked (PLAN.md A12).
 */
@RunWith(AndroidJUnit4::class)
class BecomingNoisyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun <T> main(block: () -> T): T {
        var r: Result<T>? = null
        instrumentation.runOnMainSync { r = runCatching(block) }
        return r!!.getOrThrow()
    }

    @Test
    fun becomingNoisyIsReportedAndInterruptsNothing() {
        val context = instrumentation.targetContext
        val factory = main { ExoPlatformPlayerFactory(context) }
        val got = mutableListOf<AudioRouteChange>()
        main {
            factory.onOutputChange = { got += it }
            factory.simulateBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            factory.simulateBroadcast(AudioManager.ACTION_HEADSET_PLUG)
        }
        main {
            assertEquals(listOf(AudioRouteChange.OUTPUT_GONE), got)
            assertFalse(factory.interrupted, "the shared frame decides; no interruption that blocks a later start")
            factory.release()
            factory.simulateBroadcast(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            assertEquals(1, got.size, "nothing after release")
        }
    }
}
