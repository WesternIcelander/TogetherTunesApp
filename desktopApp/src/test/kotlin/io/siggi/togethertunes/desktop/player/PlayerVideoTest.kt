package io.siggi.togethertunes.desktop.player

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.ReadyState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

/** [PlayerVideo] draws the factory's video player into Compose (the picture of the test pattern), black without one. */
@OptIn(ExperimentalTestApi::class)
class PlayerVideoTest {
    private val h = PlayerHarness()

    @AfterTest
    fun tearDown() = h.close()

    private fun brightSamples(image: androidx.compose.ui.graphics.ImageBitmap): Int {
        val px = image.toPixelMap()
        var bright = 0
        for (y in 0 until px.height step 8) for (x in 0 until px.width step 8) {
            val c = px[x, y]
            if (c.red + c.green + c.blue > 0.6f) bright++
        }
        return bright
    }

    @Test
    fun showsThePictureOfThePlayingVideo() = runComposeUiTest {
        setContent { PlayerVideo(h.factory, Modifier.size(320.dp, 180.dp).testTag("video")) }
        assertTrue(brightSamples(onNodeWithTag("video").captureToImage()) == 0, "black without a video player")
        val p = h.newPlayer()
        h.on { p.load(MediaSource.File(TestMedia.video.absolutePath, hasVideo = true), 3000.0) }
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        h.on { p.play() }
        waitUntil(timeoutMillis = 10_000) { brightSamples(onNodeWithTag("video").captureToImage()) > 50 }
        h.on { p.unload() }
        waitUntil(timeoutMillis = 5_000) { brightSamples(onNodeWithTag("video").captureToImage()) == 0 }
    }
}
