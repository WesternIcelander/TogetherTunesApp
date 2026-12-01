package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Play while downloading against the live test server (PLAN.md A10): a fixture song's `audio.m4a` read through the
 * range reader as a player reads it (the moov at the front, then the middle, then all of it) equals the file served
 * whole, and the cached copy is complete afterwards.
 */
class MediaReaderLiveTest {
    @Test
    fun readsAFixtureSongThroughTheRangeReader() = runBlocking {
        val token = TestServer.token("A")
        val dir = Files.createTempDirectory("reader-live").toString()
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
                val whole = api.getMedia(ServerMediaDownloadSource.mediaPath(ref)) { r ->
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
                withTimeout(60_000) {
                    val reader = manager.openReader(ref)
                    try {
                        suspend fun readFully(offset: Long, n: Int): ByteArray {
                            val out = ByteArray(n)
                            var done = 0
                            while (done < n) {
                                val k = reader.read(offset + done, out, done, n - done)
                                if (k < 0) break
                                done += k
                            }
                            assertEquals(n, done)
                            return out
                        }
                        val head = minOf(4096, whole.size)
                        assertContentEquals(whole.copyOfRange(0, head), readFully(0, head))
                        assertEquals(whole.size.toLong(), reader.length())
                        assertTrue(reader.contentType.startsWith("audio/"), reader.contentType)
                        val mid = whole.size / 2
                        val n = minOf(8192, whole.size - mid)
                        assertContentEquals(whole.copyOfRange(mid, mid + n), readFully(mid.toLong(), n))
                        assertContentEquals(whole, readFully(0, whole.size))
                        assertEquals(-1, reader.read(whole.size.toLong(), ByteArray(10)))
                        // The background download completes the cached copy.
                        while (withContext(manager.storeDispatcher) { store.local(ref) } == null) delay(50)
                    } finally {
                        reader.close()
                    }
                }
                val local = withContext(manager.storeDispatcher) { store.local(ref) }
                assertTrue(local != null, "the cached copy is complete")
                assertContentEquals(whole, files.readBytes(local.path))
            } finally {
                manager.close()
                scope.cancel()
                index.close()
            }
        }
    }
}
