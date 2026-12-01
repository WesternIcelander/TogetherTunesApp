package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.ui.progressReader
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.AutoplaySelection
import io.siggi.togethertunes.shared.api.model.AutoplaySelections
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.SelectedPlaylist
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.PlaylistApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.applyMove
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import io.siggi.togethertunes.ui.frame.Frame
import io.siggi.togethertunes.ui.frame.frameActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Library tab's playlists and the playlist screen on the Compose frames, with the shared FrameViewModel on a
 * fake server and room: + New Playlist, the dots (button, Ctrl / Cmd-click, double-click, long press), the menu
 * with Rename… and Delete…, the others' autoplay playlists, dragging the playlists (mouse; touch after a long
 * press) and a playlist's entries into a new order.
 */
@OptIn(ExperimentalTestApi::class)
class PlaylistSidebarTest {
    private class Server : FrameApi, PlaylistApi, LibraryApi {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var playlists = listOf(
            Playlist("likes", "Liked Songs", builtin = "likes"),
            Playlist("p1", "Road trip"),
            Playlist("p2", "Focus"),
            Playlist("p3", "Gym"),
        )
        val mine: MutableList<String> = Collections.synchronizedList(mutableListOf("p1"))
        @Volatile var entries = listOf(
            PlaylistEntry("e1", item("i1", "Alpha"), 1),
            PlaylistEntry("e2", item("i2", "Bravo"), 2),
            PlaylistEntry("e3", item("i3", "Charlie"), 3),
        )

        override suspend fun me(): Me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice")
        override suspend fun playlists(): List<Playlist> = playlists
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()

        override suspend fun create(name: String): Playlist {
            calls += "create $name"
            val p = Playlist("p9", name)
            playlists = playlists.take(1) + p + playlists.drop(1)
            return p
        }
        override suspend fun rename(id: String, name: String) {
            calls += "rename $id $name"
            playlists = playlists.map { if (it.id == id) it.copy(name = name) else it }
        }
        override suspend fun delete(id: String) {
            calls += "delete $id"
            playlists = playlists.filter { it.id != id }
        }
        override suspend fun order(ids: List<String>, before: String?) {
            calls += "order $ids before=$before"
            val byId = playlists.associateBy { it.id }
            playlists = playlists.take(1) + applyMove(playlists.drop(1).map { it.id }, ids, before).map { byId.getValue(it) }
        }
        override suspend fun autoplay(room: String): AutoplaySelections = listing(room)
        override suspend fun setAutoplay(room: String, playlistId: String, on: Boolean): AutoplaySelections {
            calls += (if (on) "select " else "deselect ") + playlistId
            if (on) mine += playlistId else mine -= playlistId
            return listing(room)
        }
        override suspend fun setOnlyAutoplay(room: String, playlistIds: List<String>): AutoplaySelections {
            calls += "only $playlistIds"
            mine.clear()
            mine += playlistIds
            return listing(room)
        }
        private fun listing(room: String) = AutoplaySelections(room, true, listOf(
            AutoplaySelection(Actor("user", "u1", "Alice"), mine.toList().map { id -> SelectedPlaylist(id, id) }),
            AutoplaySelection(Actor("user", "u2", "Bob"), listOf(SelectedPlaylist("b1", "Bob's mix"))),
        ))

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> = CursorPage()
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        override suspend fun playlist(id: String): PlaylistWithEntries = PlaylistWithEntries(id, playlists.first { it.id == id }.name, entries = entries)
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw ApiException(404, "playlist_not_found", "Not found")
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries {
            calls += "move $playlistId $entryIds before=$before"
            val byId = entries.associateBy { it.id }
            entries = applyMove(entries.map { it.id }, entryIds, before).map { byId.getValue(it) }
            return playlist(playlistId)
        }
    }

    private class FakeRoom(override val ref: String) : FrameRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true
        override suspend fun request(msg: JsonObject): JsonObject = JsonObject(emptyMap())
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit
    }

    private val server = Server()
    private val rooms = mutableListOf<FakeRoom>()
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }

    private fun vm(start: Route = Route.Songs) = FrameViewModel(
        api = server,
        rooms = { ref -> FakeRoom(ref).also { rooms += it } },
        scope = scope,
        nav = Navigator(start),
        initialUser = FrameUser("u1", "Alice", "alice"),
        tickMs = 0,
        libraryApi = server,
        playlistApi = server,
    ).also { it.start() }

    private fun DesktopComposeUiTest.show(vm: FrameViewModel) {
        setContent {
            TogetherTunesTheme {
                val state by vm.state.collectAsState()
                val nav by vm.nav.state.collectAsState()
                Frame(state, vm.progressReader(), nav, frameActions(vm), video = {}, onNarrow = vm::setNarrow, cover = cover,
                    lists = vm.library)
            }
        }
    }

    private fun FrameViewModel.joinLounge() {
        navigate(Route.Room("lounge"))
        navigate(Route.Songs)
        rooms.last().state.value = RoomState(1, RoomInfo(id = "r1", slug = "lounge", name = "Lounge", controlMode = "open"), Timeline("idle"))
    }

    @Test
    fun wideDotsClicksMenuAndQuestions() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val vm = vm()
        show(vm)
        onNodeWithTag("sidebar.newPlaylist").assertIsDisplayed()
        onNodeWithTag("sidebar.playlist.likes").assertTextContains("Liked Songs")
        assertEquals(0, count("sidebar.dot.p1"), "no room, no dots")
        // a click opens
        onNodeWithTag("sidebar.playlist.p2").performMouseInput { click() }
        waitForIdle()
        assertEquals(Route.Playlist("p2"), vm.nav.state.value.route)

        runOnIdle { vm.joinLounge() }
        waitUntil(timeoutMillis = 3000) { count("sidebar.dot.p1") > 0 }
        onNodeWithTag("sidebar.others").assertIsDisplayed()
        onNodeWithTag("sidebar.others.b1").assertTextContains("Bob's mix", substring = true)
        screenshot("a5-playlists-wide-room.png")
        // the dot toggles; Ctrl-click toggles; double-click = the only one
        onNodeWithTag("sidebar.dot.p2").performClick()
        waitUntil(timeoutMillis = 3000) { "select p2" in server.calls }
        assertEquals(Route.Songs, vm.nav.state.value.route, "the dot doesn't open the playlist")
        onNodeWithTag("sidebar.playlist.p3").performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse { click(center) }
            key { keyUp(Key.CtrlLeft) }
        }
        waitUntil(timeoutMillis = 3000) { "select p3" in server.calls }
        onNodeWithTag("sidebar.playlist.likes").performMouseInput { doubleClick() }
        waitUntil(timeoutMillis = 3000) { "only [likes]" in server.calls }
        assertEquals(Route.Liked, vm.nav.state.value.route, "the first click opened it")
        assertEquals(listOf("likes"), server.mine.toList())

        // right-click: the menu with the room's choices; Rename… asks for the name
        onNodeWithTag("sidebar.playlist.p1").performMouseInput { rightClick(center) }
        waitUntil(timeoutMillis = 3000) { count("playlistmenu.RENAME") > 0 }
        onNodeWithTag("playlistmenu.USE").assertIsDisplayed()
        onNodeWithTag("playlistmenu.ONLY").assertIsDisplayed()
        screenshot("a5-playlists-menu.png")
        onNodeWithTag("playlistmenu.RENAME").performClick()
        waitUntil(timeoutMillis = 3000) { count("playlistDialog.field") > 0 }
        onNodeWithTag("playlistDialog.text").assertTextContains("Rename the playlist")
        onNodeWithTag("playlistDialog.field").performTextReplacement("Road trip 2")
        screenshot("a5-playlists-rename.png")
        onNodeWithTag("playlistDialog.ok").performClick()
        waitUntil(timeoutMillis = 3000) { "rename p1 Road trip 2" in server.calls }
        waitUntil(timeoutMillis = 3000) { onAllText("Road trip 2") > 0 }
        // ⋯ → Delete… asks first
        onNodeWithTag("sidebar.more.p2").performClick()
        waitUntil(timeoutMillis = 3000) { count("playlistmenu.DELETE") > 0 }
        onNodeWithTag("playlistmenu.DELETE").performClick()
        waitUntil(timeoutMillis = 3000) { count("playlistDialog.ok") > 0 }
        onNodeWithTag("playlistDialog.text").assertTextContains("Delete the playlist \"Focus\"? The songs stay in your library.")
        onNodeWithTag("playlistDialog.ok").assertTextContains("Delete")
        onNodeWithTag("playlistDialog.ok").performClick()
        waitUntil(timeoutMillis = 3000) { "delete p2" in server.calls }
        waitUntil(timeoutMillis = 3000) { count("sidebar.playlist.p2") == 0 }
        // + New Playlist: the name, then it opens
        onNodeWithTag("sidebar.newPlaylist").performClick()
        waitUntil(timeoutMillis = 3000) { count("playlistDialog.field") > 0 }
        onNodeWithTag("playlistDialog.text").assertTextContains("Name of the new playlist")
        onNodeWithTag("playlistDialog.field").performTextReplacement("  Mix ")
        onNodeWithTag("playlistDialog.ok").assertTextContains("Create")
        onNodeWithTag("playlistDialog.ok").performClick()
        waitUntil(timeoutMillis = 3000) { "create Mix" in server.calls }
        waitUntil(timeoutMillis = 3000) { vm.nav.state.value.route == Route.Playlist("p9") }
        onNodeWithTag("sidebar.playlist.p9").assertIsDisplayed()
        vm.close()
    }

    @Test
    fun widePlaylistsAndEntriesDragIntoANewOrder() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val vm = vm(Route.Playlist("p1"))
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("sidebar.playlist.p3") > 0 && count("list.row.e3") > 0 }
        // the sidebar: Gym above Road trip
        drag("sidebar.playlist.p3", "sidebar.playlist.p1", upperHalf = true)
        waitUntil(timeoutMillis = 3000) { server.calls.any { it.startsWith("order") } }
        assertEquals("order [p3] before=p1", server.calls.first { it.startsWith("order") })
        waitForIdle()
        assertTrue(top("sidebar.playlist.p3") < top("sidebar.playlist.p1"))
        assertEquals(Route.Playlist("p1"), vm.nav.state.value.route, "a drag doesn't open anything")
        // the playlist's rows: Alpha after Charlie (the lower half of the last row: the end)
        drag("list.row.e1", "list.row.e3", upperHalf = false)
        waitUntil(timeoutMillis = 3000) { server.calls.any { it.startsWith("move") } }
        assertEquals("move p1 [e1] before=null", server.calls.first { it.startsWith("move") })
        waitForIdle()
        assertTrue(top("list.row.e2") < top("list.row.e1"))
        assertTrue(top("list.row.e3") < top("list.row.e1"))
        screenshot("a5-playlists-dragged.png")
        vm.close()
    }

    @Test
    fun narrowLongPressTogglesAndDragsAfterALongPress() = runDesktopComposeUiTest(width = 400, height = 800) {
        val vm = vm()
        show(vm)
        runOnIdle { vm.selectTab(io.siggi.togethertunes.shared.viewmodel.MobileTab.LIBRARY) }
        waitUntil(timeoutMillis = 3000) { count("sidebar.playlist.p1") > 0 }
        // without a room a long press opens the menu
        onNodeWithTag("sidebar.playlist.p1").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 3000) { count("playlistmenu.OPEN") > 0 }
        assertEquals(0, count("playlistmenu.USE"))
        onNodeWithTag("playlistmenu.OPEN").performClick()
        waitForIdle()
        assertEquals(Route.Playlist("p1"), vm.nav.state.value.route)
        runOnIdle {
            vm.joinLounge()
            vm.selectTab(io.siggi.togethertunes.shared.viewmodel.MobileTab.LIBRARY)
            vm.selectTab(io.siggi.togethertunes.shared.viewmodel.MobileTab.LIBRARY)
        }
        waitUntil(timeoutMillis = 3000) { count("sidebar.dot.p2") > 0 }
        // with a room: a long press toggles it for autoplay
        onNodeWithTag("sidebar.playlist.p2").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 3000) { "select p2" in server.calls }
        onNodeWithTag("sidebar.playlist.likes").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 3000) { "select likes" in server.calls }
        screenshot("a5-playlists-narrow.png")
        // a long press then a move drags it (and toggles nothing)
        val before = server.calls.size
        val from = bounds("sidebar.playlist.p3")
        val to = bounds("sidebar.playlist.p1")
        onNodeWithTag("sidebar.playlist.p3").performTouchInput {
            down(center)
            advanceEventTime(1000)
            val dy = to.top + 4f - (from.top + from.height / 2)
            for (i in 1..10) moveBy(Offset(0f, dy / 10))
            up()
        }
        waitUntil(timeoutMillis = 3000) { server.calls.any { it.startsWith("order") } }
        assertEquals(listOf("order [p3] before=p1"), server.calls.drop(before))
        vm.close()
    }

    /** Drags [from] with the mouse onto [to]'s upper or lower half. */
    private fun DesktopComposeUiTest.drag(from: String, to: String, upperHalf: Boolean) {
        val a = bounds(from)
        val b = bounds(to)
        val target = if (upperHalf) b.top + b.height / 4 else b.top + b.height * 3 / 4
        val dy = target - (a.top + a.height / 2)
        onNodeWithTag(from).performMouseInput {
            moveTo(center)
            press()
            for (i in 1..10) moveBy(Offset(0f, dy / 10))
            release()
        }
    }

    private fun DesktopComposeUiTest.bounds(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun DesktopComposeUiTest.top(tag: String) = bounds(tag).top

    private fun DesktopComposeUiTest.count(tag: String): Int = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.onAllText(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}

private fun item(id: String, title: String) =
    ItemSummary(id = id, kind = "audio", title = title, source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)
