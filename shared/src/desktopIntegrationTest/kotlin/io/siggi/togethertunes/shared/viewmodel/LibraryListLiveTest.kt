package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.library.SessionLibraryApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The library lists against the live test server (the fixture's media of every type, its playlist and
 * likes): every list loads through [SessionLibraryApi] with the server's real answers, sorting asks the
 * server, the Shows views group the fixture episode, and another person's autoplay playlist reads while it
 * is selected in the room.
 */
class LibraryListLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val items = manifest.getValue("items").jsonObject
    private fun id(role: String) = items.getValue(role).jsonObject.getValue("id").jsonPrimitive.content
    private fun title(role: String) = items.getValue(role).jsonObject.getValue("title").jsonPrimitive.content
    private val playlistId = manifest.getValue("playlist").jsonObject.getValue("id").jsonPrimitive.content
    private val playlistName = manifest.getValue("playlist").jsonObject.getValue("name").jsonPrimitive.content
    private val roomId = manifest.getValue("room").jsonObject.getValue("id").jsonPrimitive.content
    private val roomSlug = manifest.getValue("room").jsonObject.getValue("slug").jsonPrimitive.content
    private val showName = items.getValue("showEpisode").jsonObject.getValue("show").jsonObject.getValue("name").jsonPrimitive.content

    private suspend fun loaded(vm: LibraryListViewModel): LibraryListState =
        withTimeout(20_000) { vm.state.first { it.load != ListLoad.LOADING } }

    @Test
    fun everyListLoadsFromTheServer() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tokenA = TestServer.token("A")
        ApiClient(base, { tokenA }, OkHttp.create()).use { client ->
            val api = SessionLibraryApi(client)
            fun vm(route: Route) = LibraryListViewModel(route, api, scope).also { it.start() }
            try {
                val songs = loaded(vm(Route.Songs))
                assertEquals(ListLoad.READY, songs.load, songs.failure)
                val cover = songs.rows.first { it.itemId == id("audioCover") }
                assertEquals(title("audioCover"), cover.title)
                assertTrue(cover.added.isNotEmpty() && cover.time.isNotEmpty())
                assertTrue(cover.coverUrl!!.startsWith("$base/media/${id("audioCover")}/v/"))
                assertTrue(songs.rows.none { it.itemId == id("movie") }, "songs and music videos only")

                val sorted = vm(Route.Songs)
                loaded(sorted)
                sorted.sortBy(SortColumn.TITLE)
                val byTitle = loaded(sorted)
                assertEquals(ListLoad.READY, byTitle.load, byTitle.failure)
                val titles = byTitle.rows.map { it.title.lowercase() }
                assertEquals(titles.sorted(), titles, "the server sorted by title")

                assertEquals(listOf(id("movie")), loaded(vm(Route.Movies)).rows.map { it.itemId })
                assertEquals(listOf(id("video")), loaded(vm(Route.Videos)).rows.map { it.itemId })
                assertTrue(loaded(vm(Route.Uncategorized)).rows.any { it.itemId == id("uncategorized") })

                val shows = loaded(vm(Route.Shows))
                assertEquals(listOf(showName), shows.shows.map { it.name })
                val show = loaded(vm(shows.shows.single().route))
                assertEquals(showName, show.title)
                assertEquals(listOf("Season 1"), show.sections.map { it.heading })
                assertEquals(listOf(id("showEpisode")), show.rows.map { it.itemId })

                val liked = loaded(vm(Route.Liked))
                assertEquals(setOf(id("audioCover"), id("mvPortrait")), liked.rows.map { it.itemId }.toSet())
                assertTrue(liked.summary.startsWith("2 songs · "))

                val playlist = loaded(vm(Route.Playlist(playlistId)))
                assertEquals(playlistName, playlist.title)
                assertEquals(4, playlist.rows.size)
                assertTrue(playlist.rows.all { it.entryId != null })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun anotherPersonsAutoplayPlaylistReadsWhileSelectedInTheRoom() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tokenA = TestServer.token("A")
        val tokenB = TestServer.token("B")
        ApiClient(base, { tokenA }, OkHttp.create()).use { alice ->
            ApiClient(base, { tokenB }, OkHttp.create()).use { bob ->
                val path = "/api/rooms/$roomId/autoplay/playlists/$playlistId"
                alice.send(HttpMethod.Put, path, JsonObject(emptyMap()))
                try {
                    val vm = LibraryListViewModel(Route.Playlist(playlistId, room = roomSlug), SessionLibraryApi(bob), scope)
                    vm.start()
                    val s = loaded(vm)
                    assertEquals(ListLoad.READY, s.load, s.failure)
                    assertEquals(playlistName, s.title)
                    assertTrue(s.othersPlaylist)
                    assertTrue(s.summary.startsWith("4 songs · ") && s.summary.endsWith("'s playlist"), s.summary)
                    assertEquals(LibraryListViewModel.EMPTY_PLAYLIST, s.emptyText)
                } finally {
                    alice.send(HttpMethod.Delete, path)
                    scope.cancel()
                }
                // not selected any more: Bob can't read it
                val gone = LibraryListViewModel(Route.Playlist(playlistId, room = roomSlug), SessionLibraryApi(bob),
                    CoroutineScope(SupervisorJob() + Dispatchers.Default)).also { it.start() }
                val failed = loaded(gone)
                assertEquals(ListLoad.FAILED, failed.load)
                assertTrue(failed.failure!!.startsWith(LibraryListViewModel.LOAD_FAILED))
            }
        }
    }

    @Test
    fun theSongInteractionsReadsAnswerFromTheServer() = runBlocking {
        val tokenA = TestServer.token("A")
        ApiClient(base, { tokenA }, OkHttp.create()).use { client ->
            val api = SessionLibraryApi(client)
            // GET /api/me/settings: the fixture user set nothing, so the default
            assertEquals("play", api.doubleClickAlone())
            // GET /api/items/{id}: the fixture's items have no linked media
            assertEquals(emptyList(), api.itemLinks(id("audioCover")))
            // GET /api/library/{id}/playlists: the playlists holding the item (Liked Songs too), for Remove from library…
            assertEquals(listOf("Liked Songs", playlistName), api.playlistsHolding(id("audioCover")))
            assertEquals(emptyList(), api.playlistsHolding(id("movie")))
            assertEquals("$base/items/${id("movie")}", api.absoluteUrl(Route.Item(id("movie")).path), "Copy link")
        }
    }
}
