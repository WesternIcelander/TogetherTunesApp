package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.library.EditRequest
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.OrderHashAnswer
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.upload.ByteArrayUploadSource
import io.siggi.togethertunes.shared.upload.UploadSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The frame's drop targets ([DragDrop]) on a fake frame: what each target takes (by content, payload, rights and the
 * room's control mode), where a drop shows its position, and what each drop does: songs added to a sidebar playlist
 * (with the server's classify question) or at a position in the open playlist, its own entries moved, the playlists
 * reordered, files and links into playlists and library views, and the queue's moves, requests, links and uploads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DragDropTest {
    private class FakeLibrary : LibraryApi {
        var playlist = PlaylistWithEntries("p1", "Road trip", entries = listOf(
            PlaylistEntry("e1", item("i1"), 1), PlaylistEntry("e2", item("i2"), 2), PlaylistEntry("e3", item("i3"), 3),
        ))
        val moves = mutableListOf<String>()
        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int) =
            CursorPage(listOf(LibraryEntry(item("i9"), 1)))
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        override suspend fun playlist(id: String): PlaylistWithEntries = playlist
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw UnsupportedOperationException()
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries {
            moves += "move $playlistId $entryIds before=$before"
            return playlist
        }
        /** Adds sent with the order hash (`POST …/entries {itemIds, expectHash}`). */
        val adds = mutableListOf<String>()
        var needsType = setOf<String>()
        override suspend fun playlistEdit(playlistId: String, likes: Boolean, request: EditRequest<*>): OrderHashAnswer {
            if (request !is EditRequest.Add) return super.playlistEdit(playlistId, likes, request)
            request.itemIds.firstOrNull { it in needsType }?.let {
                throw NeedsClassificationException(409, "Needs a type", ApiError("needs_classification", suggested = ClassificationSuggestion("music_video")), it)
            }
            adds += "add $playlistId ${request.itemIds} before=${request.beforeEntryId}"
            return OrderHashAnswer(request.expectHash, match = true, entryIds = request.itemIds.indices.map { "n$it" })
        }
    }

    private class Host(val scope: TestScope) : DragDropHost {
        val calls = mutableListOf<String>()
        val sent = mutableListOf<JsonObject>()
        override var roomState: RoomState? = null
        override var canUpload = true
        override var canImportLinks = true
        val library = FakeLibrary()
        var shown: LibraryListViewModel? = null
        var classify: MediaTypeChoice? = MediaTypeChoice("music_video")
        var needsType = setOf<String>()
        var refuse: Exception? = null
        /** Offers `POST …/entries {itemIds}` (several songs in one change). */
        var multi = false

        override suspend fun addItemsToPlaylist(playlistId: String, itemIds: List<String>, beforeEntryId: String?) {
            if (!multi) throw UnsupportedOperationException("itemIds")
            itemIds.firstOrNull { it in needsType }?.let {
                throw NeedsClassificationException(409, "Needs a type", ApiError("needs_classification", suggested = ClassificationSuggestion("music_video")), it)
            }
            refuse?.let { throw it }
            calls += "addItems $playlistId $itemIds before=$beforeEntryId"
        }

        override fun list(route: Route): LibraryListViewModel? = shown?.takeIf { it.route == route }

        fun show(route: Route): LibraryListViewModel =
            LibraryListViewModel(route, library, scope).also { it.start(); shown = it }

        override fun upload(target: UploadTarget, files: List<UploadSource>) {
            calls += "upload $target ${files.map { it.name }}"
        }
        override fun uploadRequests(files: List<UploadSource>) {
            calls += "uploadRequests ${files.map { it.name }}"
        }
        override fun addFromLink(options: AddLinkOptions) {
            calls += "addFromLink $options"
        }
        override fun movePlaylist(id: String, before: String?) {
            calls += "movePlaylist $id before=$before"
        }
        override fun moveQueue(entryIds: List<String>, before: String?, section: String) {
            calls += "moveQueue $entryIds before=$before $section"
        }
        override suspend fun request(msg: JsonObject): JsonObject {
            refuse?.let { throw it }
            sent += msg
            return JsonObject(emptyMap())
        }
        override suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?) {
            if (itemId in needsType && choice == null) {
                throw NeedsClassificationException(409, "Needs a type", ApiError("needs_classification", suggested = ClassificationSuggestion("music_video")), itemId)
            }
            refuse?.let { throw it }
            calls += "add $playlistId $itemId before=$beforeEntryId" + (choice?.let { " " + it.mediaType } ?: "")
        }
        override suspend fun askClassify(title: String?, suggested: ClassificationSuggestion?): MediaTypeChoice? {
            calls += "ask $title ${suggested?.mediaType}"
            return classify
        }
        override fun playlistChanged(id: String) {
            calls += "changed $id"
        }
        override fun report(text: String, error: Boolean) {
            calls += (if (error) "error " else "notice ") + text
        }
        override fun showError(text: String?) {
            if (text != null) calls += "showError $text"
        }
    }

    private val scope = TestScope(UnconfinedTestDispatcher())
    private val host = Host(scope)
    private val dd = DragDrop(host, scope)

    private fun you(
        canModerate: Boolean = false, canYoutube: Boolean = true, canUpload: Boolean = true, restriction: RoomRestriction? = null,
        identified: Boolean = true,
    ) = RoomStateYou(
        identified = identified, canVote = true, canRequest = true, canRequestLibrary = true, canYoutube = canYoutube,
        canUpload = canUpload, canModerate = canModerate, restriction = restriction,
    )

    private fun room(controlMode: String = "owner", you: RoomStateYou = you(canModerate = true), alone: Boolean = false) = RoomState(
        version = 1, room = RoomInfo(id = "r1", name = "Lounge", controlMode = controlMode, alone = alone, you = you), timeline = Timeline("idle"),
        queue = listOf(WaitingEntry("q1", item = RoomItem("i1")), WaitingEntry("q2", item = RoomItem("i2"))),
    )

    private val queueRows = DragPayload.Items(DragSource.QUEUE, listOf("i1"), entryIds = listOf("q1"))
    private val ownRows = DragPayload.Items(DragSource.PLAYLIST, listOf("i1"), "p1", listOf("e1"))
    private val songs = DragPayload.Items(DragSource.SEARCH, listOf("a", "b"))
    private fun file(name: String) = ByteArrayUploadSource(name, ByteArray(3))

    @Test
    fun aSidebarPlaylistTakesSongsFilesAndLinksButNotItsOwnEntries() {
        val t = DropTarget.SidebarPlaylist("p2", "Focus")
        assertTrue(dd.accepts(t, DropContent.INTERNAL, songs))
        assertTrue(dd.accepts(t, DropContent.INTERNAL, queueRows), "dragging out of the queue needs no rights")
        assertFalse(dd.accepts(DropTarget.SidebarPlaylist("p1", "Road trip"), DropContent.INTERNAL, ownRows))
        assertFalse(dd.accepts(t, DropContent.INTERNAL, DragPayload.Playlist("p3")))
        assertTrue(dd.accepts(t, DropContent.FILES, null))
        assertTrue(dd.accepts(t, DropContent.LINK, null))
        assertFalse(dd.accepts(t, DropContent.NONE, null))
        assertFalse(dd.positioned(t, DropContent.INTERNAL, songs))
        host.canUpload = false
        host.canImportLinks = false
        assertFalse(dd.accepts(t, DropContent.FILES, null), "without the right to upload")
        assertFalse(dd.accepts(t, DropContent.LINK, null), "without the right to import links")
        host.canUpload = true
        host.canImportLinks = true

        // songs are added at the end, in order; an uncategorized video asks for its type first
        host.needsType = setOf("b")
        dd.drop(t, Dropped.Internal(songs, listOf("Alpha", "Bravo")), "ignored")
        assertEquals(listOf("add p2 a before=null", "ask Bravo music_video", "add p2 b before=null music_video", "changed p2",
            "notice 2 songs added to Focus."), host.calls)
        host.calls.clear()
        host.classify = null
        dd.drop(t, Dropped.Internal(songs, listOf("Alpha", "Bravo")), null)
        assertEquals(listOf("add p2 a before=null", "ask Bravo music_video", "changed p2", "notice 1 song added to Focus."), host.calls,
            "Cancel in the question: that one isn't added")
        host.calls.clear()
        host.refuse = ApiException(403, "forbidden", "Not yours.")
        dd.drop(t, Dropped.Internal(DragPayload.Items(DragSource.LIBRARY, listOf("x")), listOf("X")), null)
        assertEquals(listOf("error Not yours."), host.calls)
        host.refuse = null
        host.calls.clear()

        dd.drop(t, Dropped.Files(listOf(file("a.mp3"))), null)
        dd.drop(t, Dropped.Link("https://example.com/v"), null)
        assertEquals(listOf(
            "upload ${UploadTarget.Playlist("p2", "Focus")} [a.mp3]",
            "addFromLink ${AddLinkOptions(playlistId = "p2", url = "https://example.com/v")}",
        ), host.calls)
    }

    @Test
    fun theSidebarsPlaylistsReorderAndTheLibraryEntriesTakeFilesAndLinks() {
        assertTrue(dd.accepts(DropTarget.SidebarPlaylists, DropContent.INTERNAL, DragPayload.Playlist("p3")))
        assertFalse(dd.accepts(DropTarget.SidebarPlaylists, DropContent.INTERNAL, songs))
        assertFalse(dd.accepts(DropTarget.SidebarPlaylists, DropContent.FILES, null))
        assertTrue(dd.positioned(DropTarget.SidebarPlaylists, DropContent.INTERNAL, DragPayload.Playlist("p3")))
        dd.drop(DropTarget.SidebarPlaylists, Dropped.Internal(DragPayload.Playlist("p3")), "p1")
        val movies = DropTarget.SidebarLibrary(LibraryTarget.MOVIES)
        assertTrue(dd.accepts(movies, DropContent.FILES, null))
        assertTrue(dd.accepts(movies, DropContent.LINK, null))
        assertFalse(dd.accepts(movies, DropContent.INTERNAL, songs), "nothing from inside the app")
        dd.drop(movies, Dropped.Files(listOf(file("m.mkv"))), null)
        dd.drop(movies, Dropped.Link("https://example.com/m"), null)
        dd.drop(movies, Dropped.Internal(songs), null)
        assertEquals(listOf(
            "movePlaylist p3 before=p1",
            "upload ${UploadTarget.Library(LibraryTarget.MOVIES)} [m.mkv]",
            "addFromLink ${AddLinkOptions(url = "https://example.com/m", targetName = "Movies", mediaType = "movie")}",
        ), host.calls)
    }

    @Test
    fun theOpenPlaylistTakesDropsAtAPositionAndMovesItsOwnEntries() {
        val vm = host.show(Route.Playlist("p1"))
        val t = DropTarget.List(Route.Playlist("p1"))
        assertFalse(dd.accepts(DropTarget.List(Route.Playlist("p7")), DropContent.INTERNAL, songs), "not the list shown")
        assertTrue(dd.accepts(t, DropContent.INTERNAL, ownRows))
        assertTrue(dd.accepts(t, DropContent.INTERNAL, songs))
        assertTrue(dd.positioned(t, DropContent.INTERNAL, songs))
        // its own entries move (a move that changes nothing isn't sent)
        dd.drop(t, Dropped.Internal(ownRows), "e2")
        assertEquals(emptyList(), host.library.moves)
        dd.drop(t, Dropped.Internal(ownRows), null)
        assertEquals(listOf("move p1 [e1] before=null"), host.library.moves)
        // songs from elsewhere are shown before the row at once and sent as one add with the order hash
        dd.drop(t, Dropped.Internal(songs, listOf("A", "B")), "e2")
        assertEquals(listOf("add p1 [a, b] before=e2"), host.library.adds)
        assertEquals(emptyList(), host.calls)
        assertEquals("2 songs added.", vm.songs.state.value.notice)
        host.calls.clear()
        dd.drop(t, Dropped.Files(listOf(file("v.mp4"))), "e3")
        dd.drop(t, Dropped.Link("https://example.com/v"), "e3")
        assertEquals(listOf(
            "upload ${UploadTarget.Playlist("p1", "Road trip", "e3")} [v.mp4]",
            "addFromLink ${AddLinkOptions(playlistId = "p1", beforeEntryId = "e3", url = "https://example.com/v")}",
        ), host.calls)
        host.calls.clear()
        // sorted by another column: no position, own entries don't move, songs go to the end
        vm.sortBy(SortColumn.TITLE)
        assertFalse(dd.positioned(t, DropContent.INTERNAL, songs))
        assertFalse(dd.accepts(t, DropContent.INTERNAL, ownRows))
        dd.drop(t, Dropped.Internal(songs, listOf("A", "B")), "e2")
        assertEquals("add p1 [a, b] before=null", host.library.adds.last())
    }

    @Test
    fun theOpenPlaylistShowsADropAtOnceAndAsksForTypesOneByOneWhenTheServerNeedsThem() {
        val vm = host.show(Route.Playlist("p1"))
        val t = DropTarget.List(Route.Playlist("p1"))
        host.library.needsType = setOf("b")
        host.needsType = setOf("b")
        dd.drop(t, Dropped.Internal(songs, listOf("Alpha", "Bravo")), "e2")
        // the add was refused as a whole (needs a type): the rows went back, the songs go one at a time, asking
        assertEquals(emptyList(), host.library.adds)
        assertEquals(listOf("add p1 a before=e2", "ask Bravo music_video", "add p1 b before=e2 music_video", "changed p1",
            "notice 2 songs added."), host.calls)
        assertEquals(listOf("e1", "e2", "e3"), vm.state.value.rows.map { it.key }, "the list as the server has it")
    }

    @Test
    fun aSidebarPlaylistTakesSeveralSongsAsOneChange() {
        val t = DropTarget.SidebarPlaylist("p2", "Focus")
        host.multi = true
        dd.drop(t, Dropped.Internal(songs, listOf("Alpha", "Bravo")), null)
        assertEquals(listOf("addItems p2 [a, b] before=null", "changed p2", "notice 2 songs added to Focus."), host.calls)
        host.calls.clear()
        // one needs a type: nothing changed, so they go one at a time, asking
        host.needsType = setOf("b")
        dd.drop(t, Dropped.Internal(songs, listOf("Alpha", "Bravo")), null)
        assertEquals(listOf("add p2 a before=null", "ask Bravo music_video", "add p2 b before=null music_video", "changed p2",
            "notice 2 songs added to Focus."), host.calls)
        host.calls.clear()
        host.needsType = emptySet()
        // a refusal changes nothing: its message
        host.refuse = ApiException(404, "item_not_found", "That song is gone.")
        dd.drop(t, Dropped.Internal(songs, listOf("Alpha", "Bravo")), null)
        assertEquals(listOf("changed p2", "error That song is gone."), host.calls)
        host.refuse = null
        host.calls.clear()
        // a single song is one call as before
        dd.drop(t, Dropped.Internal(DragPayload.Items(DragSource.LIBRARY, listOf("x")), listOf("X")), null)
        assertEquals(listOf("add p2 x before=null", "changed p2", "notice 1 song added to Focus."), host.calls)
    }

    @Test
    fun aLibraryViewTakesFilesAndLinksWithoutAPosition() {
        host.show(Route.Show("Lost"))
        val t = DropTarget.List(Route.Show("Lost"))
        assertTrue(dd.accepts(t, DropContent.FILES, null))
        assertFalse(dd.accepts(t, DropContent.INTERNAL, songs))
        assertFalse(dd.positioned(t, DropContent.FILES, null))
        dd.drop(t, Dropped.Files(listOf(file("Lost.S01E02.mkv"))), null)
        dd.drop(t, Dropped.Link("https://example.com/e"), null)
        assertEquals(listOf(
            "upload ${UploadTarget.Library(LibraryTarget.SHOWS, "Lost")} [Lost.S01E02.mkv]",
            "addFromLink ${AddLinkOptions(url = "https://example.com/e", targetName = "Shows", showFields = true)}",
        ), host.calls)
        host.show(Route.Search("x"))
        assertFalse(dd.accepts(DropTarget.List(Route.Search("x")), DropContent.FILES, null), "search results take nothing")
    }

    @Test
    fun theQueueMovesEntriesWithTheRightsAndRequestsEverythingElse() {
        val req = DropTarget.Queue("manual")
        assertFalse(dd.accepts(req, DropContent.INTERNAL, songs), "no room open")
        host.roomState = room()
        assertTrue(dd.accepts(req, DropContent.INTERNAL, queueRows))
        assertTrue(dd.positioned(req, DropContent.INTERNAL, queueRows))
        assertFalse(dd.positioned(req, DropContent.INTERNAL, songs))
        assertTrue(dd.accepts(req, DropContent.INTERNAL, songs))
        assertFalse(dd.accepts(req, DropContent.INTERNAL, DragPayload.Items(DragSource.QUEUE, listOf("c"))), "Now Playing drags out only")
        dd.drop(DropTarget.Queue("autoplay"), Dropped.Internal(queueRows), "q2")
        assertEquals(listOf("moveQueue [q1] before=q2 autoplay"), host.calls)
        dd.drop(req, Dropped.Internal(songs), "q1")
        assertEquals(listOf("a", "b"), host.sent.map { it["itemId"]!!.jsonPrimitive.content })
        // vote mode: the queue doesn't move (not a target for queue rows), songs are still requested
        host.roomState = room("vote", you())
        assertFalse(dd.accepts(req, DropContent.INTERNAL, queueRows))
        assertFalse(dd.positioned(req, DropContent.INTERNAL, queueRows))
        assertTrue(dd.accepts(req, DropContent.INTERNAL, songs))
        // a refused request shows the server's message
        host.refuse = ApiException(403, "forbidden", "Requests are closed.")
        dd.drop(req, Dropped.Internal(songs), null)
        assertTrue("showError Requests are closed.; Requests are closed." in host.calls)
        host.refuse = null
    }

    @Test
    fun linksAndFilesOnTheQueueByTheRequestRules() {
        val req = DropTarget.Queue("manual")
        host.roomState = room("open", you())
        assertTrue(dd.accepts(req, DropContent.LINK, null))
        assertTrue(dd.accepts(req, DropContent.FILES, null))
        dd.drop(req, Dropped.Link("https://example.com/v"), null)
        assertEquals("https://example.com/v", host.sent.single()["youtubeUrl"]!!.jsonPrimitive.content)
        dd.drop(req, Dropped.Link(null), null)
        dd.drop(req, Dropped.Files(listOf(file("a.mp3"))), null)
        assertEquals(listOf("showError That isn't a link.", "uploadRequests [a.mp3]"), host.calls)
        host.roomState = room("open", you(canYoutube = false, canUpload = false))
        assertFalse(dd.accepts(req, DropContent.LINK, null))
        assertFalse(dd.accepts(req, DropContent.FILES, null))
        host.roomState = room("open", you(restriction = RoomRestriction("ban")))
        assertFalse(dd.accepts(req, DropContent.LINK, null), "banned")
        assertFalse(dd.accepts(req, DropContent.INTERNAL, queueRows), "banned: refused, not a target")
        // local alone mode: its queue is on the device (library songs only)
        host.roomState = room("owner", you(canModerate = true), alone = true)
        assertFalse(dd.accepts(req, DropContent.LINK, null))
        assertFalse(dd.accepts(req, DropContent.FILES, null))
        assertTrue(dd.accepts(req, DropContent.INTERNAL, queueRows))
        assertTrue(dd.accepts(req, DropContent.INTERNAL, songs))
    }

    private companion object {
        fun item(id: String) = ItemSummary(id = id, kind = "audio", title = "Song $id", source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)
    }
}
