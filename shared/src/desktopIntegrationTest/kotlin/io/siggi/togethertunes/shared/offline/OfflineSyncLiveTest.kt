package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The offline sync against the live test server (`apps.md` "Offline sync"): the first sync stores the whole library
 * and every playlist at the server's versions; a second sync asks the library's changes and gets `304` for the list;
 * a new playlist is fetched alone, and once deleted it leaves the offline database.
 */
class OfflineSyncLiveTest {
    @Test
    fun syncsTheLibraryAndPlaylistsOfTheLiveServer() = runBlocking {
        val token = TestServer.token("A")
        val dir = Files.createTempDirectory("offline-live").toString()
        val databases = OfflineDatabases(dir, JdbcOfflineDriverFactory())
        ApiClient(TestServer.baseUrl, BearerTokenSource { token }).use { api ->
            val store = databases.open("live", "alice")
            try {
                val sync = OfflineSync(api, store)
                val first = sync.sync()
                assertTrue(first.libraryFull) // since=0
                val me = api.get<Me>("/api/me")
                assertEquals(me.libraryVersion, store.libraryVersion)
                val library = api.items("/api/library", LibraryEntry.serializer(), 200).toList()
                assertEquals(library.map { it.item.id }.toSet(), store.libraryEntries().map { it.item.id }.toSet())
                assertEquals(library.associate { it.item.id to it.item.mediaVersion }, store.libraryEntries().associate { it.item.id to it.item.mediaVersion })
                val listed = api.get<CursorPage<Playlist>>("/api/playlists?limit=200").items
                assertEquals(listed.map { it.id }, store.playlists().map { it.playlist.id })
                for (p in listed) {
                    val stored = store.playlist(p.id)!!
                    assertFalse(stored.entriesOutdated, p.name)
                    assertEquals(p.entryCount, store.playlistEntries(p.id).size, p.name)
                    assertTrue(stored.entriesEtag!!.startsWith("\"p"), stored.entriesEtag)
                }
                assertTrue(store.settings!!.containsKey("theme"))

                // Nothing changed: the changes come back empty and the list answers 304.
                val second = sync.sync()
                assertFalse(second.libraryFull)
                assertTrue(second.playlistListNotModified)
                assertTrue(second.playlistsFetched.isEmpty())

                // A new playlist with a song: only it is fetched.
                val created = api.post<JsonObject, Playlist>("/api/playlists", buildJsonObject { put("name", "Offline sync live test") })
                api.post<JsonObject, JsonObject>(
                    "/api/playlists/${created.id}/entries",
                    JsonObject(mapOf("itemIds" to JsonArray(listOf(JsonPrimitive(library.first().item.id))))),
                )
                val third = sync.sync()
                assertFalse(third.playlistListNotModified)
                assertEquals(listOf(created.id), third.playlistsFetched)
                assertEquals(listOf(library.first().item.id), store.playlistEntries(created.id).map { it.item.id })

                // Deleted on the server: gone here too.
                api.delete("/api/playlists/${created.id}")
                sync.sync()
                assertNull(store.playlist(created.id))
            } finally {
                store.close()
                databases.delete("live", "alice")
            }
        }
    }
}
