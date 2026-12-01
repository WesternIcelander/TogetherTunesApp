package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Available offline" against the live test server (PLAN.md A10): alice's playlists synced, the first one with entries
 * made available offline, and every ready item's `audio.m4a` downloaded into the pinned store on the real file system;
 * switched off again, the files go back to the cache.
 */
class OfflinePlaylistsLiveTest {
    @Test
    fun aSyncedPlaylistIsDownloadedIntoThePinnedStore() = runBlocking {
        val token = TestServer.token("A")
        val dir = Files.createTempDirectory("offline-playlists-live").toString()
        val databases = OfflineDatabases("$dir/db", JdbcOfflineDriverFactory())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        ApiClient(TestServer.baseUrl, BearerTokenSource { token }).use { api ->
            val index = databases.open("live", "alice")
            val store = MediaStore(platformMediaFileSystem(), "$dir/pinned", "$dir/cache", index)
            val net = FixedNetworkMonitor()
            val downloads = MediaDownloads(store, index, ServerMediaDownloadSource(api, index), net, scope)
            val offline = OfflinePlaylists(store, index, downloads, net, scope)
            try {
                OfflineSync(api, index).sync()
                val playlist = index.playlists().map { it.playlist }.first { index.playlistEntries(it.id).any { e -> e.item.status == "ready" } }
                val ready = index.playlistEntries(playlist.id).map { it.item }.filter { it.status == "ready" }.distinctBy { it.id }
                downloads.start()
                offline.start()
                offline.setAvailableOffline(playlist.id, on = true)
                val done = withTimeoutOrNull(120_000) {
                    offline.state.first { st -> st.playlists[playlist.id]?.let { it.items > 0 && it.done } == true }
                }
                assertNotNull(done, "${offline.state.value.playlists} ${downloads.state.value}")
                for (item in ready) {
                    val local = store.local(MediaRef(item.id, item.mediaVersion, "audio.m4a"))
                    assertEquals(MediaStoreKind.PINNED, local?.store, "${item.title}: ${done.items[item.id]}")
                    assertEquals(OfflineItemState.AVAILABLE, done.items[item.id]?.state)
                }
                assertEquals(ready.size, done.playlists.getValue(playlist.id).available)

                offline.setAvailableOffline(playlist.id, on = false)
                withTimeoutOrNull(30_000) { offline.state.first { it.playlists.isEmpty() } }
                for (item in ready) {
                    assertEquals(MediaStoreKind.CACHE, store.local(MediaRef(item.id, item.mediaVersion, "audio.m4a"))?.store)
                }
                assertTrue(index.pinnedItems().isEmpty())
            } finally {
                offline.close()
                downloads.close()
                scope.cancel()
                index.close()
            }
        }
    }
}
