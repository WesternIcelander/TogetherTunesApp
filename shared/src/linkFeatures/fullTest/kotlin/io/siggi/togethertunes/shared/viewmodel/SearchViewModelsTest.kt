package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomRestriction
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun item(id: String, title: String, artist: String? = null) =
    ItemSummary(id = id, kind = "audio", title = title, artist = artist, status = "ready", mediaType = "audio", mediaVersion = 1)

/**
 * The search's view models on a fake server and a fake room: the dropdown's wait, stale answers, keyboard, clicks and
 * double-clicks, Search online and back, See all results; the online results' actions and errors; and the search
 * screen's library results (sorting, paging) with its Online results section searched once.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelsTest {
    private class FakeSearch : SearchApi, io.siggi.togethertunes.shared.library.OnlineSearchApi {
        val calls = mutableListOf<String>()
        var results: (String) -> List<SearchResult> = { q -> listOf(SearchResult(item("i1", "$q one", "A")), SearchResult(item("i2", "$q two"))) }
        var next: String? = null
        var online: (String) -> List<VideoCandidate> = { q -> listOf(VideoCandidate("v1", "$q video", "Chan", 61_000), VideoCandidate("v2", "$q other")) }
        var gates = ArrayDeque<CompletableDeferred<Unit>>()
        var onlineFail: Exception? = null

        override suspend fun search(q: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<SearchResult> {
            calls += "search $q ${params.joinToString("&") { it.first + "=" + it.second }} cursor=$cursor limit=$limit"
            gates.removeFirstOrNull()?.await()
            return CursorPage(results(q), if (cursor == null) next else null)
        }

        override suspend fun onlineSearch(q: String, limit: Int): List<VideoCandidate> {
            calls += "online $q limit=$limit"
            gates.removeFirstOrNull()?.await()
            onlineFail?.let { throw it }
            return online(q)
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

    private class FakeRoom(name: String, you: RoomStateYou) : FrameRoom {
        override val ref: String = "den"
        override val state = MutableStateFlow<RoomState?>(
            RoomState(1, RoomInfo(id = "r1", name = name, controlMode = "open", you = you), Timeline("idle")),
        )
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        val requests = mutableListOf<JsonObject>()
        var ack: JsonObject = buildJsonObject { put("type", "ack"); put("entryId", "new") }
        var refuse: ApiException? = null

        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true
        override suspend fun request(msg: JsonObject): JsonObject {
            refuse?.let { throw it }
            requests += msg
            return ack
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit

        fun summary() = requests.map { m ->
            "add " + (m["itemId"] ?: m["youtubeUrl"])!!.jsonPrimitive.content
        }
    }

    private class Host(override var room: FrameRoom?, var canImportLinks: Boolean = true) : SongHost {
        override val signedIn: Boolean = true
        val links = mutableListOf<AddLinkOptions>()
        override fun hasPermission(permission: String): Boolean = canImportLinks && permission == IMPORT_LINKS_PERMISSION
        override val frameExtras: FrameExtras = object : FrameExtras {
            override val addLink: AddFromLinkViewModel? = null
            override val canImportLinks: Boolean get() = this@Host.canImportLinks
            override val canAddFromLink: Boolean get() = this@Host.canImportLinks
            override fun addFromLink(options: AddLinkOptions) {
                links += options
            }
        }
        override fun libraryChanged() = Unit
        override fun unliked(itemId: String) = Unit
    }

    private val canAll = RoomStateYou(canRequest = true, canRequestLibrary = true, canYoutube = true)

    private class Env(val test: TestScope, you: RoomStateYou) {
        val search = FakeSearch()
        val library = FakeLibrary()
        val room = FakeRoom("Den", you)
        val host = Host(room)
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))
        val opened = mutableListOf<Route>()
        val drop = SearchDropViewModel(search, library, scope, host, { opened += it }, nowMs = { test.testScheduler.currentTime.toDouble() }, extraApis = io.siggi.togethertunes.shared.ExtraApis(onlineSearch = search))

        fun list(route: Route) = LibraryListViewModel(route, library, scope, host = host, search = search, extraApis = io.siggi.togethertunes.shared.ExtraApis(onlineSearch = search),
            nowMs = { test.testScheduler.currentTime.toDouble() }).also { it.start() }
    }

    private fun env(you: RoomStateYou = canAll, block: suspend TestScope.(Env) -> Unit) = runTest {
        val e = Env(this, you)
        try {
            block(e)
        } finally {
            e.scope.cancel()
        }
    }

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun theDropdownSearchesOneSecondAfterTheLastKeystrokeWithTwoOrMoreCharacters() = env { e ->
        val d = e.drop
        d.input("k")
        assertFalse(d.pending, "one character: nothing")
        d.input("  k  ")
        assertFalse(d.pending, "one after trimming")
        d.input("ka")
        assertTrue(d.pending)
        wait(999)
        assertEquals(emptyList(), e.search.calls, "not before a second")
        d.input("kat")
        wait(999)
        assertEquals(emptyList(), e.search.calls, "a keystroke restarts the wait")
        wait(1)
        assertEquals(listOf("search kat  cursor=null limit=8"), e.search.calls)
        val s = d.state.value
        assertTrue(s.open)
        assertEquals("kat", s.query)
        assertEquals(listOf("kat one", "kat two"), s.rows.map { it.title })
        assertEquals("A", s.rows[0].artist)
        assertEquals("https://tunes.example/media/i1/v/1/cover-thumb.jpg", s.rows[0].coverUrl)
        assertEquals("", s.status)
        assertTrue(s.extras.canSearchOnline)
        // typing again closes it and waits again; shortening below two characters cancels the wait
        d.input("katy")
        assertFalse(d.state.value.open)
        d.input("k")
        wait(5000)
        assertEquals(1, e.search.calls.size)
        // Escape stops the wait
        d.input("abc")
        d.escape()
        wait(5000)
        assertEquals(1, e.search.calls.size)
    }

    @Test
    fun searchingShowsSearchingAndOnlyTheNewestAnswerCounts() = env { e ->
        val d = e.drop
        val first = CompletableDeferred<Unit>()
        e.search.gates.addLast(first)
        d.input("old")
        wait(1000)
        assertEquals("Searching…", d.state.value.status)
        assertTrue(d.state.value.loading)
        d.input("new")
        wait(1000)
        first.complete(Unit)
        runCurrent()
        assertEquals("new", d.state.value.query)
        assertEquals(listOf("new one", "new two"), d.state.value.rows.map { it.title }, "the older answer arriving late is dropped")
        e.search.results = { emptyList() }
        d.input("none")
        wait(1000)
        assertEquals("Nothing found.", d.state.value.status)
    }

    @Test
    fun arrowsEnterAndSeeAll() = env { e ->
        val d = e.drop
        d.input("song")
        wait(1000)
        d.move(1)
        assertEquals(0, d.state.value.active)
        d.move(1)
        d.move(1)
        assertEquals(-1, d.state.value.active, "past the last row: back to the field")
        d.move(-1)
        assertEquals(1, d.state.value.active, "up from the field: the last row")
        assertNull(d.enter())
        assertEquals(listOf<Route>(Route.Item("i2")), e.opened, "Enter on a row opens it")
        assertFalse(d.state.value.open)
        // Enter with no row chosen: the search screen for the field's text
        d.input(" song ")
        wait(1000)
        d.enter()
        assertEquals(Route.Search("song"), e.opened.last())
        // See all results
        d.input("more")
        wait(1000)
        d.seeAll()
        assertEquals(Route.Search("more"), e.opened.last())
        assertFalse(d.state.value.open)
        // Enter before the wait is over: the search screen, and no dropdown later
        d.input("fast")
        d.enter()
        wait(2000)
        assertEquals(Route.Search("fast"), e.opened.last())
        assertFalse(d.state.value.open)
    }

    @Test
    fun aClickOpensAfterTheWaitWhereADoubleClickAddsAndTheDoubleClickRequestsIt() = env { e ->
        val d = e.drop
        d.input("song")
        wait(1000)
        assertTrue(d.doubleClickAdds())
        d.clickRow(0)
        wait(OPEN_CLICK_DELAY_MS - 1)
        assertEquals(emptyList(), e.opened)
        wait(1)
        assertEquals(listOf<Route>(Route.Item("i1")), e.opened)
        assertFalse(d.state.value.open, "opening closes the dropdown")
        d.input("song")
        wait(1000)
        d.clickRow(1)
        wait(100)
        d.clickRow(1)
        wait(1000)
        assertEquals(listOf<Route>(Route.Item("i1")), e.opened, "the double-click cancels the open")
        assertEquals(listOf("add i2"), e.room.summary())
        assertEquals("1 song added to Den.", d.songs.state.value.notice)
    }

    @Test
    fun withoutTheRightToRequestAClickOpensAtOnce() = env(RoomStateYou(canRequest = true, canRequestLibrary = false, canYoutube = true)) { e ->
        val d = e.drop
        d.input("song")
        wait(1000)
        assertFalse(d.doubleClickAdds())
        d.clickRow(0)
        assertEquals(listOf<Route>(Route.Item("i1")), e.opened)
        e.host.room = null
        d.input("song")
        wait(1000)
        assertFalse(d.doubleClickAdds(), "no room open here")
    }

    @Test
    fun theSongMenuHasNoSelect() = env { e ->
        val d = e.drop
        d.input("song")
        wait(1000)
        val entries = d.songs.menuFor(d.state.value.rows[0])
        assertTrue(entries.isNotEmpty())
        assertTrue(entries.none { it is SongMenuEntry.Song && it.action == SongAction.SELECT })
        assertTrue(entries.any { it is SongMenuEntry.Song && it.action == SongAction.OPEN })
        d.songs.openMenu(d.state.value.rows[0])
        val open = d.songs.state.value.menu!!.entries.first { it is SongMenuEntry.Song && it.action == SongAction.OPEN }
        d.choose(open, wide = true)
        assertEquals(listOf<Route>(Route.Item("i1")), e.opened)
        assertFalse(d.state.value.open)
    }

    @Test
    fun searchOnlineReplacesTheResultsAndLibraryResultsGoesBack() = env { e ->
        val d = e.drop
        d.input("fire")
        wait(1000)
        d.searchOnline()
        assertEquals(DropMode.EXTRA, d.state.value.mode)
        assertEquals("online fire limit=8", e.search.calls.last())
        val o = d.extras.online!!.state.value
        assertEquals(listOf("fire video", "fire other"), o.rows.map { it.title })
        assertEquals("Chan · 1:01", o.rows[0].detail)
        assertEquals(listOf(OnlineAction.ADD_TO_QUEUE, OnlineAction.ADD_TO_LIBRARY), o.actions)
        assertEquals(2, d.rowCount)
        d.move(1)
        val effect = d.enter()
        assertIs<SongEffect.OpenUrl>(effect)
        assertEquals("https://www.youtube.com/watch?v=v1", effect.url, "Enter on an online row: its watch page in the browser")
        d.backToLibrary()
        assertEquals(DropMode.LIBRARY, d.state.value.mode)
        assertEquals(-1, d.state.value.active)
        assertEquals(listOf("fire one", "fire two"), d.state.value.rows.map { it.title })
        assertTrue(d.extras.online!!.state.value.rows.isEmpty())
        // an online answer on its way when going back is dropped
        val gate = CompletableDeferred<Unit>()
        e.search.gates.addLast(gate)
        d.searchOnline()
        d.backToLibrary()
        gate.complete(Unit)
        runCurrent()
        assertTrue(d.extras.online!!.state.value.rows.isEmpty())
        // typing closes the online results too
        d.searchOnline()
        d.input("firew")
        assertEquals(DropMode.LIBRARY, d.state.value.mode)
        assertTrue(d.extras.online!!.state.value.rows.isEmpty())
    }

    @Test
    fun onlyPeopleWhoMayImportLinksSearchOnline() = env { e ->
        e.host.canImportLinks = false
        val d = e.drop
        d.input("fire")
        wait(1000)
        assertFalse(d.state.value.extras.canSearchOnline)
        d.searchOnline()
        assertEquals(DropMode.LIBRARY, d.state.value.mode)
        assertTrue(e.search.calls.none { it.startsWith("online") })
        e.host.canImportLinks = true
        d.hostChanged()
        assertTrue(d.state.value.extras.canSearchOnline)
    }

    @Test
    fun onlineAddToQueueRequestsTheLinkAndAddToLibraryOpensTheDialog() = env { e ->
        val d = e.drop
        d.input("fire")
        wait(1000)
        d.searchOnline()
        val row = d.extras.online!!.state.value.rows[0]
        d.act(row, OnlineAction.ADD_TO_QUEUE)
        assertEquals(listOf("add https://www.youtube.com/watch?v=v1"), e.room.summary())
        assertEquals("fire video added to Den. New videos play once they have been downloaded.", d.extras.online!!.state.value.notice)
        assertFalse(d.extras.online!!.state.value.noticeError)
        e.room.ack = buildJsonObject { put("type", "ack"); put("state", "suggested") }
        d.act(row, OnlineAction.ADD_TO_QUEUE)
        assertEquals("fire video suggested to Den.", d.extras.online!!.state.value.notice)
        e.room.refuse = ApiException(403, "timed_out", "You're timed out here.")
        d.act(row, OnlineAction.ADD_TO_QUEUE)
        assertEquals("fire video: You're timed out here.", d.extras.online!!.state.value.notice)
        assertTrue(d.extras.online!!.state.value.noticeError)
        // a double-click on the row does its Add to Queue
        e.room.refuse = null
        assertFalse(d.extras.online!!.click(row))
        wait(100)
        assertTrue(d.extras.online!!.click(row))
        assertEquals(3, e.room.requests.size)
        // Add to library…: the dialog with the link, and the dropdown closes
        d.act(row, OnlineAction.ADD_TO_LIBRARY)
        assertEquals(listOf(AddLinkOptions(url = "https://www.youtube.com/watch?v=v1")), e.host.links)
        assertFalse(d.state.value.open)
    }

    @Test
    fun onlineRowsHaveNoAddToQueueWithoutTheRightOrTheRoom() = env(RoomStateYou(canRequest = true, canYoutube = true, restriction = RoomRestriction("ban"))) { e ->
        val online = OnlineResults(e.search, e.scope, e.host)
        assertEquals(listOf(OnlineAction.ADD_TO_LIBRARY), online.state.value.actions, "banned there")
        e.room.state.value = e.room.state.value!!.let { it.copy(room = it.room.copy(you = canAll)) }
        online.hostChanged()
        assertEquals(listOf(OnlineAction.ADD_TO_QUEUE, OnlineAction.ADD_TO_LIBRARY), online.state.value.actions)
        e.host.room = null
        online.hostChanged()
        assertEquals(listOf(OnlineAction.ADD_TO_LIBRARY), online.state.value.actions)
        online.addToQueue(OnlineRow("v", "T", "", "", "u"))
        assertEquals("Open a room first: Add to Queue adds the video to the room's queue.", online.state.value.notice)
    }

    @Test
    fun theHourlyLimitAndOtherErrorsShowTheServersMessage() = env { e ->
        val online = OnlineResults(e.search, e.scope, e.host)
        e.search.onlineFail = ApiException(429, "too_many_searches", "Too many searches in the past hour; try again in 12 minutes.")
        online.search(" fire ")
        assertEquals("online fire limit=10", e.search.calls.last())
        assertEquals("Too many searches in the past hour; try again in 12 minutes.", online.state.value.error)
        assertFalse(online.state.value.loading)
        e.search.onlineFail = ApiException(403, "feature_disabled", "YouTube downloads are disabled")
        online.search("fire")
        assertEquals("Adding videos from links is turned off on this server.", online.state.value.error)
        e.search.onlineFail = null
        e.search.online = { emptyList() }
        online.search("fire")
        assertNull(online.state.value.error)
        assertEquals("Nothing found online.", online.state.value.status)
    }

    @Test
    fun theSearchScreenListsTheLibraryResultsSortedAndPagedAndSearchesOnlineOnce() = env { e ->
        e.search.next = "c2"
        val vm = e.list(Route.Search("fire"))
        val s = vm.state.value
        assertEquals(ListLoad.READY, s.load)
        assertEquals("The whole server; your own library first.", s.summary)
        assertEquals(listOf("fire one", "fire two"), s.rows.map { it.title })
        assertEquals("", s.rows[0].added, "search results have no date added")
        assertTrue(s.canLoadMore)
        assertEquals(ALL_COLUMNS.filter { it != SortColumn.ADDED }, s.sortColumns)
        assertEquals(listOf("search fire  cursor=null limit=100", "online fire limit=10"), e.search.calls)
        val online = assertNotNull(vm.extras.online)
        assertEquals(listOf("fire video", "fire other"), online.state.value.rows.map { it.title })
        vm.loadMore()
        assertEquals("search fire  cursor=c2 limit=100", e.search.calls.last())
        assertEquals(listOf(1, 2, 3, 4), vm.state.value.rows.map { it.num })
        assertFalse(vm.state.value.canLoadMore)
        // sorting asks the library search again, not the online one
        vm.sortBy(SortColumn.TITLE)
        assertEquals("search fire sort=title&order=asc cursor=null limit=100", e.search.calls.last())
        assertEquals(1, e.search.calls.count { it.startsWith("online") })
        e.search.results = { emptyList() }
        vm.reload()
        assertEquals("Nothing found.", vm.state.value.emptyText)
        assertTrue(vm.state.value.isEmpty)
        assertEquals(1, e.search.calls.count { it.startsWith("online") })
    }

    @Test
    fun theSearchScreenWithoutAQueryAndWithoutOnlineSearch() = env { e ->
        val empty = e.list(Route.Search())
        assertEquals("Type in the search box at the top.", empty.state.value.emptyText)
        assertTrue(empty.state.value.isEmpty)
        assertNull(empty.extras.online)
        assertEquals(emptyList(), e.search.calls)
        empty.close()
        e.host.canImportLinks = false
        val vm = e.list(Route.Search("fire"))
        assertTrue(e.search.calls.none { it.startsWith("online") }, "only for people who may search online")
        // the rights load later: it searches then, once
        e.host.canImportLinks = true
        vm.hostChanged()
        vm.hostChanged()
        assertEquals(1, e.search.calls.count { it.startsWith("online") })
    }
}
