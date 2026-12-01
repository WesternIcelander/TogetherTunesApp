package io.siggi.togethertunes.shared.api

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable

/**
 * A media file's answer while it is read (`GET /media/{id}/v/{N}/…`, PLAN.md A10 "Shared download manager"): the
 * status and headers at once, the body as it arrives.
 */
interface MediaResponse {
    /** The HTTP status. */
    val status: Int

    /** The header [name] (any case), null when it wasn't sent. */
    fun header(name: String): String?

    /** Reads up to [count] bytes of the body into [buffer] at [offset]: the count read, -1 at the end. */
    suspend fun read(buffer: ByteArray, offset: Int = 0, count: Int = buffer.size): Int
}

/**
 * How media files are fetched: [ApiClient]'s own connection, or on iOS a background `URLSession`
 * (BackgroundDownloadTransport), which the system carries on while the app is suspended. [ApiClient.getMedia] adds
 * the bearer header and reads the errors.
 */
interface MediaTransport {
    /**
     * Sends `GET` [url] with [headers] and hands the answer (any status) to [handle] while its body can be read;
     * returns what [handle] returns. Throws when there was no answer (no connection, a timeout).
     */
    suspend fun <R> get(url: String, headers: Map<String, String>, handle: suspend (MediaResponse) -> R): R
}

/** [MediaTransport] over a Ktor client (the API client's own connection). */
internal class KtorMediaTransport(private val http: HttpClient) : MediaTransport {
    override suspend fun <R> get(url: String, headers: Map<String, String>, handle: suspend (MediaResponse) -> R): R =
        http.prepareRequest {
            method = HttpMethod.Get
            this.url.takeFrom(url)
            for ((name, value) in headers) header(name, value)
        }.execute { response ->
            val body = response.bodyAsChannel()
            handle(object : MediaResponse {
                override val status: Int = response.status.value
                override fun header(name: String): String? = response.headers[name]
                override suspend fun read(buffer: ByteArray, offset: Int, count: Int): Int = body.readAvailable(buffer, offset, count)
            })
        }
}
