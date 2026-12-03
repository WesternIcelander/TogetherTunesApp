package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.ui.asStoreBuild
import io.siggi.togethertunes.ui.progressReader
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.YoutubeImportEvent
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import io.siggi.togethertunes.shared.api.model.YoutubeImportResult
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.LinkImportApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import io.siggi.togethertunes.ui.frame.Frame
import io.siggi.togethertunes.ui.frame.frameActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * "+ Add from link" on the Compose frames, with the shared FrameViewModel on a fake server: the header button by
 * the account's rights, the dialog with its generic hint, the lookup's stages, the classify dialog (a type, Leave
 * uncategorized) and the list loading again with "Added.".
 */
@OptIn(ExperimentalTestApi::class)
class AddFromLinkTest {
    private class Server(val canImport: Boolean) : FrameApi, LibraryApi, LinkImportApi {
        val requests: MutableList<YoutubeImportRequest> = Collections.synchronizedList(mutableListOf())
        @Volatile var events = Channel<YoutubeImportEvent>(Channel.UNLIMITED)
        @Volatile var entries = listOf(PlaylistEntry("e1", item("i1", "Alpha"), 1))
        @Volatile var songs = listOf(LibraryEntry(item("i1", "Alpha"), 1))

        override suspend fun me(): Me = Me(
            kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice",
            permissions = if (canImport) listOf("library.youtube") else emptyList(),
        )
        override suspend fun playlists(): List<Playlist> = listOf(Playlist("likes", "Liked Songs", builtin = "likes"), Playlist("p1", "Road trip"))
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> =
            CursorPage(songs)
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        override suspend fun playlist(id: String): PlaylistWithEntries = PlaylistWithEntries(id, "Road trip", entries = entries)
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw ApiException(404, "playlist_not_found", "Not found")
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries = playlist(playlistId)

        override fun importLink(request: YoutubeImportRequest): Flow<YoutubeImportEvent> {
            requests += request
            val ch = events
            return flow {
                for (e in ch) {
                    emit(e)
                    if (e is YoutubeImportEvent.Result) return@flow
                }
            }
        }

        fun fail(e: ApiException) {
            val ch = events
            events = Channel(Channel.UNLIMITED)
            ch.close(e)
        }
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }

    private fun vm(server: Server, start: Route) = FrameViewModel(
        api = server,
        rooms = { error("no rooms in this test") },
        scope = scope,
        nav = Navigator(start),
        initialUser = FrameUser("u1", "Alice", "alice"),
        tickMs = 0,
        libraryApi = server,
        linkImportApi = server,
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

    @Test
    fun wideAPlaylistAddsALinkAfterTheTypeQuestion() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val server = Server(canImport = true)
        val vm = vm(server, Route.Playlist("p1"))
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("list.addLink") > 0 }
        onNodeWithTag("list.addLink").assertTextEquals("+ Add from link")
        onNodeWithTag("list.addLink").performClick()
        onNodeWithTag("addLink.dialog").assertIsDisplayed()
        onNodeWithTag("addLink.prompt").assertTextEquals("Enter a link:")
        onNodeWithTag("addLink.hint").assertTextEquals("A link to a song or video.")
        onNodeWithTag("addLink.add").assertIsNotEnabled()
        onNodeWithTag("addLink.url").performTextReplacement("https://example.com/watch?v=new")
        onNodeWithTag("addLink.add").assertIsEnabled()
        onNodeWithTag("addLink.add").performClick()
        waitUntil(timeoutMillis = 3000) { server.requests.isNotEmpty() }
        assertEquals(YoutubeImportRequest("https://example.com/watch?v=new", addToLibrary = true, playlistId = "p1"), server.requests.single())
        onNodeWithTag("addLink.status").assertTextEquals("Looking up the link…")
        onNodeWithTag("addLink.add").assertIsNotEnabled()
        server.events.trySend(YoutubeImportEvent.Progress("page", "Reading the video page…"))
        waitUntil(timeoutMillis = 3000) { text("addLink.status").startsWith("Reading the video page… ") }
        screenshot("a5-addlink-wide-lookup.png")

        server.fail(ApiException.of(409, ApiError("needs_classification", "Choose a type", itemId = "i9",
            suggested = ClassificationSuggestion("music_video")), null))
        waitUntil(timeoutMillis = 3000) { count("classify.dialog") > 0 }
        onNodeWithTag("classify.question").assertTextContains("https://example.com/watch?v=new: what kind of video is this?", substring = true)
        onNodeWithTag("classify.leave").assertIsDisplayed()
        screenshot("a5-addlink-wide-classify.png")
        onNodeWithTag("classify.type.movie").performClick()
        server.entries = server.entries + PlaylistEntry("e2", item("i9", "New video"), 2)
        onNodeWithTag("classify.ok").performClick()
        waitUntil(timeoutMillis = 3000) { server.requests.size == 2 }
        assertEquals(
            YoutubeImportRequest("https://example.com/watch?v=new", addToLibrary = true, mediaType = "movie", playlistId = "p1"),
            server.requests.last(),
        )
        server.events.trySend(YoutubeImportEvent.Result(YoutubeImportResult("i9", cached = false, status = "pending")))
        waitUntil(timeoutMillis = 3000) { count("addLink.dialog") == 0 && count("list.notice") > 0 }
        onNodeWithTag("list.notice").assertTextEquals("Added; it is being fetched and will be ready shortly.")
        waitUntil(timeoutMillis = 3000) { hasText("New video") }
        vm.close()
    }

    @Test
    fun aStoreBuildHasNoAddFromLink() = asStoreBuild {
        runDesktopComposeUiTest(width = 1280, height = 800) {
            val server = Server(canImport = true)
            server.songs = emptyList()
            val vm = vm(server, Route.Songs)
            assertEquals(null, vm.addLink, "no Add from link dialog")
            show(vm)
            waitUntil(timeoutMillis = 3000) { hasText("No songs or music videos in your library yet. Drop audio and video files here.") }
            assertEquals(0, count("list.addLink"), "no + Add from link on All My Songs")
            vm.navigate(Route.Playlist("p1"))
            waitUntil(timeoutMillis = 3000) { hasText("Alpha") }
            assertEquals(0, count("list.addLink"), "nor on an own playlist")
            vm.close()
        }
    }

    @Test
    fun narrowAllMySongsLeavesAVideoUncategorizedAndShowsServerErrors() = runDesktopComposeUiTest(width = 400, height = 800) {
        val server = Server(canImport = true)
        val vm = vm(server, Route.Songs)
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("list.addLink") > 0 }
        onNodeWithTag("list.addLink").performClick()
        onNodeWithTag("addLink.url").performTextReplacement("not a link")
        onNodeWithTag("addLink.add").performClick()
        server.fail(ApiException.of(400, ApiError("invalid_youtube_url", "That isn't a link this server can add"), null))
        waitUntil(timeoutMillis = 3000) { count("addLink.error") > 0 }
        onNodeWithTag("addLink.error").assertTextEquals("That isn't a link this server can add")
        onNodeWithTag("addLink.url").performTextReplacement("https://example.com/v")
        onNodeWithTag("addLink.add").performClick()
        server.fail(ApiException.of(409, ApiError("needs_classification", "Choose a type", itemId = "i9"), null))
        waitUntil(timeoutMillis = 3000) { count("classify.dialog") > 0 }
        screenshot("a5-addlink-narrow-classify.png")
        // nothing chosen: the form says so
        onNodeWithTag("classify.ok").performClick()
        onNodeWithTag("classify.error").assertTextEquals("Choose what kind of video this is.")
        onNodeWithTag("classify.leave").performClick()
        waitUntil(timeoutMillis = 3000) { server.requests.size == 3 }
        assertEquals(YoutubeImportRequest("https://example.com/v", addToLibrary = true, mediaType = "uncategorized"), server.requests.last())
        server.events.trySend(YoutubeImportEvent.Result(YoutubeImportResult("i9", cached = true, status = "ready")))
        waitUntil(timeoutMillis = 3000) { count("addLink.dialog") == 0 && count("list.notice") > 0 }
        onNodeWithTag("list.notice").assertTextEquals("Added.")
        vm.close()
    }

    @Test
    fun noButtonWithoutTheRight() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val without = vm(Server(canImport = false), Route.Songs)
        show(without)
        waitUntil(timeoutMillis = 3000) { hasText("Alpha") }
        waitForIdle()
        assertEquals(0, count("list.addLink"))
        without.close()
    }

    @Test
    fun cancelClosesTheDialog() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val server = Server(canImport = true)
        val vm = vm(server, Route.Songs)
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("list.addLink") > 0 }
        onNodeWithTag("list.addLink").performClick()
        onNodeWithTag("addLink.cancel").performClick()
        waitForIdle()
        assertEquals(0, count("addLink.dialog"))
        assertEquals(0, server.requests.size)
        vm.close()
    }

    private fun DesktopComposeUiTest.count(tag: String): Int = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.hasText(text: String): Boolean =
        onAllNodes(androidx.compose.ui.test.hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun DesktopComposeUiTest.text(tag: String): String =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.let { c -> if (androidx.compose.ui.semantics.SemanticsProperties.Text in c) c[androidx.compose.ui.semantics.SemanticsProperties.Text] else null }
            ?.joinToString("") { it.text }.orEmpty()

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}

private fun item(id: String, title: String) =
    ItemSummary(id = id, kind = "audio", title = title, source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)
