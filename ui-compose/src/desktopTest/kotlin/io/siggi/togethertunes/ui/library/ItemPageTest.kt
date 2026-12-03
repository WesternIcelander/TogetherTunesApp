package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.ui.asStoreBuild
import io.siggi.togethertunes.ui.progressReader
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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemPin
import io.siggi.togethertunes.shared.api.model.ItemYou
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.library.ItemApi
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The item page on the Compose frames, with the shared FrameViewModel on a fake server: the details, the actions by
 * `you.*` (Pin, Purge with its question), the playlists holding it and Add to playlist…, Edit details (open by
 * default, a field's problem, Save), and the Processing status polled until the item is ready.
 */
@OptIn(ExperimentalTestApi::class)
class ItemPageTest {
    private class Server(@Volatile var item: ItemDetails, @Volatile var job: JobView? = null) : FrameApi, ItemApi {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var patched: JsonObject? = null

        override suspend fun me(): Me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice")
        override suspend fun playlists(): List<Playlist> = listOf(Playlist("likes", "Liked Songs", builtin = "likes"), Playlist("p1", "Road trip"))
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()

        override suspend fun item(id: String): ItemDetails = item
        override suspend fun job(id: String): JobView? = job
        override suspend fun update(id: String, body: JsonObject): ItemDetails {
            calls += "patch"
            patched = body
            item = item.copy(title = (body["title"] as JsonPrimitive).content)
            return item
        }
        override suspend fun retry(id: String) {
            calls += "retry"
        }
        override suspend fun setPinned(id: String, pinned: Boolean): ItemDetails {
            calls += if (pinned) "pin" else "unpin"
            item = item.copy(pinned = if (pinned) ItemPin(5) else null)
            return item
        }
        override suspend fun purge(id: String) {
            calls += "purge"
            item = item.copy(status = "purged", hasCover = false)
        }
        override suspend fun addToLibrary(id: String, mediaType: String?, show: ShowInfo?) {
            calls += "add"
        }
        override suspend fun removeFromLibrary(id: String) {
            calls += "remove"
        }
        override suspend fun playlistsHolding(id: String): List<Playlist> = listOf(Playlist("p1", "Road trip"))
        override suspend fun addToPlaylist(playlistId: String, itemId: String, mediaType: String?, show: ShowInfo?) {
            calls += "playlist:$playlistId"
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
        itemApi = server,
    ).also { it.start() }

    private fun DesktopComposeUiTest.show(vm: FrameViewModel) {
        setContent {
            TogetherTunesTheme {
                val state by vm.state.collectAsState()
                val nav by vm.nav.state.collectAsState()
                Frame(state, vm.progressReader(), nav, frameActions(vm), video = {}, onNarrow = vm::setNarrow, cover = cover,
                    lists = vm.library, items = vm.items)
            }
        }
    }

    @Test
    fun aStoreBuildShowsNoSourceLineAndNoOpenInBrowser() = asStoreBuild {
        runDesktopComposeUiTest(width = 1280, height = 1000) {
            val server = Server(item(you = ItemYou(inLibrary = true), kind = "video", source = "youtube"))
            val vm = vm(server, Route.Item("i1"))
            show(vm)
            waitUntil(timeoutMillis = 3000) { count("item.title") > 0 }
            onNodeWithTag("item.field.Kind").assertTextEquals("Music video")
            assertEquals(0, count("item.field.Source"), "no Source line")
            assertEquals(0, count("item.openInBrowser"), "no Open in browser")
            assertEquals(0, count("item.action.FIND_VIDEO"))
            vm.close()
        }
    }

    @Test
    fun wideTheDetailsActionsPlaylistsAndEditDetails() = runDesktopComposeUiTest(width = 1280, height = 1000) {
        val server = Server(
            item(you = ItemYou(inLibrary = true, canEdit = true, canPin = true, canPurge = true), kind = "video", source = "youtube"),
        )
        val vm = vm(server, Route.Item("i1"))
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.title") > 0 }
        onNodeWithTag("item.title").assertTextEquals("Firework")
        onNodeWithTag("item.artist").assertTextEquals("Katy Perry")
        onNodeWithTag("item.field.Album").assertTextEquals("Teenage Dream")
        onNodeWithTag("item.field.Kind").assertTextEquals("Music video")
        onNodeWithTag("item.field.Source").assertTextEquals("From a link")
        onNodeWithTag("item.openInBrowser").assertTextEquals("Open in browser")
        onNodeWithTag("item.action.REMOVE_FROM_LIBRARY").assertTextEquals("Remove from my library")
        onNodeWithTag("item.action.PIN").assertIsDisplayed()
        onNodeWithTag("item.action.PURGE").assertTextEquals("Purge media")
        assertEquals(0, count("item.action.RETRY"))
        waitUntil(timeoutMillis = 3000) { count("item.playlist.p1") > 0 }
        onNodeWithTag("item.playlist.p1").assertTextEquals("Road trip")
        onNodeWithTag("item.edit.title").assertIsDisplayed()
        screenshot("a5-item-wide.png")

        onNodeWithTag("item.action.PIN").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.action.UNPIN") > 0 }
        onNodeWithTag("item.notice").assertTextEquals("Pinned: its media is never deleted automatically.")
        onNodeWithTag("item.field.Pinned").assertTextContains("its media is never deleted automatically", substring = true)

        onNodeWithTag("item.addToPlaylist").performClick()
        onNodeWithTag("item.playlistMenu.p1").performClick()
        waitUntil(timeoutMillis = 3000) { "playlist:p1" in server.calls }
        waitUntil(timeoutMillis = 3000) { text("item.notice") == "Added to Road trip (and your library)." }

        // Edit details: a field's problem, then Save.
        onNodeWithTag("item.edit.track").performScrollTo().performTextReplacement("0")
        onNodeWithTag("item.edit.save").performScrollTo().performClick()
        onNodeWithTag("item.edit.error").assertTextEquals("Check the fields marked above.")
        onNodeWithTag("item.edit.track.error", useUnmergedTree = true).assertTextEquals("A whole number from 1 to 9999")
        onNodeWithTag("item.edit.track").performTextReplacement("4")
        onNodeWithTag("item.edit.title").performScrollTo().performTextReplacement("Firework (Live)")
        onNodeWithTag("item.edit.mediaType").performScrollTo().performClick()
        onNodeWithTag("item.edit.mediaType.movie").performClick()
        onNodeWithTag("item.edit.save").performScrollTo().performClick()
        waitUntil(timeoutMillis = 3000) { server.patched != null && count("item.notice") > 0 && text("item.notice") == "Saved." }
        assertEquals(JsonPrimitive("Firework (Live)"), server.patched!!["title"])
        assertEquals(JsonPrimitive("movie"), server.patched!!["mediaType"])
        assertEquals(JsonPrimitive(4), server.patched!!["track"])
        waitUntil(timeoutMillis = 3000) { text("item.title") == "Firework (Live)" }

        // Fold Edit details.
        onNodeWithTag("item.edit.toggle").performScrollTo().performClick()
        waitForIdle()
        assertEquals(0, count("item.edit.title"))

        // Purge asks first.
        onNodeWithTag("item.action.PURGE").performScrollTo().performClick()
        onNodeWithTag("item.question.text").assertTextEquals(
            "Delete this item's media files from the server now? Its entry stays, as \"media expired\".",
        )
        screenshot("a5-item-wide-purge.png")
        onNodeWithTag("item.question.ok").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.badge") > 0 }
        onNodeWithTag("item.badge").assertTextEquals("Media expired")
        assertTrue("purge" in server.calls)
        assertEquals(0, count("item.action.PURGE"))
        vm.close()
    }

    @Test
    fun narrowTheProcessingStatusIsPolledUntilTheItemIsReady() = runDesktopComposeUiTest(width = 400, height = 900) {
        val server = Server(
            item(status = "pending", you = ItemYou(inLibrary = true, canEdit = true), source = "youtube"),
            JobView("j", "youtube", "running", progress = 0.4, attempts = 1, createdAt = 1, startedAt = 2, step = "download", stepProgress = 0.45),
        )
        val vm = vm(server, Route.Item("i1"))
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.processing.top") > 0 }
        onNodeWithTag("narrow.largeTitle").assertTextEquals("Firework")
        onNodeWithTag("item.badge").assertTextEquals("Downloading 45 %")
        onNodeWithTag("item.processing.summary").assertTextEquals("Download: running, 40%")
        onNodeWithTag("item.processing.bar").assertIsDisplayed()
        assertEquals(0, count("item.title"), "the screen's large title is the title")
        screenshot("a5-item-narrow-processing.png")
        server.item = item(status = "ready", you = ItemYou(inLibrary = true, canEdit = true), source = "youtube")
        server.job = JobView("j", "youtube", "done", progress = 1.0, attempts = 1, createdAt = 1, startedAt = 2, finishedAt = 3, log = "done.")
        waitUntil(timeoutMillis = 5000) { count("item.processing.bottom") > 0 }
        assertEquals(0, count("item.badge"))
        assertEquals(0, count("item.processing.bar"))
        onNodeWithTag("item.processing.logToggle").performScrollTo().performClick()
        onNodeWithTag("item.processing.log").assertTextEquals("done.")
        screenshot("a5-item-narrow-ready.png")
        vm.close()
    }

    @Test
    fun aMissingItemSaysSo() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val server = object : ItemApi by Server(item()) {
            override suspend fun item(id: String): ItemDetails = throw ApiException.of(404, ApiError("item_not_found", "Not found."), null)
        }
        val frame = Server(item())
        val vm = FrameViewModel(
            api = frame, rooms = { error("no rooms") }, scope = scope, nav = Navigator(Route.Item("nope")),
            initialUser = FrameUser("u1", "Alice", "alice"), tickMs = 0, itemApi = server,
        ).also { it.start() }
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.notFound") > 0 }
        onNodeWithTag("item.notFound").assertTextEquals("There is no item at this link.")
        vm.close()
    }

    private fun DesktopComposeUiTest.count(tag: String): Int = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.text(tag: String): String =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.let { c -> if (androidx.compose.ui.semantics.SemanticsProperties.Text in c) c[androidx.compose.ui.semantics.SemanticsProperties.Text] else null }
            ?.joinToString("") { it.text }.orEmpty()

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}

private fun item(
    status: String = "ready",
    you: ItemYou = ItemYou(),
    kind: String = "audio",
    source: String = "upload",
) = ItemDetails(
    id = "i1", kind = kind, title = "Firework", artist = "Katy Perry", album = "Teenage Dream", durationMs = 227_000,
    source = source, youtubeId = if (source == "youtube") "abc" else null, status = status,
    mediaType = if (kind == "audio") "audio" else "music_video", addedAt = 1000, mediaVersion = 3, hasCover = status == "ready",
    you = you, track = 4, trackTotal = 12,
)
