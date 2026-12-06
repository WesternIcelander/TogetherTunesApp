package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PanelPerson
import io.siggi.togethertunes.shared.viewmodel.PanelRow
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuItem
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuKind
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarPlaylist
import io.siggi.togethertunes.shared.viewmodel.SidebarRoom
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The narrow layout: the top bar (back, the title fading in), the screens of the tabs, the mini player
 * with its sheet, the bottom tabs; and [Frame] switching layouts by width without recreating the video.
 */
@OptIn(ExperimentalTestApi::class)
class NarrowFrameTest {
    private val sidebar = SidebarState(
        library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, if (it.route == Route.Uncategorized) 3 else null) },
        playlists = (1..12).map { SidebarPlaylist("p$it", "Playlist $it", Route.Playlist("p$it")) },
        rooms = listOf(SidebarRoom("r1", "Lounge", Route.Room("lounge"), 2, current = true), SidebarRoom("r2", "Quiet", Route.Room("quiet"), null)),
    )

    private fun row(id: String, title: String) = PanelRow("k$id", id, title, "Band", null)

    private val panel = PanelState(
        title = "Lounge",
        roomRoute = Route.Room("lounge"),
        canLeave = true,
        nowPlaying = row("i1", "Paper Planes"),
        requests = listOf(row("i2", "Second Song")),
        fromPlaylist = listOf(row("i3", "From the list")),
        earlier = listOf(row("i0", "Before")),
        people = listOf(PanelPerson("user:u2", "Bob", "Requests-only")),
        presence = "1 listening · 1 requests-only",
        video = true,
    )

    private val menu = listOf(
        PlayerMenuItem(PlayerMenuKind.AUDIO_ONLY, FrameViewModel.AUDIO_ONLY, checked = false),
        PlayerMenuItem(PlayerMenuKind.REQUESTS_ONLY, FrameViewModel.REQUESTS_ONLY, checked = false),
        PlayerMenuItem(PlayerMenuKind.NOW_PLAYING_VIEW, FrameViewModel.NOW_PLAYING_VIEW),
        PlayerMenuItem(PlayerMenuKind.FULLSCREEN, FrameViewModel.FULLSCREEN),
    )

    private fun player(controls: PlayerControls = PlayerControls.CONTROLS) = PlayerBarState(
        title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", hasRoom = true, controls = controls, playing = true,
        canSeek = controls == PlayerControls.CONTROLS, heart = true, liked = false, volume = 70, menu = menu,
    )

    private fun state(panel: PanelState? = this.panel, player: PlayerBarState = player()) = FrameState(
        user = FrameUser("u1", "Alice", "alice"),
        accountMenu = accountMenu(null),
        sidebar = sidebar,
        panel = panel,
        player = player,
    )

    private val progress = PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20")

    @Test
    fun theNarrowLayoutWithItsParts() = runDesktopComposeUiTest(width = 400, height = 800) {
        val r = WideFrameTest.Recorder()
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.selectTab(MobileTab.LIBRARY)
        nav.up()
        var navState by mutableStateOf(nav.state.value)
        setContent {
            TogetherTunesTheme {
                NarrowFrame(state(), { progress }, navState, r, video = { m -> Box(m.background(Color.Black).testTag("video")) })
            }
        }
        // the Library pane: no back, the large title, the bar's title hidden until it scrolls away
        onNodeWithTag("narrow.topbar").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("narrow.back").fetchSemanticsNodes().size)
        onNodeWithTag("narrow.largeTitle").assertIsDisplayed()
        onNodeWithTag("mini.player").assertIsDisplayed()
        onNodeWithTag("narrow.tabs").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("frame.sidebar").fetchSemanticsNodes().size)
        screenshot("a4-narrow-library.png")
        waitForIdle()
        assertTitleAlpha(0f)
        onNodeWithTag("narrow.list").performScrollToIndex(14)
        waitForIdle()
        assertTitleAlpha(1f)
        screenshot("a4-narrow-library-scrolled.png")

        // the frame's order from the top: top bar, screen, mini player, tabs at the bottom
        val root = onRoot().getBoundsInRoot()
        val tabs = onNodeWithTag("narrow.tabs").getBoundsInRoot()
        val mini = onNodeWithTag("mini.player").getBoundsInRoot()
        val bar = onNodeWithTag("narrow.topbar").getBoundsInRoot()
        assertEquals(root.bottom, tabs.bottom)
        assertEquals(root.top, bar.top)
        assertTrue(mini.bottom <= tabs.top, "the mini player above the tabs")

        // a list: the back button to the Library
        nav.navigate(Route.Liked)
        navState = nav.state.value
        waitForIdle()
        onNodeWithTag("narrow.back").assertIsDisplayed()
        onNodeWithTag("narrow.back").performClick()
        // the tabs, the mini player and its sheet
        onNodeWithTag("narrow.tab.ROOM").performClick()
        onNodeWithTag("mini.play").performClick()
        onNodeWithTag("mini.heart").performClick()
        onNodeWithTag("mini.title", useUnmergedTree = true).performClick()
        onNodeWithTag("mini.menu").performClick()
        waitForIdle()
        onNodeWithTag("sheet.AUDIO_ONLY").assertIsDisplayed()
        onNodeWithTag("sheet.mute.MUTE_UNTIL_END_OF_SONG").assertIsDisplayed()
        screenshot("a4-narrow-sheet.png")
        onNodeWithTag("sheet.AUDIO_ONLY").performClick()
        waitForIdle()
        onNodeWithTag("mini.menu").performClick()
        waitForIdle()
        onNodeWithTag("sheet.mute.MUTE_UNTIL_END_OF_SONG").performClick()
        waitForIdle()
        assertEquals(
            listOf("up", "tab ROOM", "playPause", "like", "openNowPlaying", "menu AUDIO_ONLY true", "muteMenu MUTE_UNTIL_END_OF_SONG"),
            r.calls,
        )

        // the Room tab with This Room: the sub-tabs, Leave, the people
        nav.navigate(Route.Room("lounge"))
        navState = nav.state.value
        waitForIdle()
        onNodeWithTag("narrow.subtabs").assertIsDisplayed()
        onNodeWithTag("narrow.leave").assertIsDisplayed()
        onNodeWithTag("narrow.back").assertIsDisplayed()
        screenshot("a4-narrow-this-room.png")
        onNodeWithTag("narrow.subtab.ROOMS").performClick()
        assertEquals("subTab ROOMS", r.calls.last())

        // Now Playing: the full-screen player (the video above, the controls at the bottom); no mini player, no queue
        nav.selectTab(MobileTab.NOW)
        navState = nav.state.value
        waitForIdle()
        onNodeWithTag("narrow.video").assertIsDisplayed()
        onNodeWithTag("narrow.np.title").assertIsDisplayed()
        onNodeWithTag("narrow.np.artist").assertIsDisplayed()
        onNodeWithTag("narrow.np.pos").assertIsDisplayed()
        onNodeWithTag("narrow.np.dur").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("narrow.np.tab.QUEUE").fetchSemanticsNodes().size, "the queue is in the Room tab")
        assertEquals(0, onAllNodesWithTag("mini.player").fetchSemanticsNodes().size)
        assertTitleAlpha(1f)
        screenshot("a6-narrow-now-video.png")
        val npVideo = onNodeWithTag("narrow.video").getBoundsInRoot()
        val controls = onNodeWithTag("narrow.np.controls").getBoundsInRoot()
        val npTabs = onNodeWithTag("narrow.tabs").getBoundsInRoot()
        assertEquals(400.dp, npVideo.right - npVideo.left, "the video reaches the screen's edges")
        assertEquals(225.dp, npVideo.bottom - npVideo.top, "16:9")
        assertTrue(npVideo.bottom <= controls.top, "the video above the controls")
        assertTrue(controls.bottom <= npTabs.top, "the controls above the tabs")
        val pos = onNodeWithTag("narrow.np.pos").getBoundsInRoot()
        val dur = onNodeWithTag("narrow.np.dur").getBoundsInRoot()
        val seek = onNodeWithTag("narrow.np.seek").getBoundsInRoot()
        assertTrue(pos.top >= seek.bottom - 8.dp && dur.top >= seek.bottom - 8.dp, "the times under the seek bar")
        assertTrue(pos.left < dur.left)
        onNodeWithTag("narrow.np.prev").performClick()
        onNodeWithTag("narrow.np.play").performClick()
        onNodeWithTag("narrow.np.next").performClick()
        onNodeWithTag("narrow.np.heart").performClick()
        onNodeWithTag("narrow.np.title").performClick()
        assertEquals(listOf("previous", "playPause", "next", "like", "navigate /items/i1"), r.calls.takeLast(5))
        // the ⋯ menu as a sheet
        onNodeWithTag("narrow.np.more").performClick()
        waitForIdle()
        onNodeWithTag("narrow.np.sheet").assertIsDisplayed()
        onNodeWithTag("sheet.mute.MUTE_PLAYER").assertIsDisplayed()
        screenshot("a6-narrow-now-sheet.png")
        onNodeWithTag("sheet.FULLSCREEN").performClick()
        waitForIdle()
        assertEquals("menu FULLSCREEN null", r.calls.last())
        assertEquals(0, onAllNodesWithTag("narrow.np.sheet").fetchSemanticsNodes().size)

        // Search: the bar holds the search field
        nav.selectTab(MobileTab.SEARCH)
        navState = nav.state.value
        waitForIdle()
        onNodeWithTag("narrow.search").assertIsDisplayed()
        // Account
        nav.selectTab(MobileTab.ACCOUNT)
        navState = nav.state.value
        waitForIdle()
        onNodeWithTag("narrow.account.ENCODES").performClick()
        assertEquals("account ENCODES", r.calls.last())
        screenshot("a4-narrow-account.png")
    }

    @Test
    fun withoutControlTheMiniPlayerHasMuteAndWithoutARoomNoThisRoom() = runDesktopComposeUiTest(width = 400, height = 800) {
        val r = WideFrameTest.Recorder()
        val nav = Navigator(Route.Rooms)
        nav.setNarrow(true)
        var s by mutableStateOf(state(player = player(PlayerControls.LISTENER)))
        setContent { TogetherTunesTheme { NarrowFrame(s, { progress }, nav.state.value, r, video = {}) } }
        assertEquals(0, onAllNodesWithTag("mini.play").fetchSemanticsNodes().size)
        onNodeWithTag("mini.mute").performClick()
        assertEquals("mute", r.calls.last())
        s = state(panel = null, player = PlayerBarState(FrameViewModel.NOT_IN_A_ROOM, Route.Rooms, FrameViewModel.JOIN_A_ROOM, menu = menu))
        waitForIdle()
        onNodeWithTag("narrow.subtab.THIS_ROOM").assertIsNotEnabled()
        assertEquals(0, onAllNodesWithTag("mini.heart").fetchSemanticsNodes().size)
    }

    @Test
    fun nowPlayingWithoutControlAndForAnAudioItem() = runDesktopComposeUiTest(width = 400, height = 800) {
        val r = WideFrameTest.Recorder()
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.selectTab(MobileTab.NOW)
        setContent {
            TogetherTunesTheme {
                NarrowFrame(state(panel = panel.copy(video = false), player = player(PlayerControls.LISTENER)), { progress }, nav.state.value, r,
                    video = { m -> Box(m.background(Color.Black).testTag("video")) })
            }
        }
        // the artwork: a square with margins, no video
        assertEquals(0, onAllNodesWithTag("narrow.video").fetchSemanticsNodes().size)
        val art = onNodeWithTag("narrow.np.artwork").getBoundsInRoot()
        assertEquals(400.dp - 48.dp, art.right - art.left)
        assertEquals(art.right - art.left, art.bottom - art.top)
        assertTrue(art.bottom <= onNodeWithTag("narrow.np.controls").getBoundsInRoot().top)
        screenshot("a6-narrow-now-audio.png")
        // without control: previous and next greyed out, the middle button mutes, the seek bar can't move
        onNodeWithTag("narrow.np.prev").assertIsNotEnabled()
        onNodeWithTag("narrow.np.next").assertIsNotEnabled()
        onNodeWithTag("narrow.np.seek").assertIsNotEnabled()
        assertEquals(0, onAllNodesWithTag("narrow.np.play").fetchSemanticsNodes().size)
        onNodeWithTag("narrow.np.mute").performClick()
        assertEquals(listOf("mute"), r.calls)
    }

    @Test
    fun nowPlayingOffersMovePlayerHereOverTheArtwork() = runDesktopComposeUiTest(width = 400, height = 800) {
        val r = WideFrameTest.Recorder()
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.selectTab(MobileTab.NOW)
        setContent {
            TogetherTunesTheme {
                NarrowFrame(state(panel = panel.copy(video = false), player = player().copy(moveHere = true)), { progress }, nav.state.value, r,
                    video = { m -> Box(m.background(Color.Black).testTag("video")) })
            }
        }
        assertEquals(0, onAllNodesWithTag("narrow.video").fetchSemanticsNodes().size)
        val art = onNodeWithTag("narrow.np.artwork").getBoundsInRoot()
        val button = onNodeWithTag("narrow.np.moveHere").assertIsDisplayed().assertTextEquals("Move player here").getBoundsInRoot()
        assertTrue(button.left >= art.left && button.right <= art.right && button.top >= art.top && button.bottom <= art.bottom, "over the artwork")
        screenshot("a6-narrow-move-player-here.png")
        onNodeWithTag("narrow.np.moveHere").performClick()
        assertEquals(listOf("moveSoundHere"), r.calls)
    }

    @Test
    fun nowPlayingHasTheDevicesButtonRightOfTheControlsWithItsListAsASheet() = runDesktopComposeUiTest(width = 400, height = 800) {
        val r = WideFrameTest.Recorder()
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.selectTab(MobileTab.NOW)
        val list = io.siggi.togethertunes.shared.room.DeviceList(
            true,
            listOf(
                io.siggi.togethertunes.shared.room.DeviceItem("app00001", "android", active = true, thisDevice = true, thisWindow = true),
                io.siggi.togethertunes.shared.room.DeviceItem("web00001", "web", "Desk", active = true),
            ),
        )
        val devices = io.siggi.togethertunes.shared.viewmodel.DevicesState(true, io.siggi.togethertunes.shared.room.Devices.rows(list), playbackTarget = true)
        var target = 0
        setContent {
            TogetherTunesTheme {
                androidx.compose.runtime.CompositionLocalProvider(LocalPlaybackTarget provides { target++ }) {
                    NarrowFrame(state(panel = panel.copy(video = false), player = player().copy(devices = devices)), { progress }, nav.state.value, r,
                        video = { m -> Box(m.background(Color.Black).testTag("video")) })
                }
            }
        }
        val next = onNodeWithTag("narrow.np.next").getBoundsInRoot()
        val button = onNodeWithTag("narrow.np.devices").assertIsDisplayed().getBoundsInRoot()
        assertTrue(button.left >= next.right, "right of the controls")
        onNodeWithTag("narrow.np.devices").performClick()
        onNodeWithTag("devices.sheet").assertIsDisplayed()
        onNodeWithText("Android device").assertIsDisplayed()
        onNodeWithText("Desk").assertIsDisplayed()
        screenshot("devices-narrow-sheet.png")
        // Option on, two playing: the other one is turned off.
        onNodeWithTag("devices.row.web00001").performClick()
        assertEquals("device web00001", r.calls.last())
        // The platform's picker (Android's output switcher) shows while this device plays.
        onNodeWithTag("devices.target").performClick()
        assertEquals(1, target)
    }

    @Test
    fun theFramesNoticeShowsOverBothLayoutsAndGoes() = runDesktopComposeUiTest(width = 400, height = 800) {
        val r = WideFrameTest.Recorder()
        val nav = Navigator(Route.Songs)
        var width by mutableStateOf(400)
        var notice by mutableStateOf<String?>(io.siggi.togethertunes.shared.viewmodel.OutputLossRules.STOPPED_HERE)
        setContent {
            TogetherTunesTheme {
                Box(Modifier.width(width.dp).fillMaxHeight()) {
                    Frame(state().copy(notice = notice), { progress }, nav.state.value, r, video = {}, onNarrow = { nav.setNarrow(it) })
                }
            }
        }
        onNodeWithTag("frame.notice").assertIsDisplayed()
        onNodeWithText("Headphones disconnected: sound stopped on this device.").assertIsDisplayed()
        // Tapped: dismissed (the view model clears it).
        onNodeWithTag("frame.notice").performClick()
        assertEquals("dismissNotice", r.calls.last())
        notice = null
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("frame.notice").fetchSemanticsNodes().size)
        // Wide: shown too, and it goes by itself after a few seconds.
        width = 1280
        notice = io.siggi.togethertunes.shared.viewmodel.OutputLossRules.PAUSED
        waitForIdle()
        onNodeWithTag("frame.notice").assertIsDisplayed()
        r.calls.clear()
        mainClock.advanceTimeBy(7_000)
        waitForIdle()
        assertEquals(listOf("dismissNotice"), r.calls.filter { it == "dismissNotice" })
    }

    @Test
    fun crossing800SwitchesTheLayoutAndMovesTheVideoWithoutRecreatingIt() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val r = WideFrameTest.Recorder()
        val nav = Navigator(Route.Songs)
        var width by mutableStateOf(1280)
        var navState by mutableStateOf(nav.state.value)
        val layouts = mutableListOf<Boolean>()
        var created = 0
        var disposed = 0
        setContent {
            TogetherTunesTheme {
                Box(Modifier.width(width.dp).fillMaxHeight()) {
                    Frame(
                        state(), { progress }, navState, r,
                        video = { m ->
                            DisposableEffect(Unit) {
                                created++
                                onDispose { disposed++ }
                            }
                            Box(m.background(Color.Black).testTag("video"))
                        },
                        onNarrow = { n ->
                            layouts += n
                            nav.setNarrow(n, Route.NowPlaying("lounge"))
                            navState = nav.state.value
                        },
                    )
                }
            }
        }
        onNodeWithTag("frame.panel").assertIsDisplayed()
        onNodeWithTag("panel.video").assertIsDisplayed()
        assertEquals(1, created)
        // narrow, on the Now Playing tab: the same video moves into the Now Playing screen
        nav.selectTab(MobileTab.NOW)
        navState = nav.state.value
        width = 500
        waitForIdle()
        onNodeWithTag("narrow.tabs").assertIsDisplayed()
        onNodeWithTag("narrow.video").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("frame.panel").fetchSemanticsNodes().size)
        assertEquals(1, created, "the picture is moved, not made again")
        assertEquals(0, disposed)
        // wide again: back in the right panel, the place caught up (the Now Playing pane → the Now Playing View)
        width = 1000
        waitForIdle()
        onNodeWithTag("panel.video").assertIsDisplayed()
        assertEquals(1, created)
        assertEquals(0, disposed)
        assertEquals(listOf(false, true, false), layouts)
        assertEquals(Route.NowPlaying("lounge"), nav.state.value.route)
    }

    private fun DesktopComposeUiTest.assertTitleAlpha(expected: Float) {
        // The title is drawn at its alpha: invisible text has no pixels; checked through the animation's end state.
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        val shown = onNodeWithTag("narrow.title").fetchSemanticsNode()
        assertTrue(shown.size.width > 0)
        val img = onNodeWithTag("narrow.title").captureToImage().toAwtImage()
        var ink = 0
        val bg = img.getRGB(0, 0)
        for (x in 0 until img.width) for (y in 0 until img.height) if (img.getRGB(x, y) != bg) ink++
        if (expected == 0f) assertEquals(0, ink, "the bar's title is hidden") else assertTrue(ink > 0, "the bar's title shows")
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
