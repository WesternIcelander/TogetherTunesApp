package io.siggi.togethertunes.shared.offline

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writer
import io.ktor.utils.io.writeFully
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.NotAuthenticatedException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.ApiAnswerObserver
import io.siggi.togethertunes.shared.api.model.ItemStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The download manager's server side ([ServerMediaDownloadSource], [ApiClient.getMedia]) on a MockEngine: the path
 * `/media/{id}/v/{N}/<file>` with the bearer header and `Range` (never a `sig`), `206` answers read as they come,
 * the server's errors (`404 file_not_found`, `401`), a connection cut while reading, the current version from
 * `GET /api/items/{id}`, and a whole download through the manager with real dispatchers.
 */
class ServerMediaDownloadSourceTest {
    private val opened = ArrayList<OfflineStore>()

    @AfterTest
    fun closeAll() = opened.forEach { it.close() }

    private val file = ByteArray(300_000) { (it * 7 + 1).toByte() }
    private val seen = ArrayList<HttpRequestData>()
    private val statuses = ArrayList<Int>()
    private var cut = false

    private fun api(): ApiClient = ApiClient(
        "https://tt.example",
        { "token" },
        MockEngine { request ->
            seen += request
            val path = request.url.encodedPath
            when {
                path == "/media/song/v/2/audio.m4a" -> {
                    val range = request.headers[HttpHeaders.Range]!!
                    val m = Regex("bytes=(\\d+)-(\\d*)").matchEntire(range)!!
                    val from = m.groupValues[1].toInt()
                    val to = m.groupValues[2].toIntOrNull()?.coerceAtMost(file.size - 1) ?: (file.size - 1)
                    val body = file.copyOfRange(from, to + 1)
                    val headers = headersOf(
                        HttpHeaders.ContentRange to listOf("bytes $from-$to/${file.size}"),
                        HttpHeaders.ETag to listOf("\"v2\""),
                        HttpHeaders.ContentLength to listOf(body.size.toString()),
                    )
                    if (cut) {
                        respond(
                            CoroutineScope(Dispatchers.Default).writer {
                                channel.writeFully(body, 0, 1000)
                                throw IllegalStateException("connection reset")
                            }.channel,
                            HttpStatusCode.PartialContent, headers,
                        )
                    } else {
                        respond(ByteReadChannel(body), HttpStatusCode.PartialContent, headers)
                    }
                }
                path == "/media/old/v/1/audio.m4a" ->
                    respond("""{"error":{"code":"file_not_found","message":"Not found."}}""", HttpStatusCode.NotFound, json)
                path == "/media/auth/v/1/audio.m4a" ->
                    respond("""{"error":{"code":"not_authenticated","message":"Sign in again."}}""", HttpStatusCode.Unauthorized, json)
                path == "/api/items/old" -> respond(
                    """{"id":"old","kind":"audio","title":"Old","source":"upload","status":"ready","mediaType":"audio","mediaVersion":3}""",
                    HttpStatusCode.OK, json,
                )
                path == "/api/items/gone" ->
                    respond("""{"error":{"code":"item_not_found","message":"Not found."}}""", HttpStatusCode.NotFound, json)
                else -> respond("", HttpStatusCode.NotFound)
            }
        },
        ApiAnswerObserver { status, _ -> statuses += status },
    )

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private suspend fun read(source: MediaDownloadSource, ref: MediaRef, from: Long, to: Long?): ByteArray =
        source.fetch(ref, from, to, false) { r ->
            assertEquals(206, r.status)
            val out = ArrayList<Byte>()
            val buf = ByteArray(4096)
            while (true) {
                val n = r.read(buf, 0, buf.size)
                if (n < 0) break
                for (i in 0 until n) out += buf[i]
            }
            out.toByteArray()
        }

    @Test
    fun fetchesTheVersionedPathWithTheBearerAndRangeNeverASignedUrl() = runTest {
        val source = ServerMediaDownloadSource(api(), null)
        val ref = MediaRef("song", 2, "audio.m4a")
        assertContentEquals(file.copyOfRange(100, 200), read(source, ref, 100, 199))
        assertContentEquals(file.copyOfRange(299_000, 300_000), read(source, ref, 299_000, null))
        assertEquals(listOf("bytes=100-199", "bytes=299000-"), seen.map { it.headers[HttpHeaders.Range] })
        assertTrue(seen.all { it.headers[HttpHeaders.Authorization] == "Bearer token" })
        assertTrue(seen.all { it.url.parameters.isEmpty() && "sig" !in it.url.toString() })
        assertEquals("/media/song/v/2/audio.m4a", ServerMediaDownloadSource.mediaPath(ref))
        assertEquals(listOf(206, 206), statuses, "the session hears every answer")
        assertNull(source.requestLimit(true), "no background session: the whole run")
    }

    @Test
    fun theServersErrorsAndACutConnectionAreThrownAsApiErrors() = runTest {
        val source = ServerMediaDownloadSource(api(), null)
        val gone = assertFailsWith<NotFoundException> { read(source, MediaRef("old", 1, "audio.m4a"), 0, null) }
        assertEquals("file_not_found", gone.code)
        assertFailsWith<NotAuthenticatedException> { read(source, MediaRef("auth", 1, "audio.m4a"), 0, null) }
        cut = true
        assertFailsWith<NetworkException> { read(source, MediaRef("song", 2, "audio.m4a"), 0, null) }
        cut = false
        // What the handler throws itself comes through as it is.
        assertFailsWith<MediaFileException> {
            source.fetch(MediaRef("song", 2, "audio.m4a"), 0, 9, false) { throw MediaFileException("disk full") }
        }
        assertEquals(ItemVersion(3, ItemStatus.READY), source.currentVersion("old"))
        assertNull(source.currentVersion("gone"))
    }

    @Test
    fun theManagerDownloadsAWholeFileFromTheServer() = runTest {
        val index = OfflineStore(testDriverFactory().open(testDatabasePath())).also { opened += it }
        val files = FakeMediaFileSystem()
        val store = MediaStore(files, "/data/media/a", "/cache/media/a", index)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ref = MediaRef("song", 2, "audio.m4a")
        val m = MediaDownloads(store, index, ServerMediaDownloadSource(api(), index), FixedNetworkMonitor(), scope)
        try {
            m.start()
            val done = withContext(Dispatchers.Default) {
                withTimeout(20_000) {
                    coroutineScope {
                    val first = async(start = CoroutineStart.UNDISPATCHED) { m.events.first() }
                    m.enqueue(ref, DownloadPriority.PLAYING)
                    first.await()
                    }
                }
            }
            assertTrue(done is DownloadEvent.Completed, "$done")
            val local = (done as DownloadEvent.Completed).file
            assertContentEquals(file, files.bytes(local.path))
            // Playing: 8 MiB requests, so this 300 kB file is one.
            assertEquals(listOf("bytes=0-${MediaDownloads.PLAYING_REQUEST_BYTES - 1}"), seen.map { it.headers[HttpHeaders.Range] })
            assertFalse(files.exists(store.mapPath(ref)))
        } finally {
            m.close()
            scope.cancel()
        }
    }
}
