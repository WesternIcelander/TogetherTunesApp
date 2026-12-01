package io.siggi.togethertunes.shared.upload

import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.QueueOutcome
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// Room uploads (the web's `filedrop.ts` dropFilesOnQueue and `room.ts`): a file is uploaded as a request in
// the room (`POST /api/uploads {roomId}` with `addToLibrary: false`, so the server checks the room's request
// rules before any bytes), then requested with `queue.add {uploadId}`. No type question: the request puts a
// signed-in user's upload into their library as it is (a video of unknown type stays uncategorized).

/**
 * Uploads [upload] as a request in room [roomId] (id or slug) and requests it once uploaded, through
 * [request] (the room's `request`, which waits for the `ack` and throws a refusal as an
 * [io.siggi.togethertunes.shared.api.ApiException]). Returns what the request did, or null when the upload
 * didn't finish (failed or paused: [Upload.progress] says why; [start][Upload.start] it again and call this
 * once more to continue).
 */
suspend fun requestUpload(upload: Upload, roomId: String, request: suspend (JsonObject) -> JsonObject): QueueOutcome? {
    upload.roomId = roomId
    upload.addToLibrary = false
    upload.start()
    val uploadId = upload.uploadId
    if (upload.state != UploadState.DONE || uploadId == null) return null
    val ack = request(buildJsonObject {
        put("type", "queue.add")
        put("uploadId", uploadId)
    })
    val state = (ack["state"] as? JsonPrimitive)?.contentOrNull
    return if (state == "suggested") QueueOutcome.SUGGESTED else QueueOutcome.ADDED
}

/** [requestUpload] in the room open in the frame (its id once the state is in, else what was opened). */
suspend fun FrameRoom.requestUpload(upload: Upload): QueueOutcome? =
    requestUpload(upload, state.value?.room?.id ?: ref) { request(it) }
