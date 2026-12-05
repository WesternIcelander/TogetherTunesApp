package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.ui.progressReader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AlbumCandidate
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemTrim
import io.siggi.togethertunes.shared.api.model.ItemUndo
import io.siggi.togethertunes.shared.api.model.ItemYou
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.LookupCover
import io.siggi.togethertunes.shared.api.model.LookupDetails
import io.siggi.togethertunes.shared.api.model.LookupResult
import io.siggi.togethertunes.shared.api.model.MediaUrls
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.api.model.VideoPickResult
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PreviewPlayer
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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The item tools on the Compose frames, with the shared FrameViewModel on a fake server, a fake page player and a fake
 * image picker: Trim (typed times, a dragged handle, Preview / Stop through the player, Save, Remove the trim), Undo,
 * Delete record, Find a music video, Look up details, Replace artwork and the linked media with their editor.
 */
@OptIn(ExperimentalTestApi::class)
class ItemToolsUiTest {
    private class Server(@Volatile var item: ItemDetails) : FrameApi, ItemApi, io.siggi.togethertunes.shared.library.VideoSearchApi {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val bodies: MutableList<JsonObject> = Collections.synchronizedList(mutableListOf())
        @Volatile var failNext: ApiException? = null
        @Volatile var deleted = false
        val lookups = ArrayDeque<LookupResult>()

        private fun call(name: String, body: JsonObject? = null) {
            calls += name
            body?.let { bodies += it }
            failNext?.let { failNext = null; throw it }
        }

        override suspend fun me(): Me = Me(
            kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice", permissions = listOf("library.youtube"),
        )
        override suspend fun playlists(): List<Playlist> = listOf(Playlist("likes", "Liked Songs", builtin = "likes"))
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()

        override suspend fun item(id: String): ItemDetails {
            if (deleted) throw ApiException(404, "item_not_found", "Not found.")
            return item
        }
        override suspend fun job(id: String): JobView? = null
        override suspend fun update(id: String, body: JsonObject): ItemDetails {
            call("patch", body)
            return item
        }
        override suspend fun retry(id: String) = call("retry")
        override suspend fun setPinned(id: String, pinned: Boolean): ItemDetails = item
        override suspend fun purge(id: String) = call("purge")
        override suspend fun addToLibrary(id: String, mediaType: String?, show: ShowInfo?) = call("add")
        override suspend fun removeFromLibrary(id: String) = call("remove")
        override suspend fun playlistsHolding(id: String): List<Playlist> = emptyList()
        override suspend fun addToPlaylist(playlistId: String, itemId: String, mediaType: String?, show: ShowInfo?) = call("playlist")

        override suspend fun trim(id: String, body: JsonObject): ItemDetails {
            call("trim", body)
            return item
        }
        override suspend fun undo(id: String): ItemDetails {
            call("undo")
            item = item.copy(undo = null, mediaVersion = item.mediaVersion + 1)
            return item
        }
        override suspend fun deleteRecord(id: String) {
            call("deleteRecord")
            deleted = true
        }
        override suspend fun setLinks(id: String, body: JsonObject): ItemDetails {
            call("links", body)
            return item
        }
        override suspend fun searchLibrary(query: String): List<LinkedItem> = listOf(LinkedItem("v2", "Firework (Lyrics)", "Katy Perry", status = "ready", mediaType = "music_video"))
        override suspend fun videoSearch(id: String): List<VideoCandidate> {
            call("videoSearch")
            return listOf(
                VideoCandidate("AAAAAAAAAAA", "Firework (Official Music Video)", "KatyPerryVEVO", 234_000, "music_video", "https://i.ytimg.com/vi/AAAAAAAAAAA/mqdefault.jpg"),
                VideoCandidate("BBBBBBBBBBB", "Firework (Lyrics)", "Lyrics Channel", 230_000),
            )
        }
        override suspend fun videoPick(id: String, videoId: String): VideoPickResult {
            call("pick:$videoId")
            return VideoPickResult("v9", "pending", true, "music_video")
        }
        override suspend fun lookup(id: String, body: JsonObject): LookupResult {
            call("lookup", body)
            return lookups.removeFirst()
        }
        override suspend fun applyLookupCover(id: String, lookupToken: String): ItemDetails {
            call("cover:$lookupToken")
            return item
        }
        override suspend fun uploadCover(id: String, bytes: ByteArray, contentType: String): ItemDetails {
            call("upload:${bytes.size}:$contentType")
            return item
        }
        override suspend fun mediaUrls(id: String): MediaUrls {
            call("mediaUrls")
            return MediaUrls(1, item.mediaVersion, mapOf("mezz.mp4" to "/media/i1/v/3/mezz.mp4?sig=s", "audio.m4a" to "/media/i1/v/3/audio.m4a?sig=s"))
        }
    }

    private class FakePlayer : PreviewPlayer {
        val log: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var source: MediaSource? = null
        @Volatile override var positionMs = 0.0
        override val durationMs = 13_000.0
        @Volatile override var playing = false
        override val error: PlayerError? = null
        override fun load(source: MediaSource) {
            this.source = source
            log += "load"
        }
        override fun play() {
            playing = true
            log += "play"
        }
        override fun pause() {
            playing = false
            log += "pause"
        }
        override fun seek(positionMs: Double) {
            this.positionMs = positionMs
            log += "seek:" + positionMs.toLong()
        }
        override fun setGain(gain: Double) = Unit
        override fun refresh() = Unit
        override fun release() {
            log += "release"
        }
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }
    private val thumbs: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun vm(server: Server, player: FakePlayer) = FrameViewModel(
        api = server,
        rooms = { error("no rooms in this test") },
        scope = scope,
        nav = Navigator(Route.Item("i1")),
        initialUser = FrameUser("u1", "Alice", "alice"),
        tickMs = 0,
        itemApi = server,
        previewPlayers = { player },
        extraApis = io.siggi.togethertunes.shared.ExtraApis(videoSearch = server),
    ).also { it.start() }

    private fun DesktopComposeUiTest.show(vm: FrameViewModel, picker: ImagePicker? = null) {
        val env = ItemToolsEnv(
            previewVideo = { m -> Box(m.background(Color.DarkGray)) },
            thumbnail = { url, m ->
                thumbs += url
                Box(m.background(Color.Gray))
            },
            imagePicker = picker,
        )
        setContent {
            TogetherTunesTheme {
                val state by vm.state.collectAsState()
                val nav by vm.nav.state.collectAsState()
                ProvideItemToolsEnv(env) {
                    Frame(
                        state, vm.progressReader(), nav, frameActions(vm), video = {}, onNarrow = vm::setNarrow, cover = cover,
                        lists = vm.library, items = vm.items,
                    )
                }
            }
        }
    }

    private fun video(you: ItemYou = ItemYou(inLibrary = true, canEdit = true), trim: ItemTrim? = ItemTrim(originalMs = 13_000)) = ItemDetails(
        id = "i1", kind = "video", title = "Firework", artist = "Katy Perry", durationMs = 13_000, status = "ready",
        mediaType = "music_video", addedAt = 1000, mediaVersion = 3, hasCover = true, you = you, trim = trim,
    )

    @Test
    fun wideTrimTypedTimesPreviewAndSave() = runDesktopComposeUiTest(width = 1400, height = 1400) {
        val server = Server(video())
        val player = FakePlayer()
        val vm = vm(server, player)
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.trim") > 0 }
        onNodeWithTag("item.trim.video").performScrollTo()
        onNodeWithTag("item.player.video").assertIsDisplayed()
        onNodeWithTag("item.trim.video.note").assertTextEquals("Times are on the original file (0:13.000 long).")
        onNodeWithTag("item.trim.video.hint").assertTextEquals("No change.")
        onNodeWithTag("item.trim.video.save").assertIsNotEnabled()
        assertEquals(1, count("item.trim.audio"), "the audio-only rooms' trim too")
        // a typed start
        onNodeWithTag("item.trim.video.start").performTextReplacement("4")
        onNodeWithTag("item.trim.video.start").performImeAction()
        waitUntil(timeoutMillis = 3000) { text("item.trim.video.hint").startsWith("No video re-encode") }
        onNodeWithTag("item.trim.video.start").assertTextContains("0:04.000")
        // a typo
        onNodeWithTag("item.trim.video.end").performTextReplacement("1:xx")
        onNodeWithTag("item.trim.video.end").performImeAction()
        waitUntil(timeoutMillis = 3000) { count("item.trim.video.error") > 0 }
        onNodeWithTag("item.trim.video.error").assertTextEquals("Type a time as m:ss.mmm, e.g. 1:05.250.")
        // the end handle dragged (its accessibility action)
        onNodeWithTag("item.trim.video.endHandle", useUnmergedTree = true).performSemanticsAction(SemanticsActions.SetProgress) { it(10_000f / 13_000f) }
        waitUntil(timeoutMillis = 3000) { text("item.trim.video.end").contains("0:10.000") }
        // Preview plays the selection's part the current version has, and reads Stop while it plays
        onNodeWithTag("item.trim.video.preview").performClick()
        waitUntil(timeoutMillis = 3000) { player.playing }
        assertEquals(listOf("load", "seek:4000", "play"), player.log.toList())
        onNodeWithTag("item.trim.video.preview").assertTextContains("Stop")
        onNodeWithTag("item.player.play").performScrollTo().assertIsDisplayed()
        screenshot("a5-tools-trim-wide.png")
        onNodeWithTag("item.trim.video.preview").performClick()
        waitUntil(timeoutMillis = 3000) { !player.playing }
        onNodeWithTag("item.trim.video.preview").assertTextContains("Preview")
        // Save
        onNodeWithTag("item.trim.video.save").performClick()
        waitUntil(timeoutMillis = 3000) { "trim" in server.calls }
        assertEquals(JsonObject(mapOf("videoStartMs" to JsonPrimitive(4000L), "videoEndMs" to JsonPrimitive(10_000L))), server.bodies.last())
        waitUntil(timeoutMillis = 3000) { text("item.notice").startsWith("Trim saved") }
        vm.close()
    }

    @Test
    fun narrowAudioTrimRemovesTheTrimAndUndoAndDeleteRecord() = runDesktopComposeUiTest(width = 420, height = 1600) {
        val server = Server(
            video(
                you = ItemYou(inLibrary = true, canEdit = true, canDeleteRecord = true),
                trim = ItemTrim(originalMs = 10_000, audioStartMs = 2000, audioEndMs = 7000),
            ).copy(kind = "audio", mediaType = "audio", undo = ItemUndo(0)),
        )
        val vm = vm(server, FakePlayer())
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.trim.audio") > 0 }
        assertEquals(0, count("item.trim.video"))
        assertEquals(0, count("item.player.video"), "no picture for audio")
        onNodeWithTag("item.trim.audio.start").performScrollTo().assertTextContains("0:02.000")
        onNodeWithTag("item.trim.audio.extra").performScrollTo().assertTextEquals("Remove the trim")
        screenshot("a5-tools-trim-narrow.png")
        onNodeWithTag("item.trim.audio.extra").performClick()
        waitUntil(timeoutMillis = 3000) { "trim" in server.calls }
        assertEquals("""{"audioStartMs":null}""", server.bodies.last().toString())

        onNodeWithTag("item.action.UNDO").performScrollTo().assertTextContains("Undo the change from", substring = true)
        onNodeWithTag("item.action.UNDO").performClick()
        waitUntil(timeoutMillis = 3000) { "undo" in server.calls && count("item.action.UNDO") == 0 }
        waitUntil(timeoutMillis = 3000) { text("item.notice") == "Undone." }

        onNodeWithTag("item.action.DELETE_RECORD").performScrollTo().assertTextEquals("Delete record")
        onNodeWithTag("item.action.DELETE_RECORD").performClick()
        onNodeWithTag("item.question.text").assertTextContains("as if it had never existed", substring = true)
        onNodeWithTag("item.question.ok").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.deleted") > 0 }
        onNodeWithTag("item.deleted").assertTextEquals("The item's record was deleted.")
        onNodeWithTag("item.notice").assertTextEquals("Deleted.")
        vm.close()
    }

    @Test
    fun findAMusicVideoShowsTheCandidatesAndLinksThePick() = runDesktopComposeUiTest(width = 1280, height = 1000) {
        val server = Server(video(trim = null).copy(kind = "audio", mediaType = "audio"))
        val vm = vm(server, FakePlayer())
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.action.FIND_VIDEO") > 0 }
        onNodeWithTag("item.action.FIND_VIDEO").assertTextEquals("Find a music video…")
        onNodeWithTag("item.action.FIND_VIDEO").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.videoSearch.row.AAAAAAAAAAA") > 0 }
        onNodeWithTag("item.videoSearch.status").assertTextEquals("Pick one:")
        onNodeWithTag("item.videoSearch.song").assertTextEquals("Firework")
        onNodeWithTag("item.videoSearch.open.AAAAAAAAAAA").assertTextEquals("Open in browser")
        onNodeWithTag("item.videoSearch.use.AAAAAAAAAAA").assertTextEquals("Use this video")
        assertTrue("https://i.ytimg.com/vi/AAAAAAAAAAA/mqdefault.jpg" in thumbs, "the server's still")
        assertTrue("https://i.ytimg.com/vi/BBBBBBBBBBB/hqdefault.jpg" in thumbs, "the video's own still")
        screenshot("a5-tools-findvideo.png")
        onNodeWithTag("item.videoSearch.use.AAAAAAAAAAA").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.videoSearch") == 0 }
        assertTrue("pick:AAAAAAAAAAA" in server.calls)
        waitUntil(timeoutMillis = 3000) { text("item.notice") == "Linked to Firework as Music Video." }

        // the server's limit, in the dialog
        server.failNext = ApiException(429, "too_many_searches", "Too many", ApiError("too_many_searches", "Too many"))
        onNodeWithTag("item.action.FIND_VIDEO").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.videoSearch.error") > 0 }
        onNodeWithTag("item.videoSearch.error").assertTextEquals("Too many searches in the past hour. Try again later.")
        onNodeWithTag("item.videoSearch.cancel").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.videoSearch") == 0 }
        vm.close()
    }

    @Test
    fun lookUpDetailsReviewsAndApplies() = runDesktopComposeUiTest(width = 1280, height = 1600) {
        val server = Server(video(you = ItemYou(inLibrary = true, canEdit = true, canLookUp = true), trim = null).copy(kind = "audio", mediaType = "audio"))
        server.lookups += LookupResult("albums", albums = listOf(AlbumCandidate("Teenage Dream", "Katy Perry", date = "2010-08-24", track = 4, trackTotal = 12)))
        server.lookups += LookupResult(
            "found", LookupDetails(title = "Firework", artist = "Katy Perry", album = "Teenage Dream", track = 4, trackTotal = 12, genre = "Pop"),
            lookupToken = "tok", cover = LookupCover("/api/items/i1/lookup/tok/cover", 1200, 1200),
        )
        val vm = vm(server, FakePlayer())
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.lookup.run") > 0 }
        onNodeWithTag("item.lookup.run").performScrollTo().performClick()
        waitUntil(timeoutMillis = 3000) { count("item.lookup.album.0") > 0 }
        onNodeWithTag("item.lookup.status").assertTextEquals("Which album is it on? Pick one to look its details up.")
        onNodeWithTag("item.lookup.album.0").assertTextContains("Katy Perry · 2010 · track 4 of 12", substring = true)
        onNodeWithTag("item.lookup.album.0").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.lookup.row.album") > 0 }
        onNodeWithTag("item.lookup.check.album").assertIsOn()
        onNodeWithTag("item.lookup.check.genre").assertIsOn()
        assertEquals(1, count("item.lookup.row.title"))
        assertEquals(0, count("item.lookup.check.title"), "the same: no checkbox")
        onNodeWithTag("item.lookup.cover.caption").assertTextEquals("Found · 1200 × 1200")
        onNodeWithTag("item.lookup.cover.use").assertIsOff()
        screenshot("a5-tools-lookup.png")
        onNodeWithTag("item.lookup.check.genre").performClick()
        onNodeWithTag("item.lookup.cover.use").performClick()
        onNodeWithTag("item.lookup.apply").performScrollTo().performClick()
        waitUntil(timeoutMillis = 3000) { "cover:tok" in server.calls }
        assertEquals(setOf("album", "track", "trackTotal", "lookupToken"), server.bodies.last().keys)
        waitUntil(timeoutMillis = 3000) { text("item.notice") == "Applied. The new cover shows once the card is made again." }
        assertEquals(0, count("item.lookup.row.album"))
        vm.close()
    }

    @Test
    fun replaceArtworkThroughThePicker() = runDesktopComposeUiTest(width = 1280, height = 1200) {
        val server = Server(video(trim = null))
        val picks = ArrayDeque(
            listOf(
                PickedImage("a.gif", "image/gif", 10) { ByteArray(10) },
                PickedImage("a.png", "image/png", 4) { ByteArray(4) },
            ),
        )
        val vm = vm(server, FakePlayer())
        show(vm, picker = { done -> done(picks.removeFirst()) })
        waitUntil(timeoutMillis = 3000) { count("item.artwork.pick") > 0 }
        onNodeWithTag("item.artwork.pick").performScrollTo().assertTextEquals("Replace artwork")
        onNodeWithTag("item.artwork.pick").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.artwork.error") > 0 }
        onNodeWithTag("item.artwork.error").assertTextEquals("Pick a JPEG, PNG or WebP image.")
        onNodeWithTag("item.artwork.pick").performClick()
        waitUntil(timeoutMillis = 3000) { "upload:4:image/png" in server.calls }
        waitUntil(timeoutMillis = 3000) { text("item.notice") == "Artwork replaced. The new cover shows once the card is made again." }
        vm.close()
    }

    @Test
    fun linkedMediaAreListedAndEdited() = runDesktopComposeUiTest(width = 1280, height = 1800) {
        val server = Server(
            video(trim = null).copy(
                kind = "audio", mediaType = "audio",
                links = listOf(ItemLink("l1", "music_video", LinkedItem("v1", "Firework (MV)", "Katy Perry", status = "ready", mediaType = "music_video"))),
            ),
        )
        val vm = vm(server, FakePlayer())
        show(vm)
        waitUntil(timeoutMillis = 3000) { count("item.links.0") > 0 }
        assertEquals(0, count("item.action.FIND_VIDEO"), "a linked video: no search")
        onNodeWithTag("item.links.0.open").assertTextEquals("Firework (MV)")
        // the editor: a library item, then an external link
        onNodeWithTag("item.edit.links.search").performScrollTo().performTextReplacement("fire")
        waitUntil(timeoutMillis = 3000) { count("item.edit.links.result.v2") > 0 }
        onNodeWithTag("item.edit.links.result.v2").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.edit.link.1") > 0 }
        onNodeWithTag("item.edit.links.type").performScrollTo().performClick()
        onNodeWithTag("item.edit.links.type.external").performClick()
        onNodeWithTag("item.edit.links.url").performScrollTo().performTextReplacement("shop.example")
        onNodeWithTag("item.edit.links.add").performClick()
        onNodeWithTag("item.edit.links.error").assertTextEquals("Enter a link starting with http:// or https://.")
        onNodeWithTag("item.edit.links.url").performTextReplacement("https://www.shop.example/x")
        onNodeWithTag("item.edit.links.add").performClick()
        waitUntil(timeoutMillis = 3000) { count("item.edit.link.2") > 0 }
        onNodeWithTag("item.edit.link.2.open").assertTextEquals("shop.example")
        screenshot("a5-tools-links.png")
        onNodeWithTag("item.edit.link.0.remove").performScrollTo().performClick()
        onNodeWithTag("item.edit.save").performScrollTo().performClick()
        waitUntil(timeoutMillis = 3000) { "links" in server.calls }
        val links = server.bodies.last()["links"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("music_video", "external"), links.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("v2", links[0]["itemId"]!!.jsonPrimitive.content)
        waitUntil(timeoutMillis = 3000) { text("item.notice") == "Saved." }
        // a video link opens its item page
        onNodeWithTag("item.links.0.open").performScrollTo().performClick()
        waitUntil(timeoutMillis = 3000) { vm.nav.state.value.route == Route.Item("v1") }
        vm.close()
    }

    private fun DesktopComposeUiTest.count(tag: String): Int = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.text(tag: String): String =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.let { c ->
                val t = if (androidx.compose.ui.semantics.SemanticsProperties.Text in c) c[androidx.compose.ui.semantics.SemanticsProperties.Text] else null
                val e = if (androidx.compose.ui.semantics.SemanticsProperties.EditableText in c) c[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text else null
                e ?: t?.joinToString("") { it.text }
            }.orEmpty()

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
