package io.siggi.togethertunes.shared.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.onUpload
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ApiErrorBody
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import io.siggi.togethertunes.shared.api.model.YoutubeImportResult
import io.siggi.togethertunes.shared.upload.UploadTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.serializer

/**
 * Where the bearer token for a server comes from (the token store, A1). `null`: no token, so the
 * request goes out without `Authorization` (e.g. `GET /api/server-info` before signing in).
 */
fun interface BearerTokenSource {
    suspend fun bearerToken(): String?
}

/**
 * Told about every answer the server gave to a request (not about network failures): its HTTP status
 * and the bearer token the request carried (`null`: none was sent). The session ([io.siggi.togethertunes.shared.session.AccountSession])
 * uses it to slide the token's expiry on every request the server accepted and to notice a `401`.
 * It runs in the request's coroutine before the answer is returned or thrown; it must not throw.
 */
fun interface ApiAnswerObserver {
    suspend fun onAnswer(status: Int, sentToken: String?)
}

/**
 * The HTTP client for one server (`../plan/docs/api.md`): JSON over HTTPS with `Authorization: Bearer`.
 *
 * - [baseUrl] is the server's `publicBaseUrl` (a trailing `/` is dropped); paths are given from the
 *   root, e.g. `/api/library?limit=50`.
 * - The token is read from [tokens] for every request, so a new token (sign in again) is used at once.
 * - Every failure is an [ApiException]: the server's error mapped by status and code
 *   ([NeedsClassificationException], [NotAuthenticatedException], …), or [NetworkException].
 * - Nothing here logs; tokens, codes and signed URLs never reach a log (CLAUDE.md "Secrets").
 *
 * [engine]: tests pass Ktor's `MockEngine`; without one the platform's engine is used (OkHttp on
 * Android and desktop, Darwin on Apple). [observer] hears every answer's status ([ApiAnswerObserver]).
 */
class ApiClient(
    baseUrl: String,
    private val tokens: BearerTokenSource = BearerTokenSource { null },
    engine: HttpClientEngine? = null,
    private val observer: ApiAnswerObserver? = null,
    /** Told whether the server could be reached (any answer) or not (a failed connection), PLAN.md A10. */
    private val reachability: io.siggi.togethertunes.shared.offline.ServerReachability? = null,
) : AutoCloseable {
    val baseUrl: String = baseUrl.trimEnd('/')

    private val http: HttpClient = appHttpClient(engine) {
        expectSuccess = false
        // Never follow redirects: the token would go along to wherever it points. The base URL is the
        // server's own publicBaseUrl, so a redirect is an error (`http_3xx`).
        followRedirects = false
    }

    /** The absolute URL of [path] (from the root, with any query). */
    fun absoluteUrl(path: String): String = baseUrl + (if (path.startsWith("/")) path else "/$path")

    // ---- Plain requests ----

    /** Sends a request and decodes the JSON answer with [deserializer]. [body] is sent as JSON. */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun <T> request(
        method: HttpMethod,
        path: String,
        deserializer: DeserializationStrategy<T>,
        body: JsonElement? = null,
        authenticated: Boolean = true,
    ): T {
        val text = requestText(method, path, body, authenticated)
        return decode(deserializer, text, 200)
    }

    /** Sends a request whose answer isn't needed (`204`, or a body the caller ignores). */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun send(method: HttpMethod, path: String, body: JsonElement? = null, authenticated: Boolean = true) {
        requestText(method, path, body, authenticated)
    }

    suspend inline fun <reified T> get(path: String, authenticated: Boolean = true): T =
        request(HttpMethod.Get, path, serializer<T>(), null, authenticated)

    suspend inline fun <reified B, reified T> post(path: String, body: B, authenticated: Boolean = true): T =
        request(HttpMethod.Post, path, serializer<T>(), ApiJson.encodeToJsonElement(serializer<B>(), body), authenticated)

    suspend inline fun <reified B, reified T> put(path: String, body: B, authenticated: Boolean = true): T =
        request(HttpMethod.Put, path, serializer<T>(), ApiJson.encodeToJsonElement(serializer<B>(), body), authenticated)

    @Throws(ApiException::class, CancellationException::class)
    suspend fun delete(path: String) = send(HttpMethod.Delete, path)

    /**
     * Sends [bytes] as the body with [contentType] (an uploaded file, e.g. Replace artwork's image, or an upload's
     * chunk) and decodes the JSON answer with [deserializer]. [headers] go along (e.g. `Content-Range`); [onSent]
     * hears how many of the bytes have gone out so far, as they are sent.
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun <T> requestBytes(
        method: HttpMethod,
        path: String,
        deserializer: DeserializationStrategy<T>,
        bytes: ByteArray,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        onSent: ((sentBytes: Long) -> Unit)? = null,
    ): T {
        val type = try {
            ContentType.parse(contentType)
        } catch (_: Exception) {
            ContentType.Application.OctetStream
        }
        val text = requestText(method, path, ByteArrayContent(bytes, type), true, headers, onSent)
        return decode(deserializer, text, 200)
    }

    /**
     * [requestBytes] through [transport] instead of this client's own connection (an upload's chunk on a background
     * session): the same headers (the bearer token, [headers]), the same answers and errors.
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun <T> requestVia(
        transport: UploadTransport,
        method: HttpMethod,
        path: String,
        deserializer: DeserializationStrategy<T>,
        bytes: ByteArray,
        contentType: String,
        headers: Map<String, String> = emptyMap(),
        onSent: ((sentBytes: Long) -> Unit)? = null,
    ): T {
        val token = tokens.bearerToken()
        val all = LinkedHashMap<String, String>()
        all[HttpHeaders.Accept] = ContentType.Application.Json.toString()
        all[HttpHeaders.ContentType] = contentType
        if (token != null) all[HttpHeaders.Authorization] = "Bearer $token"
        all.putAll(headers)
        val answer = network { transport.send(method.value, absoluteUrl(path), all, bytes) { onSent?.invoke(it) } }
        observer?.onAnswer(answer.status, token)
        if (answer.status !in 200..299) {
            val retry = answer.retryAfter?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
            throw failure(answer.status, answer.text, retry, HttpStatusCode.fromValue(answer.status).description)
        }
        return decode(deserializer, answer.text, answer.status)
    }

    /**
     * A conditional `GET` (the offline sync, `apps.md#offline-sync`): [ifNoneMatch] (a stored `ETag`, sent as it
     * came; null: none) → [Conditional.NotModified] on `304`, else the decoded answer with its `ETag`.
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun <T> getConditional(path: String, deserializer: DeserializationStrategy<T>, ifNoneMatch: String?): Conditional<T> {
        val token = tokens.bearerToken()
        val (response, text) = network {
            val response = http.request {
                prepare(HttpMethod.Get, path, null, token, ContentType.Application.Json)
                if (ifNoneMatch != null) header(HttpHeaders.IfNoneMatch, ifNoneMatch)
            }
            response to response.bodyAsText()
        }
        observer?.onAnswer(response.status.value, token)
        if (response.status == HttpStatusCode.NotModified) return Conditional.NotModified
        if (!response.status.isSuccess()) throw failure(response, text)
        return Conditional.Fresh(decode(deserializer, text, response.status.value), response.headers[HttpHeaders.ETag])
    }

    /**
     * Fetches a media file (`/media/{id}/v/{N}/…`, the download manager) with the bearer header and [headers] (e.g.
     * `Range`), through [transport] (null: this client's own connection), and hands a `2xx` answer to [handle] while
     * its body arrives. Any other status is thrown as the matching [ApiException] (`404 file_not_found`, a `401`, …),
     * and a connection that fails, also while the body is read, as [NetworkException]; what [handle] throws itself
     * comes through as it is. No signed URL is used, so no `sig` is ever in a URL, and nothing is logged.
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun <R> getMedia(
        path: String,
        headers: Map<String, String> = emptyMap(),
        transport: MediaTransport? = null,
        handle: suspend (MediaResponse) -> R,
    ): R {
        val token = tokens.bearerToken()
        val all = LinkedHashMap<String, String>()
        all[HttpHeaders.Accept] = "*/*"
        if (token != null) all[HttpHeaders.Authorization] = "Bearer $token"
        all.putAll(headers)
        var handlerFailure: Throwable? = null
        try {
            return (transport ?: mediaTransport).get(absoluteUrl(path), all) { response ->
                reachability?.reached()
                observer?.onAnswer(response.status, token)
                if (response.status !in 200..299) {
                    val text = try {
                        readText(response, MAX_ERROR_BYTES)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ""
                    }
                    val retry = response.header(HttpHeaders.RetryAfter)?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
                    throw failure(response.status, text, retry, HttpStatusCode.fromValue(response.status).description)
                }
                val reading = object : MediaResponse by response {
                    override suspend fun read(buffer: ByteArray, offset: Int, count: Int): Int = try {
                        response.read(buffer, offset, count)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        throw NetworkException(cause = e)
                    }
                }
                try {
                    handle(reading)
                } catch (e: Throwable) {
                    handlerFailure = e
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            throw e
        } catch (e: Throwable) {
            if (e === handlerFailure) throw e
            reachability?.failed()
            throw NetworkException(cause = e)
        }
    }

    private val mediaTransport: MediaTransport by lazy { KtorMediaTransport(http) }

    private suspend fun readText(response: MediaResponse, max: Int): String {
        val buffer = ByteArray(max)
        var n = 0
        while (n < max) {
            val r = response.read(buffer, n, max - n)
            if (r < 0) break
            n += r
        }
        return buffer.decodeToString(0, n)
    }

    private suspend fun requestText(method: HttpMethod, path: String, body: JsonElement?, authenticated: Boolean): String =
        requestText(method, path, body?.let { TextContent(ApiJson.encodeToString(JsonElement.serializer(), it), ContentType.Application.Json) }, authenticated)

    private suspend fun requestText(
        method: HttpMethod,
        path: String,
        content: OutgoingContent?,
        authenticated: Boolean,
        headers: Map<String, String> = emptyMap(),
        onSent: ((Long) -> Unit)? = null,
    ): String {
        val token = if (authenticated) tokens.bearerToken() else null
        val (response, text) = network {
            val response = http.request {
                prepare(method, path, null, token, ContentType.Application.Json)
                for ((name, value) in headers) header(name, value)
                if (onSent != null) onUpload { sent, _ -> onSent(sent) }
                if (content != null) setBody(content)
            }
            response to response.bodyAsText()
        }
        observer?.onAnswer(response.status.value, token)
        if (!response.status.isSuccess()) throw failure(response, text)
        return text
    }

    private fun HttpRequestBuilder.prepare(method: HttpMethod, path: String, body: JsonElement?, token: String?, accept: ContentType) {
        this.method = method
        url.takeFrom(absoluteUrl(path))
        header(HttpHeaders.Accept, accept.toString())
        if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
        if (body != null) setBody(TextContent(ApiJson.encodeToString(JsonElement.serializer(), body), ContentType.Application.Json))
    }

    // ---- Cursor paging ----

    /**
     * One page of a list endpoint: [path] (which may have its own query) with `cursor` and `limit`
     * added. `cursor` `null`: the first page.
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun <T> page(path: String, itemSerializer: KSerializer<T>, cursor: String? = null, limit: Int? = null): CursorPage<T> =
        request(HttpMethod.Get, pagePath(path, cursor, limit), CursorPage.serializer(itemSerializer))

    /**
     * Every page of a list endpoint in turn, fetched as the flow is collected, until a page has no
     * `nextCursor` (or the server repeats a cursor, which would never end).
     */
    fun <T> pages(path: String, itemSerializer: KSerializer<T>, limit: Int? = null): Flow<CursorPage<T>> = flow {
        var cursor: String? = null
        val seen = HashSet<String>()
        while (true) {
            val page = page(path, itemSerializer, cursor, limit)
            emit(page)
            cursor = page.nextCursor ?: break
            if (!seen.add(cursor)) break
        }
    }

    /** The items of every page of a list endpoint, fetched page by page as the flow is collected. */
    fun <T> items(path: String, itemSerializer: KSerializer<T>, limit: Int? = null): Flow<T> = flow {
        pages(path, itemSerializer, limit).collect { page -> page.items.forEach { emit(it) } }
    }

    /** [path] with `cursor` and `limit` set (replacing any already in it). */
    fun pagePath(path: String, cursor: String?, limit: Int?): String {
        val builder = URLBuilder("http://localhost" + (if (path.startsWith("/")) path else "/$path"))
        if (cursor != null) builder.parameters[PARAM_CURSOR] = cursor else builder.parameters.remove(PARAM_CURSOR)
        if (limit != null) builder.parameters[PARAM_LIMIT] = limit.toString()
        return builder.build().encodedPathAndQuery
    }

    // ---- POST /api/imports/youtube ----

    /**
     * Imports a link (`POST /api/imports/youtube`), asking for the lookup's stages
     * (`Accept: application/x-ndjson`). The flow emits [YoutubeImportEvent.Progress] per stage while a
     * new video is looked up, then one [YoutubeImportEvent.Result], and completes. A known item, or an
     * error before the lookup starts, comes back as plain JSON at once, so the answer's `Content-Type`
     * decides how it is read. A failure (also the stream's `error` line, with its status) is thrown as
     * the matching [ApiException], e.g. [NeedsClassificationException] after an import into the library.
     */
    fun importYoutube(request: YoutubeImportRequest): Flow<YoutubeImportEvent> = channelFlow<Any> {
        // A channel flow, because Ktor may run `execute`'s block in another context (Apple), where a
        // plain flow mustn't emit. A failure is sent as the last element rather than thrown here, so
        // the stages already sent still reach the collector before it.
        try {
            val token = tokens.bearerToken()
            val body = ApiJson.encodeToJsonElement(YoutubeImportRequest.serializer(), request)
            network {
                http.prepareRequest { prepare(HttpMethod.Post, IMPORT_PATH, body, token, NDJSON) }.execute { response ->
                    observer?.onAnswer(response.status.value, token)
                    if (!response.isNdjson()) {
                        val text = response.bodyAsText()
                        if (!response.status.isSuccess()) throw failure(response, text)
                        send(YoutubeImportEvent.Result(decode(YoutubeImportResult.serializer(), text, response.status.value)))
                        return@execute
                    }
                    if (!response.status.isSuccess()) throw ApiException.of(response.status.value, null, response.retryAfter(), response.status.description)
                    val channel = response.bodyAsChannel()
                    while (true) {
                        val line = channel.readUTF8Line() ?: throw NetworkException(STREAM_CUT_OFF)
                        if (line.isBlank()) continue
                        val event = parseImportLine(line, response.status.value) ?: continue
                        send(event)
                        if (event is YoutubeImportEvent.Result) return@execute
                    }
                }
            }
        } catch (e: ApiException) {
            send(ImportFailed(e))
        }
    }.transform { element ->
        if (element is ImportFailed) throw element.exception
        emit(element as YoutubeImportEvent)
    }

    private class ImportFailed(val exception: ApiException)

    /** One line of the import stream: an event, `null` for a type this client doesn't know, or the thrown error line. */
    private fun parseImportLine(line: String, status: Int): YoutubeImportEvent? {
        val obj = decode(JsonObject.serializer(), line, status)
        return when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "progress" -> YoutubeImportEvent.Progress(
                stage = obj["stage"]?.jsonPrimitive?.contentOrNull ?: "",
                text = obj["text"]?.jsonPrimitive?.contentOrNull ?: "",
            )
            "result" -> YoutubeImportEvent.Result(decode(YoutubeImportResult.serializer(), line, status))
            "error" -> {
                val lineStatus = obj["status"]?.jsonPrimitive?.intOrNull ?: 500
                val error = obj["error"]?.let { e ->
                    try { ApiJson.decodeFromJsonElement(ApiError.serializer(), e) } catch (_: SerializationException) { null } catch (_: IllegalArgumentException) { null }
                }
                throw ApiException.of(lineStatus, error, obj["retryAfter"]?.jsonPrimitive?.longOrNull)
            }
            else -> null
        }
    }

    override fun close() = http.close()

    // ---- Helpers ----

    private fun HttpResponse.isNdjson(): Boolean =
        contentType()?.withoutParameters()?.match(NDJSON) == true

    private fun HttpResponse.retryAfter(): Long? =
        headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()?.takeIf { it >= 0 }

    /** The exception for a failed answer with body [text]. */
    private fun failure(response: HttpResponse, text: String): ApiException =
        failure(response.status.value, text, response.retryAfter(), response.status.description)

    private fun failure(status: Int, text: String, retryAfter: Long?, description: String): ApiException {
        val error = try {
            ApiJson.decodeFromString(ApiErrorBody.serializer(), text).error
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        return ApiException.of(status, error, retryAfter, description)
    }

    private fun <T> decode(deserializer: DeserializationStrategy<T>, text: String, status: Int): T {
        try {
            @Suppress("UNCHECKED_CAST")
            if (deserializer == Unit.serializer()) return Unit as T
            return ApiJson.decodeFromString(deserializer, text)
        } catch (e: SerializationException) {
            throw ApiException(status, INVALID_RESPONSE, "The server's answer couldn't be read", cause = e)
        } catch (e: IllegalArgumentException) {
            throw ApiException(status, INVALID_RESPONSE, "The server's answer couldn't be read", cause = e)
        }
    }

    /** Runs a network exchange; anything but an [ApiException] or a cancellation becomes a [NetworkException]. */
    private suspend inline fun <R> network(block: () -> R): R {
        try {
            return block().also { reachability?.reached() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e is NetworkException) reachability?.failed() else reachability?.reached()
            throw e
        } catch (e: Throwable) {
            reachability?.failed()
            throw NetworkException(cause = e)
        }
    }

    companion object {
        const val IMPORT_PATH = "/api/imports/youtube"
        const val INVALID_RESPONSE = "invalid_response"
        private const val STREAM_CUT_OFF = "The connection closed before the import finished"
        private const val MAX_ERROR_BYTES = 64 * 1024
        private const val PARAM_CURSOR = "cursor"
        private const val PARAM_LIMIT = "limit"
        val NDJSON = ContentType("application", "x-ndjson")
    }
}

/** The answer of [ApiClient.getConditional]. */
sealed interface Conditional<out T> {
    /** `304`: what was stored under the `ETag` sent is still current. */
    data object NotModified : Conditional<Nothing>

    /** A new answer, with its `ETag` (null: the server sent none). */
    data class Fresh<T>(val value: T, val etag: String?) : Conditional<T>
}

/** What `POST /api/imports/youtube` reports while it runs. */
sealed interface YoutubeImportEvent {
    /** A lookup stage ([io.siggi.togethertunes.shared.api.model.YoutubeLookupStage]) with the server's text. */
    data class Progress(val stage: String, val text: String) : YoutubeImportEvent

    /** The import is done (the last event). */
    data class Result(val result: YoutubeImportResult) : YoutubeImportEvent
}
