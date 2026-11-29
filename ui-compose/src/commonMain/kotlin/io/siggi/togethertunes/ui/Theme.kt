package io.siggi.togethertunes.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

/** The app's Material 3 theme: the platform's colour scheme (dynamic colour on Android 12+), light or dark. */
@Composable
fun TogetherTunesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = platformColorScheme(darkTheme), content = content)
}

/** The colour scheme on this platform: Android uses the wallpaper's dynamic colours where it can. */
@Composable
internal expect fun platformColorScheme(darkTheme: Boolean): ColorScheme
