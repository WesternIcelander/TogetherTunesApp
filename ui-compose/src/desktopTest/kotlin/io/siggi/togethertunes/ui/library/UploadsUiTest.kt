package io.siggi.togethertunes.ui.library

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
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
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.upload.ByteArrayUploadSource
import io.siggi.togethertunes.shared.upload.Upload
import io.siggi.togethertunes.shared.upload.UploadProgress
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.MediaTypeChoice
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.UploadsApi
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import io.siggi.togethertunes.ui.frame.Frame
import io.siggi.togethertunes.ui.frame.frameActions
import io.siggi.togethertunes.ui.progressReader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

/** A fake upload server for the UI tests (any number of uploads, 4-byte chunks); [gate] holds the chunks back until opened. */
internal class FakeUploads : UploadsApi {
    val completes: MutableMap<String, JsonObject> = Collections.synchronizedMap(mutableMapOf())
    val starts: MutableMap<String, JsonObject> = Collections.synchronizedMap(mutableMapOf())
    val playlistAdds: MutableList<Pair<String, MediaTypeChoice?>> = Collections.synchronizedList(mutableListOf())
    @Volatile var gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
    private val names = Collections.synchronizedMap(mutableMapOf<String, String>())
    @Volatile private var next = 0

    private val client = ApiClient("http://tt.example", { "tok" }, MockEngine { r ->
        val body = r.body.toByteArray().decodeToString()
        val path = r.url.encodedPath
        when {
            r.method == HttpMethod.Post && path == "/api/uploads" -> {
                val o = Json.parseToJsonElement(body).jsonObject
                val name = o["filename"]!!.jsonPrimitive.content
                starts[name] = o
                val id = "u" + (next++)
                names[id] = name
                json("""{"uploadId":"$id","chunkSize":4,"size":10}""", HttpStatusCode.Created)
            }
            r.method == HttpMethod.Put -> {
                gate.await()
                val end = Regex("bytes (\\d+)-(\\d+)/10").matchEntire(r.headers[HttpHeaders.ContentRange]!!)!!.groupValues[2].toLong() + 1
                json("""{"receivedBytes":$end,"size":10}""")
            }
            r.method == HttpMethod.Post && path.endsWith("/complete") -> {
                val name = names[path.removePrefix("/api/uploads/").removeSuffix("/complete")]!!
                completes[name] = Json.parseToJsonElement(body).jsonObject
                json("""{"itemId":"item-$name","deduplicated":false}""")
            }
            else -> json("""{"error":{"code":"unexpected","message":"unexpected"}}""", HttpStatusCode.InternalServerError)
        }
    })

    override fun newUpload(source: UploadSource, onProgress: (UploadProgress) -> Unit): Upload =
        Upload(client, source, MemoryKeyValueStore(), onProgress = onProgress)

    override suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?) {
        playlistAdds += itemId to choice
    }

    override suspend fun addToLibrary(itemId: String, choice: MediaTypeChoice) = Unit

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))
}

/** A file picker that "picks" what the test gives it. */
internal class FakePicker(var files: List<UploadSource>) : FilePicker {
    var asked = 0
    override fun pick(onPicked: (List<UploadSource>) -> Unit) {
        asked++
        onPicked(files)
    }
}

internal fun audioFile(name: String) = ByteArrayUploadSource(name, ByteArray(10) { it.toByte() }, 1, "audio/mpeg")
internal fun videoFile(name: String) = ByteArrayUploadSource(name, ByteArray(10) { it.toByte() }, 1, "video/mp4")

/**
 * "+ Upload files" on the Compose frames with the shared FrameViewModel: the button by the account's right, the file
 * picker, the uploads box with each file's line, the Media type question for a video (asked while it uploads), the
 * Show episodes dialog, Cancel and Close.
 */
@OptIn(ExperimentalTestApi::class)
class UploadsUiTest {
    private class Server(val canUpload: Boolean) : FrameApi, LibraryApi {
        override suspend fun me(): Me = Me(
            kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice",
            permissions = if (canUpload) listOf("library.upload") else emptyList(),
        )
        override suspend fun playlists(): List<Playlist> = listOf(Playlist("likes", "Liked Songs", builtin = "likes"), Playlist("p1", "Road trip"))
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()
        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> =
            CursorPage(listOf(LibraryEntry(item("i1", "Alpha"), 1)))
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        override suspend fun playlist(id: String): PlaylistWithEntries =
            PlaylistWithEntries(id, "Road trip", entries = listOf(PlaylistEntry("e1", item("i1", "Alpha"), 1)))
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw ApiException(404, "playlist_not_found", "Not found")
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries = playlist(playlistId)
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }

    private fun vm(server: Server, uploads: FakeUploads, start: Route) = FrameViewModel(
        api = server,
        rooms = { error("no rooms in this test") },
        scope = scope,
        nav = Navigator(start),
        initialUser = FrameUser("u1", "Alice", "alice"),
        tickMs = 0,
        libraryApi = server,
        uploadsApi = uploads,
    ).also { it.start() }

    private fun DesktopComposeUiTest.show(vm: FrameViewModel, picker: FilePicker?) {
        setContent {
            TogetherTunesTheme {
                val state by vm.state.collectAsState()
                val nav by vm.nav.state.collectAsState()
                CompositionLocalProvider(LocalFilePicker provides picker) {
                    Frame(state, vm.progressReader(), nav, frameActions(vm), video = {}, onNarrow = vm::setNarrow, cover = cover, lists = vm.library)
                }
            }
        }
    }

    @Test
    fun wideAPlaylistAsksForAVideosTypeWhileItUploads() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val uploads = FakeUploads()
        uploads.gate = CompletableDeferred()
        val picker = FakePicker(listOf(audioFile("song.mp3"), videoFile("clip.mp4")))
        val vm = vm(Server(canUpload = true), uploads, Route.Playlist("p1"))
        show(vm, picker)
        waitUntil(timeoutMillis = 3000) { count("list.upload") > 0 }
        onNodeWithTag("list.upload").assertTextEquals("+ Upload files")
        onNodeWithTag("list.upload").performClick()
        assertEquals(1, picker.asked)
        // The question shows at once, over the box; the files upload meanwhile.
        waitUntil(timeoutMillis = 3000) { count("uploadType.dialog") > 0 }
        onNodeWithTag("uploadType.question").assertTextEquals("clip.mp4: what kind of video is this? It is uploading meanwhile.")
        onNodeWithTag("uploadType.leave").assertIsDisplayed()
        onNodeWithTag("uploads.title", useUnmergedTree = true).assertTextEquals("Uploading to Road trip")
        waitUntil(timeoutMillis = 3000) { text("uploads.line.0.text").contains("Uploading") }
        screenshot("a7-upload-wide-type.png")
        // Show needs its name; then Movie.
        onNodeWithTag("uploadType.type.show").performClick()
        onNodeWithTag("uploadType.ok").performClick()
        onNodeWithTag("uploadType.error").assertTextEquals("A show episode needs the show's name.")
        onNodeWithTag("uploadType.type.movie").performClick()
        onNodeWithTag("uploadType.ok").performClick()
        uploads.gate.complete(Unit)
        waitUntil(timeoutMillis = 5000) { count("uploads.summary") > 0 }
        onNodeWithTag("uploads.summary", useUnmergedTree = true).assertTextEquals("2 files added to Road trip.")
        onNodeWithTag("uploads.line.0.text", useUnmergedTree = true).assertTextEquals("  Added")
        assertEquals(listOf("item-song.mp3" to null, "item-clip.mp4" to MediaTypeChoice("movie")), uploads.playlistAdds.toList())
        assertEquals("movie", uploads.completes["clip.mp4"]!!["mediaType"]!!.jsonPrimitive.content)
        waitUntil(timeoutMillis = 3000) { count("list.notice") > 0 }
        onNodeWithTag("list.notice").assertTextEquals("2 files added to Road trip.")
        screenshot("a7-upload-wide-done.png")
        onNodeWithTag("uploads.close").performClick()
        waitForIdle()
        assertEquals(0, count("uploads.box"))
        vm.close()
    }

    @Test
    fun narrowShowsAskForTheEpisodes() = runDesktopComposeUiTest(width = 400, height = 800) {
        val uploads = FakeUploads()
        val picker = FakePicker(listOf(videoFile("Name S01E01.mp4"), videoFile("extra.mp4")))
        val vm = vm(Server(canUpload = true), uploads, Route.Shows)
        show(vm, picker)
        waitUntil(timeoutMillis = 3000) { count("list.upload") > 0 }
        onNodeWithTag("list.upload").performClick()
        waitUntil(timeoutMillis = 3000) { count("episodes.dialog") > 0 }
        onNodeWithTag("episodes.intro").assertTextEquals("Which show and episode is each file? They are uploading meanwhile.")
        onNodeWithTag("episodes.row.0.episode").assertTextContains("1")
        screenshot("a7-upload-narrow-episodes.png")
        onNodeWithTag("episodes.ok").performClick()
        onNodeWithTag("episodes.error").assertTextEquals("extra.mp4 needs the show's name and an episode number.")
        onNodeWithTag("episodes.all").performTextReplacement("The Show")
        onNodeWithTag("episodes.row.1.episode").performTextReplacement("2")
        onNodeWithTag("episodes.ok").performClick()
        waitUntil(timeoutMillis = 5000) { count("uploads.summary") > 0 }
        onNodeWithTag("uploads.summary", useUnmergedTree = true).assertTextEquals("2 files added to Shows.")
        val show = uploads.completes["extra.mp4"]!!["show"]!!.jsonObject
        assertEquals("The Show", show["name"]!!.jsonPrimitive.content)
        assertEquals("2", show["episode"]!!.jsonPrimitive.content)
        screenshot("a7-upload-narrow-done.png")
        vm.close()
    }

    @Test
    fun cancelInTheBoxStopsTheUploads() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val uploads = FakeUploads()
        uploads.gate = CompletableDeferred()
        val vm = vm(Server(canUpload = true), uploads, Route.Movies)
        show(vm, FakePicker(listOf(videoFile("film.mp4"), audioFile("song.mp3"))))
        waitUntil(timeoutMillis = 3000) { count("list.upload") > 0 }
        onNodeWithTag("list.upload").performClick()
        waitUntil(timeoutMillis = 3000) { count("uploads.cancel") > 0 }
        // Movies take videos only: one line.
        assertEquals(1, count("uploads.line.0"))
        assertEquals(0, count("uploads.line.1"))
        onNodeWithTag("uploads.cancel").performClick()
        waitUntil(timeoutMillis = 3000) { count("uploads.box") == 0 }
        waitUntil(timeoutMillis = 3000) { count("list.notice") > 0 }
        onNodeWithTag("list.notice").assertTextEquals("Upload cancelled.")
        assertEquals(null, uploads.completes["film.mp4"])
        runBlocking { uploads.gate.complete(Unit) }
        vm.close()
    }

    @Test
    fun noButtonWithoutTheRightOrAPicker() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val without = vm(Server(canUpload = false), FakeUploads(), Route.Songs)
        show(without, FakePicker(emptyList()))
        waitUntil(timeoutMillis = 3000) { hasText("Alpha") }
        waitForIdle()
        assertEquals(0, count("list.upload"))
        without.close()
    }

    @Test
    fun noButtonWithoutAPicker() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val vm = vm(Server(canUpload = true), FakeUploads(), Route.Songs)
        show(vm, null)
        waitUntil(timeoutMillis = 3000) { hasText("Alpha") }
        waitForIdle()
        assertEquals(0, count("list.upload"))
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
