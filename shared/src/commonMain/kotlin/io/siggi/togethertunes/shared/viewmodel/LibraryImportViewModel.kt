package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminApi
import io.siggi.togethertunes.shared.admin.ImportProblem
import io.siggi.togethertunes.shared.admin.ImportSource
import io.siggi.togethertunes.shared.admin.ImportStatus
import io.siggi.togethertunes.shared.admin.ZipUploadStatus
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.upload.Upload
import io.siggi.togethertunes.shared.upload.UploadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

// Import a music library in a user's panel (the web's `libimportui.ts`; ui.md "Admin page: Import a music library, as
// built"): the export as a zip uploaded in chunks (resumable: the upload id is remembered for the file, so picking it
// again continues where the server is; retried with a growing delay on network and server errors; Cancel deletes it),
// or a folder or zip on the server; then the check, Import / Cancel, the progress and the result, polled while shown.

/** Only one zip upload runs at a time (as on the web's page). */
class ZipUploadGuard {
    var running: String? = null
        internal set
}

/** The zip upload's bar and line. */
data class ZipUploadView(val fraction: Float, val text: String, val failed: Boolean = false)

/** What the section shows. */
data class LibraryImportState(
    val loaded: Boolean = false,
    val view: ImportView = ImportView(showForm = false),
    /** "From an uploaded zip file" / "From the server: …". */
    val source: String? = null,
    /** The problems shown (the first ones, or all after Show all). */
    val problems: List<String> = emptyList(),
    val problemsHeading: String? = null,
    /** "Show all 37 problems", or null. */
    val moreProblems: String? = null,
    /** The upload running for this user, if any. */
    val upload: ZipUploadView? = null,
    val error: String? = null,
    val busy: Boolean = false,
    /** Cancel import's question is open. */
    val confirmCancelImport: Boolean = false,
) {
    /** The form shows (also while uploading, for the bar and Cancel). */
    val formShown: Boolean get() = loaded && (view.showForm || upload != null)
    val uploading: Boolean get() = upload != null && !upload.failed
}

@Serializable
internal data class StoredZipUpload(val uploadId: String, val savedAt: Long)

class LibraryImportViewModel(
    private val api: AdminApi,
    scope: CoroutineScope,
    val userId: String,
    private val store: KeyValueStore,
    private val guard: ZipUploadGuard,
    private val nowMs: () -> Long,
    private val pollMs: (Long) -> Long = { it },
    private val retryDelayMs: (Int) -> Long = { LibraryImportRules.RETRY_DELAYS_MS[minOf(it, LibraryImportRules.RETRY_DELAYS_MS.size - 1)] },
) : AdminPart(scope) {
    private val mutableState = MutableStateFlow(LibraryImportState())
    val state: StateFlow<LibraryImportState> = mutableState.asStateFlow()

    private var last: ImportStatus? = null
    private var allProblems: List<ImportProblem>? = null
    private var poll: Job? = null
    private var shows = 0

    private var upload: Job? = null
    private var uploadSource: UploadSource? = null
    private var uploadId: String? = null
    private var sent = 0L
    private var phase = ZipPhase.STARTING
    private var uploadError: String? = null

    private fun update(f: (LibraryImportState) -> LibraryImportState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    /** The section shows: fetch now and again while it shows (often while something runs). */
    fun show() {
        if (closed) return
        shows++
        if (poll?.isActive == true) return
        poll = scope.launch {
            while (true) {
                refreshNow()
                val wait = pollMs(LibraryImportRules.pollDelayMs(last))
                if (wait <= 0) break
                delay(wait)
            }
        }
    }

    fun hide() {
        shows = maxOf(0, shows - 1)
        if (shows == 0) {
            poll?.cancel()
            poll = null
        }
    }

    /** Fetches the state again now. */
    fun refresh() = launchGuarded({}) { refreshNow() }

    private suspend fun refreshNow() {
        try {
            val s = api.libraryImport(userId)
            if (closed) return
            val before = last?.import
            if (before?.id != s.import?.id || before?.state != s.import?.state) allProblems = null
            last = s
            update { it.copy(loaded = true, error = if (it.error == loadFailure) null else it.error) }
            draw()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (closed) return
            loadFailure = loadMessage(e)
            update { it.copy(loaded = true, error = loadFailure) }
        }
    }

    private var loadFailure: String? = null

    private fun draw() {
        val s = last ?: return
        val view = LibraryImportRules.importView(s)
        val i = s.import
        val shown = if (i != null && view.showProblems) allProblems ?: i.problems else emptyList()
        update {
            it.copy(
                view = view,
                source = i?.let { LibraryImportRules.sourceText(it.source) },
                problems = shown.map(LibraryImportRules::problemText),
                problemsHeading = if (shown.isNotEmpty() && i != null) LibraryImportRules.problemsHeading(i.counts.problems) else null,
                moreProblems = if (allProblems == null && i != null && view.showProblems) LibraryImportRules.moreProblemsText(i) else null,
                upload = uploadView(),
            )
        }
    }

    private fun uploadView(): ZipUploadView? {
        val src = uploadSource ?: return null
        val failed = phase == ZipPhase.FAILED
        return ZipUploadView(if (src.size > 0) (sent.toFloat() / src.size).coerceIn(0f, 1f) else 1f, LibraryImportRules.uploadText(phase, sent, src.size, uploadError), failed)
    }

    private fun drawUpload() = update { it.copy(upload = uploadView()) }

    // ---- Actions ----

    /** Check with a folder or zip on the server. */
    fun checkPath(path: String, smartPlaylists: Boolean) {
        val p = path.trim()
        if (p.isEmpty()) {
            update { it.copy(error = LibraryImportRules.ENTER_PATH) }
            return
        }
        act { api.checkImport(userId, ImportSource(path = p), smartPlaylists) }
    }

    /** Check with an uploaded zip: the upload runs (resuming an earlier one of the same file), then the check starts. */
    fun uploadZip(source: UploadSource?, smartPlaylists: Boolean) {
        if (source == null) {
            update { it.copy(error = LibraryImportRules.CHOOSE_A_ZIP) }
            return
        }
        if (!LibraryImportRules.isZipName(source.name)) {
            update { it.copy(error = LibraryImportRules.NOT_A_ZIP) }
            return
        }
        if (guard.running != null) {
            update { it.copy(error = LibraryImportRules.ANOTHER_UPLOAD) }
            return
        }
        guard.running = userId
        uploadSource = source
        uploadId = null
        sent = 0
        phase = ZipPhase.STARTING
        uploadError = null
        update { it.copy(error = null) }
        drawUpload()
        upload = scope.launch { runUpload(source, smartPlaylists) }
    }

    private suspend fun runUpload(source: UploadSource, smartPlaylists: Boolean) {
        val key = LibraryImportRules.uploadKey(source.name, source.size, source.lastModified)
        var attempt = 0
        while (true) {
            try {
                val status = send(source, key)
                setPhase(ZipPhase.FINISHING)
                api.checkImport(userId, ImportSource(uploadId = status.uploadId), smartPlaylists)
                store.setQuietly(key, null)
                finishUpload()
                refreshNow()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!Upload.retryable(e)) {
                    if (e is ApiException && e.status != 401 && e.status != 403 && e.status != 507) store.setQuietly(key, null)
                    uploadError = message(e)
                    phase = ZipPhase.FAILED
                    finishUpload()
                    update { it.copy(error = "Upload failed: ${uploadError ?: "unknown error"}") }
                    refreshNow()
                    return
                }
                uploadError = message(e)
                setPhase(ZipPhase.RETRYING)
                delay(retryDelayMs(attempt))
                attempt++
            }
        }
    }

    private fun setPhase(p: ZipPhase) {
        phase = p
        drawUpload()
    }

    /** Sends what the server doesn't have yet and completes the upload. */
    private suspend fun send(source: UploadSource, key: String): ZipUploadStatus {
        val size = source.size
        var status: ZipUploadStatus? = null
        val stored = uploadId ?: storedId(key)
        if (stored != null) {
            status = try {
                api.zipUpload(stored).takeIf { it.size == size }
            } catch (e: ApiException) {
                if (e.status != 404) throw e
                null // gone (used, or cleaned up): start over
            }
            if (status == null) store.setQuietly(key, null)
        }
        if (status == null) {
            setPhase(ZipPhase.STARTING)
            status = api.createZipUpload(size, source.name)
            store.setQuietly(key, ApiJson.encodeToString(StoredZipUpload.serializer(), StoredZipUpload(status.uploadId, nowMs())))
        }
        return sendChunks(source, status)
    }

    private suspend fun sendChunks(source: UploadSource, first: ZipUploadStatus): ZipUploadStatus {
        val size = source.size
        var status = first
        uploadId = status.uploadId
        sent = status.receivedBytes
        while (!status.complete && status.receivedBytes < size) {
            setPhase(ZipPhase.UPLOADING)
            val n = LibraryImportRules.nextChunk(status.receivedBytes, status.chunkSize)
            val (start, end) = LibraryImportRules.chunkRange(n, status.chunkSize, size)
            val bytes = source.read(start, end)
            val id = status.uploadId
            status = try {
                api.putZipChunk(id, n, bytes) { s ->
                    sent = start + s
                    drawUpload()
                }
            } catch (e: ApiException) {
                if (e.status == 409 && e.code == "upload_offset_mismatch") api.zipUpload(id) else throw e
            }
            sent = status.receivedBytes
            drawUpload()
        }
        if (!status.complete) {
            setPhase(ZipPhase.FINISHING)
            status = api.completeZipUpload(status.uploadId)
        }
        return status
    }

    private fun storedId(key: String): String? {
        val raw = try {
            store.get(key)
        } catch (_: Exception) {
            null
        } ?: return null
        val s = try {
            ApiJson.decodeFromString(StoredZipUpload.serializer(), raw)
        } catch (_: Exception) {
            null
        }
        if (s == null || !(nowMs() - s.savedAt < LibraryImportRules.STORE_MAX_AGE_MS)) {
            store.setQuietly(key, null)
            return null
        }
        return s.uploadId
    }

    private fun finishUpload() {
        if (guard.running == userId) guard.running = null
        upload = null
        uploadSource?.close()
        uploadSource = null
        drawUpload()
    }

    /** Cancel on the upload: it stops and the server's copy is deleted. */
    fun cancelUpload() {
        val src = uploadSource ?: return
        upload?.cancel()
        upload = null
        store.setQuietly(LibraryImportRules.uploadKey(src.name, src.size, src.lastModified), null)
        val id = uploadId
        uploadId = null
        if (guard.running == userId) guard.running = null
        src.close()
        uploadSource = null
        drawUpload()
        if (id != null) {
            scope.launch {
                try {
                    api.deleteZipUpload(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Left for the server to clean up.
                }
                refreshNow()
            }
        }
    }

    /** A button of the section; Cancel import asks first. */
    fun action(a: ImportAction) {
        when (a) {
            ImportAction.IMPORT -> act { api.startImport(userId) }
            ImportAction.CANCEL -> act { api.cancelImport(userId) }
            ImportAction.CANCEL_IMPORT -> update { it.copy(confirmCancelImport = true) }
        }
    }

    /** Cancel import's answer. */
    fun confirmCancelImport(yes: Boolean) {
        update { it.copy(confirmCancelImport = false) }
        if (yes) act { api.cancelImport(userId) }
    }

    /** Show all N problems: every page of `…/problems`. */
    fun showAllProblems() = act {
        val all = mutableListOf<ImportProblem>()
        var cursor: String? = null
        do {
            val page = api.importProblems(userId, cursor)
            all += page.items
            cursor = page.nextCursor
        } while (cursor != null && all.size < LibraryImportRules.MAX_PROBLEMS)
        allProblems = all
        draw()
    }

    private fun act(block: suspend () -> Unit) {
        if (closed || mutableState.value.busy) return
        update { it.copy(busy = true, error = null) }
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(error = message(e)) }
            } finally {
                update { it.copy(busy = false) }
            }
            refreshNow()
        }
    }

    /** Administration closed: polling stops and an upload pauses (picking the same file again continues it). */
    override fun close() {
        poll?.cancel()
        upload?.cancel()
        if (guard.running == userId) guard.running = null
        uploadSource?.close()
        super.close()
    }
}
