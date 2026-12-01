package io.siggi.togethertunes.shared.upload

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.viewmodel.MediaTypeChoice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The chunked uploader against a fake server (the web's `uploads.ts` behaviour): pre-check, chunks with
 * `Content-Range` and the server's chunk size, retries with their waits, resuming from the remembered id,
 * `complete` with the type, cancel and pause, and room uploads.
 */
class UploadTest {
    private val file = ByteArray(10) { it.toByte() }
    private val source = ByteArrayUploadSource("song.m4a", file, lastModified = 1234)
    private val key = "tt.upload.10:1234:song.m4a"
    private val day = 24L * 3600 * 1000

    /** A fake upload server: one upload, `chunkSize` 4, with switches for the failures a test wants. */
    private inner class FakeServer(val scope: TestScope) {
        val requests = mutableListOf<Pair<HttpRequestData, String>>()
        var received = 0L
        var chunkSize = 4L
        var known = true
        var statusSize = 10L
        /** Answers to give to PUTs before the real one, in order (status, code). */
        val putFailures = ArrayDeque<Pair<Int, String>>()
        /** Times (virtual ms) of every PUT. */
        val putTimes = mutableListOf<Long>()
        var startAnswer: (MockRequestHandleScope.() -> HttpResponseData)? = null
        var completeAnswer: (MockRequestHandleScope.() -> HttpResponseData)? = null
        var onPut: (() -> Unit)? = null

        fun client(base: String = "http://tt.example") = ApiClient(base, { "tok" }, MockEngine { r ->
            val body = r.body.toByteArray()
            requests += r to body.decodeToString()
            handle(r, body)
        })

        private fun MockRequestHandleScope.handle(r: HttpRequestData, body: ByteArray): HttpResponseData {
            val path = r.url.encodedPath
            return when {
                r.method == HttpMethod.Post && path == "/api/uploads" ->
                    startAnswer?.invoke(this) ?: json("""{"uploadId":"up1","chunkSize":$chunkSize,"size":10}""", HttpStatusCode.Created)
                r.method == HttpMethod.Get && path == "/api/uploads/up1" ->
                    if (known) json("""{"receivedBytes":$received,"size":$statusSize}""") else error(404, "upload_not_found")
                r.method == HttpMethod.Put && path == "/api/uploads/up1" -> {
                    putTimes += scope.testScheduler.currentTime
                    onPut?.invoke()
                    val fail = putFailures.removeFirstOrNull()
                    if (fail != null) return error(fail.first, fail.second)
                    val range = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(r.headers[HttpHeaders.ContentRange]!!)!!
                    val start = range.groupValues[1].toLong()
                    val end = range.groupValues[2].toLong() + 1
                    assertEquals(end - start, body.size.toLong())
                    assertTrue(body.contentEquals(file.copyOfRange(start.toInt(), end.toInt())))
                    if (start > received) return error(409, "upload_offset_mismatch")
                    received = maxOf(received, end)
                    json("""{"receivedBytes":$received,"size":10}""")
                }
                r.method == HttpMethod.Post && path == "/api/uploads/up1/complete" ->
                    completeAnswer?.invoke(this) ?: json("""{"itemId":"item1","deduplicated":false}""")
                else -> error(500, "unexpected ${r.method.value} $path")
            }
        }

        fun puts() = requests.filter { it.first.method == HttpMethod.Put }.map { it.first.headers[HttpHeaders.ContentRange] }
        fun body(method: HttpMethod, path: String): JsonObject =
            Json.parseToJsonElement(requests.last { it.first.method == method && it.first.url.encodedPath == path }.second).jsonObject
        fun count(method: HttpMethod, path: String) = requests.count { it.first.method == method && it.first.url.encodedPath == path }
    }

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun MockRequestHandleScope.error(status: Int, code: String, more: String = "") =
        json("""{"error":{"code":"$code","message":"msg $code"$more}}""", HttpStatusCode.fromValue(status))

    private fun upload(server: FakeServer, store: MemoryKeyValueStore, base: String = "http://tt.example",
                       states: MutableList<UploadProgress>? = null, now: Long = 100 * day) =
        Upload(server.client(base), source, store, onProgress = { states?.add(it) }, now = { now })

    @Test
    fun sendsTheChunksAtTheServersSizeAndCompletes() = runTest {
        val server = FakeServer(this)
        val store = MemoryKeyValueStore()
        val states = mutableListOf<UploadProgress>()
        val u = upload(server, store, states = states)
        var storedWhileSending: String? = null
        server.onPut = { storedWhileSending = store.get(key) }
        u.start()
        assertEquals(UploadState.DONE, u.state)
        assertEquals(UploadResult("item1", false), u.progress.value.result)
        assertEquals("up1", u.uploadId)
        // plain http: no pre-check
        val start = server.body(HttpMethod.Post, "/api/uploads")
        assertEquals("song.m4a", start["filename"]!!.jsonPrimitive.content)
        assertEquals(10, start["size"]!!.jsonPrimitive.int)
        assertTrue(start["addToLibrary"]!!.jsonPrimitive.boolean)
        assertNull(start["contentId"])
        assertNull(start["roomId"])
        assertEquals(listOf("bytes 0-3/10", "bytes 4-7/10", "bytes 8-9/10"), server.puts())
        assertEquals(JsonObject(mapOf("addToLibrary" to kotlinx.serialization.json.JsonPrimitive(true))),
            server.body(HttpMethod.Post, "/api/uploads/up1/complete"))
        // remembered while sending, forgotten once done
        assertEquals("up1", Json.parseToJsonElement(storedWhileSending!!).jsonObject["uploadId"]!!.jsonPrimitive.content)
        assertNull(store.get(key))
        assertFalse(u.resumable)
        assertEquals(UploadState.STARTING, states.first().state)
        assertTrue(states.any { it.state == UploadState.UPLOADING })
        assertEquals(UploadState.PROCESSING, states[states.size - 2].state)
        assertEquals(UploadProgress(UploadState.DONE, 10, 10, result = UploadResult("item1", false)), states.last())
        assertTrue(states.none { it.state == UploadState.CHECKING })
    }

    @Test
    fun theDefaultChunkIs8MiBWhenTheServerSaysNone() = runTest {
        val server = FakeServer(this)
        server.chunkSize = 0
        upload(server, MemoryKeyValueStore()).start()
        assertEquals(listOf("bytes 0-9/10"), server.puts())
        assertEquals(8L * 1024 * 1024, Upload.DEFAULT_CHUNK_BYTES)
    }

    @Test
    fun anHttpsServerGetsTheContentIdAndADuplicateSendsNoBytes() = runTest {
        val server = FakeServer(this)
        server.startAnswer = { json("""{"uploadId":"up1","chunkSize":4,"size":10,"deduplicated":true,"itemId":"old","status":"ready"}""") }
        val states = mutableListOf<UploadProgress>()
        val u = upload(server, MemoryKeyValueStore(), base = "https://tt.example", states = states)
        u.start()
        val id = server.body(HttpMethod.Post, "/api/uploads")["contentId"]!!.jsonPrimitive.content
        assertEquals(ContentId.of(source), id)
        assertTrue(id.startsWith("sha256c8m:10:"))
        assertEquals(UploadResult("old", true), u.progress.value.result)
        assertEquals(emptyList(), server.puts())
        assertEquals(0, server.count(HttpMethod.Post, "/api/uploads/up1/complete"))
        assertEquals(listOf(0.0, 1.0), states.filter { it.state == UploadState.CHECKING }.map { it.checked })
        assertEquals(10, u.progress.value.sentBytes)
    }

    @Test
    fun aDuplicateUncategorizedVideoAsksForItsType() = runTest {
        val server = FakeServer(this)
        server.startAnswer = {
            error(409, "needs_classification", ""","itemId":"vid","uploadId":"up9","suggested":{"mediaType":"movie"}""")
        }
        val u = upload(server, MemoryKeyValueStore(), base = "https://tt.example")
        u.start()
        assertEquals(UploadState.DONE, u.state)
        val r = u.progress.value.result!!
        assertEquals("vid", r.itemId)
        assertTrue(r.deduplicated)
        assertEquals("movie", r.classify?.suggested?.mediaType)
        assertEquals("up9", u.uploadId)
    }

    @Test
    fun completeCarriesTheTypeAskedForMeanwhile() = runTest {
        val server = FakeServer(this)
        val answer = CompletableDeferred<UploadCompleteFields?>()
        val u = upload(server, MemoryKeyValueStore())
        u.beforeComplete = { answer.await() }
        val job = launch { u.start() }
        u.progress.first { it.state == UploadState.PROCESSING }
        testScheduler.advanceUntilIdle()
        assertEquals(UploadState.PROCESSING, u.state, "every byte sent, waiting for the answer")
        assertEquals(3, server.puts().size)
        assertEquals(0, server.count(HttpMethod.Post, "/api/uploads/up1/complete"))
        answer.complete(UploadCompleteFields(MediaTypeChoice(MediaType.SHOW, ShowInfo("Show", 1, 2)), title = "Pilot"))
        job.join()
        val body = server.body(HttpMethod.Post, "/api/uploads/up1/complete")
        assertEquals("show", body["mediaType"]!!.jsonPrimitive.content)
        assertEquals(buildJsonObject { put("name", "Show"); put("season", 1); put("episode", 2) }, body["show"])
        assertEquals("Pilot", body["title"]!!.jsonPrimitive.content)
        assertTrue(body["addToLibrary"]!!.jsonPrimitive.boolean)
        assertEquals(UploadState.DONE, u.state)
    }

    @Test
    fun noAnswerToTheTypeQuestionCancels() = runTest {
        val server = FakeServer(this)
        val store = MemoryKeyValueStore()
        val u = upload(server, store)
        u.beforeComplete = { null }
        u.start()
        assertEquals(UploadState.FAILED, u.state)
        assertEquals("Cancelled", u.progress.value.error)
        assertEquals(0, server.count(HttpMethod.Post, "/api/uploads/up1/complete"))
        assertNull(store.get(key))
        u.start()
        assertEquals(UploadState.FAILED, u.state, "a cancelled upload doesn't start again")
    }

    @Test
    fun completeAskingForATypeIsAResultToClassify() = runTest {
        val server = FakeServer(this)
        server.completeAnswer = { error(409, "needs_classification", ""","itemId":"vid"""") }
        val u = upload(server, MemoryKeyValueStore())
        u.start()
        assertEquals(UploadResult("vid", false, UploadClassify("vid", null)), u.progress.value.result)
    }

    @Test
    fun serverAndNetworkErrorsAreRetriedAfter1_2_5_10_30_30Seconds() = runTest {
        val server = FakeServer(this)
        repeat(6) { server.putFailures += 503 to "unavailable" }
        val states = mutableListOf<UploadProgress>()
        val u = upload(server, MemoryKeyValueStore(), states = states)
        u.start()
        assertEquals(UploadState.DONE, u.state)
        val first = server.putTimes.first()
        assertEquals(listOf(0L, 1000, 3000, 8000, 18000, 48000, 78000), server.putTimes.take(7).map { it - first })
        assertEquals(listOf("msg unavailable; retrying in 1 s", "msg unavailable; retrying in 2 s"),
            states.filter { it.state == UploadState.RETRYING }.take(2).map { it.error })
        assertEquals(listOf("bytes 0-3/10", "bytes 4-7/10", "bytes 8-9/10"), server.puts().drop(6))
    }

    @Test
    fun whatIsRetried() {
        fun e(status: Int) = io.siggi.togethertunes.shared.api.ApiException.of(status, null, null)
        assertTrue(Upload.retryable(io.siggi.togethertunes.shared.api.NetworkException()))
        assertTrue(Upload.retryable(e(408)))
        assertTrue(Upload.retryable(e(500)))
        assertTrue(Upload.retryable(e(502)))
        assertFalse(Upload.retryable(e(507)), "low disk space waits for an admin")
        assertFalse(Upload.retryable(e(413)))
        assertFalse(Upload.retryable(e(422)))
        assertFalse(Upload.retryable(e(403)))
        assertFalse(Upload.retryable(IllegalStateException()))
    }

    @Test
    fun aRefusedFileIsForgottenButLowDiskSpaceAndSignInKeepIt() = runTest {
        for ((status, kept) in listOf(422 to false, 507 to true, 403 to true, 401 to true)) {
            val server = FakeServer(this)
            server.putFailures += status to "refused"
            val store = MemoryKeyValueStore()
            val u = upload(server, store)
            u.start()
            assertEquals(UploadState.FAILED, u.state, "$status")
            assertEquals("msg refused", u.progress.value.error)
            assertEquals(kept, store.get(key) != null, "$status kept")
            assertEquals(1, server.putTimes.size, "$status is not retried")
        }
    }

    @Test
    fun resumesFromWhatTheServerHas() = runTest {
        val server = FakeServer(this)
        server.received = 6
        val store = MemoryKeyValueStore(mapOf(key to """{"uploadId":"up1","savedAt":${100 * day - 6 * day}}"""))
        val u = upload(server, store)
        assertTrue(u.resumable)
        u.start()
        assertEquals(0, server.count(HttpMethod.Post, "/api/uploads"))
        assertEquals(1, server.count(HttpMethod.Get, "/api/uploads/up1"))
        assertEquals(listOf("bytes 6-9/10"), server.puts(), "the default 8 MiB chunk: the server's size came with the start")
        assertEquals(UploadState.DONE, u.state)
    }

    @Test
    fun aRememberedUploadOlderThan7DaysIsForgotten() = runTest {
        val server = FakeServer(this)
        val store = MemoryKeyValueStore(mapOf(key to """{"uploadId":"up1","savedAt":${100 * day - 7 * day}}"""))
        val u = upload(server, store)
        assertFalse(u.resumable)
        assertNull(store.get(key))
        u.start()
        assertEquals(1, server.count(HttpMethod.Post, "/api/uploads"))
        assertEquals(0, server.count(HttpMethod.Get, "/api/uploads/up1"))
    }

    @Test
    fun anUploadTheServerLostOrOfAnotherSizeStartsOver() = runTest {
        for (lost in listOf(true, false)) {
            val server = FakeServer(this)
            if (lost) server.known = false else server.statusSize = 11
            val store = MemoryKeyValueStore(mapOf(key to """{"uploadId":"up1","savedAt":${100 * day}}"""))
            val u = upload(server, store)
            u.start()
            assertEquals(1, server.count(HttpMethod.Get, "/api/uploads/up1"), "lost=$lost")
            assertEquals(1, server.count(HttpMethod.Post, "/api/uploads"), "lost=$lost")
            assertEquals(UploadState.DONE, u.state)
        }
    }

    @Test
    fun anOffsetMismatchAsksWhereTheServerIs() = runTest {
        val server = FakeServer(this)
        server.putFailures += 409 to "upload_offset_mismatch"
        server.onPut = { if (server.putTimes.size == 1) server.received = 4 }
        val u = upload(server, MemoryKeyValueStore())
        u.start()
        assertEquals(listOf("bytes 0-3/10", "bytes 4-7/10", "bytes 8-9/10"), server.puts())
        assertEquals(1, server.count(HttpMethod.Get, "/api/uploads/up1"))
        assertEquals(UploadState.DONE, u.state)
    }

    @Test
    fun pauseStopsAndStartContinues() = runTest {
        val server = FakeServer(this)
        server.putFailures += 500 to "oops"
        val store = MemoryKeyValueStore()
        val u = upload(server, store)
        val job = launch { u.start() }
        u.progress.first { it.state == UploadState.RETRYING }
        u.pause()
        job.join()
        assertEquals(UploadState.PAUSED, u.state)
        assertNotNull(store.get(key), "still resumable")
        u.start()
        assertEquals(UploadState.DONE, u.state)
        assertEquals(1, server.count(HttpMethod.Get, "/api/uploads/up1"), "asked the server where it was")
    }

    @Test
    fun roomUploadsAreRequestsQueuedByUploadId() = runTest {
        val server = FakeServer(this)
        val sent = mutableListOf<JsonObject>()
        val u = upload(server, MemoryKeyValueStore())
        val outcome = requestUpload(u, "testroom") { msg ->
            sent += msg
            buildJsonObject { put("type", "ack"); put("state", "suggested") }
        }
        assertEquals(QueueOutcome.SUGGESTED, outcome)
        val start = server.body(HttpMethod.Post, "/api/uploads")
        assertEquals("testroom", start["roomId"]!!.jsonPrimitive.content)
        assertFalse(start["addToLibrary"]!!.jsonPrimitive.boolean)
        assertFalse(server.body(HttpMethod.Post, "/api/uploads/up1/complete")["addToLibrary"]!!.jsonPrimitive.boolean)
        assertEquals(listOf(buildJsonObject { put("type", "queue.add"); put("uploadId", "up1") }), sent)
    }

    @Test
    fun aRoomUploadTheServerRefusesIsNotRequested() = runTest {
        val server = FakeServer(this)
        server.startAnswer = { error(403, "upload_requests_off") }
        val u = upload(server, MemoryKeyValueStore())
        var asked = false
        assertNull(requestUpload(u, "testroom") { asked = true; JsonObject(emptyMap()) })
        assertFalse(asked)
        assertEquals("msg upload_requests_off", u.progress.value.error)
    }

    /** A transport (iOS: the background session) that answers the chunks itself, like the server would. */
    private class FakeTransport(private val file: ByteArray) : UploadTransport {
        val calls = mutableListOf<Pair<String, Map<String, String>>>()
        var received = 0L
        val failures = ArrayDeque<TransportAnswer>()
        var noAnswer = 0

        override suspend fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray, onSent: (Long) -> Unit): TransportAnswer {
            calls += "$method $url" to headers
            if (noAnswer > 0) {
                noAnswer--
                throw IllegalStateException("The network connection was lost.")
            }
            failures.removeFirstOrNull()?.let { return it }
            val range = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(headers["Content-Range"]!!)!!
            val start = range.groupValues[1].toLong()
            assertTrue(body.contentEquals(file.copyOfRange(start.toInt(), start.toInt() + body.size)))
            onSent(body.size.toLong())
            received = start + body.size
            return TransportAnswer(200, """{"receivedBytes":$received,"size":${file.size}}""")
        }
    }

    @Test
    fun chunksGoThroughTheTransportWithTheSameHeadersAndErrors() = runTest {
        val server = FakeServer(this)
        val transport = FakeTransport(file)
        transport.failures += TransportAnswer(503, """{"error":{"code":"unavailable","message":"busy"}}""", "7")
        transport.noAnswer = 0
        val states = mutableListOf<UploadProgress>()
        val u = Upload(server.client(), source, MemoryKeyValueStore(), onProgress = { states += it }, now = { 100 * day }, transport = transport)
        u.start()
        assertEquals(UploadState.DONE, u.state)
        // the API client's own connection sent no chunk
        assertEquals(0, server.count(HttpMethod.Put, "/api/uploads/up1"))
        assertEquals(1, server.count(HttpMethod.Post, "/api/uploads/up1/complete"))
        val (first, headers) = transport.calls.first()
        assertEquals("PUT http://tt.example/api/uploads/up1", first)
        assertEquals("Bearer tok", headers["Authorization"])
        assertEquals("application/octet-stream", headers["Content-Type"])
        assertEquals("bytes 0-3/10", headers["Content-Range"])
        // the 503 was retried after 1 s like any server error; then every chunk went through the transport
        assertEquals(listOf("bytes 0-3/10", "bytes 0-3/10", "bytes 4-7/10", "bytes 8-9/10"), transport.calls.map { it.second["Content-Range"] })
        assertTrue(states.any { it.state == UploadState.RETRYING && it.error == "busy; retrying in 1 s" })
        assertTrue(states.any { it.state == UploadState.UPLOADING && it.sentBytes == 4L })
    }

    @Test
    fun aTransportWithoutAnAnswerIsANetworkErrorAndRetried() = runTest {
        val server = FakeServer(this)
        val transport = FakeTransport(file)
        transport.noAnswer = 1
        val states = mutableListOf<UploadProgress>()
        val u = Upload(server.client(), source, MemoryKeyValueStore(), onProgress = { states += it }, now = { 100 * day }, transport = transport)
        u.start()
        assertEquals(UploadState.DONE, u.state)
        assertTrue(states.any { it.state == UploadState.RETRYING && it.error == "Could not reach the server; retrying in 1 s" })
    }
}
