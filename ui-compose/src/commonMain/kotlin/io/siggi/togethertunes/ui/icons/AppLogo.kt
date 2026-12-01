package io.siggi.togethertunes.ui.icons

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import io.siggi.togethertunes.ui.LocalTTColours
import io.siggi.togethertunes.ui.resources.Res
import io.siggi.togethertunes.ui.resources.logo_colour
import io.siggi.togethertunes.ui.resources.logo_flat
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.vectorResource

/**
 * The TogetherTunes logo in a [size] square, by the user's Logo preference ([LocalTTColours]): the colour logo, never
 * tinted, or the flat logo drawn in the accent colour. Decorative (the app name beside it says what it is). The app
 * icon itself never changes.
 */
@Composable
fun AppLogo(size: Dp, modifier: Modifier = Modifier) {
    val tt = LocalTTColours.current
    if (tt.flatLogo) {
        Icon(vectorResource(Res.drawable.logo_flat), contentDescription = null, tint = tt.accent, modifier = modifier.size(size).testTag("logo.flat"))
    } else {
        Image(painterResource(Res.drawable.logo_colour), contentDescription = null, modifier = modifier.size(size).testTag("logo.colour"))
    }
}
