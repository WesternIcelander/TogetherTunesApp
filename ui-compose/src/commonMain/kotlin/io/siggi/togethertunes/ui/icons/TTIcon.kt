package io.siggi.togethertunes.ui.icons

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.PLAY_ICON_SCALE
import io.siggi.togethertunes.ui.resources.Res
import io.siggi.togethertunes.ui.resources.cover_music_dark
import io.siggi.togethertunes.ui.resources.cover_music_light
import io.siggi.togethertunes.ui.resources.cover_musicvideo_dark
import io.siggi.togethertunes.ui.resources.cover_musicvideo_light
import io.siggi.togethertunes.ui.resources.cover_video_dark
import io.siggi.togethertunes.ui.resources.cover_video_light
import io.siggi.togethertunes.ui.resources.ic_autoplayoff
import io.siggi.togethertunes.ui.resources.ic_autoplayon
import io.siggi.togethertunes.ui.resources.ic_delete
import io.siggi.togethertunes.ui.resources.ic_device_selector
import io.siggi.togethertunes.ui.resources.ic_edit
import io.siggi.togethertunes.ui.resources.ic_heart_empty
import io.siggi.togethertunes.ui.resources.ic_heart_full
import io.siggi.togethertunes.ui.resources.ic_library
import io.siggi.togethertunes.ui.resources.ic_more
import io.siggi.togethertunes.ui.resources.ic_next
import io.siggi.togethertunes.ui.resources.ic_nowplaying
import io.siggi.togethertunes.ui.resources.ic_pause
import io.siggi.togethertunes.ui.resources.ic_play
import io.siggi.togethertunes.ui.resources.ic_prev
import io.siggi.togethertunes.ui.resources.ic_room
import io.siggi.togethertunes.ui.resources.ic_search
import io.siggi.togethertunes.ui.resources.ic_skip
import io.siggi.togethertunes.ui.resources.ic_speaker
import io.siggi.togethertunes.ui.resources.ic_speaker_mute
import io.siggi.togethertunes.ui.resources.ic_stop
import io.siggi.togethertunes.ui.resources.ic_upvote
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.vectorResource

// Siggi's icons (../web/static/img/icons, copied by tools/sync-graphics.sh as vector drawables). Each is a
// single-colour template: its black fill is replaced by the tint, which comes from the theme (the content
// colour by default), so it follows light and dark mode, the accent, disabled and selected colours.

/** The vector drawable of [name]. */
internal fun drawableOf(name: IconName): DrawableResource = when (name) {
    IconName.PLAY -> Res.drawable.ic_play
    IconName.PAUSE -> Res.drawable.ic_pause
    IconName.STOP -> Res.drawable.ic_stop
    IconName.PREV -> Res.drawable.ic_prev
    IconName.NEXT -> Res.drawable.ic_next
    IconName.HEART_EMPTY -> Res.drawable.ic_heart_empty
    IconName.HEART_FULL -> Res.drawable.ic_heart_full
    IconName.SPEAKER -> Res.drawable.ic_speaker
    IconName.SPEAKER_MUTE -> Res.drawable.ic_speaker_mute
    IconName.UPVOTE -> Res.drawable.ic_upvote
    IconName.DELETE -> Res.drawable.ic_delete
    IconName.SKIP -> Res.drawable.ic_skip
    IconName.MORE -> Res.drawable.ic_more
    IconName.EDIT -> Res.drawable.ic_edit
    IconName.AUTOPLAY_ON -> Res.drawable.ic_autoplayon
    IconName.AUTOPLAY_OFF -> Res.drawable.ic_autoplayoff
    IconName.LIBRARY -> Res.drawable.ic_library
    IconName.NOW_PLAYING -> Res.drawable.ic_nowplaying
    IconName.ROOM -> Res.drawable.ic_room
    IconName.SEARCH -> Res.drawable.ic_search
    IconName.DEVICE_SELECTOR -> Res.drawable.ic_device_selector
}

/** The missing-cover picture of [kind] for the light or the dark scheme. */
internal fun drawableOf(kind: CoverKind, dark: Boolean): DrawableResource = when (kind) {
    CoverKind.MUSIC -> if (dark) Res.drawable.cover_music_dark else Res.drawable.cover_music_light
    CoverKind.MUSIC_VIDEO -> if (dark) Res.drawable.cover_musicvideo_dark else Res.drawable.cover_musicvideo_light
    CoverKind.VIDEO -> if (dark) Res.drawable.cover_video_dark else Res.drawable.cover_video_light
}

/** [name] as an [ImageVector] (for places that take one, such as a text field's icon). */
@Composable
fun ttIconVector(name: IconName): ImageVector = vectorResource(drawableOf(name))

/**
 * Siggi's icon [name] in a [size] square, drawn in [tint] (the content colour by default). Play, pause and stop
 * fill only about 100 of their 256 inside their circle, so beside other icons they are drawn [playSize] large.
 */
@Composable
fun TTIcon(
    name: IconName,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
) {
    Icon(ttIconVector(name), contentDescription = contentDescription, modifier = modifier.size(size), tint = tint)
}

/** The size of the play / pause / stop icon beside icons of [neighbour] size (2.56 times, as on the web). */
fun playSize(neighbour: Dp): Dp = neighbour * PLAY_ICON_SCALE

/** Whether the theme being shown is dark (its background is), which picks the dark missing-cover pictures. */
@Composable
fun isThemeDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/**
 * The missing-cover picture of [kind] filling [modifier]'s box: the light or the dark one by the theme being
 * shown, so it switches with the system's mode or the app's Appearance without a restart.
 */
@Composable
fun MissingCover(kind: CoverKind, modifier: Modifier = Modifier) {
    Image(painterResource(drawableOf(kind, isThemeDark())), contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
}
