package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.api.model.OverlayBackdrop
import io.siggi.togethertunes.shared.api.model.OverlayLayout
import io.siggi.togethertunes.shared.api.model.OverlayQr
import io.siggi.togethertunes.shared.api.model.OverlayText
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.NOW_VIEW_HIDE_MS
import io.siggi.togethertunes.shared.viewmodel.NowViewState
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuItem
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuKind
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.RoomStage
import io.siggi.togethertunes.shared.viewmodel.RoomViewState
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The wide Now Playing View: it fills the window (no header, sidebars or panel), the video letterboxed in the
 * output frame or the card, the player bar hiding itself after 5 s unless the pointer is over it or a menu is open,
 * Close and Escape, and the QR overlay drawn where the layout puts it.
 */
@OptIn(ExperimentalTestApi::class)
class NowPlayingUiTest {
    private val menu = listOf(
        PlayerMenuItem(PlayerMenuKind.AUDIO_ONLY, FrameViewModel.AUDIO_ONLY, checked = false),
        PlayerMenuItem(PlayerMenuKind.REQUESTS_ONLY, FrameViewModel.REQUESTS_ONLY, checked = false),
        PlayerMenuItem(PlayerMenuKind.SHOW_QR, FrameViewModel.SHOW_QR, checked = true),
        PlayerMenuItem(PlayerMenuKind.NOW_PLAYING_VIEW, FrameViewModel.EXIT_NOW_PLAYING_VIEW),
        PlayerMenuItem(PlayerMenuKind.FULLSCREEN, FrameViewModel.FULLSCREEN),
    )

    private val player = PlayerBarState(
        title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", hasRoom = true, controls = PlayerControls.CONTROLS,
        playing = true, canSeek = true, heart = true, volume = 70, menu = menu,
    )

    private val card = RoomStage(video = false, cardTitle = "Paper Planes", cardArtist = "Band")

    /** A small layout: a 4×4 matrix of 20 px modules at (1000, 400) in a 1280×720 frame, the text under it. */
    private val layout = OverlayLayout(
        mode = "always", enabled = true, available = true, url = "https://tunes.example/r/lounge",
        qr = OverlayQr(x = 1000.0, y = 400.0, width = 80.0, height = 80.0, radius = 6.0, modules = 4, modulePx = 20.0, quietZone = 0,
            rows = listOf("1000", "0000", "0000", "0001")),
        text = OverlayText(value = "Requests at tunes.example/r/lounge", font = "DejaVu Sans", bold = true, size = 24.0, x = 900.0,
            baseline = 530.0, advance = 360.0, backdrop = OverlayBackdrop(890.0, 500.0, 380.0, 40.0, 6.0)),
    )

    private fun state(now: NowViewState) = FrameState(
        user = FrameUser("u1", "Alice", "alice"),
        accountMenu = accountMenu(null),
        sidebar = SidebarState(),
        panel = PanelState(title = "Lounge", roomRoute = Route.Room("lounge"), canLeave = true),
        player = player,
        roomView = RoomViewState("Lounge", now.stage),
        nowView = now,
    )

    private val progress = PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20")

    @Test
    fun theCardWithTheQrCodeFillsTheWindowAndTheBarHidesAfter5s() = runDesktopComposeUiTest(width = 1280, height = 720) {
        val r = WideFrameTest.Recorder()
        setContent {
            TogetherTunesTheme {
                WideFrame(state(NowViewState(card, layout)), { progress }, Route.NowPlaying("lounge"), r, video = { m -> Box(m.background(Color.Black)) })
            }
        }
        onNodeWithTag("now.view").assertIsDisplayed()
        onNodeWithTag("now.card").assertIsDisplayed()
        onNodeWithTag("now.card.title").assertIsDisplayed()
        onNodeWithTag("now.qr").assertIsDisplayed()
        onNodeWithTag("now.bar").assertIsDisplayed()
        onNodeWithTag("now.close").assertIsDisplayed()
        for (gone in listOf("frame.header", "frame.sidebar", "frame.panel")) assertEquals(0, onAllNodesWithTag(gone).fetchSemanticsNodes().size, gone)
        val frame = onNodeWithTag("now.frame").getBoundsInRoot()
        assertEquals(1280.dp, frame.right - frame.left)
        assertEquals(720.dp, frame.bottom - frame.top)
        screenshot("a6-now-card-bar.png")

        // the bar and Close fade out after 5 s without a mouse move; the QR stays where the stream has it
        mainClock.advanceTimeBy(NOW_VIEW_HIDE_MS + 1_000)
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("now.bar").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("now.close").fetchSemanticsNodes().size)
        val img = captureToImage().toAwtImage()
        screenshot("a6-now-card-qr.png")
        fun white(x: Int, y: Int) = img.getRGB(x, y) and 0xFFFFFF == 0xFFFFFF
        assertTrue(white(1010, 410), "the first module (frame px 1000..1020, 400..420) is drawn white")
        assertTrue(white(1070, 470), "the last module")
        assertTrue(!white(1030, 410), "a dark module shows the backdrop")
        val backdrop = img.getRGB(1030, 410) and 0xFF
        assertTrue(backdrop < 0x12, "the translucent black backdrop darkens the card ($backdrop)")
        var textInk = 0
        for (x in 900 until 1260) for (y in 505 until 538) if ((img.getRGB(x, y) and 0xFF) > 0xC0) textInk++
        assertTrue(textInk > 200, "the text is drawn on its backdrop ($textInk)")

        // a mouse move brings them back; Close leaves the view
        onNodeWithTag("now.view").performMouseInput {
            moveTo(Offset(300f, 300f))
            moveTo(Offset(320f, 310f))
        }
        waitForIdle()
        onNodeWithTag("now.bar").assertIsDisplayed()
        onNodeWithTag("now.close").performClick()
        assertEquals("exitNowPlaying", r.calls.last())
        // Escape too
        onNodeWithTag("now.view").performKeyInput { pressKey(Key.Escape) }
        assertEquals(listOf("exitNowPlaying", "exitNowPlaying"), r.calls)
    }

    @Test
    fun theBarStaysWhileThePointerIsOverItOrItsMenuIsOpen() = runDesktopComposeUiTest(width = 1280, height = 900) {
        val r = WideFrameTest.Recorder()
        var now by mutableStateOf(NowViewState(RoomStage(video = true)))
        setContent {
            TogetherTunesTheme {
                WideFrame(state(now), { progress }, Route.NowPlaying("lounge"), r, video = { m -> Box(m.background(Color.Black).testTag("video")) })
            }
        }
        // the video letterboxed in the output frame: full width, 16:9, centred
        onNodeWithTag("now.video").assertIsDisplayed()
        val frame = onNodeWithTag("now.frame").getBoundsInRoot()
        assertEquals(1280.dp, frame.right - frame.left)
        assertEquals(720.dp, frame.bottom - frame.top)
        assertEquals(90.dp, frame.top)
        assertEquals(0, onAllNodesWithTag("now.qr").fetchSemanticsNodes().size)
        // the pointer over the bar holds it
        val bar = onNodeWithTag("now.bar").getBoundsInRoot()
        onNodeWithTag("now.view").performMouseInput { moveTo(Offset(100f, (bar.top.value + 10f))) }
        mainClock.advanceTimeBy(NOW_VIEW_HIDE_MS * 2)
        waitForIdle()
        onNodeWithTag("now.bar").assertIsDisplayed()
        // the ⋯ menu open holds it too (the pointer leaves the bar for the menu)
        onNodeWithTag("pb.menu").performClick()
        waitForIdle()
        onNodeWithTag("now.view").performMouseInput { moveTo(Offset(100f, 100f)) }
        mainClock.advanceTimeBy(NOW_VIEW_HIDE_MS * 2)
        waitForIdle()
        onNodeWithTag("now.bar").assertIsDisplayed()
        onNodeWithTag("pb.menu.SHOW_QR").assertIsDisplayed()
        onNodeWithTag("pb.menu.NOW_PLAYING_VIEW").performClick()
        waitForIdle()
        assertEquals("menu NOW_PLAYING_VIEW null", r.calls.last())
        // closed: it hides again after 5 s
        mainClock.advanceTimeBy(NOW_VIEW_HIDE_MS + 1_000)
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("now.bar").fetchSemanticsNodes().size)
        // the QR over the video once the stream shows it
        now = NowViewState(RoomStage(video = true), layout)
        waitForIdle()
        onNodeWithTag("now.qr").assertIsDisplayed()
        screenshot("a6-now-video-qr.png")
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(onRootImage(), "png", File(dir, name))
    }

    private fun DesktopComposeUiTest.onRootImage() = captureToImage().toAwtImage()
}
