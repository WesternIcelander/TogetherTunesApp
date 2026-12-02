package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.OFFLINE_ACTION
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Browsing offline (PLAN.md A10 "Alone mode offline"): [OfflineLibraryApi] and [OfflineFrameApi] answer from the
 * server while it can be reached, from the offline database while it can't (also when a request fails to connect),
 * with the library views filtered and sorted by the server's rules, and refuse edits offline.
 */
class OfflineApisTest {
    private val store = OfflineStore(testDriverFactory().open(testDatabasePath()))
    private val offline = MutableStateFlow(false)

    @AfterTest
    fun close() = store.close()

    private fun item(id: String, title: String, type: String = "audio", artist: String? = "Artist", added: Long = 0, show: ShowInfo? = null) =
        LibraryEntry(testItem(id, title, show = show).copy(mediaType = type, artist = artist), added, "upload")

    private fun fill() {
        store.applyLibraryChanges(
            listOf(
                item("a", "Banana", added = 3),
                item("b", "apple", artist = null, added = 1),
                item("c", "Cherry", type = "music_video", added = 5),
                item("u", "Loose", type = "uncategorized", added = 4),
                item("m", "Film", type = "movie", added = 2),
                item("s2", "Two", type = "show", show = ShowInfo("The Show", 1, 2)),
                item("s1", "One", type = "show", show = ShowInfo("the show ", 1, 1)),
                item("s0", "Pilot", type = "show", show = ShowInfo("The Show", null, 1)),
                item("z", "Zed", type = "show", show = ShowInfo("Another", 1, 1)),
            ),
            emptyList(),
        )
        store.replacePlaylistList(
            listOf(Playlist("likes", "Liked Songs", builtin = "likes", version = 1), Playlist("p", "Road trip", version = 2), Playlist("q", "Never synced", version = 1)),
        )
        store.storePlaylistEntries(PlaylistWithEntries("likes", "Liked Songs", builtin = "likes", version = 1, entries = listOf(PlaylistEntry("l1", testItem("a")))), null)
        store.storePlaylistEntries(PlaylistWithEntries("p", "Road trip", version = 2, entries = listOf(PlaylistEntry("e1", testItem("c")), PlaylistEntry("e2", testItem("a")))), null)
        store.settings = buildJsonObject { put("doubleClickAlone", JsonPrimitive("queue")) }
    }

    /** A server that can't be reached ([down]) or answers with a marker. */
    private class Server : LibraryApi, FrameApi {
        var down = false
        val calls = mutableListOf<String>()

        private fun call(name: String) {
            calls += name
            if (down) throw NetworkException()
        }

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> {
            call("page")
            return CursorPage(listOf(LibraryEntry(testItem("server"), 0)))
        }
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse().also { call("shows") }
        override suspend fun likes(): PlaylistWithEntries = PlaylistWithEntries("server", "S").also { call("likes") }
        override suspend fun playlist(id: String): PlaylistWithEntries = PlaylistWithEntries("server", "S").also { call("playlist") }
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw NetworkException()
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList<ItemLink>().also { call("links") }
        override suspend fun doubleClickAlone(): String? = "play".also { call("settings") }
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = call("removeEntry")
        override suspend fun unlike(itemId: String) = call("unlike")
        override suspend fun playlistsHolding(itemId: String): List<String> = listOf("server").also { call("holding") }
        override suspend fun removeFromLibrary(itemId: String) = call("removeFromLibrary")
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries =
            PlaylistWithEntries("server", "S").also { call("move") }

        override suspend fun me(): Me = Me().also { call("me") }
        override suspend fun playlists(): List<Playlist> = listOf(Playlist("server", "S")).also { call("playlists") }
        override suspend fun uncategorizedCount(): Int = 99.also { call("uncategorized") }
        override suspend fun rooms(): List<Room> = emptyList<Room>().also { call("rooms") }
        override suspend fun liked(itemId: String): Boolean = false.also { call("liked") }
        override suspend fun setLiked(itemId: String, liked: Boolean) = call("setLiked")
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()
    }

    private fun apis(server: Server, io: TestDispatcher): Pair<OfflineLibraryApi, OfflineFrameApi> {
        val reads = OfflineReads(offline, { store }, io)
        return OfflineLibraryApi(server, reads) to OfflineFrameApi(server, reads)
    }

    private suspend fun LibraryApi.ids(path: String = LibraryListViewModel.LIBRARY_PATH, vararg params: Pair<String, String>) =
        libraryPage(path, params.toList(), null, 100).items.map { it.item.id }

    @Test
    fun onlineTheServerAnswersAndAFailedConnectionFallsBackToTheDatabase() = runTest {
        fill()
        val server = Server()
        val (lib, frame) = apis(server, StandardTestDispatcher(testScheduler))
        assertEquals(listOf("server"), lib.ids())
        assertEquals("play", lib.doubleClickAlone())
        assertEquals(99, frame.uncategorizedCount())
        server.down = true
        assertTrue(lib.ids().isNotEmpty() && "server" !in lib.ids(), "the request failed: the stored library")
        assertEquals("Road trip", lib.playlist("p").name)
        assertEquals(listOf("likes", "p", "q"), frame.playlists().map { it.id })
        // an edit that can't reach the server fails as it does (offline isn't known yet)
        assertFailsWith<NetworkException> { lib.unlike("a") }
    }

    @Test
    fun offlineTheDatabaseAnswersAtOnceWithTheServersViewsAndOrder() = runTest {
        fill()
        offline.value = true
        val server = Server()
        val (lib, frame) = apis(server, StandardTestDispatcher(testScheduler))
        // All My Songs (audio + music videos), newest added first, as the server lists it by default
        assertEquals(listOf("c", "a", "b"), lib.ids(params = arrayOf("type" to "audio,music_video")))
        assertEquals(listOf("b", "a", "c"), lib.ids(params = arrayOf("type" to "audio,music_video", "order" to "desc")))
        assertEquals(listOf("b", "a", "c"), lib.ids(params = arrayOf("type" to "audio,music_video", "sort" to "title", "order" to "asc")))
        assertEquals(listOf("c", "a", "b"), lib.ids(params = arrayOf("type" to "audio,music_video", "sort" to "title", "order" to "desc")))
        assertEquals(listOf("c", "a", "b"), lib.ids(params = arrayOf("type" to "audio,music_video", "sort" to "artist")), "ties in the own order, no artist last")
        assertEquals(listOf("m"), lib.ids(params = arrayOf("type" to "movie")))
        assertEquals(listOf("u"), lib.ids(LibraryListViewModel.UNCATEGORIZED_PATH))
        assertEquals(9, lib.ids().size, "no type: everything")
        assertEquals(emptyList(), lib.libraryPage(LibraryListViewModel.LIBRARY_PATH, emptyList(), "next", 100).items, "one page")
        // shows: by name, seasons without a number first, episodes in order
        val shows = lib.shows().shows
        assertEquals(listOf("Another", "The Show"), shows.map { it.name })
        assertEquals(listOf(null, 1), shows[1].seasons.map { it.season })
        assertEquals(listOf("s1", "s2"), shows[1].seasons[1].episodes.map { it.item.id })
        assertEquals(listOf("s0", "s1", "s2"), lib.shows("THE SHOW").shows.single().seasons.flatMap { s -> s.episodes.map { it.item.id } })
        // playlists and Liked Songs with their stored entries; one never synced isn't there
        assertEquals(listOf("c", "a"), lib.playlist("p").entries.map { it.item.id })
        assertEquals(listOf("a"), lib.likes().entries.map { it.item.id })
        assertEquals(NOT_STORED, assertFailsWith<ApiException> { lib.playlist("q") }.message)
        assertEquals(setOf("Liked Songs", "Road trip"), lib.playlistsHolding("a").toSet())
        assertEquals("queue", lib.doubleClickAlone())
        assertEquals(emptyList(), lib.itemLinks("a"))
        // the sidebar
        assertEquals(listOf("Liked Songs", "Road trip", "Never synced"), frame.playlists().map { it.name })
        assertEquals(1, frame.uncategorizedCount())
        assertTrue(frame.liked("a"))
        assertEquals(false, frame.liked("c"))
        assertEquals(emptyList(), server.calls, "nothing was asked of the server")
    }

    @Test
    fun editsAreRefusedOffline() = runTest {
        fill()
        offline.value = true
        val server = Server()
        val (lib, frame) = apis(server, StandardTestDispatcher(testScheduler))
        for (edit in listOf<suspend () -> Unit>(
            { lib.unlike("a") },
            { lib.removePlaylistEntry("p", "e1") },
            { lib.removeFromLibrary("a") },
            { lib.moveEntries("p", listOf("e1"), null) },
            { frame.setLiked("a", true) },
        )) {
            val e = assertFailsWith<ApiException> { edit() }
            assertEquals(OFFLINE_CODE, e.code)
            assertEquals(OFFLINE_ACTION, e.message)
        }
        assertEquals(emptyList(), server.calls)
        offline.value = false
        lib.unlike("a")
        assertEquals(listOf("unlike"), server.calls)
    }

    @Test
    fun withoutADatabaseOfflineReadsFail() = runTest {
        offline.value = true
        val reads = OfflineReads(offline, { null }, StandardTestDispatcher(testScheduler))
        val lib = OfflineLibraryApi(Server(), reads)
        assertEquals(NOT_STORED, assertFailsWith<ApiException> { lib.likes() }.message)
        assertNull(OfflineLibraryApi.storedWithEntries(store, "nothing"))
    }
}
