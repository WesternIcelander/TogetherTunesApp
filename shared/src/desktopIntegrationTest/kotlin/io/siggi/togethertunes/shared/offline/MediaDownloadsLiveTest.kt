package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The download manager against the live test server (PLAN.md A10 "Shared download manager"): a fixture song's
 * `audio.m4a` fetched with the bearer and Range requests into the real file system's sparse partial file, equal to
 * the file served whole; and a version that doesn't exist (`404 file_not_found`) stopping as gone, since the item has
 * no newer one.
 */
class MediaDownloadsLiveTest {
    @Test
    fun downloadsAFixtureSongAndStopsOnAMissingVersion() = runBlocking {
        val token = TestServer.token("A")
        val dir = Files.createTempDirectory("downloads-live").toString()
        val databases = OfflineDatabases("$dir/db", JdbcOfflineDriverFactory())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        ApiClient(TestServer.baseUrl, BearerTokenSource { token }).use { api ->
            val index = databases.open("live", "alice")
            val files = platformMediaFileSystem()
            val store = MediaStore(files, "$dir/pinned", "$dir/cache", index)
            val manager = MediaDownloads(store, index, ServerMediaDownloadSource(api, index), FixedNetworkMonitor(), scope, playingRequestBytes = 64L * 1024)
            try {
                val song = api.items("/api/library", LibraryEntry.serializer(), 200).toList()
                    .map { it.item }
                    .first { it.status == ItemStatus.READY && it.kind == ItemKind.AUDIO && it.mediaVersion > 0 }
                val ref = MediaRef(song.id, song.mediaVersion, "audio.m4a")
                // The whole file, served in one answer, to compare with.
                val whole = api.getMedia(ServerMediaDownloadSource.mediaPath(ref)) { r ->
                    assertEquals(200, r.status)
                    assertTrue(r.header("ETag")!!.startsWith("\""), "a strong ETag")
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = r.read(buf, 0, buf.size)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                manager.start()
                val done = kotlinx.coroutines.withTimeoutOrNull(60_000) {
                    val first = async(start = CoroutineStart.UNDISPATCHED) { manager.events.first { it.ref == ref } }
                    manager.enqueue(ref, DownloadPriority.PLAYING)
                    first.await()
                }
                assertTrue(done is DownloadEvent.Completed, "$done ${manager.state.value}")
                assertContentEquals(whole, files.readBytes((done as DownloadEvent.Completed).file.path))
                assertEquals(whole.size.toLong(), index.mediaFile(ref.itemId, ref.mediaVersion, "audio.m4a")!!.size)

                val missing = MediaRef(song.id, song.mediaVersion + 1000, "audio.m4a")
                val gone = withTimeout(60_000) {
                    val first = async(start = CoroutineStart.UNDISPATCHED) { manager.events.first { it.ref == missing } }
                    manager.enqueue(missing, DownloadPriority.OFFLINE)
                    first.await()
                }
                assertEquals(DownloadEvent.Failed(missing, DownloadPhase.GONE, null), gone)
                assertTrue(index.downloadJobs().isEmpty())
            } finally {
                manager.close()
                scope.cancel()
                index.close()
            }
        }
    }
}
