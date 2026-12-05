package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ShowGroup
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.ShowSeason
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The library lists on a fake server: every list, paging, sorting (remembered), the playlists' header, the Shows views and the load states. */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryListViewModelTest {
    private class FakeApi : LibraryApi {
        val calls = mutableListOf<String>()
        /** Pages by cursor ("" for the first). */
        var pages: Map<String, CursorPage<LibraryEntry>> = emptyMap()
        var shows = ShowsResponse()
        var likes = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        var playlist = PlaylistWithEntries("p1", "Road trip")
        var autoplay = AutoplayPlaylist(Actor("user", "u2", "Bob"), PlaylistWithEntries("p9", "Bob's mix"))
        var fail: Exception? = null
        var failMore: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        private suspend fun call(text: String) {
            calls += text
            gate?.await()
            fail?.let { throw it }
        }

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> {
            call("$path ${params.joinToString("&") { it.first + "=" + it.second }} cursor=$cursor limit=$limit")
            if (cursor != null) failMore?.let { throw it }
            return pages[cursor.orEmpty()] ?: CursorPage()
        }

        override suspend fun shows(name: String?): ShowsResponse {
            call("shows $name")
            return if (name == null) shows else ShowsResponse(shows.shows.filter { showKey(it.name) == showKey(name) })
        }

        override suspend fun likes(): PlaylistWithEntries = likes.also { call("likes") }
        override suspend fun playlist(id: String): PlaylistWithEntries = playlist.also { call("playlist $id") }
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = autoplay.also { call("autoplay $room $id") }
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<io.siggi.togethertunes.shared.api.model.ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        var failMove: Exception? = null
        var moveGate: CompletableDeferred<Unit>? = null
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries {
            calls += "move $playlistId $entryIds before=$before"
            moveGate?.await()
            failMove?.let { throw it }
            val p = if (playlistId == likes.id) likes else playlist
            val byId = p.entries.associateBy { it.id }
            val moved = p.copy(entries = applyMove(p.entries.map { it.id }, entryIds, before).map { byId.getValue(it) })
            if (p === likes) likes = moved else playlist = moved
            return moved
        }
    }

    private fun item(
        id: String,
        title: String,
        artist: String? = null,
        album: String? = null,
        durationMs: Long? = null,
        status: String = "ready",
        show: ShowInfo? = null,
    ) = ItemSummary(
        id = id, kind = "audio", title = title, artist = artist, album = album, durationMs = durationMs,
        status = status, mediaType = if (show != null) "show" else "audio", show = show, mediaVersion = 2,
    )

    private val scope = TestScope(UnconfinedTestDispatcher())
    private val api = FakeApi()
    private val prefs = MemoryKeyValueStore()

    private fun vm(route: Route, chosen: MutableMap<String, SortState> = mutableMapOf()) =
        LibraryListViewModel(route, api, scope, prefs, chosen, dateText = { "d$it" }).also { it.start() }

    @Test
    fun allMySongsLoadsItsFirstPageThenMoreWithTheWebsRows() {
        api.pages = mapOf(
            "" to CursorPage(listOf(
                LibraryEntry(item("i1", "One", "Artist", "Album", 187_000), 1000),
                LibraryEntry(item("i2", "Two", status = "processing"), 2000),
                LibraryEntry(item("i3", "Three", status = "failed"), 3000),
            ), nextCursor = "c2"),
            "c2" to CursorPage(listOf(LibraryEntry(item("i4", "Four"), 4000))),
        )
        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        val vm = vm(Route.Songs)
        assertEquals(ListLoad.LOADING, vm.state.value.load)
        assertEquals("Loading…", vm.state.value.loadingText)
        assertEquals("All My Songs", vm.state.value.title)
        gate.complete(Unit)
        val s = vm.state.value
        assertEquals(ListLoad.READY, s.load)
        assertNull(s.loadingText)
        assertEquals(listOf("/api/library type=audio,music_video cursor=null limit=100"), api.calls)
        assertEquals(listOf(1, 2, 3), s.rows.map { it.num })
        val one = s.rows[0]
        assertEquals(LibraryRow("1", "i1", 1, "One", "Artist", "Album", "d1000", "3:07",
            "https://tunes.example/media/i1/v/2/cover-thumb.jpg", null, summary = one.summary), one)
        assertEquals("i1", one.summary.id)
        assertEquals(Route.Item("i1"), one.route)
        assertEquals("processing", s.rows[1].status)
        assertEquals("Failed", s.rows[2].status)
        assertNull(s.rows[1].coverUrl, "no cover before the item is ready")
        assertTrue(s.canLoadMore)
        assertEquals(ALL_COLUMNS, s.sortColumns)
        assertFalse(s.playlistHeader)

        vm.loadMore()
        val t = vm.state.value
        assertEquals("/api/library type=audio,music_video cursor=c2 limit=100", api.calls.last())
        assertEquals(listOf(1, 2, 3, 4), t.rows.map { it.num })
        assertEquals(listOf("1", "2", "3", "4"), t.rows.map { it.key })
        assertFalse(t.canLoadMore)
        vm.loadMore()
        assertEquals(2, api.calls.size, "nothing more to load")
    }

    @Test
    fun theOtherLibraryListsAndTheirEmptyTexts() {
        val cases = listOf(
            Route.Songs to ("/api/library type=audio,music_video" to LibraryListViewModel.EMPTY_SONGS),
            Route.Movies to ("/api/library type=movie" to "No movies in your library yet. Drop video files here to add them."),
            Route.Videos to ("/api/library type=video" to LibraryListViewModel.EMPTY_VIDEOS),
            Route.Uncategorized to ("/api/library/uncategorized " to
                "No uncategorized items in your library. Files dropped here are added without a type."),
        )
        for ((route, expected) in cases) {
            api.calls.clear()
            val s = vm(route).state.value
            assertEquals(expected.first + " cursor=null limit=100", api.calls.single())
            assertTrue(s.isEmpty, route.path)
            assertEquals(expected.second, s.emptyText)
        }
        assertEquals("Items in your library that have no type yet: open one to give it one.", vm(Route.Uncategorized).state.value.summary)
        assertTrue(LibraryListViewModel.EMPTY_VIDEOS.startsWith("No videos in your library yet. Videos are clips"))
    }

    @Test
    fun aFailedLoadSaysWhyAndTryAgainLoadsAgain() {
        api.fail = ApiException(500, "internal", "Something broke")
        val vm = vm(Route.Movies)
        assertEquals(ListLoad.FAILED, vm.state.value.load)
        assertEquals("Couldn't load this list: Something broke", vm.state.value.failure)
        assertFalse(vm.state.value.isEmpty, "the empty text doesn't show for a failure")
        api.fail = null
        vm.retry()
        assertEquals(ListLoad.READY, vm.state.value.load)
        assertNull(vm.state.value.failure)
        assertEquals(2, api.calls.size)
    }

    @Test
    fun aFailedNextPageKeepsTheRowsAndLoadMoreTriesAgain() {
        api.pages = mapOf("" to CursorPage(listOf(LibraryEntry(item("i1", "One"), 1)), nextCursor = "c2"))
        api.failMore = ApiException(503, "busy", "Try later")
        val vm = vm(Route.Songs)
        vm.loadMore()
        assertEquals("Try later", vm.state.value.moreError)
        assertEquals(1, vm.state.value.rows.size)
        assertTrue(vm.state.value.canLoadMore)
        api.failMore = null
        vm.loadMore()
        assertNull(vm.state.value.moreError)
    }

    @Test
    fun sortingAPagedListAsksTheServerAndIsRememberedPerList() {
        val vm = vm(Route.Songs)
        vm.sortBy(SortColumn.TITLE)
        assertEquals("/api/library type=audio,music_video&sort=title&order=asc cursor=null limit=100", api.calls.last())
        assertEquals(SortState(SortColumn.TITLE), vm.state.value.sort)
        assertEquals("title:asc", prefs.get("tt.listSort.songs"))
        vm.sortBy(SortColumn.TITLE)
        assertEquals("/api/library type=audio,music_video&sort=title&order=desc cursor=null limit=100", api.calls.last())
        assertEquals("title:desc", prefs.get("tt.listSort.songs"))
        // the next time the list opens, and only that list
        api.calls.clear()
        vm(Route.Songs)
        assertEquals("/api/library type=audio,music_video&sort=title&order=desc cursor=null limit=100", api.calls.single())
        assertEquals(SortState.DEFAULT, vm(Route.Movies).state.value.sort)
        // # (ascending, from another column) forgets it
        vm.sortBy(SortColumn.NUM)
        assertEquals(SortState.DEFAULT, vm.state.value.sort)
        assertNull(prefs.get("tt.listSort.songs"))
    }

    @Test
    fun aStoreThatFailsStillKeepsTheSortForTheRun() {
        val broken = object : io.siggi.togethertunes.shared.prefs.KeyValueStore {
            override fun get(key: String): String? = throw IllegalStateException("blocked")
            override fun set(key: String, value: String?) = throw IllegalStateException("blocked")
        }
        val chosen = mutableMapOf<String, SortState>()
        val a = LibraryListViewModel(Route.Videos, api, scope, broken, chosen).also { it.start() }
        a.sortBy(SortColumn.DURATION)
        val b = LibraryListViewModel(Route.Videos, api, scope, broken, chosen).also { it.start() }
        assertEquals(SortState(SortColumn.DURATION), b.state.value.sort)
    }

    @Test
    fun aPlaylistShowsItsHeaderAndSortsHereKeepingTheEntryNumbers() {
        api.playlist = PlaylistWithEntries("p1", "Road trip", entries = listOf(
            PlaylistEntry("e1", item("i1", "banana", durationMs = 120_000), 10),
            PlaylistEntry("e2", item("i2", "Apple", durationMs = 180_000), 20),
            PlaylistEntry("e3", item("i1", "banana", durationMs = 120_000), 30),
        ))
        val vm = vm(Route.Playlist("p1"))
        val s = vm.state.value
        assertEquals(listOf("playlist p1"), api.calls)
        assertEquals("Road trip", s.title)
        assertEquals("3 songs · 7m", s.summary)
        assertTrue(s.playlistHeader)
        assertEquals("https://tunes.example/media/i1/v/2/cover.jpg", s.coverUrl)
        assertEquals(listOf("e1", "e2", "e3"), s.rows.map { it.entryId })
        assertEquals("d20", s.rows[1].added)
        assertFalse(s.othersPlaylist)
        vm.sortBy(SortColumn.TITLE)
        assertEquals(1, api.calls.size, "sorted here")
        assertEquals(listOf(2, 1, 3), vm.state.value.rows.map { it.num })
        assertEquals("title:asc", prefs.get("tt.listSort.playlist:p1"))
        vm.sortBy(SortColumn.TITLE)
        assertEquals(listOf(1, 3, 2), vm.state.value.rows.map { it.num })
        // the remembered sort applies when it loads again
        assertEquals(listOf(1, 3, 2), vm(Route.Playlist("p1")).state.value.rows.map { it.num })
        assertEquals(SortState.DEFAULT, vm(Route.Liked).state.value.sort, "per playlist")
    }

    @Test
    fun rowsDragTheirSongsAndTheSelectionAndTheListsAreDropTargets() {
        api.playlist = PlaylistWithEntries("p1", "Road trip", entries = listOf(
            PlaylistEntry("e1", item("i1", "One"), 10),
            PlaylistEntry("e2", item("i2", "Two"), 20),
            PlaylistEntry("e3", item("i3", "Three"), 30),
        ))
        val own = vm(Route.Playlist("p1"))
        assertEquals(DragPayload.Items(DragSource.PLAYLIST, listOf("i2"), "p1", listOf("e2")), own.dragPayload("e2"))
        assertEquals(listOf("https://tunes.example/items/i2"), own.dragLinks("e2"))
        assertEquals(listOf("Two"), own.dragTitles("e2"))
        // a drag from a selected row carries every selected row, in list order
        own.songs.setSelected(setOf("e3", "e1"))
        assertEquals(DragPayload.Items(DragSource.PLAYLIST, listOf("i1", "i3"), "p1", listOf("e1", "e3")), own.dragPayload("e3"))
        assertEquals(DragPayload.Items(DragSource.PLAYLIST, listOf("i2"), "p1", listOf("e2")), own.dragPayload("e2"))
        assertEquals(ListDropTarget.Playlist("p1", "Road trip", ordered = true), own.dropTarget())
        assertEquals(listOf("e1", "e2", "e3"), own.entryOrder())
        own.sortBy(SortColumn.TITLE)
        assertEquals(ListDropTarget.Playlist("p1", "Road trip", ordered = false), own.dropTarget(), "sorted: no position")
        // the narrow Select mode doesn't drag
        own.songs.setSelecting(true)
        assertNull(own.dragPayload("e1"))

        api.likes = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes", entries = listOf(PlaylistEntry("l1", item("i5", "Five"), 1)))
        val liked = vm(Route.Liked)
        assertEquals(DragPayload.Items(DragSource.LIKED, listOf("i5"), "likes", listOf("l1")), liked.dragPayload("l1"))
        assertEquals(ListDropTarget.Playlist("likes", "Liked Songs", ordered = true), liked.dropTarget())
        // someone else's playlist: songs drag out without entry ids, and it takes no drops
        api.autoplay = AutoplayPlaylist(Actor("user", "u2", "Bob"), PlaylistWithEntries("p9", "Bob's mix",
            entries = listOf(PlaylistEntry("b1", item("i7", "Seven"), 1))))
        val others = vm(Route.Playlist("p9", room = "lounge"))
        assertEquals(DragPayload.Items(DragSource.OTHERS_PLAYLIST, listOf("i7")), others.dragPayload(others.state.value.rows[0].key))
        assertNull(others.dropTarget())

        api.pages = mapOf("" to CursorPage(listOf(LibraryEntry(item("i1", "One"), 1))))
        val songs = vm(Route.Songs)
        assertEquals(DragPayload.Items(DragSource.LIBRARY, listOf("i1")), songs.dragPayload("1"))
        assertEquals(ListDropTarget.Library(LibraryTarget.SONGS), songs.dropTarget())
        assertEquals(ListDropTarget.Library(LibraryTarget.MOVIES), vm(Route.Movies).dropTarget())
        assertEquals(ListDropTarget.Library(LibraryTarget.SHOWS, "Lost"), vm(Route.Show("Lost")).dropTarget())
    }

    @Test
    fun likedSongsAndAnotherPersonsAutoplayPlaylist() {
        val liked = vm(Route.Liked).state.value
        assertEquals("likes", api.calls.last())
        assertEquals("Liked Songs", liked.title)
        assertEquals("0 songs · 0m", liked.summary)
        assertNull(liked.coverUrl)
        assertTrue(liked.isEmpty)
        assertEquals("This playlist is empty. Add songs from a link.", liked.emptyText)

        api.autoplay = AutoplayPlaylist(Actor("user", "u2", "Bob"), PlaylistWithEntries("p9", "Bob's mix",
            entries = listOf(PlaylistEntry("e1", item("i1", "One", durationMs = 20_000), 1))))
        val other = vm(Route.Playlist("p9", room = "lounge")).state.value
        assertEquals("autoplay lounge p9", api.calls.last())
        assertEquals("Bob's mix", other.title)
        assertEquals("1 song · 20s · Bob's playlist", other.summary)
        assertTrue(other.othersPlaylist)
        api.autoplay = AutoplayPlaylist(Actor("user", "u2", "Bob"), PlaylistWithEntries("p9", "Bob's mix"))
        assertEquals("This playlist is empty.", vm(Route.Playlist("p9", room = "lounge")).state.value.emptyText)
    }

    @Test
    fun theShowsOverviewAndOneShowsSeasonsAndEpisodes() {
        fun ep(id: String, season: Int?, n: Int) =
            LibraryEntry(item(id, "Ep $n", durationMs = 1_800_000, show = ShowInfo("The Show", season, n)), n.toLong())
        api.shows = ShowsResponse(listOf(
            ShowGroup("The Show", listOf(
                ShowSeason(null, listOf(ep("x1", null, 1))),
                ShowSeason(1, listOf(ep("a1", 1, 1), ep("a2", 1, 2))),
                ShowSeason(2, listOf(ep("b1", 2, 1))),
            )),
            ShowGroup("Mini", listOf(ShowSeason(null, listOf(ep("m1", null, 1))))),
            ShowGroup("Solo", listOf(ShowSeason(1, listOf(ep("s1", 1, 1))))),
        ))
        val overview = vm(Route.Shows).state.value
        assertEquals("shows null", api.calls.last())
        assertEquals("3 shows", overview.summary)
        assertEquals(
            listOf(
                ShowLink("The Show", "2 seasons · 4 episodes", Route.Show("The Show")),
                ShowLink("Mini", "1 episode", Route.Show("Mini")),
                ShowLink("Solo", "1 season · 1 episode", Route.Show("Solo")),
            ),
            overview.shows,
        )
        assertEquals(emptyList(), overview.sortColumns)
        assertFalse(overview.isEmpty)

        val one = vm(Route.Show("the show"))
        val s = one.state.value
        assertEquals("shows the show", api.calls.last())
        assertEquals("The Show", s.title, "spelled as the server spells it")
        assertEquals("4 episodes · 2h 0m", s.summary)
        assertTrue(s.backToShows)
        assertEquals(listOf("No season", "Season 1", "Season 2"), s.sections.map { it.heading })
        assertEquals(listOf(1, 2, 3, 4), s.rows.map { it.num })
        assertEquals(emptyList(), s.sortColumns, "a show's episodes keep their order")
        one.sortBy(SortColumn.TITLE)
        assertEquals(SortState.DEFAULT, one.state.value.sort)
        // one season without a number: no heading; a season with a number: its heading
        assertEquals(listOf(null), vm(Route.Show("Mini")).state.value.sections.map { it.heading })
        assertEquals(listOf("Season 1"), vm(Route.Show("Solo")).state.value.sections.map { it.heading })
        val none = vm(Route.Show("Gone")).state.value
        assertTrue(none.isEmpty)
        assertEquals("No episodes of this show in your library.", none.emptyText)

        api.shows = ShowsResponse()
        val empty = vm(Route.Shows).state.value
        assertEquals("0 shows", empty.summary)
        assertTrue(empty.isEmpty)
        assertTrue(empty.emptyText.startsWith("No shows in your library yet."))
    }

    @Test
    fun theListsKeepTheViewModelOfTheListShown() {
        val lists = LibraryLists(api, scope, prefs, titleOf = { if (it is Route.Playlist) "Road trip" else screenTitle(it) })
        assertNull(lists.list(Route.Rooms))
        assertNull(lists.list(Route.Item("i1")))
        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        val a = lists.list(Route.Playlist("p1"))!!
        assertEquals("Road trip", a.state.value.title, "the frame's name until it loads")
        assertNull(lists.loadedTitle(Route.Playlist("p1")))
        gate.complete(Unit)
        assertEquals("Road trip", lists.loadedTitle(Route.Playlist("p1")))
        assertSame(a, lists.list(Route.Playlist("p1")))
        assertEquals(1, api.calls.size, "loaded once")
        val b = lists.list(Route.Songs)!!
        assertNotSame(a, b)
        assertNull(lists.loadedTitle(Route.Playlist("p1")))
        lists.reload()
        assertEquals(3, api.calls.size)
        lists.close()
    }

    @Test
    fun aClosedListStopsAndAReplacedRequestDoesNotDrawIntoTheList() {
        val gate = CompletableDeferred<Unit>()
        api.gate = gate
        api.pages = mapOf("" to CursorPage(listOf(LibraryEntry(item("i1", "One"), 1))))
        val vm = vm(Route.Songs)
        vm.close()
        gate.complete(Unit)
        assertEquals(ListLoad.LOADING, vm.state.value.load)
        vm.retry()
        assertEquals(1, api.calls.size, "closed: no more requests")
    }

    @Test
    fun totalsAndCountsAsTheWebWritesThem() {
        assertEquals("4h 20m", formatTotal(4 * 3600_000.0 + 20 * 60_000))
        assertEquals("23m", formatTotal(23 * 60_000.0 + 10_000))
        assertEquals("0m", formatTotal(0.0))
        assertEquals("20s", formatTotal(20_000.0))
        assertEquals("1m", formatTotal(59_600.0))
        assertEquals("0m", formatTotal(Double.NaN))
        assertEquals(3000.0, totalDuration(listOf(item("a", "a", durationMs = 1000), item("b", "b"), item("c", "c", durationMs = -5),
            item("d", "d", durationMs = 2000))))
        assertEquals("1 song", songCount(1))
        assertEquals("69 songs", songCount(69))
        assertTrue(Regex("^[A-Z][a-z]{2} \\d{1,2}, \\d{4}$").matches(addedDateText(1_764_460_800_000)))
    }

    @Test
    fun anOwnPlaylistsRowsMoveInItsOwnOrderOnly() {
        api.playlist = PlaylistWithEntries("p1", "Road trip", entries = listOf(
            PlaylistEntry("e1", item("i1", "Alpha"), 1),
            PlaylistEntry("e2", item("i2", "Bravo"), 2),
            PlaylistEntry("e3", item("i3", "Charlie"), 3),
            PlaylistEntry("e4", item("i4", "Delta"), 4),
        ))
        val vm = vm(Route.Playlist("p1"))
        assertTrue(vm.state.value.canReorder)
        // shown at once, then the server's answer
        val gate = CompletableDeferred<Unit>()
        api.moveGate = gate
        vm.moveEntries(listOf("e3"), "e1")
        assertEquals(listOf("e3", "e1", "e2", "e4"), vm.state.value.rows.map { it.key })
        assertEquals(listOf(1, 2, 3, 4), vm.state.value.rows.map { it.num }, "# is the place in the playlist")
        assertEquals("https://tunes.example/media/i3/v/2/cover.jpg", vm.state.value.coverUrl, "the cover is the first entry's")
        assertEquals("move p1 [e3] before=e1", api.calls.last())
        gate.complete(Unit)
        api.moveGate = null
        assertEquals(listOf("e3", "e1", "e2", "e4"), vm.state.value.rows.map { it.key })
        // several (the selection, in list order) to the end
        vm.songs.click(vm.state.value.rows[0], Mods.NONE, onTitle = false, wide = true) {}
        vm.songs.click(vm.state.value.rows[2], Mods(ctrl = true), onTitle = false, wide = true) {}
        assertEquals(listOf("e3", "e2"), vm.dragKeys("e2"))
        assertEquals(listOf("e4"), vm.dragKeys("e4"), "a row that isn't selected drags alone")
        vm.moveEntries(vm.dragKeys("e2"), null)
        assertEquals("move p1 [e3, e2] before=null", api.calls.last())
        assertEquals(listOf("e1", "e4", "e3", "e2"), vm.state.value.rows.map { it.key })
        // no-ops and unknown rows send nothing
        val n = api.calls.size
        vm.moveEntries(listOf("e3", "e2"), null)
        vm.moveEntries(listOf("e1"), "e4")
        vm.moveEntries(listOf("x"), null)
        vm.moveEntries(emptyList(), null)
        assertEquals(n, api.calls.size)
        // a refusal: its message, and the list loads again
        api.failMove = ApiException(409, "before_entry_not_found", "That song isn't in the playlist any more.")
        vm.moveEntries(listOf("e1"), null)
        assertEquals("That song isn't in the playlist any more.", vm.songs.state.value.error)
        assertEquals("playlist p1", api.calls.last())
        assertEquals(listOf("e1", "e4", "e3", "e2"), vm.state.value.rows.map { it.key })
        api.failMove = null
        // sorted by another column: no reordering
        vm.sortBy(SortColumn.TITLE)
        assertFalse(vm.state.value.canReorder)
        val m = api.calls.size
        vm.moveEntries(listOf("e2"), "e1")
        assertEquals(m, api.calls.size)
        vm.sortBy(SortColumn.NUM)
        assertTrue(vm.state.value.canReorder)
    }

    @Test
    fun likedSongsReorderOtherListsDont() {
        api.likes = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes", entries = listOf(
            PlaylistEntry("l1", item("i1", "Alpha"), 1), PlaylistEntry("l2", item("i2", "Bravo"), 2),
        ))
        val liked = vm(Route.Liked)
        assertTrue(liked.state.value.canReorder)
        liked.moveEntries(listOf("l2"), "l1")
        assertEquals("move likes [l2] before=l1", api.calls.last())
        assertEquals(listOf("l2", "l1"), liked.state.value.rows.map { it.key })
        api.autoplay = AutoplayPlaylist(Actor("user", "u2", "Bob"), PlaylistWithEntries("p9", "Bob's mix", entries = listOf(
            PlaylistEntry("b1", item("i1", "Alpha"), 1), PlaylistEntry("b2", item("i2", "Bravo"), 2),
        )))
        val others = vm(Route.Playlist("p9", room = "r1"))
        assertFalse(others.state.value.canReorder, "another person's playlist is read only")
        api.pages = mapOf("" to CursorPage(listOf(LibraryEntry(item("i1", "Alpha"), 1))))
        assertFalse(vm(Route.Songs).state.value.canReorder)
    }

    private class AddLinkHost(var allowed: Boolean) : SongHost {
        override val room: io.siggi.togethertunes.shared.frame.FrameRoom? = null
        override val signedIn = true
        val opened = mutableListOf<AddLinkOptions>()
        override fun hasPermission(permission: String): Boolean = allowed && permission == IMPORT_LINKS_PERMISSION
        override val frameExtras: FrameExtras = object : FrameExtras {
            override val addLink: AddFromLinkViewModel? = null
            override val canImportLinks: Boolean get() = allowed
            override val canAddFromLink: Boolean get() = allowed
            override fun addFromLink(options: AddLinkOptions) {
                opened += options
            }
        }
        override fun libraryChanged() = Unit
        override fun unliked(itemId: String) = Unit
    }

    @Test
    fun addFromLinkShowsOnAllMySongsAndOwnPlaylistsForPeopleWhoMayImportLinks() {
        val host = AddLinkHost(allowed = false)
        fun hosted(route: Route) = LibraryListViewModel(route, api, scope, prefs, mutableMapOf(), dateText = { "d$it" }, host = host).also { it.start() }
        val songs = hosted(Route.Songs)
        assertNull(songs.state.value.extras.addLink, "not before the rights allow it")
        host.allowed = true
        songs.hostChanged()
        assertEquals(AddLinkOptions(), songs.state.value.extras.addLink, "All My Songs adds to the library only")
        songs.addFromLink()
        assertEquals(listOf(AddLinkOptions()), host.opened)
        assertEquals(AddLinkOptions(playlistId = "p1"), hosted(Route.Playlist("p1")).state.value.extras.addLink)
        assertEquals(AddLinkOptions(playlistId = "likes"), hosted(Route.Liked).state.value.extras.addLink)
        assertNull(hosted(Route.Playlist("p9", room = "r1")).state.value.extras.addLink, "not on another person's playlist")
        assertNull(hosted(Route.Movies).state.value.extras.addLink)
        assertNull(hosted(Route.Uncategorized).state.value.extras.addLink)
        host.allowed = false
        songs.hostChanged()
        assertNull(songs.state.value.extras.addLink)
        songs.addFromLink()
        assertEquals(1, host.opened.size)
    }

    @Test
    fun aLinkAddedReloadsTheListWithItsNotice() {
        val lists = LibraryLists(api, scope, prefs, dateText = { "d$it" })
        api.playlist = PlaylistWithEntries("p1", "Road trip")
        val vm = lists.list(Route.Playlist("p1"))!!
        assertEquals(listOf("playlist p1"), api.calls)
        lists.addedWithNotice("Added.")
        assertEquals(listOf("playlist p1", "playlist p1"), api.calls)
        assertEquals("Added.", vm.songs.state.value.notice)
    }
}
