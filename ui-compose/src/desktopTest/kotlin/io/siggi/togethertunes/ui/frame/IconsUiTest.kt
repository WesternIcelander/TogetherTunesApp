package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PanelRow
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarPlaylist
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.PLAY_ICON_SCALE
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.icons.TTIcon
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Siggi's icons and missing-cover pictures in Compose: every one loads, an icon is drawn in the theme's colour (never
 * the SVG's black) and a missing cover in the scheme's picture, both switching with light / dark mode while the app
 * runs, and play / pause is 2.56 times its neighbours in the player bar and the mini player.
 */
@OptIn(ExperimentalTestApi::class)
class IconsUiTest {
    @Test
    fun everyIconAndMissingCoverIsDrawn() = runDesktopComposeUiTest(width = 900, height = 400) {
        setContent {
            TogetherTunesTheme(darkTheme = false) {
                Surface {
                    Column {
                        FlowRow {
                            for (n in IconName.entries) TTIcon(n, contentDescription = null, size = 40.dp, modifier = Modifier.testTag("icon." + n.file))
                        }
                        FlowRow {
                            for (k in CoverKind.entries) {
                                Column(Modifier.testTag("cover." + k.file)) { CoverPlaceholder(96.dp, k) }
                            }
                        }
                    }
                }
            }
        }
        screenshot("icons-all-light.png")
        for (n in IconName.entries) {
            val node = onNodeWithTag("icon." + n.file)
            node.assertIsDisplayed()
            assertTrue(inkedShare(node) > 0.02, "${n.file} draws something")
        }
        for (k in CoverKind.entries) {
            onNodeWithTag("cover.none." + k.file, useUnmergedTree = true).assertIsDisplayed()
        }
        // the three pictures differ from each other
        val pictures = CoverKind.entries.map { k -> pixels(onNodeWithTag("cover." + k.file)) }
        assertTrue(pictures[0] != pictures[1] && pictures[1] != pictures[2], "a picture per media type")
    }

    @Test
    fun iconsAndCoversFollowLightAndDarkWithoutARestart() = runDesktopComposeUiTest(width = 400, height = 300) {
        var dark by mutableStateOf(false)
        var onSurface = Color.Unspecified
        var accent = Color.Unspecified
        setContent {
            TogetherTunesTheme(darkTheme = dark) {
                onSurface = MaterialTheme.colorScheme.onSurface
                accent = MaterialTheme.colorScheme.primary
                Surface {
                    Column {
                        TTIcon(IconName.HEART_FULL, contentDescription = null, size = 64.dp, modifier = Modifier.testTag("icon"))
                        TTIcon(IconName.AUTOPLAY_ON, contentDescription = null, size = 64.dp, tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("accent"))
                        Column(Modifier.testTag("cover")) { CoverPlaceholder(96.dp, CoverKind.MUSIC) }
                    }
                }
            }
        }
        waitForIdle()
        screenshot("icons-theme-light.png")
        val lightText = onSurface
        val lightIcon = centre(onNodeWithTag("icon"))
        assertClose(lightText, lightIcon, "light: the icon in the text colour")
        assertClose(accent, centre(onNodeWithTag("accent")), "light: the accent")
        assertTrue(luminance(lightIcon) < 0.3, "light: a dark icon on the light background")
        val lightCover = averageLuminance(onNodeWithTag("cover"))

        dark = true
        waitForIdle()
        screenshot("icons-theme-dark.png")
        val darkIcon = centre(onNodeWithTag("icon"))
        assertClose(onSurface, darkIcon, "dark: the icon in the light text colour")
        assertClose(accent, centre(onNodeWithTag("accent")), "dark: the accent")
        assertTrue(luminance(darkIcon) > 0.7, "dark: a light icon (never the SVG's black)")
        val darkCover = averageLuminance(onNodeWithTag("cover"))
        assertTrue(darkCover < lightCover - 0.1, "the dark missing-cover picture ($darkCover) is darker than the light one ($lightCover)")

        dark = false
        waitForIdle()
        assertClose(lightText, centre(onNodeWithTag("icon")), "back to light")
        assertEquals(lightCover, averageLuminance(onNodeWithTag("cover")), 0.01)
    }

    private val player = PlayerBarState(
        title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", hasRoom = true, controls = PlayerControls.CONTROLS,
        playing = false, canSeek = true, heart = true, liked = false, volume = 70,
    )

    @Test
    fun playIs256TimesItsNeighboursInThePlayerBarAndTheMiniPlayer() = runDesktopComposeUiTest(width = 1280, height = 400) {
        setContent {
            TogetherTunesTheme {
                Surface {
                    Column {
                        PlayerBar(player, { PlayerProgress(0.0, 200_000.0, "0:00", "3:20") }, WideFrameTest.Recorder(), noCover)
                        MiniPlayer(player.copy(title = "Mini"), WideFrameTest.Recorder(), noCover, Modifier.testTag("mini"))
                    }
                }
            }
        }
        screenshot("icons-player-bar.png")
        fun width(tag: String, label: String) = onNode(
            hasContentDescription(label).and(androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(tag))),
            useUnmergedTree = true,
        ).getBoundsInRoot().let { it.right - it.left }
        val prev = width("pb.prev", FrameViewModel.PREVIOUS)
        val play = width("pb.play", FrameViewModel.PLAY)
        assertEquals(PLAY_ICON_SCALE, play / prev, 0.02f, "the player bar's play icon is 2.56 times previous")
        val heart = width("mini.heart", FrameViewModel.LIKE)
        val miniPlay = width("mini.play", FrameViewModel.PLAY)
        assertEquals(PLAY_ICON_SCALE, miniPlay / heart, 0.02f, "the mini player's play icon is 2.56 times the heart")
        // and the play button is still at least the platform's minimum hit target (48 dp)
        val button = onNodeWithTag("mini.play").getBoundsInRoot()
        assertTrue(button.right - button.left >= 48.dp, "hit target")
        onRoot().assertIsDisplayed()
    }

    private fun frameState(): FrameState {
        fun row(id: String, title: String, kind: CoverKind) = PanelRow("k$id", id, title, "Band", null, coverKind = kind)
        return FrameState(
            user = FrameUser("u1", "Alice", "alice"),
            accountMenu = accountMenu(null),
            sidebar = SidebarState(
                library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, null, it.route == Route.Songs) },
                playlists = listOf(SidebarPlaylist("p1", "Road trip", Route.Playlist("p1"), autoplay = true),
                    SidebarPlaylist("p2", "Focus", Route.Playlist("p2"), autoplay = false)),
            ),
            panel = PanelState(
                title = "Lounge", roomRoute = Route.Room("lounge"), canLeave = true,
                nowPlaying = row("i1", "A song", CoverKind.MUSIC),
                requests = listOf(row("i2", "A music video", CoverKind.MUSIC_VIDEO)),
                fromPlaylist = listOf(row("i3", "A movie", CoverKind.VIDEO)),
            ),
            player = player.copy(playing = true, liked = true),
        )
    }

    /** Screenshots of the wide and the narrow layout in light and dark mode, for review. */
    @Test
    fun wideAndNarrowInLightAndDark() {
        for (dark in listOf(false, true)) {
            val scheme = if (dark) "dark" else "light"
            runDesktopComposeUiTest(width = 1280, height = 800) {
                setContent {
                    TogetherTunesTheme(darkTheme = dark) {
                        WideFrame(frameState(), { PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20") }, Route.Songs, WideFrameTest.Recorder(), video = {})
                    }
                }
                onNodeWithTag("frame.player").assertIsDisplayed()
                screenshot("icons-wide-$scheme.png")
            }
            runDesktopComposeUiTest(width = 400, height = 800) {
                val nav = Navigator(Route.Songs)
                nav.setNarrow(true)
                nav.selectTab(MobileTab.ROOM)
                setContent {
                    TogetherTunesTheme(darkTheme = dark) {
                        NarrowFrame(frameState(), { PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20") }, nav.state.value, WideFrameTest.Recorder(), video = {})
                    }
                }
                onNodeWithTag("narrow.tabs").assertIsDisplayed()
                screenshot("icons-narrow-$scheme.png")
            }
        }
    }

    // ---- pixels ----

    private fun pixels(node: SemanticsNodeInteraction): List<Int> {
        val img = node.captureToImage().toAwtImage()
        return (0 until img.height step 4).flatMap { y -> (0 until img.width step 4).map { x -> img.getRGB(x, y) } }
    }

    private fun centre(node: SemanticsNodeInteraction): Color {
        val img = node.captureToImage().toAwtImage()
        return Color(img.getRGB(img.width / 2, img.height / 2))
    }

    /** The share of pixels that differ from the corner (the background). */
    private fun inkedShare(node: SemanticsNodeInteraction): Double {
        val img = node.captureToImage().toAwtImage()
        val bg = img.getRGB(0, 0)
        var n = 0
        for (y in 0 until img.height) for (x in 0 until img.width) if (img.getRGB(x, y) != bg) n++
        return n.toDouble() / (img.width * img.height)
    }

    private fun averageLuminance(node: SemanticsNodeInteraction): Double {
        val img = node.captureToImage().toAwtImage()
        var sum = 0.0
        for (y in 0 until img.height) for (x in 0 until img.width) sum += luminance(Color(img.getRGB(x, y)))
        return sum / (img.width * img.height)
    }

    private fun luminance(c: Color): Double = 0.2126 * c.red + 0.7152 * c.green + 0.0722 * c.blue

    private fun assertClose(expected: Color, actual: Color, message: String) {
        val ok = abs(expected.red - actual.red) < 0.03f && abs(expected.green - actual.green) < 0.03f && abs(expected.blue - actual.blue) < 0.03f
        assertTrue(ok, "$message: expected $expected, drawn $actual")
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
