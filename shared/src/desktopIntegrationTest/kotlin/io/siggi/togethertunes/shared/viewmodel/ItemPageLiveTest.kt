package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.library.SessionItemApi
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item page against the live test server: an admin's page with the details, the actions `you.*` allows, the
 * playlists holding it, Pin / Unpin and a saved edit (each put back); another user's view without Edit details.
 */
class ItemPageLiveTest {
    private fun itemId(role: String) =
        TestServer.manifest.getValue("items").jsonObject.getValue(role).jsonObject.getValue("id").jsonPrimitive.content

    private val playlistName = TestServer.manifest.getValue("playlist").jsonObject.getValue("name").jsonPrimitive.content

    private class Host : ItemHost {
        override val playlists: List<Playlist> = emptyList()
        override fun libraryChanged() = Unit
    }

    @Test
    fun anAdminsPageWithItsActionsAndASavedEdit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val token = TestServer.token("A")
        ApiClient(TestServer.baseUrl, { token }, OkHttp.create()).use { client ->
            val vm = ItemPageViewModel(itemId("audioCover"), SessionItemApi(client), scope, Host())
            try {
                vm.start()
                var s = withTimeout(30_000) { vm.state.first { it.load == ItemLoad.READY && it.inPlaylists != null } }
                assertEquals("Test Tone With Cover", s.title)
                assertEquals("Test Artist", s.artist)
                assertNull(s.badge)
                assertNotNull(s.coverUrl)
                assertTrue(s.fields.any { it.label == "Kind" && it.value == "Audio" })
                assertTrue(ItemAction.REMOVE_FROM_LIBRARY in s.actions)
                assertTrue(ItemAction.PIN in s.actions || ItemAction.UNPIN in s.actions)
                assertTrue(ItemAction.PURGE in s.actions)
                assertTrue(s.inPlaylists!!.any { it.name == playlistName }, "in the fixture playlist: ${s.inPlaylists}")
                val edit = assertNotNull(s.edit)
                assertTrue(edit.open)
                assertTrue(!edit.hasMediaType, "an audio item has no media type field")

                // Pin, then put it back.
                val wasPinned = ItemAction.UNPIN in s.actions
                vm.act(if (wasPinned) ItemAction.UNPIN else ItemAction.PIN)
                s = withTimeout(30_000) { vm.state.first { !it.working && it.notice != null && ((ItemAction.UNPIN in it.actions) != wasPinned) } }
                assertEquals(if (wasPinned) "Unpinned." else "Pinned: its media is never deleted automatically.", s.notice)
                vm.act(if (wasPinned) ItemAction.PIN else ItemAction.UNPIN)
                withTimeout(30_000) { vm.state.first { !it.working && (ItemAction.UNPIN in it.actions) == wasPinned } }

                // A field's problem from the server's rules, then a saved genre, then put back.
                val genre = edit.input.genre
                vm.setInput { it.copy(date = "2023-02-29") }
                vm.save()
                assertEquals("Check the fields marked above.", vm.state.value.edit!!.error)
                vm.setInput { it.copy(date = edit.input.date, genre = "Live Test Genre") }
                vm.save()
                s = withTimeout(30_000) { vm.state.first { it.notice == "Saved." && it.edit?.saving == false } }
                assertTrue(s.fields.any { it.label == "Genre" && it.value == "Live Test Genre" })
                vm.setInput { it.copy(genre = genre) }
                vm.save()
                s = withTimeout(30_000) { vm.state.first { it.edit?.saving == false && it.edit?.input?.genre == genre && it.notice == "Saved." } }
                assertTrue(s.fields.none { it.value == "Live Test Genre" })
            } finally {
                vm.close()
                scope.cancel()
            }
        }
        Unit
    }

    @Test
    fun anotherUsersViewHasNoEditDetailsAndAVideoHasItsMediaType() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bob = TestServer.token("B")
        ApiClient(TestServer.baseUrl, { bob }, OkHttp.create()).use { client ->
            val vm = ItemPageViewModel(itemId("movie"), SessionItemApi(client), scope, Host())
            try {
                vm.start()
                val s = withTimeout(30_000) { vm.state.first { it.load == ItemLoad.READY } }
                assertEquals("Test Movie", s.title)
                assertTrue(s.fields.any { it.label == "Kind" && it.value == "Movie" })
                assertNull(s.edit, "bob may not edit alice's item")
                assertTrue(ItemAction.PURGE !in s.actions)
                assertTrue(ItemAction.COPY_LINK in s.actions)
            } finally {
                vm.close()
            }
        }
        val alice = TestServer.token("A")
        ApiClient(TestServer.baseUrl, { alice }, OkHttp.create()).use { client ->
            val vm = ItemPageViewModel(itemId("showEpisode"), SessionItemApi(client), scope, Host())
            try {
                vm.start()
                val s = withTimeout(30_000) { vm.state.first { it.load == ItemLoad.READY } }
                val edit = assertNotNull(s.edit)
                assertEquals("show", edit.mediaType)
                assertEquals("Test Show", edit.showName)
                assertEquals("1", edit.season)
                assertEquals("2", edit.episode)
                assertTrue(s.fields.any { it.value == "Show episode: Test Show S1 E2" })
            } finally {
                vm.close()
                scope.cancel()
            }
        }
        Unit
    }
}
