package io.siggi.togethertunes.ui.dnd

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performMultiModalInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.AutoplaySelections
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.library.EditRequest
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.OrderHashAnswer
import io.siggi.togethertunes.shared.library.PlaylistApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.upload.UploadProgress
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.viewmodel.DragPayload
import io.siggi.togethertunes.shared.viewmodel.DragSource
import io.siggi.togethertunes.shared.viewmodel.DropContent
import io.siggi.togethertunes.shared.viewmodel.Dropped
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.MediaTypeChoice
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PanelTab
import io.siggi.togethertunes.shared.viewmodel.UploadsApi
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import io.siggi.togethertunes.ui.frame.Frame
import io.siggi.togethertunes.ui.frame.frameActions
import io.siggi.togethertunes.ui.library.FakeUploads
import io.siggi.togethertunes.ui.library.audioFile
import io.siggi.togethertunes.ui.library.videoFile
import io.siggi.togethertunes.ui.progressReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Drag and drop across the wide Compose frame with the shared FrameViewModel on a fake server and room: songs dragged
 * from a list to a sidebar playlist and to the queue (with the label beside the pointer), queue and Recents rows
 * dragged out without queue rights, the queue's multi-select moved into the other section, files and links dropped in
 * from other apps (as the system's drag hands them over), and a drag leaving the window going on as the system's.
 */
@OptIn(ExperimentalTestApi::class)
class DragDropUiTest {
    private class Server : FrameApi, LibraryApi, PlaylistApi {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override suspend fun me(): Me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice",
            permissions = listOf("library.upload"))
        override suspend fun playlists(): List<Playlist> = listOf(
            Playlist("likes", "Liked Songs", builtin = "likes"), Playlist("p1", "Road trip"), Playlist("p2", "Focus"),
        )
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> =
            CursorPage(listOf(LibraryEntry(item("i1", "Alpha"), 1), LibraryEntry(item("i2", "Bravo"), 2)))
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        override suspend fun playlist(id: String): PlaylistWithEntries = PlaylistWithEntries(id, if (id == "p1") "Road trip" else "Focus",
            entries = listOf(PlaylistEntry("e1", item("i7", "Seven"), 1)))
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw ApiException(404, "playlist_not_found", "Not found")
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries = playlist(playlistId)
        override suspend fun playlistEdit(playlistId: String, likes: Boolean, request: EditRequest<*>): OrderHashAnswer {
            if (request !is EditRequest.Add) return super.playlistEdit(playlistId, likes, request)
            calls += "add $playlistId ${request.itemIds} before=${request.beforeEntryId}"
            return OrderHashAnswer(request.expectHash, match = true, entryIds = request.itemIds.map { "n$it" })
        }

        override suspend fun create(name: String): Playlist = Playlist("p9", name)
        override suspend fun rename(id: String, name: String) = Unit
        override suspend fun delete(id: String) = Unit
        override suspend fun order(ids: List<String>, before: String?) {
            calls += "order $ids before=$before"
        }
        override suspend fun autoplay(room: String): AutoplaySelections = AutoplaySelections(room, true, emptyList())
        override suspend fun setAutoplay(room: String, playlistId: String, on: Boolean): AutoplaySelections = autoplay(room)
        override suspend fun setOnlyAutoplay(room: String, playlistIds: List<String>): AutoplaySelections = autoplay(room)
    }

    /** The uploads (as [FakeUploads]), with every add to a playlist recorded with its place. */
    private class Uploads : UploadsApi {
        val inner = FakeUploads()
        val adds: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun newUpload(source: UploadSource, onProgress: (UploadProgress) -> Unit) = inner.newUpload(source, onProgress)
        override suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?) {
            adds += "$playlistId $itemId before=$beforeEntryId"
        }
        override suspend fun addToLibrary(itemId: String, choice: MediaTypeChoice) = Unit
    }

    private class FakeRoom(override val ref: String) : FrameRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        override val actor = MutableStateFlow<Actor?>(Actor("user", "u1", "Alice"))
        override val ingest = MutableStateFlow<Map<String, IngestStatus>>(emptyMap())
        val sent: MutableList<JsonObject> = Collections.synchronizedList(mutableListOf())
        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true
        override suspend fun request(msg: JsonObject): JsonObject {
            sent += msg
            return JsonObject(emptyMap())
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit
        fun types() = sent.map { it["type"]!!.jsonPrimitive.content }
    }

    private val server = Server()
    private val uploads = Uploads()
    private val rooms = mutableListOf<FakeRoom>()
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }
    private var drag: AppDrag? = null

    init {
        appDragCreated = { drag = it }
    }

    @AfterTest
    fun after() {
        appDragCreated = null
    }

    private fun roomItem(id: String) = RoomItem(id = id, kind = "audio", title = "Song $id", artist = "Band", mediaType = "song", source = "upload")

    private val owner = RoomStateYou(role = "owner", identified = true, canVote = true, canRequest = true, canRequestLibrary = true,
        canYoutube = true, canUpload = true, canSkip = true, canModerate = true)
    private val listener = RoomStateYou(role = "member", identified = true, canVote = true, canRequest = true, canRequestLibrary = true,
        canYoutube = true, canUpload = true)

    private fun state(controlMode: String = "owner", you: RoomStateYou = owner) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", slug = "lounge", name = "Lounge", controlMode = controlMode, you = you),
        timeline = Timeline("playing", "c1"),
        current = CurrentEntry("c1", item = roomItem("i0")),
        queue = listOf(
            WaitingEntry("e1", item = roomItem("q1")),
            WaitingEntry("e2", item = roomItem("q2")),
            WaitingEntry("a1", item = roomItem("q3"), section = "autoplay"),
        ),
        history = listOf(RoomHistoryEntry("h1", "played", roomItem("r1")), RoomHistoryEntry("h2", "played", roomItem("r2"))),
    )

    private fun vm(start: Route = Route.Songs) = FrameViewModel(
        api = server,
        rooms = { ref -> FakeRoom(ref).also { rooms += it } },
        scope = scope,
        nav = Navigator(start),
        initialUser = FrameUser("u1", "Alice", "alice"),
        tickMs = 0,
        libraryApi = server,
        playlistApi = server,
        uploadsApi = uploads,
    ).also { it.start() }

    /** Opens the room (its state [s]) and goes back to [back]. */
    private fun DesktopComposeUiTest.join(vm: FrameViewModel, s: RoomState, back: Route = Route.Songs): FakeRoom {
        runOnIdle { vm.navigate(Route.Room("lounge")) }
        val r = rooms.last()
        runOnIdle {
            r.state.value = s
            vm.navigate(back)
        }
        waitForIdle()
        return r
    }

    private fun DesktopComposeUiTest.show(vm: FrameViewModel, system: SystemDragDrop? = null) {
        setContent {
            TogetherTunesTheme {
                val state by vm.state.collectAsState()
                val nav by vm.nav.state.collectAsState()
                CompositionLocalProvider(LocalSystemDragDrop provides system) {
                    Frame(state, vm.progressReader(), nav, frameActions(vm), video = {}, onNarrow = vm::setNarrow, cover = cover, lists = vm.library)
                }
            }
        }
    }

    @Test
    fun songsDragToASidebarPlaylistAndToTheQueue() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val vm = vm()
        show(vm)
        val room = join(vm, state())
        waitUntil(timeoutMillis = 3000) { count("list.row.2") > 0 && count("sidebar.playlist.p2") > 0 }
        // the label follows the pointer while the song is dragged; the playlist is marked as a whole
        dragTo("list.row.1", bounds("sidebar.playlist.p2").center) {
            onNodeWithTag("drag.label").assertTextContains("Alpha")
            assertEquals(io.siggi.togethertunes.shared.viewmodel.DropTarget.SidebarPlaylist("p2", "Focus"), drag?.over?.target)
            assertFalse(drag!!.overPositioned)
            screenshot("a7-drag-to-playlist.png")
        }
        waitUntil(timeoutMillis = 3000) { uploads.adds.isNotEmpty() }
        assertEquals(listOf("p2 i1 before=null"), uploads.adds)
        waitUntil(timeoutMillis = 3000) { count("list.notice") > 0 }
        onNodeWithTag("list.notice").assertTextContains("1 song added to Focus.")
        assertEquals(0, count("drag.label"))
        assertEquals(Route.Songs, vm.nav.state.value.route, "a drag opens nothing")
        // to the queue: requested
        dragTo("list.row.2", bounds("entry.q:e1").center)
        waitUntil(timeoutMillis = 3000) { room.types().contains("queue.add") }
        assertEquals("i2", room.sent.last()["itemId"]!!.jsonPrimitive.content)
        // onto something that takes nothing (the header): nothing happens
        val before = uploads.adds.size to room.sent.size
        dragTo("list.row.2", bounds("frame.header").center)
        assertEquals(before, uploads.adds.size to room.sent.size)
        vm.close()
    }

    @Test
    fun queueAndRecentsRowsDragOutWithoutRightsAndTheSelectionMovesWithThem() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val vm = vm()
        show(vm)
        val room = join(vm, state("vote", listener))
        waitUntil(timeoutMillis = 3000) { count("entry.q:e2") > 0 && count("sidebar.playlist.p2") > 0 }
        // vote mode, no rights to move the queue: its rows still drag out to a playlist
        dragTo("entry.q:e2", bounds("sidebar.playlist.p2").center)
        waitUntil(timeoutMillis = 3000) { uploads.adds.isNotEmpty() }
        assertEquals(listOf("p2 q2 before=null"), uploads.adds)
        // but not within the queue
        dragTo("entry.q:e2", bounds("entry.q:e1").topCenter + Offset(0f, 4f))
        assertFalse(room.types().contains("queue.move"))

        // the owner: Ctrl-click two rows, drag them into From Playlist before its first entry
        room.state.value = state()
        waitForIdle()
        ctrlClick("entry.q:e1")
        ctrlClick("entry.q:e2")
        assertTrue(vm.state.value.panel!!.requests.all { it.selected })
        dragTo("entry.q:e1", bounds("entry.q:a1").topCenter + Offset(0f, 4f)) {
            assertTrue(drag!!.overPositioned, "a move shows where it lands")
        }
        waitUntil(timeoutMillis = 3000) { room.types().contains("queue.move") }
        val move = room.sent.last { it["type"]!!.jsonPrimitive.content == "queue.move" }
        assertEquals(listOf("e1", "e2"), move["entryIds"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals("a1", move["beforeEntryId"]!!.jsonPrimitive.content)
        assertEquals("autoplay", move["section"]!!.jsonPrimitive.content)
        // a plain click ends the selection
        onNodeWithTag("frame.middle").performMouseInput { click(center) }
        waitForIdle()
        assertTrue(vm.state.value.panel!!.requests.none { it.selected })

        // Recents: Shift-click selects the range, and both drag to a playlist
        runOnIdle { vm.selectPanelTab(PanelTab.RECENTS) }
        waitUntil(timeoutMillis = 3000) { count("entry.h:h2") > 0 }
        uploads.adds.clear()
        ctrlClick("entry.h:h1")
        onNodeWithTag("entry.h:h2").performMultiModalInput {
            key { keyDown(Key.ShiftLeft) }
            mouse { click(center) }
            key { keyUp(Key.ShiftLeft) }
        }
        dragTo("entry.h:h2", bounds("sidebar.playlist.p1").center)
        waitUntil(timeoutMillis = 3000) { uploads.adds.size == 2 }
        assertEquals(listOf("p1 r1 before=null", "p1 r2 before=null"), uploads.adds)
        vm.close()
    }

    @Test
    fun anOwnPlaylistTakesSongsAtAPositionAndThePlaylistsStillReorder() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val vm = vm(Route.Playlist("p1"))
        show(vm)
        join(vm, state(), back = Route.Playlist("p1"))
        waitUntil(timeoutMillis = 3000) { count("list.row.e1") > 0 && count("entry.q:e1") > 0 }
        // a queue row dropped on the open playlist's row: added before it
        dragTo("entry.q:e1", bounds("list.row.e1").topCenter + Offset(0f, 4f)) {
            assertTrue(drag!!.overPositioned)
        }
        // shown at once and sent as one add with the order hash
        waitUntil(timeoutMillis = 3000) { server.calls.any { it.startsWith("add") } }
        assertEquals("add p1 [q1] before=e1", server.calls.first { it.startsWith("add") })
        assertTrue(uploads.adds.isEmpty())
        // the sidebar's playlists still drag among themselves
        dragTo("sidebar.playlist.p2", bounds("sidebar.playlist.p1").topCenter + Offset(0f, 4f))
        waitUntil(timeoutMillis = 3000) { server.calls.any { it.startsWith("order") } }
        assertEquals("order [p2] before=p1", server.calls.first { it.startsWith("order") })
        vm.close()
    }

    @Test
    fun filesAndLinksFromOtherAppsGoWhereTheyAreDropped() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val vm = vm()
        show(vm, DesktopSystemDragDrop())
        val room = join(vm, state("open", listener))
        waitUntil(timeoutMillis = 3000) { count("sidebar./movies") > 0 && count("entry.q:e1") > 0 }
        val d = assertNotNull(drag)
        // files over Movies in the sidebar: marked as a whole; over the queue: taken by the request rules
        runOnIdle {
            assertTrue(d.systemStarted(DropContent.FILES, null))
            d.systemMoved(bounds("sidebar./movies").center)
        }
        waitForIdle()
        assertEquals(io.siggi.togethertunes.shared.viewmodel.DropTarget.SidebarLibrary(io.siggi.togethertunes.shared.viewmodel.LibraryTarget.MOVIES), d.over?.target)
        screenshot("a7-files-over-movies.png")
        runOnIdle { d.systemMoved(bounds("frame.middle").center) }
        assertEquals(io.siggi.togethertunes.shared.viewmodel.DropTarget.List(Route.Songs), d.over?.target, "All My Songs takes files")
        runOnIdle { d.systemEnded() }
        assertNull(d.over)
        // dropped on Movies: uploaded there (the audio file is skipped)
        runOnIdle { assertTrue(d.systemDrop(Dropped.Files(listOf(videoFile("film.mp4"))), bounds("sidebar./movies").center)) }
        waitUntil(timeoutMillis = 3000) { vm.uploads!!.state.value.batches.isNotEmpty() }
        assertEquals("Uploading to Movies", vm.uploads!!.state.value.batches.first().title)
        // a link on the queue is requested; files there are uploaded as requests
        runOnIdle { assertTrue(d.systemDrop(Dropped.Link("https://example.com/watch?v=x"), bounds("entry.q:e1").center)) }
        waitUntil(timeoutMillis = 3000) { room.sent.any { it["youtubeUrl"] != null } }
        runOnIdle { assertTrue(d.systemDrop(Dropped.Files(listOf(audioFile("req.mp3"))), bounds("entry.q:e2").center)) }
        waitUntil(timeoutMillis = 3000) { vm.uploads!!.state.value.batches.any { it.title == "Uploading requests" } }
        // our own songs coming back from outside go where they are dropped
        runOnIdle {
            assertTrue(d.systemDrop(Dropped.Internal(DragPayload.Items(DragSource.SEARCH, listOf("i9"))), bounds("sidebar.playlist.p2").center))
        }
        waitUntil(timeoutMillis = 3000) { uploads.adds.contains("p2 i9 before=null") }
        // dropped where nothing takes it: refused
        runOnIdle { assertFalse(d.systemDrop(Dropped.Files(listOf(audioFile("x.mp3"))), bounds("frame.header").center)) }
        vm.close()
    }

    @Test
    fun aDragLeavingTheWindowGoesOnAsTheSystemsDrag() = runDesktopComposeUiTest(width = 1400, height = 900) {
        val vm = vm()
        show(vm, DesktopSystemDragDrop())
        waitUntil(timeoutMillis = 3000) { count("list.row.1") > 0 }
        val d = assertNotNull(drag)
        val from = bounds("list.row.1")
        onNodeWithTag("list.row.1").performMouseInput {
            moveTo(Offset(width / 3f, height / 2f))
            press()
            val target = Offset(-40f, from.center.y)
            val start = Offset(from.left + width / 3f, from.center.y)
            for (i in 1..12) moveTo(Offset(width / 3f, height / 2f) + (target - start) * (i / 12f))
            release()
        }
        waitForIdle()
        val (payload, links) = assertNotNull(d.handedOff)
        assertEquals(DragPayload.Items(DragSource.LIBRARY, listOf("i1")), payload)
        assertEquals(listOf("https://tunes.example/items/i1"), links)
        assertNull(d.payload, "the drag in the window ended")
        assertTrue(uploads.adds.isEmpty())
        vm.close()
    }

    /** Drags [from] with the mouse to [to] (the window's coordinates); [during] runs before it is let go. */
    private fun DesktopComposeUiTest.dragTo(from: String, to: Offset, during: (() -> Unit)? = null) {
        val a = bounds(from)
        val start = Offset(a.left + 30f, a.center.y)
        onNodeWithTag(from).performMouseInput {
            moveTo(start - a.topLeft)
            press()
            for (i in 1..12) moveTo(start - a.topLeft + (to - start) * (i / 12f))
        }
        waitForIdle()
        during?.invoke()
        onNodeWithTag(from).performMouseInput { release() }
        waitForIdle()
    }

    private fun DesktopComposeUiTest.ctrlClick(tag: String) {
        onNodeWithTag(tag).performMultiModalInput {
            key { keyDown(Key.CtrlLeft) }
            mouse { click(Offset(30f, centerY)) }
            key { keyUp(Key.CtrlLeft) }
        }
        waitForIdle()
    }

    private fun DesktopComposeUiTest.bounds(tag: String): Rect = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun DesktopComposeUiTest.count(tag: String): Int = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }

    private companion object {
        fun item(id: String, title: String) =
            ItemSummary(id = id, kind = "audio", title = title, source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)
    }
}
