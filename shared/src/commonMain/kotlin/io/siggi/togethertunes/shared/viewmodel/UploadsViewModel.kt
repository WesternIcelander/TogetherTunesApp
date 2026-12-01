package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.library.SessionItemApi
import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.upload.Upload
import io.siggi.togethertunes.shared.upload.UploadCompleteFields
import io.siggi.togethertunes.shared.upload.UploadProgress
import io.siggi.togethertunes.shared.upload.UploadResult
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.upload.UploadState
import io.siggi.togethertunes.shared.upload.UploadTransport
import io.siggi.togethertunes.shared.upload.requestUpload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

// Uploading picked (or dropped) files (the web's `filedrop.ts`; ui.md "Library rules"): every file starts uploading
// at once, one file at a time per batch (Upload: the pre-check on https servers, then the chunks), and a box shows
// each file's line until the batch is through.
// - Into a playlist (Liked Songs too): videos need a type, asked at once while the files upload (one video: its
//   type; several: one type for all, show left out); either may be left uncategorized. An upload waits for the
//   answer only before its `complete`; Cancel stops the batch. Each finished item is added to the playlist (which
//   also puts it in the library); a server that still wants a type asks with the classify question.
// - Into a library view (All My Songs, Movies, Shows, Videos, Uncategorized Items): each file gets the view's type
//   (UploadRules libraryPlan; audio on Movies is skipped and named); Shows asks for every file's show, season and
//   episode first (the Show episodes dialog), the files uploading meanwhile.
// - As requests in a room: uploaded with the room's id (`addToLibrary: false`), then `queue.add {uploadId}`; no
//   type question.
// The summary line goes to [UploadsViewModel]'s report (the list shown); a batch without failures leaves the box after
// 4 s. UI-free: every platform draws [UploadsState] and picks the files (UploadSource).

/** Where picked files go. */
sealed class UploadTarget {
    /** Into a playlist (an own playlist or Liked Songs), at the end or before [beforeEntryId]. */
    data class Playlist(val id: String, val name: String, val beforeEntryId: String? = null) : UploadTarget()

    /** Into a library view; [showName] is the show open in the Shows list (prefills the episodes). */
    data class Library(val target: LibraryTarget, val showName: String? = null) : UploadTarget()

    /** As requests in the room open here ([roomId]: its id or slug). */
    data class Room(val roomId: String) : UploadTarget()
}

/** One file's line in the box: its name, its state ("Uploading 42%", "Added") and the bar's share (null: no bar). */
data class UploadFileLine(val name: String, val text: String, val fraction: Double? = null, val error: Boolean = false)

/** One batch of files in the box. */
data class UploadBatchState(
    val id: Long,
    /** "Uploading to Movies", "Uploading requests". */
    val title: String,
    val lines: List<UploadFileLine>,
    /** Still uploading (Cancel shows); else the Close button shows. */
    val running: Boolean,
    /** The summary once through ("2 files added to Movies."), and whether it names failures. */
    val summary: String? = null,
    val error: Boolean = false,
)

/** The type question for picked videos, or the server's classify question for one of them. */
data class UploadTypeQuestion(
    val batchId: Long,
    val question: String,
    val types: List<MediaTypeOption>,
    val fields: ClassifyFields,
    val error: String? = null,
    /** "Leave uncategorized" shows. */
    val allowLeave: Boolean = true,
    /** "Add" (the question asked at once), "Add to library" (the server's classify question). */
    val submitLabel: String = UploadsViewModel.ADD,
) {
    val title: String get() = AddFromLinkViewModel.MEDIA_TYPE
    val showFieldsShown: Boolean get() = fields.mediaType == MediaType.SHOW
}

/** The Show episodes dialog: one row per video file. */
data class EpisodesQuestion(
    val batchId: Long,
    val intro: String,
    val rows: List<EpisodeRow>,
    /** "Show name for all" shows (several files) and its value. */
    val showAll: Boolean,
    val allName: String,
    val error: String? = null,
) {
    val title: String get() = UploadsViewModel.SHOW_EPISODES
}

/** What the uploads show. */
data class UploadsState(
    val batches: List<UploadBatchState> = emptyList(),
    /** The type question shown (others wait behind it). */
    val question: UploadTypeQuestion? = null,
    /** The Show episodes dialog shown (others wait behind it). */
    val episodes: EpisodesQuestion? = null,
    /** Of the running batches' files: bytes sent and in all (the system notification's bar). */
    val sentBytes: Long = 0,
    val totalBytes: Long = 0,
    /** Files of the running batches still to finish. */
    val filesLeft: Int = 0,
) {
    /** Some batch is still uploading (keep the app going in the background). */
    val running: Boolean get() = batches.any { it.running }

    /** The share sent of the running batches (0..1). */
    val fraction: Double get() = if (totalBytes > 0) sentBytes.toDouble() / totalBytes else 0.0

    /** The system notification's line: "Uploading 2 files · 45%". */
    val notificationText: String
        get() = "Uploading " + (if (filesLeft == 1) "1 file" else "$filesLeft files") + " · " + (fraction * 100).toInt() + "%"
}

/** The server calls the uploads need (tests pass fakes). */
interface UploadsApi {
    /** A new upload of [source] (the account's server, store and transport); [onProgress] hears every report. */
    fun newUpload(source: UploadSource, onProgress: (UploadProgress) -> Unit): Upload

    /** `POST /api/playlists/{id}/entries {itemId, beforeEntryId?, mediaType?, show?}`. */
    suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?)

    /** `PUT /api/library/{itemId} {mediaType, show?}`. */
    suspend fun addToLibrary(itemId: String, choice: MediaTypeChoice)

    /**
     * `POST /api/playlists/{id}/entries {itemIds, beforeEntryId?}`: several songs in one change, checked up front (a 404 /
     * 409 changes nothing). Fakes without it throw [UnsupportedOperationException] (the songs go one at a time).
     */
    suspend fun addItemsToPlaylist(playlistId: String, itemIds: List<String>, beforeEntryId: String?): Unit =
        throw UnsupportedOperationException("itemIds")
}

/** [UploadsApi] on an account's [api], the upload ids kept in [store] (the account's), chunks sent by [transport] if any. */
class SessionUploadsApi(
    private val api: ApiClient,
    private val store: KeyValueStore,
    private val transport: UploadTransport? = null,
) : UploadsApi {
    override fun newUpload(source: UploadSource, onProgress: (UploadProgress) -> Unit): Upload =
        Upload(api, source, store, onProgress = onProgress, transport = transport)

    override suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?) {
        val base = LinkedHashMap<String, JsonElement>()
        base["itemId"] = JsonPrimitive(itemId)
        if (beforeEntryId != null) base["beforeEntryId"] = JsonPrimitive(beforeEntryId)
        api.send(
            HttpMethod.Post,
            "/api/playlists/" + playlistId.encodeURLPathPart() + "/entries",
            SessionItemApi.typeBody(base, choice?.mediaType, choice?.show),
        )
    }

    override suspend fun addItemsToPlaylist(playlistId: String, itemIds: List<String>, beforeEntryId: String?) {
        val body = LinkedHashMap<String, JsonElement>()
        body["itemIds"] = kotlinx.serialization.json.JsonArray(itemIds.map { JsonPrimitive(it) })
        if (beforeEntryId != null) body["beforeEntryId"] = JsonPrimitive(beforeEntryId)
        api.send(HttpMethod.Post, "/api/playlists/" + playlistId.encodeURLPathPart() + "/entries", kotlinx.serialization.json.JsonObject(body))
    }

    override suspend fun addToLibrary(itemId: String, choice: MediaTypeChoice) = api.send(
        HttpMethod.Put,
        "/api/library/" + itemId.encodeURLPathPart(),
        SessionItemApi.typeBody(emptyMap(), choice.mediaType, choice.show),
    )
}

/**
 * The uploads of one account ([upload] picked files to an [UploadTarget]), the box ([UploadsState.batches]) and the
 * questions. Runs on [scope] (the main thread; the account's frame). [onChanged] hears that something was added (the
 * list shown loads again); [onReport] gets a batch's summary line (and whether it names failures). A room batch
 * requests through [request] (the room's `request`).
 */
class UploadsViewModel(
    private val api: UploadsApi,
    private val scope: CoroutineScope,
    private val onChanged: (UploadTarget) -> Unit = {},
    private val onReport: (UploadTarget, String, Boolean) -> Unit = { _, _, _ -> },
    private val boxMs: Long = BOX_MS,
) {
    private val mutableState = MutableStateFlow(UploadsState())

    /** What the box and the questions show. */
    val state: StateFlow<UploadsState> = mutableState.asStateFlow()

    private var nextId = 1L
    private val batches = LinkedHashMap<Long, Batch>()
    private val questions = ArrayDeque<Question>()
    private var closed = false

    /** Uploads [files] to [target]; [request] sends a room's `queue.add` (room targets). */
    fun upload(target: UploadTarget, files: List<UploadSource>, request: (suspend (JsonObject) -> JsonObject)? = null) {
        if (closed || files.isEmpty()) return
        when (target) {
            is UploadTarget.Playlist -> toPlaylist(target, files)
            is UploadTarget.Library -> toLibrary(target, files)
            is UploadTarget.Room -> if (request != null) toRoom(target, files, request)
        }
    }

    /** Cancel in the box: stops every upload of the batch. */
    fun cancel(batchId: Long) {
        val b = batches[batchId] ?: return
        if (!b.running) return
        b.cancel()
    }

    /** Cancel in the system notification: stops every running batch. */
    fun cancelAll() {
        for (b in batches.values.toList()) if (b.running) b.cancel()
    }

    /** Close in the box (a batch that is through). */
    fun close(batchId: Long) {
        val b = batches[batchId] ?: return
        if (b.running) return
        batches.remove(batchId)
        publish()
    }

    /** Stops everything (signing out). */
    fun stop() {
        closed = true
        for (b in batches.values.toList()) {
            b.cancel()
            for (f in b.files) f.source.close()
        }
        for (q in questions.toList()) q.cancel()
        questions.clear()
        batches.clear()
        publish()
    }

    // ---- The type question ----

    fun setType(type: String) = editType { it.copy(fields = it.fields.copy(mediaType = type), error = null) }

    fun setShowName(text: String) = editType { it.copy(fields = it.fields.copy(showName = text)) }

    fun setSeason(text: String) = editType { it.copy(fields = it.fields.copy(season = text)) }

    fun setEpisode(text: String) = editType { it.copy(fields = it.fields.copy(episode = text)) }

    /** Add (or Add to library): the chosen type, or what is missing. */
    fun submitType() {
        val q = questions.firstOrNull() as? Question.Type ?: return
        val f = q.state.fields
        when (val r = classifyBody(f.mediaType, f.showName, f.season, f.episode)) {
            is MediaTypeBody.Problem -> editType { it.copy(error = r.error) }
            is MediaTypeBody.Ok -> answer(q, TypeAnswer.Chosen(r.body))
        }
    }

    /** Leave uncategorized. */
    fun leaveUncategorized() {
        val q = questions.firstOrNull() as? Question.Type ?: return
        if (!q.state.allowLeave) return
        answer(q, TypeAnswer.Chosen(MediaTypeChoice(MediaType.UNCATEGORIZED)))
    }

    /** Cancel in the type question: the batch stops (the question asked at once), or the file isn't added (classify). */
    fun cancelType() {
        val q = questions.firstOrNull() as? Question.Type ?: return
        answer(q, TypeAnswer.Cancelled)
    }

    // ---- The Show episodes dialog ----

    fun setEpisodeShowName(index: Int, text: String) = editRow(index) { it.copy(showName = text) }

    fun setEpisodeSeason(index: Int, text: String) = editRow(index) { it.copy(season = text) }

    fun setEpisodeNumber(index: Int, text: String) = editRow(index) { it.copy(episode = text) }

    /** "Show name for all": every row gets it (a blank field changes nothing). */
    fun setAllShowName(text: String) = editEpisodes { it.copy(allName = text, rows = fillShowName(it.rows, text)) }

    /** Add: every file's show, season and episode, or the first problem. */
    fun submitEpisodes() {
        val q = questions.firstOrNull() as? Question.Episodes ?: return
        when (val r = episodeBodies(q.state.rows)) {
            is EpisodeBodies.Problem -> editEpisodes { it.copy(error = r.error) }
            is EpisodeBodies.Ok -> answer(q, r.choices)
        }
    }

    /** Cancel in the Show episodes dialog: the batch stops. */
    fun cancelEpisodes() {
        val q = questions.firstOrNull() as? Question.Episodes ?: return
        answer(q, null)
    }

    // ---- The batches ----

    private fun toPlaylist(t: UploadTarget.Playlist, files: List<UploadSource>) {
        val b = newBatch(TO + t.name, files)
        val q = fileQuestion(files.map { it.info })
        val answer: CompletableDeferred<TypeAnswer> = when (q.ask) {
            FileQuestion.Ask.NONE -> CompletableDeferred(TypeAnswer.NotAsked)
            FileQuestion.Ask.ONE -> askType(b, (q.name ?: THE_VIDEO) + WHAT_KIND_ONE, CLASSIFY_TYPES, ClassifyFields(), ADD)
            FileQuestion.Ask.SEVERAL -> askType(b, q.videos.toString() + WHAT_KIND_SEVERAL, CLASSIFY_TYPES.filter { it != MediaType.SHOW }, ClassifyFields(), ADD)
        }
        b.onCancel = { if (!answer.isCompleted) dropQuestionsOf(b) }
        for (f in b.files) {
            f.upload.beforeComplete = {
                when (val a = answer.await()) {
                    TypeAnswer.Cancelled -> null
                    TypeAnswer.NotAsked -> UploadCompleteFields()
                    is TypeAnswer.Chosen -> if (isVideoFile(f.source.info)) UploadCompleteFields(type = a.choice) else UploadCompleteFields()
                }
            }
        }
        b.job = scope.launch {
            // Cancel in the type question stops every upload (also those still waiting or hashing).
            launch {
                if (answer.await() == TypeAnswer.Cancelled) b.cancel()
            }.also { b.watchers += it }
            var added = 0
            val failed = mutableListOf<String>()
            for (f in b.files) {
                if (b.cancelled) break
                val done = f.run() ?: run {
                    if (!b.cancelled) failed += f.failure()
                    null
                } ?: continue
                try {
                    val a = answer.await()
                    if (a == TypeAnswer.Cancelled) break
                    val choice = (a as? TypeAnswer.Chosen)?.choice?.takeIf { isVideoFile(f.source.info) }
                    if (addToPlaylist(b, t, f, done, choice)) {
                        added++
                        f.set(ADDED)
                        onChanged(t)
                    } else {
                        f.set(NOT_ADDED_NO_TYPE)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    f.set(NOT_ADDED + message(e), error = true)
                    failed += f.source.name + ": " + message(e)
                }
            }
            finish(b, t, addedText(added, t.name), NOT_ADDED_LIST, failed)
        }
    }

    /** Adds a finished upload's item to the playlist (asking for a type if the server still wants one). */
    private suspend fun addToPlaylist(b: Batch, t: UploadTarget.Playlist, f: FileUpload, done: UploadResult, choice: MediaTypeChoice?): Boolean {
        try {
            api.addToPlaylist(t.id, done.itemId, t.beforeEntryId, choice)
            return true
        } catch (e: NeedsClassificationException) {
            val a = askType(b, classifyQuestion(f.source.name), CLASSIFY_TYPES, classifyDefaults(e.suggested), AddFromLinkViewModel.ADD_TO_LIBRARY).await()
            val c = (a as? TypeAnswer.Chosen)?.choice ?: return false
            api.addToPlaylist(t.id, done.itemId, t.beforeEntryId, c)
            return true
        }
    }

    private fun toLibrary(t: UploadTarget.Library, files: List<UploadSource>) {
        val name = t.target.title
        val plan = libraryPlan(t.target, files) { it.info }
        val taken = plan.uploads.map { it.first }.toSet()
        for (f in files) if (f !in taken) f.close()
        if (plan.uploads.isEmpty()) {
            if (plan.skipped.isNotEmpty()) onReport(t, NOT_ADDED_LIST + plan.skipped.joinToString("; "), true)
            return
        }
        val b = newBatch(TO + name, plan.uploads.map { it.first })
        val episodes: CompletableDeferred<List<MediaTypeChoice>?>? = if (t.target == LibraryTarget.SHOWS) {
            askEpisodes(b, plan.uploads.map { it.first.name }, t.showName.orEmpty())
        } else {
            null
        }
        b.onCancel = { if (episodes != null && !episodes.isCompleted) dropQuestionsOf(b) }
        val choices = b.files.mapIndexed { i, f ->
            val choice: suspend () -> MediaTypeChoice? = {
                if (episodes == null) MediaTypeChoice(plan.uploads[i].second) else episodes.await()?.get(i)
            }
            f.upload.beforeComplete = { choice()?.let { UploadCompleteFields(type = it) } }
            choice
        }
        b.job = scope.launch {
            if (episodes != null) {
                launch { if (episodes.await() == null) b.cancel() }.also { b.watchers += it }
            }
            var added = 0
            val failed = plan.skipped.toMutableList()
            for ((i, f) in b.files.withIndex()) {
                if (b.cancelled) break
                val done = f.run() ?: run {
                    if (!b.cancelled) failed += f.failure()
                    null
                } ?: continue
                try {
                    // A file the server already had (the pre-check) and that still needs a type: add it with ours.
                    if (done.classify != null) {
                        val c = choices[i]() ?: break
                        api.addToLibrary(done.itemId, c)
                    }
                    added++
                    f.set(ADDED)
                    onChanged(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    f.set(NOT_ADDED + message(e), error = true)
                    failed += f.source.name + ": " + message(e)
                }
            }
            finish(b, t, addedText(added, name), NOT_ADDED_LIST, failed)
        }
    }

    private fun toRoom(t: UploadTarget.Room, files: List<UploadSource>, request: suspend (JsonObject) -> JsonObject) {
        val media = files.filter { isMediaFile(it.info) }
        val skipped = files.filter { !isMediaFile(it.info) }.map { it.name + ": " + NOT_MEDIA }
        for (f in files) if (!isMediaFile(f.info)) f.close()
        if (media.isEmpty()) {
            if (skipped.isNotEmpty()) onReport(t, NOT_REQUESTED_LIST + skipped.joinToString("; "), true)
            return
        }
        val b = newBatch(REQUESTS, media)
        b.job = scope.launch {
            var requested = 0
            val failed = skipped.toMutableList()
            for (f in b.files) {
                if (b.cancelled) break
                try {
                    val outcome = requestUpload(f.upload, t.roomId, request)
                    if (outcome == null) {
                        if (!b.cancelled) failed += f.failure()
                        continue
                    }
                    requested++
                    f.set(if (outcome == QueueOutcome.SUGGESTED) SUGGESTED else REQUESTED)
                    onChanged(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    f.set(NOT_REQUESTED + message(e), error = true)
                    failed += f.source.name + ": " + message(e)
                }
            }
            finish(b, t, (if (requested == 1) "1 file" else "$requested files") + " requested.", NOT_REQUESTED_LIST, failed)
        }
    }

    private fun finish(b: Batch, t: UploadTarget, text: String, failedPrefix: String, failed: List<String>) {
        b.running = false
        for (f in b.files) f.source.close()
        for (w in b.watchers) w.cancel()
        dropQuestionsOf(b)
        if (b.cancelled) {
            batches.remove(b.id)
            publish()
            onReport(t, CANCELLED, false)
            return
        }
        val summary = text + if (failed.isNotEmpty()) " " + failedPrefix + failed.joinToString("; ") else ""
        b.summary = summary
        b.error = failed.isNotEmpty()
        publish()
        onReport(t, summary, failed.isNotEmpty())
        if (failed.isEmpty() && boxMs > 0) {
            scope.launch {
                delay(boxMs)
                if (batches[b.id] === b) {
                    batches.remove(b.id)
                    publish()
                }
            }
        }
    }

    private fun newBatch(title: String, files: List<UploadSource>): Batch {
        val b = Batch(nextId++, title)
        b.files = files.map { FileUpload(b, it) }
        batches[b.id] = b
        publish()
        return b
    }

    // ---- The questions ----

    /**
     * The server's classify question for an item added by a drop (`withClassification`: an uncategorized video going
     * into a playlist): asked in the same Media type dialog, after any question already shown. The type chosen ("Leave
     * uncategorized" too), or null for Cancel (the item isn't added).
     */
    suspend fun askClassify(title: String, suggested: io.siggi.togethertunes.shared.api.model.ClassificationSuggestion?): MediaTypeChoice? {
        if (closed) return null
        val a = askType(null, classifyQuestion(title), CLASSIFY_TYPES, classifyDefaults(suggested), AddFromLinkViewModel.ADD_TO_LIBRARY).await()
        return (a as? TypeAnswer.Chosen)?.choice
    }

    private fun askType(b: Batch?, question: String, types: List<String>, fields: ClassifyFields, submit: String): CompletableDeferred<TypeAnswer> {
        val d = CompletableDeferred<TypeAnswer>()
        questions.addLast(
            Question.Type(
                b,
                UploadTypeQuestion(b?.id ?: 0L, question, types.map { MediaTypeOption(it, mediaTypeLabel(it)) }, fields, allowLeave = true, submitLabel = submit),
                d,
            ),
        )
        publish()
        return d
    }

    private fun askEpisodes(b: Batch, names: List<String>, fallback: String): CompletableDeferred<List<MediaTypeChoice>?> {
        val d = CompletableDeferred<List<MediaTypeChoice>?>()
        val rows = episodeRows(names, fallback)
        val intro = if (names.size == 1) EPISODES_ONE else EPISODES_SEVERAL
        questions.addLast(Question.Episodes(b, EpisodesQuestion(b.id, intro, rows, names.size > 1, commonShowName(rows)), d))
        publish()
        return d
    }

    private fun answer(q: Question.Type, a: TypeAnswer) {
        questions.remove(q)
        q.deferred.complete(a)
        publish()
    }

    private fun answer(q: Question.Episodes, a: List<MediaTypeChoice>?) {
        questions.remove(q)
        q.deferred.complete(a)
        publish()
    }

    /** A cancelled batch's open questions go (answered as cancelled). */
    private fun dropQuestionsOf(b: Batch) {
        val mine = questions.filter { it.batch != null && it.batch === b }
        if (mine.isEmpty()) return
        questions.removeAll(mine.toSet())
        for (q in mine) q.cancel()
        publish()
    }

    private fun editType(f: (UploadTypeQuestion) -> UploadTypeQuestion) {
        val q = questions.firstOrNull() as? Question.Type ?: return
        q.state = f(q.state)
        publish()
    }

    private fun editEpisodes(f: (EpisodesQuestion) -> EpisodesQuestion) {
        val q = questions.firstOrNull() as? Question.Episodes ?: return
        q.state = f(q.state)
        publish()
    }

    private fun editRow(index: Int, f: (EpisodeRow) -> EpisodeRow) = editEpisodes { e ->
        if (index !in e.rows.indices) e else e.copy(rows = e.rows.mapIndexed { i, r -> if (i == index) f(r) else r })
    }

    // ---- State ----

    private fun publish() {
        var sent = 0L
        var total = 0L
        var left = 0
        val shown = batches.values.map { b ->
            if (b.running) {
                for (f in b.files) {
                    total += f.size
                    sent += f.sentBytes
                    if (!f.finished) left++
                }
            }
            UploadBatchState(b.id, b.title, b.files.map { it.line }, b.running, b.summary, b.error)
        }
        val first = questions.firstOrNull()
        mutableState.value = UploadsState(
            batches = shown,
            question = (first as? Question.Type)?.state,
            episodes = (first as? Question.Episodes)?.state,
            sentBytes = sent,
            totalBytes = total,
            filesLeft = left,
        )
    }

    private sealed class TypeAnswer {
        data object NotAsked : TypeAnswer()
        data object Cancelled : TypeAnswer()
        data class Chosen(val choice: MediaTypeChoice) : TypeAnswer()
    }

    private sealed class Question(val batch: Batch?) {
        /** Answers it as cancelled. */
        abstract fun cancel()

        class Type(batch: Batch?, var state: UploadTypeQuestion, val deferred: CompletableDeferred<TypeAnswer>) : Question(batch) {
            override fun cancel() {
                deferred.complete(TypeAnswer.Cancelled)
            }
        }

        class Episodes(batch: Batch, var state: EpisodesQuestion, val deferred: CompletableDeferred<List<MediaTypeChoice>?>) : Question(batch) {
            override fun cancel() {
                deferred.complete(null)
            }
        }
    }

    private inner class Batch(val id: Long, val title: String) {
        var files: List<FileUpload> = emptyList()
        var running = true
        var cancelled = false
        var summary: String? = null
        var error = false
        var job: Job? = null
        val watchers = mutableListOf<Job>()
        var onCancel: () -> Unit = {}

        fun cancel() {
            if (cancelled || !running) return
            cancelled = true
            onCancel()
            for (f in files) f.upload.cancel()
            dropQuestionsOf(this)
        }
    }

    private inner class FileUpload(val batch: Batch, val source: UploadSource) {
        val size: Long = source.size
        var line = UploadFileLine(source.name, WAITING)
        var sentBytes = 0L
        var finished = false
        private var last: UploadProgress? = null
        val upload: Upload = api.newUpload(source) { p -> progress(p) }

        private fun progress(p: UploadProgress) {
            last = p
            sentBytes = if (p.state == UploadState.DONE) size else p.sentBytes
            val fraction = when (p.state) {
                UploadState.CHECKING -> p.checked
                UploadState.UPLOADING, UploadState.RETRYING, UploadState.PAUSED -> if (size > 0) p.sentBytes.toDouble() / size else 0.0
                else -> null
            }
            line = UploadFileLine(
                source.name,
                uploadLine(p.state, p.sentBytes, p.size, p.checked) + (p.error?.let { ": $it" } ?: ""),
                fraction,
                error = p.state == UploadState.FAILED,
            )
            publish()
        }

        /** Uploads the file; the result once done, null when it failed or was stopped. */
        suspend fun run(): UploadResult? {
            upload.start()
            finished = true
            val r = last?.result ?: upload.progress.value.result
            publish()
            return if (upload.state == UploadState.DONE) r else null
        }

        fun failure(): String = source.name + ": " + (upload.progress.value.error ?: STOPPED)

        fun set(text: String, error: Boolean = false) {
            finished = true
            line = line.copy(text = text, fraction = null, error = error)
            publish()
        }
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        const val BOX_MS = 4000L

        /** The button on the lists and the room view. */
        const val UPLOAD_FILES = "+ Upload files"
        /** The room view's (requests) button. */
        const val UPLOAD_REQUESTS = "Upload files"
        const val UPLOADS = "Uploads"
        const val CANCEL = "Cancel"
        const val CLOSE = "Close"
        const val ADD = "Add"
        const val TO = "Uploading to "
        const val REQUESTS = "Uploading requests"
        const val WAITING = "Waiting…"
        const val ADDED = "Added"
        const val NOT_ADDED = "Not added: "
        const val NOT_ADDED_NO_TYPE = "Uploaded, not added (no type chosen)"
        const val NOT_ADDED_LIST = "Not added: "
        const val REQUESTED = "Requested"
        const val SUGGESTED = "Suggested"
        const val NOT_REQUESTED = "Not requested: "
        const val NOT_REQUESTED_LIST = "Not requested: "
        const val CANCELLED = "Upload cancelled."
        const val STOPPED = "stopped"
        const val THE_VIDEO = "The video"
        const val WHAT_KIND_ONE = ": what kind of video is this? It is uploading meanwhile."
        /** The web says "drop them one at a time"; the apps pick files too. */
        const val WHAT_KIND_SEVERAL = " videos: what kind are they? They all get this type (show episodes: add them one at a time," +
            " or set them on each item's page later). They are uploading meanwhile."
        const val SHOW_EPISODES = "Show episodes"
        const val EPISODES_ONE = "Which show and episode is this? It is uploading meanwhile."
        const val EPISODES_SEVERAL = "Which show and episode is each file? They are uploading meanwhile."
        const val SHOW_NAME_FOR_ALL = "Show name for all"
        const val FILE = "File"

        /** "1 file added to Movies.", "3 files added to Lounge.". */
        fun addedText(n: Int, name: String): String = (if (n == 1) "1 file" else "$n files") + " added to " + name + "."
    }
}

/** What the rules know about a source. */
val UploadSource.info: FileInfo get() = FileInfo(name, type)
