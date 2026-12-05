package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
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
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.LibraryLists
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.shared.viewmodel.screenTitle
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import io.siggi.togethertunes.ui.frame.FrameActions
import io.siggi.togethertunes.ui.frame.NarrowFrame
import io.siggi.togethertunes.ui.frame.WideFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import java.io.File
import java.lang.reflect.Proxy
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The library lists' Compose screens on the shared view model and a fake server: wide table, narrow rows, sorting, paging, the states, playlists and the Shows views. */
@OptIn(ExperimentalTestApi::class)
class LibraryListTest {
    private class FakeApi : LibraryApi {
        val calls = mutableListOf<String>()
        var pages: Map<String, CursorPage<LibraryEntry>> = emptyMap()
        var shows = ShowsResponse()
        var playlist = PlaylistWithEntries("p1", "Road trip")
        var fail: Exception? = null

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> {
            calls += "$path ${params.joinToString("&") { it.first + "=" + it.second }} cursor=$cursor"
            fail?.let { throw it }
            return pages[cursor.orEmpty()] ?: CursorPage()
        }

        override suspend fun shows(name: String?): ShowsResponse {
            calls += "shows $name"
            return if (name == null) shows else ShowsResponse(shows.shows.filter { it.name == name })
        }

        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes").also { calls += "likes" }
        override suspend fun playlist(id: String): PlaylistWithEntries = playlist.also { calls += "playlist $id" }
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist =
            AutoplayPlaylist(Actor("user", "u2", "Bob"), playlist).also { calls += "autoplay $room $id" }
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<io.siggi.togethertunes.shared.api.model.ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries =
            throw ApiException(409, "conflict", "Not here")
    }

    private val api = FakeApi()
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val navigated = mutableListOf<String>()
    private val covers = mutableListOf<String?>()
    private val cover: CoverImage = { url, size, kind ->
        covers += url
        CoverPlaceholder(size, kind)
    }

    private fun item(id: String, title: String, artist: String? = null, album: String? = null, durationMs: Long? = null, status: String = "ready",
        show: ShowInfo? = null) = ItemSummary(id = id, kind = "audio", title = title, artist = artist, album = album, durationMs = durationMs, status = status, mediaType = if (show != null) "show" else "audio", show = show, mediaVersion = 1)

    private fun vm(route: Route) = LibraryListViewModel(route, api, scope, dateText = { "Nov 30, 2026" }).also { it.start() }

    @Test
    fun theWideTableWithSortableHeadingsPagingAndRows() = runDesktopComposeUiTest(width = 1000, height = 700) {
        api.pages = mapOf(
            "" to CursorPage(listOf(
                LibraryEntry(item("i1", "Morning Song", "The Band", "First Album", 187_000), 1),
                LibraryEntry(item("i2", "Broken Upload", status = "failed"), 2),
            ), nextCursor = "c2"),
            "c2" to CursorPage(listOf(LibraryEntry(item("i3", "Third", "Solo"), 3))),
        )
        val vm = vm(Route.Songs)
        setContent { TogetherTunesTheme { LibraryListScreen(vm, { navigated += it.path }, cover) } }
        onNodeWithTag("middle.title").assertTextContains("All My Songs")
        for (c in listOf("num", "title", "artist", "album", "added", "duration")) onNodeWithTag("list.sort.$c").assertIsDisplayed()
        onNodeWithText("First Album").assertIsDisplayed()
        onNodeWithText("Nov 30, 2026", useUnmergedTree = true)
        onNodeWithText("3:07").assertIsDisplayed()
        onNodeWithText("Failed", substring = true).assertIsDisplayed()
        // the end of the list loads the next page by itself
        waitForIdle()
        onNodeWithTag("list.row.3").assertIsDisplayed()
        assertEquals("/api/library type=audio,music_video cursor=c2", api.calls[1])
        assertTrue("https://tunes.example/media/i1/v/1/cover-thumb.jpg" in covers, "rows show the thumbnail")
        assertTrue(null in covers, "the failed item has the placeholder")
        screenshot("a5-list-wide.png")

        onNodeWithTag("list.sort.title").performClick()
        waitForIdle()
        assertEquals("/api/library type=audio,music_video&sort=title&order=asc cursor=null", api.calls[2])
        onNodeWithTag("list.sort.title").assertTextContains("Title ▲")
        onNodeWithTag("list.sort.title").performClick()
        waitForIdle()
        onNodeWithTag("list.sort.title").assertTextContains("Title ▼")

        // a click on the title opens the item after the double-click wait
        onNodeWithTag("list.title.1", useUnmergedTree = true).performClick()
        waitUntil(timeoutMillis = 3000) { navigated.isNotEmpty() }
        assertEquals(listOf("/items/i1"), navigated)
    }

    @Test
    fun theNarrowRowsShowNumberCoverTitleAndArtistOnly() = runDesktopComposeUiTest(width = 400, height = 700) {
        api.pages = mapOf("" to CursorPage(listOf(LibraryEntry(item("i1", "Morning Song", "The Band", "First Album", 187_000), 1))))
        val vm = vm(Route.Songs)
        setContent {
            TogetherTunesTheme {
                val s by vm.state.collectAsState()
                LazyColumn { libraryListItems(s, libraryListActions(vm) { navigated += it.path }, cover, wide = false) }
            }
        }
        onNodeWithText("Morning Song").assertIsDisplayed()
        onNodeWithText("The Band").assertIsDisplayed()
        onNodeWithText("1").assertIsDisplayed()
        assertEquals(0, onAll("list.sort.title"), "no headings on the narrow layout")
        assertEquals(0, onAllText("First Album"))
        assertEquals(0, onAllText("3:07"))
        // a click on the title opens the item after the double-click wait
        onNodeWithTag("list.title.1", useUnmergedTree = true).performClick()
        waitUntil(timeoutMillis = 3000) { navigated.isNotEmpty() }
        assertEquals(listOf("/items/i1"), navigated)
    }

    @Test
    fun loadingFailedWithTryAgainAndEmpty() = runDesktopComposeUiTest(width = 1000, height = 600) {
        api.fail = ApiException(500, "internal", "Something broke")
        val vm = vm(Route.Movies)
        setContent { TogetherTunesTheme { LibraryListScreen(vm, { navigated += it.path }, cover) } }
        onNodeWithText("Couldn't load this list: Something broke").assertIsDisplayed()
        screenshot("a5-list-failed.png")
        api.fail = null
        onNodeWithTag("list.retry").performClick()
        waitForIdle()
        onNodeWithTag("list.empty").assertTextContains("No movies in your library yet. Drop video files here to add them.")
        assertEquals(0, onAll("list.failure"))
    }

    @Test
    fun aPlaylistsHeaderAndTheShowsViews() = runDesktopComposeUiTest(width = 1000, height = 700) {
        api.playlist = PlaylistWithEntries("p1", "Road trip", entries = listOf(
            PlaylistEntry("e1", item("i1", "One", "A", durationMs = 120_000), 1),
            PlaylistEntry("e2", item("i2", "Two", "B", durationMs = 180_000), 2),
        ))
        var route: Route = Route.Playlist("p1")
        var vm = vm(route)
        val content = mutableStateOf(vm)
        setContent { TogetherTunesTheme { LibraryListScreen(content.value, { navigated += it.path }, cover) } }
        onNodeWithTag("middle.title").assertTextContains("Road trip")
        onNodeWithTag("list.summary").assertTextContains("2 songs · 5m")
        onNodeWithTag("list.cover").assertIsDisplayed()
        onNodeWithTag("list.row.e2").assertIsDisplayed()
        screenshot("a5-list-playlist.png")

        fun ep(id: String, season: Int?, n: Int) = LibraryEntry(item(id, "Episode $n", durationMs = 1_500_000, show = ShowInfo("The Show", season, n)), 1)
        api.shows = ShowsResponse(listOf(ShowGroup("The Show", listOf(
            ShowSeason(1, listOf(ep("a1", 1, 1), ep("a2", 1, 2))),
            ShowSeason(2, listOf(ep("b1", 2, 1))),
        ))))
        route = Route.Shows
        vm = vm(route)
        content.value = vm
        waitForIdle()
        onNodeWithTag("list.summary").assertTextContains("1 show")
        onNodeWithText("2 seasons · 3 episodes").assertIsDisplayed()
        onNodeWithTag("list.show.The Show").performClick()
        assertEquals("/shows?show=The%20Show", navigated.last())

        content.value = vm(Route.Show("The Show"))
        waitForIdle()
        onNodeWithTag("middle.title").assertTextContains("The Show")
        onNodeWithTag("list.season.Season 1").assertIsDisplayed()
        onNodeWithTag("list.season.Season 2").assertIsDisplayed()
        onNodeWithText("Title").assertIsDisplayed()
        assertEquals(0, onAll("list.sort.title"), "a show's episodes don't sort: plain headings")
        screenshot("a5-list-show.png")
        onNodeWithTag("list.backToShows").performClick()
        assertEquals("/shows", navigated.last())
    }

    @Test
    fun theFramesShowTheListsInTheMiddleAndOnTheNarrowScreen() = runDesktopComposeUiTest(width = 1200, height = 700) {
        api.playlist = PlaylistWithEntries("p9", "Bob's mix", entries = listOf(PlaylistEntry("e1", item("i1", "One", "A", durationMs = 60_000), 1)))
        val lists = LibraryLists(api, scope, titleOf = { screenTitle(it) })
        val actions = recorder()
        val nav = Navigator(Route.Playlist("p9", room = "lounge"))
        var narrow by mutableStateOf(false)
        setContent {
            TogetherTunesTheme {
                if (narrow) {
                    NarrowFrame(frameState(), { PlayerProgress() }, nav.state.value, actions, video = {}, cover = cover, lists = lists)
                } else {
                    WideFrame(frameState(), { PlayerProgress() }, nav.state.value.route, actions, video = {}, cover = cover, lists = lists)
                }
            }
        }
        onNodeWithTag("frame.middle").assertIsDisplayed()
        onNodeWithTag("middle.title").assertTextContains("Bob's mix")
        onNodeWithTag("list.summary").assertTextContains("1 song · 1m · Bob's playlist")
        assertEquals(listOf("autoplay lounge p9"), api.calls)
        screenshot("a5-frame-wide-list.png")
        narrow = true
        waitForIdle()
        onNodeWithTag("narrow.largeTitle").assertTextContains("Bob's mix")
        onNodeWithTag("list.row.e1").assertIsDisplayed()
        assertEquals(1, api.calls.size, "the same list: not loaded again")
        screenshot("a5-frame-narrow-list.png")
    }

    /**
     * Scrolling performance (Android step, 2026-12-01): while a song plays the seek bar's position moves every
     * 250 ms, and the frame's state is rebuilt whenever the room changes. Neither may recompose the list's
     * rows (counted by the covers they draw); only the seek bar reads the position.
     */
    @Test
    fun theRowsDontRecomposeWhenThePositionMovesOrTheFrameIsRedrawn() = runDesktopComposeUiTest(width = 400, height = 900) {
        api.playlist = PlaylistWithEntries("p9", "Long", entries = (1..60).map { n ->
            PlaylistEntry("e$n", item("i$n", "Song $n", "Artist", durationMs = 60_000), n.toLong())
        })
        val lists = LibraryLists(api, scope, titleOf = { screenTitle(it) })
        val actions = recorder(identity = true)
        val nav = Navigator(Route.Playlist("p9"))
        var progress by mutableStateOf(PlayerProgress())
        var frame by mutableStateOf(frameState())
        var navState by mutableStateOf(nav.state.value)
        setContent {
            TogetherTunesTheme {
                NarrowFrame(frame, { progress }, navState, actions, video = {}, cover = cover, lists = lists)
            }
        }
        onNodeWithTag("list.row.e1").assertIsDisplayed()
        waitForIdle()
        val drawn = covers.size
        assertTrue(drawn > 0, "the visible rows drew their covers")
        for (s in 1..20) {
            progress = PlayerProgress(s * 250.0, 60_000.0, "0:0${s / 4}", "1:00")
            waitForIdle()
        }
        assertEquals(drawn, covers.size, "the position moving recomposes no row")
        repeat(5) {
            frame = frameState().copy(player = frame.player.copy())
            waitForIdle()
        }
        assertEquals(drawn, covers.size, "a redrawn frame (an equal new state) recomposes no row")

        // The Now Playing screen's seek bar does follow it.
        nav.selectTab(io.siggi.togethertunes.shared.viewmodel.MobileTab.NOW)
        navState = nav.state.value
        waitForIdle()
        progress = PlayerProgress(83_000.0, 200_000.0, "1:23", "3:20")
        waitForIdle()
        onNodeWithTag("narrow.np.pos").assertTextContains("1:23")
        progress = PlayerProgress(84_000.0, 200_000.0, "1:24", "3:20")
        waitForIdle()
        onNodeWithTag("narrow.np.pos").assertTextContains("1:24")
    }

    /** The same on the wide layout (the desktop app, tablets): the player bar's seek bar moves, the table's rows stay. */
    @Test
    fun theWideTableDoesntRecomposeWhenThePositionMoves() = runDesktopComposeUiTest(width = 1200, height = 800) {
        api.playlist = PlaylistWithEntries("p9", "Long", entries = (1..60).map { n ->
            PlaylistEntry("e$n", item("i$n", "Song $n", "Artist", durationMs = 60_000), n.toLong())
        })
        val lists = LibraryLists(api, scope, titleOf = { screenTitle(it) })
        val actions = recorder(identity = true)
        var progress by mutableStateOf(PlayerProgress())
        val frame = frameState().copy(player = PlayerBarState("Song 1", Route.Rooms, "Artist", canSeek = true))
        setContent {
            TogetherTunesTheme {
                WideFrame(frame, { progress }, Route.Playlist("p9"), actions, video = {}, cover = cover, lists = lists)
            }
        }
        onNodeWithTag("list.row.e1").assertIsDisplayed()
        waitForIdle()
        val drawn = covers.size
        for (s in 1..20) {
            progress = PlayerProgress(s * 1000.0, 60_000.0, "0:%02d".format(s), "1:00")
            waitForIdle()
        }
        onNodeWithTag("pb.pos").assertTextContains("0:20")
        assertEquals(drawn, covers.size, "the position moving recomposes no row (nor the player bar's cover)")
    }

    /**
     * Desktop windows of 900–1000 dp (test VMs, 2026-12-02: at 960 px the table lost its Title column and "Date
     * added" overlapped "#") and the tablets' widths: with the sidebar and the room panel beside it the table keeps
     * the title (at least [TITLE_MIN_WIDTH] where it can), hides optional columns instead, and no heading overlaps another.
     */
    @Test
    fun theWideTableKeepsTheTitleAtNarrowWindowWidths() = runDesktopComposeUiTest(width = 1400, height = 800) {
        api.playlist = PlaylistWithEntries("p9", "Bob's mix", entries = (1..3).map { n ->
            PlaylistEntry("e$n", item("i$n", "Song number $n", "The Artist", "An Album", 187_000), n.toLong())
        })
        val lists = LibraryLists(api, scope, titleOf = { screenTitle(it) })
        val actions = recorder()
        val frame = frameState().copy(panel = io.siggi.togethertunes.shared.viewmodel.PanelState(title = "Lounge",
            roomRoute = Route.Room("lounge"), canLeave = true))
        var windowWidth by mutableStateOf(1280)
        setContent {
            TogetherTunesTheme {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.requiredWidth(windowWidth.dp).fillMaxHeight()) {
                    WideFrame(frame, { PlayerProgress() }, Route.Playlist("p9"), actions, video = {}, cover = cover, lists = lists)
                }
            }
        }
        val headings = listOf("num", "title", "artist", "album", "added", "duration")
        // Window width → the headings that show (the middle is the window minus the 256 dp sidebar and 320 dp panel).
        val expected = mapOf(
            1400 to headings,
            1280 to headings,
            1100 to listOf("num", "title", "artist", "duration"),
            1000 to listOf("num", "title", "artist", "duration"),
            960 to listOf("num", "title", "artist"),
            900 to listOf("num", "title", "artist"),
            800 to listOf("title", "artist"),
        )
        for ((w, shown) in expected) {
            windowWidth = w
            waitForIdle()
            onNodeWithTag("list.row.e1").assertIsDisplayed()
            val title = onNodeWithTag("list.title.e1", useUnmergedTree = true).assertIsDisplayed().getBoundsInRoot()
            val titleWidth = title.right - title.left
            assertTrue(titleWidth >= if (w >= 900) 120.dp else 60.dp, "$w: the title column is $titleWidth wide")
            onNodeWithText("Song number 1", useUnmergedTree = true).assertIsDisplayed()
            for (h in headings) {
                assertEquals(if (h in shown) 1 else 0, onAll("list.sort.$h"), "$w: heading $h")
            }
            // No heading overlaps the next, and all are inside the heading row.
            val row = onNodeWithTag("list.headings").getBoundsInRoot()
            val boxes = shown.map { h -> h to onNodeWithTag("list.sort.$h").getBoundsInRoot() }.sortedBy { it.second.left }
            for ((h, b) in boxes) {
                assertTrue(b.left >= row.left && b.right <= row.right + 0.5.dp, "$w: $h ${b.left}..${b.right} in ${row.left}..${row.right}")
                assertTrue(b.right > b.left, "$w: $h has a width")
            }
            for ((a, b) in boxes.zipWithNext()) {
                assertTrue(a.second.right <= b.second.left + 0.5.dp, "$w: ${a.first} (..${a.second.right}) overlaps ${b.first} (${b.second.left}..)")
            }
            screenshot("list-frame-$w.png")
        }
    }

    @Test
    fun theColumnRules() {
        val all = WideColumns.ALL
        assertEquals(all, wideColumns(900.dp, more = true))
        assertEquals(all.copy(badge = false), wideColumns(620.dp, more = true))
        assertEquals(all.copy(badge = false, added = false), wideColumns(500.dp, more = true))
        assertEquals(WideColumns(album = false, added = false, badge = false, time = true), wideColumns(400.dp, more = true))
        assertEquals(WideColumns(album = false, added = false, badge = false, time = false), wideColumns(330.dp, more = true))
        assertEquals(WideColumns(album = false, added = false, badge = false, time = false, num = false), wideColumns(200.dp, more = true))
        // Without the ⋯ the columns stay longer.
        assertEquals(WideColumns(album = false, added = false, badge = false, time = true), wideColumns(360.dp, more = false))
    }

    private fun frameState() = FrameState(
        user = null,
        accountMenu = accountMenu(null),
        sidebar = SidebarState(),
        panel = null,
        player = PlayerBarState("Not in a room", Route.Rooms, ""),
    )

    /** Frame actions that record navigation (everything else does nothing). */
    private fun recorder(identity: Boolean = false): FrameActions = Proxy.newProxyInstance(FrameActions::class.java.classLoader, arrayOf(FrameActions::class.java)) { proxy, m, args ->
        when (m.name) {
            "navigate" -> { navigated += (args[0] as Route).path; Unit }
            "title" -> screenTitle(args[0] as Route)
            "isThisRoom" -> false
            "getPlaylists", "getFrameExtras", "getRooms", "getPanel", "getSearchDrop", "getUploads", "getDragDrop", "getAvailability" -> null
            "hashCode" -> 0
            "equals" -> identity && args[0] === proxy
            "toString" -> "recorder"
            else -> Unit
        }
    } as FrameActions

    private fun DesktopComposeUiTest.onAll(tag: String): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.onAllText(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
