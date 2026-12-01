package io.siggi.togethertunes.shared.upload

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.viewmodel.MediaTypeChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.time.Clock

// Chunked, resumable uploads (port of the web's `uploads.ts`; `../plan/docs/api.md#adding-media`):
// `POST /api/uploads` starts one, each chunk is a `PUT /api/uploads/{id}` with `Content-Range`, and
// `POST …/complete` turns it into an item.
//
// Resuming: the upload id is remembered in the given KeyValueStore (the web's localStorage) under the
// file's size, modification time and name, for 7 days. Uploading the same file again (also after the app
// was closed) asks the server how much it already has (`GET /api/uploads/{id}`) and continues from there.
// Network and server errors are retried after 1 / 2 / 5 / 10 / 30 s (then every 30 s); the server skips
// bytes it already has, so a chunk sent twice does no harm.
//
// Pre-check (`../plan/docs/library-and-ingest.md#pre-check`): with an https server, a new upload first
// computes the file's content ID (ContentId) and sends it with `POST /api/uploads`. If the server already
// has the file, it answers `200 {deduplicated: true, itemId}` and the upload is complete without any bytes.

/** Where an upload is (the web's `UploadState`). */
enum class UploadState { CHECKING, STARTING, UPLOADING, PAUSED, RETRYING, PROCESSING, DONE, FAILED }

/** A finished upload's item still needs a media type before it goes into a library (`409 needs_classification`). */
data class UploadClassify(val itemId: String, val suggested: ClassificationSuggestion?)

/**
 * A finished upload (`complete`'s `{itemId, deduplicated}`). [classify]: the file is on the server, but the
 * library add waits for a media type; finish it with `PUT /api/library/{itemId} {mediaType, show?}`.
 */
data class UploadResult(val itemId: String, val deduplicated: Boolean, val classify: UploadClassify? = null)

/** An upload's progress, as the UI shows it. */
data class UploadProgress(
    val state: UploadState,
    val sentBytes: Long,
    val size: Long,
    /** Set for [UploadState.RETRYING] (the error being retried, with the wait) and [UploadState.FAILED]. */
    val error: String? = null,
    /** Set once [UploadState.DONE]. */
    val result: UploadResult? = null,
    /** For [UploadState.CHECKING]: the share of the file hashed so far (0..1). */
    val checked: Double? = null,
)

/**
 * More fields for `complete`, asked for once every byte is sent ([Upload.beforeComplete]): the media type (a
 * video's type question), and a title or artist the uploader typed (the server reads tags and the file name
 * when left out).
 */
data class UploadCompleteFields(
    val type: MediaTypeChoice? = null,
    val title: String? = null,
    val artist: String? = null,
)

/** `GET /api/uploads/{id}` and every chunk's answer. */
@Serializable
data class UploadStatus(val receivedBytes: Long, val size: Long, val itemId: String? = null)

@Serializable
internal data class UploadCreated(
    val uploadId: String,
    val chunkSize: Long = 0,
    val size: Long = 0,
    val deduplicated: Boolean = false,
    val itemId: String? = null,
)

@Serializable
internal data class UploadCompleted(val itemId: String, val deduplicated: Boolean = false)

@Serializable
internal data class StoredUpload(val uploadId: String, val savedAt: Long)

/**
 * One file's upload to the server of [api]. Set [addToLibrary], [roomId] and [beforeComplete] before
 * [start]. [progress] (and [onProgress], which hears every report, also the ones a state flow would merge)
 * tell how it is doing.
 *
 * [store] keeps the upload id for resuming (per account, so another account's upload isn't tried); [precheck]
 * is whether the content ID pre-check is used (an https server, [ContentId.precheckAvailable]).
 */
class Upload(
    private val api: ApiClient,
    val source: UploadSource,
    private val store: KeyValueStore,
    private val precheck: Boolean = ContentId.precheckAvailable(api.baseUrl),
    private val onProgress: ((UploadProgress) -> Unit)? = null,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** Sends the chunks another way (iOS: a background session that goes on while the app is suspended); null: [api]'s own. */
    private val transport: UploadTransport? = null,
) {
    /** The key the upload id is remembered under: the file's size, modification time and name. */
    val key: String = STORE_PREFIX + source.size + ":" + source.lastModified + ":" + source.name

    /** Whether `complete` adds the item to the uploader's library (a room request: false, `queue.add` does it). */
    var addToLibrary: Boolean = true

    /** The room (id or slug) this upload is a request in (`POST /api/uploads {roomId}`). */
    var roomId: String? = null

    /**
     * Awaited once all bytes are sent, before `complete`: more fields for it (e.g. the media type a dialog asked
     * for while the file was uploading), or null to cancel the upload instead.
     */
    var beforeComplete: (suspend () -> UploadCompleteFields?)? = null

    private val _progress = MutableStateFlow(UploadProgress(UploadState.STARTING, 0, source.size))
    val progress: StateFlow<UploadProgress> = _progress.asStateFlow()

    @Volatile private var _uploadId: String? = null
    private var chunkSize: Long = DEFAULT_CHUNK_BYTES
    @Volatile private var sent: Long = 0
    @Volatile private var stopped = false
    @Volatile private var cancelled = false
    @Volatile private var running = false
    @Volatile private var work: Job? = null

    /** The content ID once computed; null when the pre-check isn't possible; [contentIdDone] tells which. */
    private var contentId: String? = null
    private var contentIdDone = false

    /** The server's id for this upload, once started (what `queue.add {uploadId}` takes). */
    val uploadId: String? get() = _uploadId

    val state: UploadState get() = _progress.value.state

    /** Whether an earlier, unfinished upload of this file is remembered here. */
    val resumable: Boolean get() = storeGet() != null

    /**
     * Starts, or continues after [pause] or a failure. Returns when the upload is done, failed or paused
     * ([state] says which). Cancelling the calling coroutine pauses it.
     */
    suspend fun start() {
        if (running || cancelled || state == UploadState.DONE) return
        running = true
        stopped = false
        var ended = false
        try {
            coroutineScope {
                val job = launch { ended = loop() }
                work = job
                if (stopped) job.cancel()
                job.join()
            }
        } finally {
            work = null
            running = false
            if (!ended && !cancelled) report(UploadState.PAUSED)
        }
    }

    /** Stops sending; [start] continues later from what the server has. */
    fun pause() {
        stopped = true
        work?.cancel()
    }

    /** Stops and forgets the upload here (the server drops the partial file later). */
    fun cancel() {
        cancelled = true
        pause()
        storeRemove()
        report(UploadState.FAILED, error = CANCELLED)
    }

    /** The retry loop: true once done or failed for good. */
    private suspend fun loop(): Boolean {
        var attempt = 0
        while (true) {
            try {
                val done = once()
                storeRemove()
                report(UploadState.DONE, result = done)
                return true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!retryable(e)) {
                    // The server refused the file (unreadable, too long, too large…) or lost the upload: nothing
                    // left to resume. 401/403 keep it, so it can continue after signing in again, and 507 (low disk
                    // space) so it can continue once space is freed.
                    if (e is ApiException && e.status != 401 && e.status != 403 && e.status != 507) storeRemove()
                    report(UploadState.FAILED, error = e.message ?: e.toString())
                    return true
                }
                val wait = RETRY_DELAYS_MS[minOf(attempt, RETRY_DELAYS_MS.size - 1)]
                attempt++
                report(UploadState.RETRYING, error = e.message + "; retrying in " + (wait / 1000) + " s")
                delay(wait)
            }
        }
    }

    /** One try of the whole upload: resume or start, the chunks, `complete`. */
    private suspend fun once(): UploadResult {
        val size = source.size
        if (_uploadId == null) _uploadId = storeGet()?.uploadId
        _uploadId?.let { id ->
            // Resume: how much does the server have?
            val status = try {
                status(id)
            } catch (e: NotFoundException) {
                null // gone (expired, or another account's): start over
            }
            if (status == null || status.size != size) {
                storeRemove()
                _uploadId = null
                sent = 0
            } else {
                sent = status.receivedBytes
            }
        }
        if (_uploadId == null) {
            val id = precheckId()
            report(UploadState.STARTING)
            val body = buildJsonObject {
                put("filename", source.name)
                put("size", size)
                put("addToLibrary", addToLibrary)
                roomId?.let { put("roomId", it) }
                id?.let { put("contentId", it) }
            }
            val created = try {
                api.request(HttpMethod.Post, UPLOADS, UploadCreated.serializer(), body)
            } catch (e: NeedsClassificationException) {
                // The pre-check found an uncategorized video: complete, but not in the library yet.
                val uploadId = e.uploadId ?: throw e
                _uploadId = uploadId
                sent = size
                return UploadResult(e.itemId, true, UploadClassify(e.itemId, e.suggested))
            }
            _uploadId = created.uploadId
            if (created.deduplicated && created.itemId != null) {
                // The server already has this file: nothing to send.
                sent = size
                return UploadResult(created.itemId, true)
            }
            if (created.chunkSize > 0) chunkSize = created.chunkSize
            sent = 0
            storeSet(created.uploadId)
        }
        val uploadId = _uploadId!!
        val path = UPLOADS + "/" + encode(uploadId)
        while (sent < size) {
            report(UploadState.UPLOADING)
            val start = sent
            val end = minOf(size, start + chunkSize)
            val bytes = source.read(start, end)
            try {
                val range = mapOf("Content-Range" to "bytes $start-${end - 1}/$size")
                val onSent = { n: Long -> publish(UploadProgress(UploadState.UPLOADING, start + n, size)) }
                val r = if (transport != null) {
                    api.requestVia(transport, HttpMethod.Put, path, UploadStatus.serializer(), bytes, OCTET_STREAM, range, onSent)
                } else {
                    api.requestBytes(HttpMethod.Put, path, UploadStatus.serializer(), bytes, OCTET_STREAM, range, onSent)
                }
                sent = r.receivedBytes
            } catch (e: ApiException) {
                if (e.status != 409) throw e
                // upload_offset_mismatch: ask where the server is and continue from there
                sent = status(uploadId).receivedBytes
            }
        }
        report(UploadState.PROCESSING)
        val ask = beforeComplete
        val extra = if (ask == null) UploadCompleteFields() else ask() ?: run {
            cancel()
            throw CancellationException(CANCELLED)
        }
        val completeBody = buildJsonObject {
            extra.type?.let { t ->
                put("mediaType", t.mediaType)
                t.show?.let { put("show", ApiJson.encodeToJsonElement(ShowInfo.serializer(), it)) }
            }
            extra.title?.let { put("title", it) }
            extra.artist?.let { put("artist", it) }
            put("addToLibrary", addToLibrary)
        }
        return try {
            val done = api.request(HttpMethod.Post, "$path/complete", UploadCompleted.serializer(), completeBody)
            UploadResult(done.itemId, done.deduplicated)
        } catch (e: NeedsClassificationException) {
            UploadResult(e.itemId, false, UploadClassify(e.itemId, e.suggested))
        }
    }

    private suspend fun status(id: String): UploadStatus =
        api.request(HttpMethod.Get, UPLOADS + "/" + encode(id), UploadStatus.serializer())

    /** The content ID for the pre-check, computed once; null where the pre-check isn't available. */
    private suspend fun precheckId(): String? {
        if (contentIdDone) return contentId
        if (!precheck || source.size <= 0) {
            contentIdDone = true
            return null
        }
        report(UploadState.CHECKING, checked = 0.0)
        contentId = try {
            ContentId.of(source) { done -> report(UploadState.CHECKING, checked = done) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Can't read or hash the file here: upload it normally (the server hashes it anyway).
            null
        }
        contentIdDone = true
        return contentId
    }

    private fun report(state: UploadState, error: String? = null, result: UploadResult? = null, checked: Double? = null) =
        publish(UploadProgress(state, sent, source.size, error, result, checked))

    private fun publish(p: UploadProgress) {
        _progress.value = p
        onProgress?.invoke(p)
    }

    // ---- The remembered upload id ----

    private fun storeGet(): StoredUpload? {
        val raw = store.getOrNull(key) ?: return null
        val s = try {
            ApiJson.decodeFromString(StoredUpload.serializer(), raw)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
        if (s == null || !(now() - s.savedAt < STORE_MAX_AGE_MS)) {
            store.setQuietly(key, null)
            return null
        }
        return s
    }

    private fun storeSet(uploadId: String) =
        store.setQuietly(key, ApiJson.encodeToString(StoredUpload.serializer(), StoredUpload(uploadId, now())))

    private fun storeRemove() = store.setQuietly(key, null)

    override fun toString(): String = "Upload(${source.name}, ${state})"

    companion object {
        const val UPLOADS = "/api/uploads"

        /** The key prefix of remembered uploads in the store. */
        const val STORE_PREFIX = "tt.upload."

        /** Remembered uploads older than this are forgotten (the server drops abandoned uploads too). */
        const val STORE_MAX_AGE_MS: Long = 7L * 24 * 3600 * 1000

        /** The chunk size until the server says its own (`chunkSize`, which wins). */
        const val DEFAULT_CHUNK_BYTES: Long = 8L * 1024 * 1024

        /** The waits before each retry; the last one repeats. */
        val RETRY_DELAYS_MS: List<Long> = listOf(1000, 2000, 5000, 10000, 30000)

        const val CANCELLED = "Cancelled"

        private const val OCTET_STREAM = "application/octet-stream"

        /**
         * Whether an error is worth retrying: no connection, a timeout, or a server-side failure. Not `507
         * insufficient_storage` (the server is low on disk space): that waits for an admin, so the upload stops
         * with the server's message and can be resumed later.
         */
        fun retryable(e: Throwable): Boolean =
            e is ApiException && e.status != 507 && (e.status == 0 || e.status == 408 || e.status >= 500)

        private fun encode(id: String): String = id.encodeURLPathPart()
    }
}
