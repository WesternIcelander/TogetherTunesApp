package io.siggi.togethertunes.shared.upload

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.room.RoomClient
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The chunked uploader against the live test server (plain http, so no pre-check): a file over the server's
 * 8 MiB chunk goes up in two chunks and becomes an item, a paused upload resumes from what the server has (also
 * with a new [Upload], from the remembered id), and a room upload is requested with `queue.add {uploadId}`.
 * Each test makes its own WAV with ffmpeg (a random tone, so the server never finds it already there).
 */
class UploadLiveTest {
    private val roomSlug = TestServer.manifest.getValue("room").jsonObject.getValue("slug").jsonPrimitive.content
    private val chunk = 8L * 1024 * 1024

    /** A stereo 48 kHz WAV of [seconds] with a random tone: 9.2 MB for 48 s, two chunks. */
    private fun wav(seconds: Int = 48): File {
        val dir = Files.createTempDirectory("tt-upload").toFile()
        val f = File(dir, "live-upload-${Random.nextInt(1_000_000)}.wav")
        val freq = 200 + Random.nextDouble() * 1500
        val p = ProcessBuilder("ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi",
            "-i", "sine=f=$freq:d=$seconds", "-ac", "2", "-ar", "48000", "-c:a", "pcm_s16le", f.absolutePath)
            .redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().decodeToString()
        check(p.waitFor() == 0) { "ffmpeg failed: $out" }
        f.deleteOnExit()
        dir.deleteOnExit()
        return f
    }

    private suspend fun client(user: String): ApiClient {
        val token = TestServer.token(user)
        return ApiClient(TestServer.baseUrl, { token }, OkHttp.create())
    }

    @Test
    fun aFileOverOneChunkBecomesAnItem() = runBlocking {
        val file = wav()
        assertTrue(file.length() > chunk)
        client("B").use { api ->
            val store = MemoryKeyValueStore()
            val seen = mutableListOf<UploadProgress>()
            val u = Upload(api, FileUploadSource(file), store, onProgress = { seen += it })
            assertFalse(ContentId.precheckAvailable(api.baseUrl), "the test server is plain http")
            withTimeout(120_000) { u.start() }
            assertEquals(UploadState.DONE, u.state, u.progress.value.error)
            val result = assertNotNull(u.progress.value.result)
            assertFalse(result.deduplicated)
            assertNull(result.classify)
            assertTrue(seen.any { it.state == UploadState.UPLOADING && it.sentBytes == chunk }, "the second chunk starts at 8 MiB")
            assertTrue(seen.none { it.state == UploadState.CHECKING })
            assertNull(store.get(u.key), "forgotten once done")
            // The server knows the upload as done, with its item.
            val status = api.get<UploadStatus>("/api/uploads/${u.uploadId}")
            assertEquals(file.length(), status.receivedBytes)
            assertEquals(result.itemId, status.itemId)
            // Uploaded again: the same file makes no new item (the server matches its hash on complete).
            val again = Upload(api, FileUploadSource(file), MemoryKeyValueStore())
            withTimeout(120_000) { again.start() }
            assertEquals(result.itemId, again.progress.value.result?.itemId)
            assertEquals(true, again.progress.value.result?.deduplicated)
        }
    }

    @Test
    fun aPausedUploadResumesFromWhatTheServerHas() = runBlocking {
        val file = wav()
        client("B").use { api ->
            val store = MemoryKeyValueStore()
            lateinit var first: Upload
            first = Upload(api, FileUploadSource(file), store, onProgress = { p ->
                // Pause while the second chunk is going out (the chunks report their bytes as they are sent).
                if (p.state == UploadState.UPLOADING && p.sentBytes > chunk) first.pause()
            })
            withTimeout(120_000) { first.start() }
            assertEquals(UploadState.PAUSED, first.state)
            val uploadId = assertNotNull(first.uploadId)
            val had = api.get<UploadStatus>("/api/uploads/$uploadId").receivedBytes
            assertTrue(had >= chunk && had < file.length(), "$had")

            // A new upload of the same file (the app restarted) finds the remembered id and continues.
            val seen = mutableListOf<UploadProgress>()
            val second = Upload(api, FileUploadSource(file), store, onProgress = { seen += it })
            assertTrue(second.resumable)
            withTimeout(120_000) { second.start() }
            assertEquals(UploadState.DONE, second.state, second.progress.value.error)
            assertEquals(uploadId, second.uploadId)
            assertEquals(had, seen.first { it.state == UploadState.UPLOADING }.sentBytes, "continued where the server was")
            assertFalse(second.resumable)
        }
    }

    @Test
    fun aRoomUploadIsRequestedByItsUploadId() = runBlocking {
        val file = wav(seconds = 5)
        val token = TestServer.token("B")
        val room = RoomClient(TestServer.baseUrl, roomSlug, "listen", "uploadLive1", BearerTokenSource { token })
        try {
            room.connect()
            withTimeout(15_000) { room.connected.first { it } }
            client("B").use { api ->
                val u = Upload(api, FileUploadSource(file), MemoryKeyValueStore())
                var ack: JsonObject? = null
                val outcome = withTimeout(120_000) {
                    requestUpload(u, roomSlug) { msg -> room.request(msg).also { ack = it } }
                }
                assertEquals(UploadState.DONE, u.state, u.progress.value.error)
                assertTrue(outcome == QueueOutcome.ADDED || outcome == QueueOutcome.SUGGESTED, "$outcome")
                assertEquals(u.progress.value.result?.itemId, ack?.get("itemId")?.jsonPrimitive?.content)
                assertFalse(u.addToLibrary)
            }
        } finally {
            room.close()
        }
    }
}
