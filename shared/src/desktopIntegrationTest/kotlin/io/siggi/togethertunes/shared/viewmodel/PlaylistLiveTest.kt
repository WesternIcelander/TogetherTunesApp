package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.library.SessionLibraryApi
import io.siggi.togethertunes.shared.library.orderHash
import io.siggi.togethertunes.shared.library.SessionPlaylistApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The playlist management against the live test server: create, rename, the sidebar order
 * (`PUT /api/playlists/order`), the entries moved from the playlist screen (`…/entries/move`), the autoplay
 * selections of the fixture room (on, off, only this one; the fixture's selections are put back), and delete.
 */
class PlaylistLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val items = manifest.getValue("items").jsonObject
    private fun id(role: String) = items.getValue(role).jsonObject.getValue("id").jsonPrimitive.content
    private val roomId = manifest.getValue("room").jsonObject.getValue("id").jsonPrimitive.content
    private val aliceId = manifest.getValue("users").jsonObject.getValue("A").jsonObject.getValue("id").jsonPrimitive.content

    private suspend fun ApiClient.playlists(): List<Playlist> = page("/api/playlists", Playlist.serializer(), limit = 200).items

    @Test
    fun createRenameOrderMoveSelectAndDelete() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tokenA = TestServer.token("A")
        ApiClient(base, { tokenA }, OkHttp.create()).use { client ->
            val api = SessionPlaylistApi(client)
            val library = SessionLibraryApi(client)
            val created = api.create("Live list")
            val before = api.autoplay(roomId)
            val mine = before.selections.filter { it.user.id == aliceId }.flatMap { s -> s.playlists.map { it.id } }
            try {
                // a new playlist goes to the top (after Liked Songs)
                var lists = client.playlists()
                assertEquals("likes", lists[0].builtin)
                assertEquals(created.id, lists[1].id)
                api.rename(created.id, "Live list 2")
                assertEquals("Live list 2", client.playlists().first { it.id == created.id }.name)

                // the sidebar order: to the end, then back before the first one
                api.order(listOf(created.id), null)
                lists = client.playlists()
                assertEquals(created.id, lists.last().id)
                val first = lists[1].id
                val (ids, beforeId) = playlistOrderBody(created.id, first)
                api.order(ids, beforeId)
                assertEquals(created.id, client.playlists()[1].id)
                assertFailsWith<ApiException> { api.order(listOf(lists[0].id), null) }.also { assertEquals(409, it.status) }

                // the playlist screen: entries move (shown at once, then the server's answer)
                for (role in listOf("audioNoCover", "mvPortrait", "video")) {
                    client.send(HttpMethod.Post, "/api/playlists/${created.id}/entries", buildJsonObject { put("itemId", id(role)) })
                }
                val vm = LibraryListViewModel(Route.Playlist(created.id), library, scope).also { it.start() }
                val loaded = withTimeout(20_000) { vm.state.first { it.load == ListLoad.READY } }
                assertTrue(loaded.canReorder)
                val keys = loaded.rows.map { it.key }
                vm.moveEntries(listOf(keys[2]), keys[0])
                assertEquals(listOf(keys[2], keys[0], keys[1]), vm.state.value.rows.map { it.key })
                // saved: the server has that order
                withTimeout(20_000) {
                    while (library.playlist(created.id).entries.map { it.id } != listOf(keys[2], keys[0], keys[1])) delay(100)
                }
                val answer = library.moveEntries(created.id, listOf(keys[0]), null)
                assertEquals(listOf(keys[2], keys[1], keys[0]), answer.entries.map { it.id }, "the server moved both")
                assertEquals(listOf(id("video"), id("mvPortrait"), id("audioNoCover")), library.playlist(created.id).entries.map { it.item.id })

                // the order hash: ours is the server's
                val served = library.playlist(created.id)
                assertEquals(orderHash(served.entries.map { it.item.id }), served.hash)
                // edits shown at once and checked against it: two songs as one add before the first row, then a remove
                vm.reload()
                val again = withTimeout(20_000) { vm.state.first { it.load == ListLoad.READY } }
                val firstKey = again.rows[0].key
                assertTrue(vm.addEntries(listOf(id("audioNoCover"), id("video")), before = firstKey))
                assertEquals(5, vm.state.value.rows.size, "shown at once")
                withTimeout(20_000) { while (vm.editsPending) delay(50) }
                val wanted = listOf(id("audioNoCover"), id("video"), id("video"), id("mvPortrait"), id("audioNoCover"))
                assertEquals(wanted, library.playlist(created.id).entries.map { it.item.id })
                assertEquals(wanted, vm.state.value.rows.map { it.itemId })
                vm.removeEntry(vm.state.value.rows[1].key)
                withTimeout(20_000) { while (vm.editsPending) delay(50) }
                assertEquals(wanted.take(1) + wanted.drop(2), library.playlist(created.id).entries.map { it.item.id })
                assertEquals(null, vm.songs.state.value.error)
                vm.close()

                // autoplay in the fixture room: on, only this one, off
                var r = api.setAutoplay(roomId, created.id, on = true)
                assertEquals(roomId, r.roomId)
                assertTrue(created.id in mySelectedPlaylists(r.selections, aliceId))
                assertEquals("Live list 2", r.selections.flatMap { it.playlists }.first { it.id == created.id }.name)
                r = api.setOnlyAutoplay(roomId, listOf(created.id))
                assertEquals(setOf(created.id), mySelectedPlaylists(r.selections, aliceId))
                r = api.setAutoplay(roomId, created.id, on = false)
                assertFalse(created.id in mySelectedPlaylists(r.selections, aliceId))
            } finally {
                api.setOnlyAutoplay(roomId, mine)
                api.delete(created.id)
                scope.cancel()
            }
            assertTrue(client.playlists().none { it.id == created.id })
            assertEquals(mine.toSet(), mySelectedPlaylists(api.autoplay(roomId).selections, aliceId))
        }
    }
}
