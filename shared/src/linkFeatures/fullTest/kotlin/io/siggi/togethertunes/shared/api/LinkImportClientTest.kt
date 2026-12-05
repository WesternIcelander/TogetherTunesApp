package io.siggi.togethertunes.shared.api

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinkImportClientTest {
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json; charset=utf-8")
    private val ndjsonHeaders = headersOf(HttpHeaders.ContentType, "application/x-ndjson; charset=utf-8")

    private fun client(
        token: String? = "tok123",
        base: String = "https://tt.example/",
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): Pair<ApiClient, MutableList<HttpRequestData>> {
        val requests = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            requests += request
            handler(request)
        }
        return ApiClient(base, { token }, engine) to requests
    }

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK, extra: Map<String, String> = emptyMap()) =
        respond(text, status, headersOf(*(mapOf(HttpHeaders.ContentType to "application/json; charset=utf-8") + extra).map { it.key to listOf(it.value) }.toTypedArray()))

    private fun MockRequestHandleScope.error(status: Int, code: String, message: String, more: String = "", retryAfter: String? = null) =
        json("""{"error":{"code":"$code","message":"$message"$more}}""", HttpStatusCode.fromValue(status),
            if (retryAfter != null) mapOf(HttpHeaders.RetryAfter to retryAfter) else emptyMap())

    @Serializable
    data class Thing(val name: String)

    // ---- Base URL and token ----

    // ---- POST /api/imports/youtube ----

    private val importRequest = YoutubeImportRequest(url = "https://example.com/watch?v=abc", addToLibrary = true, mediaType = MediaType.MUSIC_VIDEO)

    @Test
    fun importStreamsStagesThenResult() = runTest {
        val (api, requests) = client {
            respond(
                """{"type":"progress","stage":"contacting","text":"Contacting…"}
                  |{"type":"progress","stage":"page","text":"Reading the video page…"}
                  |
                  |{"type":"something_new","x":1}
                  |{"type":"result","itemId":"i7","cached":false,"status":"pending"}
                  |""".trimMargin(),
                HttpStatusCode.OK, ndjsonHeaders,
            )
        }
        val events = api.importYoutube(importRequest).toList()
        assertEquals(
            listOf<YoutubeImportEvent>(
                YoutubeImportEvent.Progress("contacting", "Contacting…"),
                YoutubeImportEvent.Progress("page", "Reading the video page…"),
            ),
            events.dropLast(1),
        )
        val result = assertIs<YoutubeImportEvent.Result>(events.last()).result
        assertEquals("i7", result.itemId)
        assertFalse(result.cached)
        assertEquals("pending", result.status)

        val r = requests.single()
        assertEquals("https://tt.example/api/imports/youtube", r.url.toString())
        assertEquals(HttpMethod.Post, r.method)
        assertEquals("application/x-ndjson", r.headers[HttpHeaders.Accept])
        assertEquals("Bearer tok123", r.headers[HttpHeaders.Authorization])
        val sent = Json.parseToJsonElement(r.body.toByteArray().decodeToString()).jsonObject
        assertEquals(setOf("url", "addToLibrary", "mediaType"), sent.keys)
        assertEquals("music_video", sent.getValue("mediaType").jsonPrimitive.content)
    }

    @Test
    fun importStagesArriveAsTheyComeIn() = runTest {
        val channel = ByteChannel(autoFlush = true)
        val (api, _) = client { respond(channel, HttpStatusCode.OK, ndjsonHeaders) }
        val firstSeen = CompletableDeferred<YoutubeImportEvent>()
        val collected = async {
            val all = mutableListOf<YoutubeImportEvent>()
            api.importYoutube(importRequest).collect { all += it; firstSeen.complete(it) }
            all
        }
        channel.writeStringUtf8("""{"type":"progress","stage":"details","text":"Getting the video details…"}""" + "\n")
        assertEquals(YoutubeImportEvent.Progress("details", "Getting the video details…"), firstSeen.await())
        channel.writeStringUtf8("""{"type":"result","itemId":"i8","cached":false,"status":"processing","entry":{"id":"e1","item":{"id":"i8","kind":"video","title":"T","source":"youtube","status":"processing","mediaType":"music_video"},"addedAt":5}}""" + "\n")
        channel.flushAndClose()
        val all = collected.await()
        assertEquals(2, all.size)
        val result = assertIs<YoutubeImportEvent.Result>(all.last()).result
        assertEquals("e1", result.entry?.id)
        assertEquals("i8", result.entry?.item?.id)
    }

    @Test
    fun importPlainAnswerForKnownItem() = runTest {
        // No lookup: plain JSON at once although the stream was asked for.
        val (api, _) = client { json("""{"itemId":"i1","cached":true,"status":"ready"}""") }
        val events = api.importYoutube(importRequest).toList()
        val result = assertIs<YoutubeImportEvent.Result>(events.single()).result
        assertTrue(result.cached)
        assertEquals("ready", result.status)
    }

    @Test
    fun importPlainErrorBeforeLookup() = runTest {
        val (api, _) = client { error(507, "insufficient_storage", "The server is low on disk space; adding media is paused.") }
        val e = assertFailsWith<InsufficientStorageException> { api.importYoutube(importRequest).toList() }
        assertEquals("The server is low on disk space; adding media is paused.", e.message)
        val (api429, _) = client { error(429, "too_many_lookups", "Too many", retryAfter = "120") }
        assertEquals(120L, assertFailsWith<RateLimitedException> { api429.importYoutube(importRequest).toList() }.retryAfterSeconds)
    }

    @Test
    fun importStreamErrorLine() = runTest {
        val (api, _) = client {
            respond(
                """{"type":"progress","stage":"contacting","text":"Contacting…"}
                  |{"type":"error","status":422,"error":{"code":"youtube_failed","message":"Failed"},"retryAfter":540}
                  |""".trimMargin(),
                HttpStatusCode.OK, ndjsonHeaders,
            )
        }
        val seen = mutableListOf<YoutubeImportEvent>()
        val e = assertFailsWith<ApiException> { api.importYoutube(importRequest).collect { seen += it } }
        assertEquals(1, seen.size)
        assertEquals(422, e.status)
        assertEquals("youtube_failed", e.code)
        assertEquals("Failed", e.message)
        assertEquals(540L, e.retryAfterSeconds)
    }

    @Test
    fun importStreamNeedsClassification() = runTest {
        val (api, _) = client {
            respond(
                """{"type":"progress","stage":"formats","text":"Checking formats…"}
                  |{"type":"error","status":409,"error":{"code":"needs_classification","message":"Choose","itemId":"i3","suggested":{"mediaType":"music_video"}}}
                  |""".trimMargin(),
                HttpStatusCode.OK, ndjsonHeaders,
            )
        }
        val e = assertFailsWith<NeedsClassificationException> { api.importYoutube(importRequest).toList() }
        assertEquals(409, e.status)
        assertEquals("i3", e.itemId)
        assertEquals(MediaType.MUSIC_VIDEO, e.suggested?.mediaType)
    }

    @Test
    fun importStreamCutOff() = runTest {
        val (api, _) = client {
            respond("""{"type":"progress","stage":"contacting","text":"Contacting…"}""" + "\n", HttpStatusCode.OK, ndjsonHeaders)
        }
        assertFailsWith<NetworkException> { api.importYoutube(importRequest).toList() }
    }

    @Test
    fun importCollectorFailuresPassThrough() = runTest {
        val lines = """{"type":"progress","stage":"contacting","text":"Contacting…"}
            |{"type":"result","itemId":"i1","cached":false,"status":"pending"}
            |""".trimMargin()
        val (api, _) = client { respond(lines, HttpStatusCode.OK, ndjsonHeaders) }
        // The collector's own exception isn't turned into a network error, and stopping early works.
        assertFailsWith<IllegalStateException> { api.importYoutube(importRequest).collect { error("collector") } }
        assertEquals(YoutubeImportEvent.Progress("contacting", "Contacting…"), api.importYoutube(importRequest).first())
    }

    @Test
    fun importUsesCurrentToken() = runTest {
        val (api, requests) = client(token = null) { error(401, "not_authenticated", "Log in to request links like this") }
        assertFailsWith<NotAuthenticatedException> { api.importYoutube(importRequest).toList() }
        assertNull(requests.single().headers[HttpHeaders.Authorization])
    }
}
