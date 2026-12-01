package io.siggi.togethertunes.shared.upload

/**
 * Another way to send an upload's chunks than the API client's own connection: on iOS a background `URLSession`
 * (BackgroundUploadTransport), which the system carries on while the app is suspended, waking the app for the next
 * chunk. [io.siggi.togethertunes.shared.api.ApiClient.requestVia] adds the headers and reads the answer.
 */
interface UploadTransport {
    /**
     * Sends [body] to [url] with [method] and [headers]; [onSent] hears how many bytes have gone out. Returns the
     * server's answer (any status); throws when there was no answer (no connection, a timeout).
     */
    suspend fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray, onSent: (Long) -> Unit): TransportAnswer
}

/** A server's answer through an [UploadTransport]: the status, the body and the `Retry-After` header. */
data class TransportAnswer(val status: Int, val text: String, val retryAfter: String? = null)
