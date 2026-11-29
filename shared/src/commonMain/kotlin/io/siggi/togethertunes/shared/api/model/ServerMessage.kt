package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * A message from the room socket (`GET /ws`, `api.md#websocket`). [parse] turns one text frame into
 * one of these; a type this client doesn't know is [Unknown] (a no-op for newer servers).
 */
sealed interface ServerMessage {
    /** The full room state (after `join`, `sync`, and most changes). */
    data class State(val state: RoomState) : ServerMessage

    /** Delta: the timeline was re-anchored on the same entry. */
    @Serializable
    data class Timeline(
        val version: Long,
        val timeline: io.siggi.togethertunes.shared.api.model.Timeline,
        val current: CurrentEntry? = null,
        val skipVotes: SkipVotes? = null,
    ) : ServerMessage

    /** Delta: only the presence changed. */
    @Serializable
    data class Presence(
        val version: Long,
        val presence: io.siggi.togethertunes.shared.api.model.Presence,
    ) : ServerMessage

    /**
     * Delta for rooms with more than 200 waiting entries: entries new or changed ([upsert]), gone
     * ([removed]), and the new orders of the queue and the suggestions by entry id.
     */
    @Serializable
    data class Queue(
        val version: Long,
        val upsert: List<WaitingEntry> = emptyList(),
        val removed: List<String> = emptyList(),
        val order: List<String> = emptyList(),
        val suggestionOrder: List<String> = emptyList(),
        val timeline: io.siggi.togethertunes.shared.api.model.Timeline,
        val current: CurrentEntry? = null,
        /** Absent: unchanged. */
        val history: List<RoomHistoryEntry>? = null,
        val skipVotes: SkipVotes? = null,
        /** Absent: unchanged. */
        val presence: io.siggi.togethertunes.shared.api.model.Presence? = null,
    ) : ServerMessage

    /** An output's status changed (no `version`: applied as is). `off`: it stopped being active. */
    @Serializable
    data class OutputStatus(
        val kind: String,
        val status: String,
        val estimatedDelayMs: Long? = null,
        val detail: String? = null,
    ) : ServerMessage

    /** Reply to a `time` request: the client's [t0] and the server's clock [ts] (epoch ms). */
    @Serializable
    data class Time(val t0: Double, val ts: Long) : ServerMessage

    /** Who the socket is; no [actor] for an anonymous socket. */
    @Serializable
    data class Identity(val actor: Actor? = null) : ServerMessage

    /** A request's success. [result] holds the reply's other fields (e.g. `entryId`, `itemId`, `state`). */
    data class Ack(val rid: String?, val result: JsonObject) : ServerMessage

    /** A request's failure (or an error without a request). */
    data class Error(val rid: String?, val status: Int, val code: String, val message: String) : ServerMessage

    /** A new request (owner and moderators). */
    @Serializable
    data class RequestNew(val request: NewRequest) : ServerMessage

    /** A YouTube lookup stage of the sender's own request. */
    data class RequestProgress(val rid: String?, val stage: String, val text: String) : ServerMessage

    /** What the ingest of the room's not-ready items is doing, by item id. */
    @Serializable
    data class Ingest(val items: Map<String, IngestStatus> = emptyMap()) : ServerMessage

    /** Taken out of the room (`room_not_found`, `room_deleted`, `room_closed`, `session_ended`). */
    @Serializable
    data class Kicked(val reason: String = "") : ServerMessage

    /** Whether this window holds the person's sound. */
    @Serializable
    data class Sound(val holder: Boolean) : ServerMessage

    /** Another window of the same person took the sound: stop loading media. */
    data object SoundReleased : ServerMessage

    /** A message type this client doesn't know. */
    data class Unknown(val type: String?, val raw: JsonObject) : ServerMessage

    companion object {
        /**
         * Parses one text frame. Throws [SerializationException] (or [IllegalArgumentException]) for
         * text that isn't a JSON object or a known message that is missing a required field.
         */
        fun parse(text: String): ServerMessage = parse(ApiJson.parseToJsonElement(text).jsonObject)

        fun parse(obj: JsonObject): ServerMessage {
            val type = (obj["type"] as? JsonPrimitive)?.contentOrNull
            return when (type) {
                "state" -> State(ApiJson.decodeFromJsonElement(RoomState.serializer(), obj))
                "timeline" -> ApiJson.decodeFromJsonElement(Timeline.serializer(), obj)
                "presence" -> ApiJson.decodeFromJsonElement(Presence.serializer(), obj)
                "queue" -> ApiJson.decodeFromJsonElement(Queue.serializer(), obj)
                "output.status" -> ApiJson.decodeFromJsonElement(OutputStatus.serializer(), obj)
                "time" -> ApiJson.decodeFromJsonElement(Time.serializer(), obj)
                "identity" -> ApiJson.decodeFromJsonElement(Identity.serializer(), obj)
                "ack" -> Ack(rid(obj), JsonObject(obj.filterKeys { it != "type" && it != "rid" }))
                "error" -> Error(
                    rid = rid(obj),
                    status = (obj["status"] as? JsonPrimitive)?.intOrNull ?: 0,
                    code = (obj["code"] as? JsonPrimitive)?.contentOrNull ?: "",
                    message = (obj["message"] as? JsonPrimitive)?.contentOrNull ?: "",
                )
                "request.new" -> ApiJson.decodeFromJsonElement(RequestNew.serializer(), obj)
                "request.progress" -> RequestProgress(
                    rid = rid(obj),
                    stage = (obj["stage"] as? JsonPrimitive)?.contentOrNull ?: "",
                    text = (obj["text"] as? JsonPrimitive)?.contentOrNull ?: "",
                )
                "ingest" -> ApiJson.decodeFromJsonElement(Ingest.serializer(), obj)
                "kicked" -> ApiJson.decodeFromJsonElement(Kicked.serializer(), obj)
                "sound" -> ApiJson.decodeFromJsonElement(Sound.serializer(), obj)
                "sound.released" -> SoundReleased
                else -> Unknown(type, obj)
            }
        }

        /** `rid` may be a number or a string; both come back as text. */
        private fun rid(obj: JsonObject): String? = (obj["rid"] as? JsonPrimitive)?.contentOrNull
    }
}
