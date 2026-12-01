package io.siggi.togethertunes.ui.frame

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.Colours
import io.siggi.togethertunes.shared.colour.HeartPref
import io.siggi.togethertunes.shared.colour.LogoPref
import io.siggi.togethertunes.shared.colour.Scheme
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PanelRow
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.PlayingSong
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarPlaylist
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.toColor
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The accent colour, heart colours and logo in Compose (`../plan/docs/api.md#user-preference-colours`): a custom accent
 * becomes `primary` and colours the flat logo and the playing song's title (only the current entry's row in the queue),
 * the liked heart takes its own colour, everything in the light and the dark scheme and switching between them while
 * the app runs; the defaults keep the platform's scheme, the pink heart and the colour logo.
 */
@OptIn(ExperimentalTestApi::class)
class AppearanceUiTest {
    private val custom = AppearancePrefs(
        accent = ColourPref.Simple(120, 80),
        heartLiked = HeartPref.Custom(ColourPref.Simple(300, 85)),
        heartUnliked = HeartPref.Text,
        logo = LogoPref.FLAT,
    )

    private val player = PlayerBarState(
        title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", hasRoom = true, controls = PlayerControls.CONTROLS,
        playing = true, canSeek = true, heart = true, liked = true, volume = 70,
    )

    private fun frameState(): FrameState {
        fun row(id: String, entry: String, title: String) = PanelRow("k$entry", id, title, "Band", null, coverKind = CoverKind.MUSIC, entryId = entry)
        return FrameState(
            user = FrameUser("u1", "Alice", "alice"),
            accountMenu = accountMenu(null),
            sidebar = SidebarState(
                library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, null, it.route == Route.Songs) },
                playlists = listOf(SidebarPlaylist("p1", "Road trip", Route.Playlist("p1"), autoplay = true)),
            ),
            panel = PanelState(
                title = "Lounge", roomRoute = Route.Room("lounge"), canLeave = true,
                nowPlaying = row("i1", "e1", "WWWWWWWW"),
                // A later request of the same item stays in the text colour.
                requests = listOf(row("i1", "e2", "WWWWWWWW")),
            ),
            player = player,
            playing = PlayingSong("i1", "e1"),
        )
    }

    @Test
    fun aCustomAccentHeartAndFlatLogoInLightAndDark() = runDesktopComposeUiTest(width = 1280, height = 800) {
        var dark by mutableStateOf(false)
        var primary = Color.Unspecified
        var onSurface = Color.Unspecified
        setContent {
            TogetherTunesTheme(darkTheme = dark, appearance = custom) {
                primary = MaterialTheme.colorScheme.primary
                onSurface = MaterialTheme.colorScheme.onSurface
                WideFrame(frameState(), { PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20") }, Route.Songs, WideFrameTest.Recorder(), video = {})
            }
        }
        for (d in listOf(false, true, false)) {
            dark = d
            waitForIdle()
            val scheme = Scheme.of(d)
            val accent = Colours.rgb(custom.accent!!, scheme).toColor()
            val heart = Colours.rgb(ColourPref.Simple(300, 85), scheme).toColor()
            assertClose(accent, primary, "$scheme: primary is the accent")
            onNodeWithTag("logo.flat", useUnmergedTree = true).assertIsDisplayed()
            assertClose(accent, at(onNodeWithTag("logo.flat", useUnmergedTree = true), 0.2f, 0.35f), "$scheme: the flat logo in the accent")
            assertClose(heart, at(onNodeWithTag("pb.heart"), 0.5f, 0.5f), "$scheme: the liked heart")
            assertClose(accent, ink(onNodeWithTag("entry.title.ke1", useUnmergedTree = true)), "$scheme: the playing entry's title")
            assertClose(onSurface, ink(onNodeWithTag("entry.title.ke2", useUnmergedTree = true)), "$scheme: a later request of the same item")
            screenshot("appearance-wide-${scheme.name.lowercase()}.png")
        }
    }

    @Test
    fun theDefaultsKeepThePlatformsLook() = runDesktopComposeUiTest(width = 1280, height = 800) {
        var primary = Color.Unspecified
        setContent {
            TogetherTunesTheme(darkTheme = false) {
                primary = MaterialTheme.colorScheme.primary
                WideFrame(frameState(), { PlayerProgress() }, Route.Songs, WideFrameTest.Recorder(), video = {})
            }
        }
        waitForIdle()
        assertClose(lightColorScheme().primary, primary, "the platform's primary")
        onNodeWithTag("logo.colour", useUnmergedTree = true).assertIsDisplayed()
        assertClose(Colours.PINK.toColor(), at(onNodeWithTag("pb.heart"), 0.5f, 0.5f), "the pink liked heart")
        assertClose(primary, ink(onNodeWithTag("entry.title.ke1", useUnmergedTree = true)), "the playing title in the platform's accent")
    }

    /** Screenshots of the wide and the narrow layout with a custom accent and the flat logo, light and dark, for review. */
    @Test
    fun screenshotsWithACustomAccent() {
        for (dark in listOf(false, true)) {
            val scheme = if (dark) "dark" else "light"
            runDesktopComposeUiTest(width = 400, height = 800) {
                val nav = Navigator(Route.Songs)
                nav.setNarrow(true)
                nav.selectTab(MobileTab.NOW)
                setContent {
                    TogetherTunesTheme(darkTheme = dark, appearance = custom) {
                        NarrowFrame(frameState(), { PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20") }, nav.state.value, WideFrameTest.Recorder(), video = {})
                    }
                }
                onNodeWithTag("narrow.tabs").assertIsDisplayed()
                screenshot("appearance-narrow-$scheme.png")
            }
        }
    }

    // ---- pixels ----

    private fun at(node: SemanticsNodeInteraction, fx: Float, fy: Float): Color {
        val img = node.captureToImage().toAwtImage()
        return Color(img.getRGB((img.width * fx).toInt(), (img.height * fy).toInt()))
    }

    /** The text's own colour: the pixel furthest from the background (the corner). */
    private fun ink(node: SemanticsNodeInteraction): Color {
        val img = node.captureToImage().toAwtImage()
        val bg = Color(img.getRGB(0, 0))
        var best = bg
        var bestD = -1f
        for (y in 0 until img.height) for (x in 0 until img.width) {
            val c = Color(img.getRGB(x, y))
            val d = max(abs(c.red - bg.red), max(abs(c.green - bg.green), abs(c.blue - bg.blue)))
            if (d > bestD) {
                bestD = d
                best = c
            }
        }
        return best
    }

    private fun assertClose(expected: Color, actual: Color, message: String) {
        val ok = abs(expected.red - actual.red) < 0.04f && abs(expected.green - actual.green) < 0.04f && abs(expected.blue - actual.blue) < 0.04f
        assertTrue(ok, "$message: expected $expected, drawn $actual")
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
