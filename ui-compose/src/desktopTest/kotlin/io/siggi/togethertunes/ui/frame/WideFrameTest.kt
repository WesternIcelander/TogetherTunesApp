package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.getBoundsInRoot
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.AccountAction
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.MuteMenuKind
import io.siggi.togethertunes.shared.viewmodel.RoomSubTab
import io.siggi.togethertunes.shared.viewmodel.PanelPerson
import io.siggi.togethertunes.shared.viewmodel.PanelRow
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PanelTab
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuItem
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuKind
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarPlaylist
import io.siggi.togethertunes.shared.viewmodel.SidebarRoom
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.SidebarTab
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.shared.viewmodel.screenTitle
import io.siggi.togethertunes.ui.TogetherTunesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class WideFrameTest {
    internal class Recorder : FrameActions {
        val calls = mutableListOf<String>()
        override fun navigate(route: Route) { calls += "navigate ${route.path}" }
        override fun search(q: String) { calls += "search $q" }
        override fun account(action: AccountAction) { calls += "account $action" }
        override fun selectSidebarTab(tab: SidebarTab) { calls += "sidebar $tab" }
        override fun selectPanelTab(tab: PanelTab) { calls += "panel $tab" }
        override fun leave() { calls += "leave" }
        override fun join(ref: String) { calls += "join $ref" }
        override fun previous() { calls += "previous" }
        override fun playPause() { calls += "playPause" }
        override fun next() { calls += "next" }
        override fun seek(positionMs: Double) { calls += "seek" }
        override fun toggleLike() { calls += "like" }
        override fun setVolume(slider: Int) { calls += "volume" }
        override fun toggleMute() { calls += "mute" }
        override fun muteMenu(kind: MuteMenuKind) { calls += "muteMenu $kind" }
        override fun menu(kind: PlayerMenuKind, on: Boolean?) { calls += "menu $kind $on" }
        override fun selectTab(tab: MobileTab) { calls += "tab $tab" }
        override fun up() { calls += "up" }
        override fun selectRoomSubTab(sub: RoomSubTab) { calls += "subTab $sub" }
        override fun openNowPlaying() { calls += "openNowPlaying" }
        override fun exitNowPlaying() { calls += "exitNowPlaying" }
        override fun moveSoundHere() { calls += "moveSoundHere" }
        override fun setMultiOutput(on: Boolean) { calls += "multi $on" }
        override fun tapDevice(deviceId: String) { calls += "device $deviceId" }
        override fun dismissNotice() { calls += "dismissNotice" }
        override fun title(route: Route): String = if (route is Route.Room) "Lounge" else screenTitle(route)
        override fun isThisRoom(ref: String): Boolean = ref == "lounge"
    }

    private val sidebar = SidebarState(
        library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, if (it.route == Route.Uncategorized) 3 else null, it.route == Route.Songs) },
        playlists = listOf(SidebarPlaylist("p1", "Road trip", Route.Playlist("p1")), SidebarPlaylist("p2", "Focus", Route.Playlist("p2"))),
        rooms = listOf(SidebarRoom("r1", "Lounge", Route.Room("lounge"), 2, current = true), SidebarRoom("r2", "Quiet", Route.Room("quiet"), null)),
    )

    private fun row(id: String, title: String, artist: String = "Band") = PanelRow("k$id", id, title, artist, null)

    private val panel = PanelState(
        title = "Lounge",
        roomRoute = Route.Room("lounge"),
        canLeave = true,
        nowPlaying = row("i1", "Paper Planes"),
        requests = listOf(row("i2", "Second Song")),
        fromPlaylist = listOf(row("i3", "From the list"), row("i4", "Another one")),
        earlier = listOf(row("i0", "Before", "Someone")),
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
        canSeek = controls == PlayerControls.CONTROLS, heart = true, liked = true, volume = 70, menu = menu,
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
    fun theWideLayoutWithItsParts() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val r = Recorder()
        var s by mutableStateOf(state())
        var route by mutableStateOf<Route>(Route.Songs)
        setContent {
            TogetherTunesTheme {
                WideFrame(s, { progress }, route, r, video = { m -> Box(m.background(Color.Black).testTag("video")) })
            }
        }
        onNodeWithTag("frame.header").assertIsDisplayed()
        onNodeWithText(FrameViewModel.APP_NAME).assertIsDisplayed()
        onNodeWithTag("frame.sidebar").assertIsDisplayed()
        onNodeWithTag("frame.panel").assertIsDisplayed()
        onNodeWithTag("video").assertIsDisplayed()
        onNodeWithTag("middle.title").assertIsDisplayed()
        onNodeWithTag("sidebar./songs").assertIsDisplayed()
        onNodeWithText("3", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("1:12").assertIsDisplayed()
        onNodeWithText("3:20").assertIsDisplayed()
        screenshot("a4-wide-frame.png")

        // the window-filling layout: header on top, player bar at the bottom, the panel against the right edge
        val root = onRoot().getBoundsInRoot()
        val panelBounds = onNodeWithTag("frame.panel").getBoundsInRoot()
        val bar = onNodeWithTag("frame.player").getBoundsInRoot()
        val header = onNodeWithTag("frame.header").getBoundsInRoot()
        assertEquals(root.right, panelBounds.right)
        assertEquals(root.bottom, bar.bottom)
        assertEquals(root.top, header.top)
        val videoBounds = onNodeWithTag("panel.video").getBoundsInRoot()
        assertEquals(panelBounds.bottom, videoBounds.bottom, "the video pane at the panel's bottom")

        // sidebar, search, account menu
        onNodeWithTag("sidebar.playlist.p1").performClick()
        onNodeWithTag("sidebar.tab.ROOMS").performClick()
        onNodeWithTag("frame.search").performTextInput("hello")
        onNodeWithTag("frame.search").performKeyInput { pressKey(Key.Enter) }
        onNodeWithTag("frame.account").performClick()
        onNodeWithTag("account.ENCODES").performClick()
        // panel
        onNodeWithTag("panel.tab.RECENTS").performClick()
        onNodeWithTag("panel.leave").performClick()
        onNodeWithTag("panel.room").performClick()
        // player bar
        onNodeWithTag("pb.prev").performClick()
        onNodeWithTag("pb.play").performClick()
        onNodeWithTag("pb.next").performClick()
        onNodeWithTag("pb.heart").performClick()
        onNodeWithTag("pb.mute").performClick()
        onNodeWithTag("pb.title").performClick()
        onNodeWithTag("pb.menu").performClick()
        screenshot("a4-wide-menu.png")
        onNodeWithTag("pb.menu.AUDIO_ONLY").performClick()
        onNodeWithTag("pb.menu").performClick()
        onNodeWithTag("pb.menu.FULLSCREEN").performClick()
        assertEquals(
            listOf(
                "navigate /playlists/p1", "sidebar ROOMS", "search hello", "account ENCODES", "panel RECENTS", "leave", "navigate /rooms/lounge",
                "previous", "playPause", "next", "like", "mute", "navigate /items/i1", "menu AUDIO_ONLY true", "menu FULLSCREEN null",
            ),
            r.calls,
        )

        // the Rooms tab and the Room tab
        s = s.copy(sidebar = sidebar.copy(tab = SidebarTab.ROOMS), panel = panel.copy(tab = PanelTab.ROOM))
        waitForIdle()
        onNodeWithTag("sidebar.room.r2").assertIsDisplayed()
        onNodeWithText("Bob").assertIsDisplayed()
        onNodeWithText("Requests-only").assertIsDisplayed()
        screenshot("a4-wide-rooms.png")

        // a room's view not joined: Join
        route = Route.Room("quiet")
        waitForIdle()
        onNodeWithTag("middle.join").performClick()
        assertEquals("join quiet", r.calls.last())
    }

    @Test
    fun withoutControlOnlyTheHeartAndNoRoomNoPanel() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val r = Recorder()
        var s by mutableStateOf(state(player = player(PlayerControls.LISTENER)))
        setContent { TogetherTunesTheme { WideFrame(s, { progress }, Route.Songs, r, video = {}) } }
        assertEquals(0, onAllNodesWithTag("pb.play").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("pb.prev").fetchSemanticsNodes().size)
        onNodeWithTag("pb.heart").assertIsDisplayed()
        onNodeWithTag("pb.mute").assertIsDisplayed()
        onNodeWithTag("pb.seek").assertIsNotEnabled()
        // audio items: the video pane collapses
        s = state(panel = panel.copy(video = false), player = player(PlayerControls.LISTENER))
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("panel.video").fetchSemanticsNodes().size)
        // no room: no panel, the player bar says so
        s = state(panel = null, player = PlayerBarState(FrameViewModel.NOT_IN_A_ROOM, Route.Rooms, FrameViewModel.JOIN_A_ROOM, menu = menu))
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("frame.panel").fetchSemanticsNodes().size)
        onNodeWithText(FrameViewModel.NOT_IN_A_ROOM).assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("pb.heart").fetchSemanticsNodes().size)
        screenshot("a4-wide-no-room.png")
        // the mute's context menu (long press here; right-click on desktop)
        onNodeWithTag("pb.mute").performClick()
        assertTrue("mute" in r.calls)
    }

    @Test
    fun theDevicesButtonOpensTheListOfDevices() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val r = Recorder()
        var s by mutableStateOf(state())
        setContent { TogetherTunesTheme { WideFrame(s, { progress }, Route.Songs, r, video = {}) } }
        // No devices list from the socket: no button.
        assertEquals(0, onAllNodesWithTag("pb.devices").fetchSemanticsNodes().size)
        val list = io.siggi.togethertunes.shared.room.DeviceList(
            false,
            listOf(
                io.siggi.togethertunes.shared.room.DeviceItem("mac00001", "desktop", "Siggi's Mac", active = true, thisDevice = true, thisWindow = true),
                io.siggi.togethertunes.shared.room.DeviceItem("web00001", "web", room = "Quiet"),
            ),
        )
        val devices = io.siggi.togethertunes.shared.viewmodel.DevicesState(false, io.siggi.togethertunes.shared.room.Devices.rows(list), playbackTarget = true)
        s = state(player = player().copy(devices = devices))
        waitForIdle()
        onNodeWithTag("pb.devices").assertIsDisplayed()
        // Left of mute, as on the web.
        assertTrue(onNodeWithTag("pb.devices").getBoundsInRoot().right <= onNodeWithTag("pb.mute").getBoundsInRoot().left)
        onNodeWithTag("pb.devices").performClick()
        onNodeWithText("Play on several devices at once").assertIsDisplayed()
        onNodeWithText("Siggi's Mac").assertIsDisplayed()
        onNodeWithText("This device").assertIsDisplayed()
        onNodeWithText("Web Browser").assertIsDisplayed()
        onNodeWithText("Quiet").assertIsDisplayed()
        onNodeWithTag("devices.mark.mac00001", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("devices.mark.web00001", useUnmergedTree = true).fetchSemanticsNodes().size)
        // No platform picker on the desktop.
        assertEquals(0, onAllNodesWithTag("devices.target").fetchSemanticsNodes().size)
        screenshot("devices-wide.png")
        onNodeWithTag("devices.row.web00001").performClick()
        assertEquals("device web00001", r.calls.last())
        onNodeWithTag("devices.multi").performClick()
        assertEquals("multi true", r.calls.last())
    }

    @Test
    fun belowTheWideWidthTheSidebarsStayOut() = runDesktopComposeUiTest(width = 700, height = 800) {
        setContent { TogetherTunesTheme { WideFrame(state(), { progress }, Route.Songs, Recorder(), video = {}) } }
        assertEquals(0, onAllNodesWithTag("frame.sidebar").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("frame.panel").fetchSemanticsNodes().size)
        onNodeWithTag("frame.player").assertIsDisplayed()
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        // The whole scene, the open menus' popups included.
        val image = captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(dir, name))
    }
}
