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

class ApiClientTest {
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

    @Test
    fun sendsBearerTokenToTheBaseUrl() = runTest {
        val (api, requests) = client { json("""{"name":"x","extra":1}""") }
        val thing = api.get<Thing>("/api/things/1")
        assertEquals(Thing("x"), thing)
        val r = requests.single()
        assertEquals("https://tt.example/api/things/1", r.url.toString())
        assertEquals(HttpMethod.Get, r.method)
        assertEquals("Bearer tok123", r.headers[HttpHeaders.Authorization])
        assertEquals("application/json", r.headers[HttpHeaders.Accept])
    }

    @Test
    fun baseUrlWithPathAndTokenReadPerRequest() = runTest {
        var token: String? = "first"
        val requests = mutableListOf<HttpRequestData>()
        val api = ApiClient("https://host.example/tt", { token }, MockEngine { requests += it; respond("{}", HttpStatusCode.OK, jsonHeaders) })
        assertEquals("https://host.example/tt", api.baseUrl)
        api.send(HttpMethod.Post, "api/x")
        token = "second"
        api.send(HttpMethod.Post, "/api/x")
        token = null
        api.send(HttpMethod.Post, "/api/x")
        assertEquals(listOf("https://host.example/tt/api/x"), requests.map { it.url.toString() }.distinct())
        assertEquals(listOf("Bearer first", "Bearer second", null), requests.map { it.headers[HttpHeaders.Authorization] })
    }

    @Test
    fun unauthenticatedRequestHasNoToken() = runTest {
        val (api, requests) = client { json("""{"name":"server"}""") }
        api.get<Thing>("/api/server-info", authenticated = false)
        assertNull(requests.single().headers[HttpHeaders.Authorization])
    }

    @Test
    fun postSendsJsonBody() = runTest {
        val (api, requests) = client { json("""{"name":"made"}""", HttpStatusCode.Created) }
        val made = api.post<Thing, Thing>("/api/things", Thing("new"))
        assertEquals("made", made.name)
        val r = requests.single()
        assertEquals(HttpMethod.Post, r.method)
        assertEquals(ContentType.Application.Json, r.body.contentType?.withoutParameters())
        assertEquals("""{"name":"new"}""", r.body.toByteArray().decodeToString())
    }

    // ---- Errors ----

    @Test
    fun needsClassification() = runTest {
        val (api, _) = client {
            error(409, "needs_classification", "Choose what kind of video this is before adding it to a library",
                ""","itemId":"i1","suggested":{"mediaType":"show","show":{"name":"Show","season":2,"episode":5}}""")
        }
        val e = assertFailsWith<NeedsClassificationException> { api.send(HttpMethod.Put, "/api/library/i1") }
        assertEquals(409, e.status)
        assertEquals("needs_classification", e.code)
        assertEquals("i1", e.itemId)
        assertEquals(MediaType.SHOW, e.suggested?.mediaType)
        assertEquals(2, e.suggested?.show?.season)
        assertEquals(5, e.suggested?.show?.episode)
        assertNull(e.uploadId)
        assertEquals("Choose what kind of video this is before adding it to a library", e.message)
    }

    @Test
    fun needsClassificationWithUploadAndNoSuggestion() = runTest {
        val (api, _) = client { error(409, "needs_classification", "Choose", ""","itemId":"i2","uploadId":"u9"""") }
        val e = assertFailsWith<NeedsClassificationException> { api.send(HttpMethod.Post, "/api/uploads") }
        assertEquals("u9", e.uploadId)
        assertNull(e.suggested)
    }

    @Test
    fun statusesMapToTypes() = runTest {
        suspend fun fails(status: Int, code: String, retryAfter: String? = null): ApiException {
            val (api, _) = client { error(status, code, "msg $code", retryAfter = retryAfter) }
            return assertFailsWith<ApiException> { api.get<Thing>("/api/x") }
        }
        val e401 = fails(401, "not_authenticated")
        assertIs<NotAuthenticatedException>(e401)
        assertEquals("msg not_authenticated", e401.message)
        assertIs<ForbiddenException>(fails(403, "forbidden"))
        val e404 = fails(404, "item_not_found")
        assertIs<NotFoundException>(e404)
        assertEquals("item_not_found", e404.code)
        val e429 = fails(429, "rate_limited", retryAfter = "30")
        assertIs<RateLimitedException>(e429)
        assertEquals(30L, e429.retryAfterSeconds)
        val e507 = fails(507, "insufficient_storage")
        assertIs<InsufficientStorageException>(e507)
        assertEquals(507, e507.status)
        val other = fails(422, "youtube_failed", retryAfter = "600")
        assertEquals(ApiException::class, other::class)
        assertEquals(422, other.status)
        assertEquals("youtube_failed", other.code)
        assertEquals(600L, other.retryAfterSeconds)
        // A 409 that isn't needs_classification (or has no itemId) stays plain.
        assertEquals(ApiException::class, fails(409, "conflict")::class)
        assertEquals(ApiException::class, fails(409, "needs_classification")::class)
    }

    @Test
    fun errorWithoutApiBody() = runTest {
        val (api, _) = client { respond("<html>Bad gateway</html>", HttpStatusCode.BadGateway, headersOf(HttpHeaders.ContentType, "text/html")) }
        val e = assertFailsWith<ApiException> { api.get<Thing>("/api/x") }
        assertEquals(502, e.status)
        assertEquals("http_502", e.code)
        assertEquals("Bad Gateway", e.message)
        assertNull(e.error)
        val (api404, _) = client { respond("", HttpStatusCode.NotFound) }
        val e404 = assertFailsWith<NotFoundException> { api404.get<Thing>("/api/x") }
        assertEquals("http_404", e404.code)
    }

    @Test
    fun redirectsAreNotFollowed() = runTest {
        val (api, requests) = client { respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, "https://elsewhere.example/api/x")) }
        assertEquals("http_301", assertFailsWith<ApiException> { api.get<Thing>("/api/x") }.code)
        assertEquals(1, requests.size)
    }

    @Test
    fun retryAfterAsDateIsIgnored() = runTest {
        val (api, _) = client { error(429, "rate_limited", "Slow down", retryAfter = "Wed, 21 Oct 2026 07:28:00 GMT") }
        assertNull(assertFailsWith<RateLimitedException> { api.get<Thing>("/api/x") }.retryAfterSeconds)
    }

    @Test
    fun networkFailure() = runTest {
        val (api, _) = client { throw IllegalStateException("connection refused") }
        val e = assertFailsWith<NetworkException> { api.get<Thing>("/api/x") }
        assertEquals(0, e.status)
        assertEquals("network_error", e.code)
    }

    @Test
    fun unreadableSuccess() = runTest {
        val (api, _) = client { json("""{"nope":true}""") }
        val e = assertFailsWith<ApiException> { api.get<Thing>("/api/x") }
        assertEquals(ApiClient.INVALID_RESPONSE, e.code)
        assertEquals(200, e.status)
    }

    // ---- Cursor paging ----

    @Test
    fun pagePathKeepsQuery() {
        val api = ApiClient("https://tt.example", engine = MockEngine { respond("") })
        assertEquals("/api/search?q=a+b&limit=5", api.pagePath("/api/search?q=a+b", null, 5))
        assertEquals("/api/library?cursor=c%2F1%3D&limit=50", api.pagePath("/api/library", "c/1=", 50))
        assertEquals("/api/library?limit=10&cursor=x", api.pagePath("/api/library?limit=10&cursor=old", "x", null))
    }

    @Test
    fun pagesFollowCursors() = runTest {
        val (api, requests) = client { r ->
            when (r.url.parameters["cursor"]) {
                null -> json("""{"items":[{"name":"a"},{"name":"b"}],"nextCursor":"c1"}""")
                "c1" -> json("""{"items":[{"name":"c"}],"nextCursor":"c2"}""")
                else -> json("""{"items":[{"name":"d"}]}""")
            }
        }
        val pages = api.pages("/api/library?sort=title", Thing.serializer(), limit = 2).toList()
        assertEquals(3, pages.size)
        assertNull(pages.last().nextCursor)
        assertEquals(listOf(null, "c1", "c2"), requests.map { it.url.parameters["cursor"] })
        assertTrue(requests.all { it.url.parameters["limit"] == "2" && it.url.parameters["sort"] == "title" })
        assertTrue(requests.all { it.headers[HttpHeaders.Authorization] == "Bearer tok123" })

        requests.clear()
        assertEquals(listOf("a", "b", "c", "d"), api.items("/api/library", Thing.serializer()).toList().map { it.name })
    }

    @Test
    fun pagesStopOnRepeatedCursor() = runTest {
        val (api, requests) = client { json("""{"items":[{"name":"a"}],"nextCursor":"same"}""") }
        assertEquals(2, api.pages("/api/x", Thing.serializer()).toList().size)
        assertEquals(2, requests.size)
    }

    @Test
    fun singlePage() = runTest {
        val (api, requests) = client { json("""{"items":[]}""") }
        val page: CursorPage<Thing> = api.page("/api/playlists", Thing.serializer(), cursor = "abc", limit = 20)
        assertTrue(page.items.isEmpty())
        assertNull(page.nextCursor)
        assertEquals("https://tt.example/api/playlists?cursor=abc&limit=20", requests.single().url.toString())
    }

    @Test
    fun pageErrorsAreTyped() = runTest {
        val (api, _) = client { error(401, "not_authenticated", "Log in") }
        assertFailsWith<NotAuthenticatedException> { api.pages("/api/library", Thing.serializer()).toList() }
    }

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

    @Test
    fun itemDetailsThroughClient() = runTest {
        val (api, _) = client { error(404, "item_not_found", "No such item") }
        val e = assertFailsWith<NotFoundException> { api.get<ItemDetails>("/api/items/zzz") }
        assertEquals("No such item", e.message)
        assertEquals(Unit, client { json("{}") }.first.get<Unit>("/api/ok"))
        assertEquals("s", client { json("\"s\"") }.first.request(HttpMethod.Get, "/api/s", String.serializer()))
    }
}
