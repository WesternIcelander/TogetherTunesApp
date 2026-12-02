package io.siggi.togethertunes.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ColourRole
import io.siggi.togethertunes.shared.colour.Colours
import io.siggi.togethertunes.shared.colour.Rgb
import io.siggi.togethertunes.shared.colour.SchemeColours
import io.siggi.togethertunes.shared.colour.ThemeColour
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.PlayingSong
import io.siggi.togethertunes.shared.viewmodel.marks

/**
 * The app's Material 3 theme: the platform's colour scheme (dynamic colour on Android 12+), light or dark, with the
 * user's [appearance] (`../plan/docs/api.md#user-preference-colours`): a custom accent replaces `primary` and the
 * colours derived from it; the hearts' colours and the logo style are in [LocalTTColours]. A change of [darkTheme] or
 * [appearance] applies at once.
 */
@Composable
fun TogetherTunesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    appearance: AppearancePrefs = AppearancePrefs.DEFAULT,
    content: @Composable () -> Unit,
) {
    SchemeTheme(platformColorScheme(darkTheme), darkTheme, appearance, content)
}

/**
 * The dark scheme whatever the app's mode (the Now Playing View and the narrow Now Playing over the picture), with the
 * user's appearance for dark.
 */
@Composable
fun ForcedDarkTheme(content: @Composable () -> Unit) {
    SchemeTheme(darkColorScheme(), true, LocalAppearance.current, content)
}

/** The app's colours beyond Material's scheme, in the scheme shown. */
@Immutable
data class TTColours(
    /** The accent (`primary`): links, the selected tab, sliders, the playing song's title. */
    val accent: Color,
    /** The filled (liked) heart. */
    val heartLiked: Color,
    /** The empty heart. */
    val heartUnliked: Color,
    /** The sidebar's mark on the open view, playlist or room: the accent at 30 % over the background. */
    val sidebarMark: Color,
    /** The flat logo in [accent] instead of the colour logo. */
    val flatLogo: Boolean,
) {
    /** A heart's colour. */
    fun heart(liked: Boolean): Color = if (liked) heartLiked else heartUnliked

}

/** The song playing for this user ([FrameState.playing]): its titles in the lists are drawn in the accent. */
val LocalPlayingSong = staticCompositionLocalOf<PlayingSong?> { null }

/**
 * What can play on this device now (PLAN.md A10): offline, the lists grey out songs without a local copy, and the rows'
 * cached badges read its local copies. The frames provide the frame's.
 */
val LocalDeviceAvailability = staticCompositionLocalOf { io.siggi.togethertunes.shared.offline.Availability.ONLINE }

/** The colour of a song title in a list: the accent when [LocalPlayingSong] marks the row, else the text colour around. */
@Composable
fun songTitleColor(itemId: String, entryId: String? = null, text: Color = Color.Unspecified): Color =
    if (LocalPlayingSong.current.marks(itemId, entryId)) LocalTTColours.current.accent else text

/** The user's appearance preferences around (for [ForcedDarkTheme]). */
val LocalAppearance = staticCompositionLocalOf { AppearancePrefs.DEFAULT }

/** The app's colours in the scheme shown ([TogetherTunesTheme] provides them). */
val LocalTTColours = staticCompositionLocalOf {
    TTColours(Color(0xFF6750A4), Color(0xFFD81B60), Color(0xFF1D1B20), Color(0x4D6750A4), flatLogo = false)
}

@Composable
private fun SchemeTheme(base: ColorScheme, dark: Boolean, appearance: AppearancePrefs, content: @Composable () -> Unit) {
    val colours = appearance.colours(dark)
    val scheme = remember(base, colours) { base.withAccent(colours) }
    val tt = remember(scheme, colours) {
        TTColours(
            accent = scheme.primary,
            heartLiked = colours.heartLiked.toColor(scheme),
            heartUnliked = colours.heartUnliked.toColor(scheme),
            sidebarMark = scheme.primary.copy(alpha = Colours.SIDEBAR_TINT_ALPHA.toFloat()).compositeOver(scheme.background),
            flatLogo = colours.flatLogo,
        )
    }
    CompositionLocalProvider(LocalAppearance provides appearance, LocalTTColours provides tt) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** [this] scheme with a custom accent in place of `primary` and the colours derived from it; unchanged for the default. */
internal fun ColorScheme.withAccent(colours: SchemeColours): ColorScheme {
    val rgb = colours.accent.rgb
    if (colours.accent.role != ColourRole.RGB || rgb == null) return this
    val accent = rgb.toColor()
    // Text on the accent: whichever of white and black reads better.
    val on = if (Colours.contrast(rgb, Rgb(255, 255, 255)) >= Colours.contrast(rgb, Rgb(0, 0, 0))) Color.White else Color.Black
    val container = accent.copy(alpha = Colours.SIDEBAR_TINT_ALPHA.toFloat()).compositeOver(background)
    return copy(
        primary = accent,
        onPrimary = on,
        primaryContainer = container,
        onPrimaryContainer = onSurface,
        inversePrimary = accent,
        secondaryContainer = container,
        onSecondaryContainer = onSurface,
        surfaceTint = accent,
    )
}

/** An sRGB colour of the shared module. */
fun Rgb.toColor(): Color = Color(0xFF000000.toInt() or packed)

/** A [ThemeColour] in [scheme]: the text colour, the accent shown, or its own colour. */
fun ThemeColour.toColor(scheme: ColorScheme): Color = when (role) {
    ColourRole.TEXT -> scheme.onSurface
    ColourRole.PLATFORM_ACCENT -> scheme.primary
    ColourRole.RGB -> rgb?.toColor() ?: scheme.onSurface
}

/** Whether [this] scheme is a dark one (by its background). */
fun ColorScheme.isDark(): Boolean = background.luminance() < 0.5f

/** The colour scheme on this platform: Android uses the wallpaper's dynamic colours where it can. */
@Composable
internal expect fun platformColorScheme(darkTheme: Boolean): ColorScheme
