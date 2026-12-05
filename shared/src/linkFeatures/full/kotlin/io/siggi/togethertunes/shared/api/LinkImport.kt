package io.siggi.togethertunes.shared.api

import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import io.siggi.togethertunes.shared.api.model.YoutubeImportResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.transform
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// `POST /api/imports/youtube` (Add from link's server call), full builds only (PLAN.md A12): [ApiClient]'s internals
// do the request; nothing of it is in a store build.

/** The import's path. */
const val IMPORT_PATH = "/api/imports/youtube"

/** The import's stream of stages. */
val NDJSON = ContentType("application", "x-ndjson")

private const val STREAM_CUT_OFF = "The connection closed before the import finished"

private fun HttpResponse.isNdjson(): Boolean = contentType()?.withoutParameters()?.match(NDJSON) == true

/**
 * Imports a link (`POST /api/imports/youtube`), asking for the lookup's stages
 * (`Accept: application/x-ndjson`). The flow emits [YoutubeImportEvent.Progress] per stage while a
 * new video is looked up, then one [YoutubeImportEvent.Result], and completes. A known item, or an
 * error before the lookup starts, comes back as plain JSON at once, so the answer's `Content-Type`
 * decides how it is read. A failure (also the stream's `error` line, with its status) is thrown as
 * the matching [ApiException], e.g. [NeedsClassificationException] after an import into the library.
 */
fun ApiClient.importYoutube(request: YoutubeImportRequest): Flow<YoutubeImportEvent> = channelFlow<Any> {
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
private fun ApiClient.parseImportLine(line: String, status: Int): YoutubeImportEvent? {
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

/** What `POST /api/imports/youtube` reports while it runs. */
sealed interface YoutubeImportEvent {
    /** A lookup stage ([io.siggi.togethertunes.shared.api.model.YoutubeLookupStage]) with the server's text. */
    data class Progress(val stage: String, val text: String) : YoutubeImportEvent

    /** The import is done (the last event). */
    data class Result(val result: YoutubeImportResult) : YoutubeImportEvent
}
