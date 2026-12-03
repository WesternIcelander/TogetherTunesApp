package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.SearchResult
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.SearchApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.viewmodel.AddLinkOptions
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.SearchDropViewModel
import io.siggi.togethertunes.shared.viewmodel.SongHost
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.asStoreBuild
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
 * The search in Compose (shared SearchDropViewModel / OnlineResults, a fake server and room): the field's dropdown
 * with its keyboard, clicks, double-click and song menu, Search online with the online rows' actions, See all
 * results, the search screen's library results with the Online results section, and the hourly limit's message.
 */
@OptIn(ExperimentalTestApi::class)
class SearchUiTest {
    private class FakeSearch : SearchApi {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        var onlineFail: Exception? = null

        override suspend fun search(q: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<SearchResult> {
            calls += "search $q limit=$limit"
            return CursorPage(listOf(SearchResult(item("i1", "Firework", "Katy")), SearchResult(item("i2", "Fireflies", "Owl City"))))
        }

        override suspend fun onlineSearch(q: String, limit: Int): List<VideoCandidate> {
            calls += "online $q limit=$limit"
            onlineFail?.let { throw it }
            return listOf(VideoCandidate("v1", "Firework (Official Video)", "KatyVEVO", 234_000), VideoCandidate("v2", "Firework live"))
        }
    }

    private class FakeLibrary : LibraryApi {
        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> = CursorPage()
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs")
        override suspend fun playlist(id: String): PlaylistWithEntries = PlaylistWithEntries(id, id)
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw ApiException(404, "not_found", "Not found")
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries =
            throw ApiException(409, "conflict", "Not here")
    }

    private class FakeRoom : FrameRoom {
        override val ref = "lounge"
        override val state = MutableStateFlow<RoomState?>(RoomState(1,
            RoomInfo(id = "r1", name = "Lounge", controlMode = "open", you = RoomStateYou(canRequest = true, canRequestLibrary = true, canYoutube = true)),
            Timeline("idle")))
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
            requests += "add " + (msg["itemId"] ?: msg["youtubeUrl"])!!.jsonPrimitive.content
            return buildJsonObject { put("type", "ack") }
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit
    }

    private val search = FakeSearch()
    private val library = FakeLibrary()
    private val room = FakeRoom()
    private val links: MutableList<AddLinkOptions> = Collections.synchronizedList(mutableListOf())
    private val host = object : SongHost {
        override val room: FrameRoom get() = this@SearchUiTest.room
        override val signedIn = true
        override val canImportLinks = true
        override val canAddFromLink = true
        override fun addFromLink(options: AddLinkOptions) {
            links += options
        }
        override fun libraryChanged() = Unit
        override fun unliked(itemId: String) = Unit
    }
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val navigated: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }
    private val env = ItemToolsEnv(thumbnail = { _, m -> Box(m.background(MaterialTheme.colorScheme.surfaceVariant)) })

    private fun drop() = SearchDropViewModel(search, library, scope, host, { navigated += it.path }, delayMs = 50)

    private fun DesktopComposeUiTest.field(drop: SearchDropViewModel, wide: Boolean) = setContent {
        TogetherTunesTheme {
            ProvideItemToolsEnv(env) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.padding(16.dp)) {
                        SearchFieldWithDrop(drop, "", { navigated += "search $it" }, cover, wide, tag = "frame.search",
                            modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }

    @Test
    fun theDropdownShowsTheLibraryResultsAndTheKeyboardMovesThroughThem() = runDesktopComposeUiTest(width = 900, height = 700) {
        val drop = drop()
        field(drop, wide = true)
        onNodeWithTag("frame.search").performTextInput("fire")
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.row.1") > 0 }
        assertEquals(listOf("search fire limit=8"), search.calls.toList())
        onNodeWithText("Firework").assertIsDisplayed()
        onNodeWithText("Owl City").assertIsDisplayed()
        onNodeWithTag("search.drop.online").assertTextContains("Search online")
        onNodeWithTag("search.drop.all").assertTextContains("See all results")
        screenshot("a7-search-drop-wide.png")
        // ↓ ↓ ↑ Enter: the first row opens
        onNodeWithTag("frame.search").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionUp)
        }
        waitForIdle()
        assertEquals(0, drop.state.value.active)
        onNodeWithTag("frame.search").performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 3000) { navigated.isNotEmpty() }
        assertEquals(listOf("/items/i1"), navigated.toList())
        waitUntil(timeoutMillis = 3000) { onAll("search.drop") == 0 }
        // Escape closes it; Enter with no row chosen opens the search screen
        onNodeWithTag("frame.search").performTextInput("s")
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.row.0") > 0 }
        onNodeWithTag("frame.search").performKeyInput { pressKey(Key.Escape) }
        waitUntil(timeoutMillis = 3000) { onAll("search.drop") == 0 }
        onNodeWithTag("frame.search").performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 3000) { navigated.size == 2 }
        assertEquals("/search?q=fires", navigated.last())
        // See all results
        onNodeWithTag("frame.search").performTextInput("!")
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.all") > 0 }
        onNodeWithTag("search.drop.all").performClick()
        waitUntil(timeoutMillis = 3000) { navigated.size == 3 }
        assertEquals("/search?q=fires!", navigated.last())
    }

    @Test
    fun aDoubleClickRequestsTheSongAndRightClickGivesTheSongMenuWithoutSelect() = runDesktopComposeUiTest(width = 900, height = 700) {
        val drop = drop()
        field(drop, wide = true)
        onNodeWithTag("frame.search").performTextInput("fire")
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.row.1") > 0 }
        onNodeWithTag("search.drop.row.1").performMouseInput { doubleClick() }
        waitUntil(timeoutMillis = 3000) { room.requests.isNotEmpty() }
        assertEquals(listOf("add i2"), room.requests.toList())
        onNodeWithTag("search.drop.notice").assertTextContains("1 song added to Lounge.")
        Thread.sleep(500)
        waitForIdle()
        assertEquals(emptyList(), navigated.toList(), "the double-click cancelled the open")
        onNodeWithTag("search.drop.row.0").performMouseInput { rightClick() }
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.menu.0") > 0 }
        onNodeWithText("Open").assertIsDisplayed()
        assertEquals(0, onAllText("Select"))
        screenshot("a7-search-drop-menu.png")
        onNodeWithText("Open").performClick()
        waitUntil(timeoutMillis = 3000) { navigated.isNotEmpty() }
        assertEquals(listOf("/items/i1"), navigated.toList())
    }

    @Test
    fun searchOnlineShowsTheOnlineRowsWithTheirActions() = runDesktopComposeUiTest(width = 900, height = 800) {
        val drop = drop()
        field(drop, wide = true)
        onNodeWithTag("frame.search").performTextInput("fire")
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.online") > 0 }
        onNodeWithTag("search.drop.online").performClick()
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.online.1") > 0 }
        assertEquals("online fire limit=8", search.calls.last())
        onNodeWithText("KatyVEVO · 3:54").assertIsDisplayed()
        onNodeWithTag("search.drop.online.0.open").assertTextContains("Open in browser")
        onNodeWithTag("search.drop.back").assertTextContains("← Library results")
        screenshot("a7-search-drop-online.png")
        onNodeWithTag("search.drop.online.0.add_to_queue").performClick()
        waitUntil(timeoutMillis = 3000) { room.requests.isNotEmpty() }
        assertEquals(listOf("add https://www.youtube.com/watch?v=v1"), room.requests.toList())
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.notice") > 0 }
        onNodeWithTag("search.drop.notice").assertTextContains("Firework (Official Video) added to Lounge. New videos play once they have been downloaded.")
        onNodeWithTag("search.drop.online.1.add_to_library").performClick()
        waitUntil(timeoutMillis = 3000) { links.isNotEmpty() }
        assertEquals(listOf(AddLinkOptions(url = "https://www.youtube.com/watch?v=v2")), links.toList())
        waitUntil(timeoutMillis = 3000) { onAll("search.drop") == 0 }
        // ← Library results goes back
        onNodeWithTag("frame.search").performTextInput("s")
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.online") > 0 }
        onNodeWithTag("search.drop.online").performClick()
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.back") > 0 }
        onNodeWithTag("search.drop.back").performClick()
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.row.0") > 0 }
    }

    @Test
    fun theNarrowFieldHasTheSameDropdown() = runDesktopComposeUiTest(width = 400, height = 760) {
        val drop = drop()
        field(drop, wide = false)
        onNodeWithTag("frame.search").performTextInput("fire")
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.row.1") > 0 }
        screenshot("a7-search-drop-narrow.png")
        onNodeWithTag("search.drop.online").performClick()
        waitUntil(timeoutMillis = 3000) { onAll("search.drop.online.1") > 0 }
        screenshot("a7-search-drop-narrow-online.png")
    }

    @Test
    fun theSearchScreenHasTheLibraryResultsAndTheOnlineResultsSection() = runDesktopComposeUiTest(width = 1000, height = 900) {
        val vm = LibraryListViewModel(Route.Search("fire"), library, scope, host = host, search = search).also { it.start() }
        setContent { TogetherTunesTheme { ProvideItemToolsEnv(env) { LibraryListScreen(vm, { navigated += it.path }, cover) } } }
        onNodeWithTag("list.summary").assertTextContains("The whole server; your own library first.")
        onNodeWithTag("list.row.1").assertIsDisplayed()
        onNodeWithTag("online.title").assertTextContains("Online results")
        waitUntil(timeoutMillis = 3000) { onAll("online.row.1") > 0 }
        assertEquals(listOf("search fire limit=100", "online fire limit=10"), search.calls.toList())
        onNodeWithTag("online.row.0.add_to_queue").assertIsDisplayed()
        screenshot("a7-search-screen-wide.png")
        onNodeWithTag("online.row.0.add_to_queue").performClick()
        waitUntil(timeoutMillis = 3000) { room.requests.isNotEmpty() }
        waitUntil(timeoutMillis = 3000) { onAll("online.notice") > 0 }
        onNodeWithTag("online.notice").assertTextContains("Firework (Official Video) added to Lounge. New videos play once they have been downloaded.")
    }

    @Test
    fun aStoreBuildHasNoOnlineSearch() = asStoreBuild {
        runDesktopComposeUiTest(width = 1000, height = 900) {
            val drop = drop()
            field(drop, wide = true)
            onNodeWithTag("frame.search").performTextInput("fire")
            waitUntil(timeoutMillis = 3000) { onAll("search.drop.row.1") > 0 }
            assertEquals(0, onAll("search.drop.online"), "no Search online in the dropdown")
            onNodeWithTag("search.drop.all").assertTextContains("See all results")
        }
        runDesktopComposeUiTest(width = 1000, height = 900) {
            val vm = LibraryListViewModel(Route.Search("fire"), library, scope, host = host, search = search).also { it.start() }
            setContent { TogetherTunesTheme { ProvideItemToolsEnv(env) { LibraryListScreen(vm, { navigated += it.path }, cover) } } }
            onNodeWithTag("list.row.1").assertIsDisplayed()
            waitForIdle()
            assertEquals(0, onAll("online.title"), "no Online results section")
            assertTrue(search.calls.none { it.startsWith("online") }, "nothing searched online")
        }
    }

    @Test
    fun theHourlyLimitShowsTheServersMessage() = runDesktopComposeUiTest(width = 1000, height = 700) {
        search.onlineFail = ApiException(429, "too_many_searches", "Too many searches in the past hour; try again in 12 minutes.")
        val vm = LibraryListViewModel(Route.Search("fire"), library, scope, host = host, search = search).also { it.start() }
        setContent { TogetherTunesTheme { ProvideItemToolsEnv(env) { LibraryListScreen(vm, { navigated += it.path }, cover) } } }
        waitUntil(timeoutMillis = 3000) { onAll("online.error") > 0 }
        onNodeWithTag("online.error").assertTextContains("Too many searches in the past hour; try again in 12 minutes.")
        assertTrue(onAll("online.row.0") == 0)
    }

    private fun DesktopComposeUiTest.onAll(tag: String): Int =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.onAllText(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text, substring = false), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}

private fun item(id: String, title: String, artist: String? = null) =
    ItemSummary(id = id, kind = "audio", title = title, artist = artist, source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)
