package io.siggi.togethertunes.ui.library

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.SongHost
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The song interactions on the Compose lists (shared SongInteractions, a fake server and room): a click on the
 * title opens after the wait, a double-click requests, Ctrl / Shift-click and the selection bar, right-click and
 * ⋯ menus with their actions, the narrow Select mode with checkboxes, the long press, Add All and the question
 * before Remove from library….
 */
@OptIn(ExperimentalTestApi::class)
class SongRowsTest {
    private class FakeApi : LibraryApi {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        var entries = listOf(
            LibraryEntry(item("i1", "Morning Song", "The Band"), 1),
            LibraryEntry(item("i2", "Second Song", "Solo"), 2),
            LibraryEntry(item("i3", "Third Song", "Trio"), 3),
        )
        var links: Map<String, List<ItemLink>> = emptyMap()

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> =
            CursorPage(entries).also { calls += "page" }
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        override suspend fun playlist(id: String): PlaylistWithEntries = PlaylistWithEntries("p1", "Road trip", entries = listOf(
            PlaylistEntry("e1", item("i1", "Morning Song", "The Band"), 1),
            PlaylistEntry("e2", item("i2", "Second Song", "Solo"), 2),
        )).also { calls += "playlist $id" }
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw ApiException(404, "not_found", "Not found")
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<ItemLink> = links[itemId].orEmpty()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) {
            calls += "removeEntry $playlistId $entryId"
        }
        override suspend fun unlike(itemId: String) {
            calls += "unlike $itemId"
        }
        override suspend fun playlistsHolding(itemId: String): List<String> = listOf("Road trip")
        override suspend fun removeFromLibrary(itemId: String) {
            calls += "removeFromLibrary $itemId"
        }
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries =
            throw ApiException(409, "conflict", "Not here")
    }

    private class FakeRoom : FrameRoom {
        override val ref = "lounge"
        override val state = MutableStateFlow<RoomState?>(RoomState(1, RoomInfo(id = "r1", name = "Lounge", controlMode = "open"), Timeline("idle")))
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        val requests: MutableList<String> = Collections.synchronizedList(mutableListOf())

        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true
        override suspend fun request(msg: JsonObject): JsonObject {
            requests += msg["type"]!!.jsonPrimitive.content + " " + (msg["itemId"] ?: msg["playlistId"])!!.jsonPrimitive.content
            return buildJsonObject { put("type", "ack") }
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit
    }

    private val api = FakeApi()
    private val room = FakeRoom()
    private val host = object : SongHost {
        override val room: FrameRoom get() = this@SongRowsTest.room
        override val signedIn = true
        override val canImportLinks = false
        override fun libraryChanged() = Unit
        override fun unliked(itemId: String) = Unit
    }
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val navigated: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }

    private fun vm(route: Route) = LibraryListViewModel(route, api, scope, host = host, dateText = { "Nov 30, 2026" }).also { it.start() }

    @Test
    fun wideClicksDoubleClicksMultiSelectAndTheBar() = runDesktopComposeUiTest(width = 1000, height = 700) {
        val vm = vm(Route.Songs)
        setContent { TogetherTunesTheme { LibraryListScreen(vm, { navigated += it.path }, cover) } }
        // a click beside the title selects the row; the bar shows
        onNodeWithTag("list.row.2").performMouseInput { click(besideTitle()) }
        waitForIdle()
        onNodeWithTag("list.selectCount").assertTextContains("1 song selected")
        // Ctrl-click and Shift-click
        modifiedClick("list.row.3", Key.CtrlLeft)
        waitForIdle()
        onNodeWithTag("list.selectCount").assertTextContains("2 songs selected")
        modifiedClick("list.row.1", Key.ShiftLeft)
        waitForIdle()
        onNodeWithTag("list.selectCount").assertTextContains("3 songs selected")
        modifiedClick("list.row.1", Key.MetaLeft)
        waitForIdle()
        onNodeWithTag("list.selectCount").assertTextContains("2 songs selected")
        screenshot("a5-songs-wide-selected.png")
        onNodeWithTag("list.selectQueue").performClick()
        waitUntil(timeoutMillis = 3000) { room.requests.size == 2 }
        assertEquals(listOf("queue.add i2", "queue.add i3"), room.requests.toList(), "in list order")
        onNodeWithTag("list.notice").assertTextContains("2 songs added to Lounge.")
        assertEquals(0, onAll("list.selectBar"))
        // a double-click on the title requests it instead of opening it
        onNodeWithTag("list.title.1", useUnmergedTree = true).performMouseInput { doubleClick() }
        waitUntil(timeoutMillis = 3000) { room.requests.size == 3 }
        assertEquals("queue.add i1", room.requests.last())
        Thread.sleep(500)
        waitForIdle()
        assertEquals(emptyList(), navigated.toList(), "the open was cancelled")
        onNodeWithTag("list.notice").assertTextContains("1 song added to Lounge.")
        // a single click on the title opens the item after the wait
        onNodeWithTag("list.title.3", useUnmergedTree = true).performMouseInput { click() }
        waitUntil(timeoutMillis = 3000) { navigated.isNotEmpty() }
        assertEquals(listOf("/items/i3"), navigated.toList())
    }

    @Test
    fun rightClickAndMoreOpenTheSongMenu() = runDesktopComposeUiTest(width = 1000, height = 700) {
        api.links = mapOf("i1" to listOf(ItemLink("l1", "music_video", LinkedItem("mv1", "Morning (Video)", status = "ready", mediaType = "music_video"))))
        val vm = vm(Route.Songs)
        setContent { TogetherTunesTheme { LibraryListScreen(vm, { navigated += it.path }, cover) } }
        onNodeWithTag("list.row.1").performMouseInput { rightClick() }
        waitUntil(timeoutMillis = 3000) { onAll("songmenu.0") > 0 }
        onNodeWithText("Add Music Video to Queue").assertIsDisplayed()
        onNodeWithText("Remove from library…").assertIsDisplayed()
        screenshot("a5-songs-menu.png")
        onNodeWithText("Add Music Video to Queue").performClick()
        waitUntil(timeoutMillis = 3000) { room.requests.isNotEmpty() }
        assertEquals(listOf("queue.add mv1"), room.requests.toList())
        // ⋯: Copy link
        onNodeWithTag("list.more.2").performClick()
        waitUntil(timeoutMillis = 3000) { onAll("songmenu.0") > 0 }
        onNodeWithText("Copy link").performClick()
        waitForIdle()
        onNodeWithTag("list.notice").assertTextContains("Copied.")
        // Remove from library… asks first
        onNodeWithTag("list.more.2").performClick()
        waitUntil(timeoutMillis = 3000) { onAll("songmenu.0") > 0 }
        onNodeWithText("Remove from library…").performClick()
        waitUntil(timeoutMillis = 3000) { onAll("list.confirmText") > 0 }
        onNodeWithTag("list.confirmText").assertTextContains("Remove \"Second Song\" from your library? It is also removed from Road trip.")
        screenshot("a5-songs-confirm.png")
        onNodeWithTag("list.confirmOk").performClick()
        waitUntil(timeoutMillis = 3000) { "removeFromLibrary i2" in api.calls }
    }

    @Test
    fun narrowSelectModeLongPressAndAddAll() = runDesktopComposeUiTest(width = 400, height = 700) {
        val vm = vm(Route.Playlist("p1"))
        setContent {
            TogetherTunesTheme {
                val s by vm.state.collectAsState()
                val songState by vm.songs.state.collectAsState()
                val actions = libraryListActions(vm) { navigated += it.path }
                androidx.compose.foundation.layout.Column {
                    androidx.compose.foundation.lazy.LazyColumn(androidx.compose.ui.Modifier.weight(1f)) {
                        item { ListHeader(s, actions, cover, wide = false, showTitle = true, songState) }
                        libraryListItems(s, actions, cover, wide = false, songState)
                    }
                    SongSelectionBar(songState, vm.songs)
                }
            }
        }
        onNodeWithTag("list.addAll.inOrder").assertIsDisplayed()
        onNodeWithTag("list.addAll.shuffled").performClick()
        waitUntil(timeoutMillis = 3000) { room.requests.isNotEmpty() }
        assertEquals(listOf("queue.addPlaylist p1"), room.requests.toList())
        // Select mode: checkboxes, a tap toggles a row, the bar adds them
        onNodeWithTag("list.select").performClick()
        waitForIdle()
        onNodeWithTag("list.selectCount").assertTextContains("Tap songs to select them")
        onNodeWithTag("list.selectQueue").assertIsNotEnabled()
        onNodeWithTag("list.row.e2").performClick()
        onNodeWithTag("list.check.e1").performClick()
        waitForIdle()
        onNodeWithTag("list.selectCount").assertTextContains("2 selected")
        onNodeWithTag("list.selectQueue").assertIsEnabled()
        screenshot("a5-songs-narrow-select.png")
        Thread.sleep(500)
        assertEquals(emptyList(), navigated.toList(), "a tap in the Select mode doesn't open the item")
        onNodeWithTag("list.selectQueue").performClick()
        waitUntil(timeoutMillis = 3000) { room.requests.size == 3 }
        assertEquals(listOf("queue.add i1", "queue.add i2"), room.requests.drop(1))
        assertEquals(0, onAll("list.selectBar"))
        // a long press opens the menu, with Remove from playlist
        onNodeWithTag("list.row.e1").performTouchInput { longClick() }
        waitUntil(timeoutMillis = 3000) { onAll("songmenu.0") > 0 }
        onNodeWithText("Remove from playlist").performClick()
        waitUntil(timeoutMillis = 3000) { "removeEntry p1 e1" in api.calls }
        // a tap opens the item after the wait
        waitUntil(timeoutMillis = 3000) { onAll("list.row.e2") > 0 }
        onNodeWithTag("list.row.e2").performClick()
        waitUntil(timeoutMillis = 3000) { navigated.isNotEmpty() }
        assertEquals(listOf("/items/i2"), navigated.toList())
    }

    /** A point on a wide row beside its title (the album column). */
    private fun androidx.compose.ui.test.MouseInjectionScope.besideTitle() = centerRight - Offset(200f, 0f)

    /** A mouse click beside the title of [tag]'s row with [key] held. */
    private fun DesktopComposeUiTest.modifiedClick(tag: String, key: Key) {
        onNodeWithTag(tag).performMultiModalInput {
            key { keyDown(key) }
            mouse { click(besideTitle()) }
            key { keyUp(key) }
        }
    }

    private fun DesktopComposeUiTest.onAll(tag: String): Int =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}

private fun item(id: String, title: String, artist: String? = null) =
    ItemSummary(id = id, kind = "audio", title = title, artist = artist, source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)
