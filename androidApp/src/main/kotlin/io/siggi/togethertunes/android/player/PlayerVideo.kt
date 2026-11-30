package io.siggi.togethertunes.android.player

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW

/**
 * The picture of whatever [factory]'s players show ([ExoPlatformPlayerFactory.videoPlayer]): a `SurfaceView`
 * (Media3's `ContentFrame` / `PlayerSurface`) inside Compose, fitted into the box with black bars, black when nothing with video plays.
 * During a crossfade the surface moves to the incoming player once it's the louder one.
 */
@OptIn(UnstableApi::class)
@Composable
fun PlayerVideo(factory: ExoPlatformPlayerFactory, modifier: Modifier = Modifier) {
    val player by factory.videoPlayer.collectAsState()
    Box(modifier.background(Color.Black)) {
        val shown = player
        if (shown != null) {
            // Fitted with black bars; black (the shutter) until the first frame, and after a reset.
            ContentFrame(
                player = shown,
                modifier = Modifier.fillMaxSize(),
                surfaceType = SURFACE_TYPE_SURFACE_VIEW,
                contentScale = ContentScale.Fit,
                keepContentOnReset = false,
                shutter = { Box(Modifier.fillMaxSize().background(Color.Black)) },
            )
        }
    }
}
