package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.MediaResponse
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.NotAuthenticatedException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.time.monotonicNanos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Job as CoroutineJob

/**
 * Why a file is downloaded, which orders the queue (PLAN.md A10): [PLAYING] first (fetched in requests of at most
 * [MediaDownloads.PLAYING_REQUEST_BYTES], so it can follow the player), then [PRECACHE] (the next queue entries), then
 * [OFFLINE] (offline playlists; on a metered network only with "Download on mobile data"). The last two fetch each
 * missing run whole.
 */
enum class DownloadPriority(val wire: String) {
    PLAYING("playing"),
    PRECACHE("precache"),
    OFFLINE("offline"),
    ;

    companion object {
        fun of(wire: String): DownloadPriority = entries.firstOrNull { it.wire == wire } ?: PRECACHE
    }
}

/** Where a download is. */
enum class DownloadPhase {
    /** Waiting for a free slot. */
    QUEUED,

    /** Fetching. */
    RUNNING,

    /** No network. */
    WAITING_FOR_NETWORK,

    /** An offline playlist's download on a metered network with "Download on mobile data" off. */
    WAITING_FOR_UNMETERED,

    /** Failed for now (no answer, the server busy): tried again after a while, or at once when the network changes. */
    RETRYING,

    /** The server refused the account's token (`401`): waits until the account signs in again. */
    SIGNED_OUT,

    /** Failed for good ([DownloadStatus.error] says why); asking for it again starts it over. */
    FAILED,

    /** The file is gone on the server and the item has no newer version (purged, or no longer visible). */
    GONE,
}

/** A download in [MediaDownloads.state]: [presentBytes] of [length] (null: not known yet) are on the device. */
data class DownloadStatus(
    val ref: MediaRef,
    val priority: DownloadPriority,
    val phase: DownloadPhase,
    val presentBytes: Long = 0,
    val length: Long? = null,
    /** Why it failed ([DownloadPhase.FAILED], [DownloadPhase.RETRYING]): the server's message or the app's own. */
    val error: String? = null,
)

/** What happened to a download ([MediaDownloads.events]). */
sealed interface DownloadEvent {
    val ref: MediaRef

    /** Complete, renamed to its final name ([file]). */
    data class Completed(override val ref: MediaRef, val file: LocalMediaFile) : DownloadEvent

    /** [ref]'s version is gone on the server: the download moved to the item's current version [to]. */
    data class Moved(override val ref: MediaRef, val to: MediaRef) : DownloadEvent

    /** Stopped for good ([DownloadPhase.FAILED] or [DownloadPhase.GONE]). */
    data class Failed(override val ref: MediaRef, val phase: DownloadPhase, val error: String?) : DownloadEvent
}

/**
 * The shared download manager of one account (PLAN.md A10 "Shared download manager"): fetches media files from the
 * server ([source], with the bearer header) into the media store's sparse partial files ([store]).
 *
 * - **Range requests:** only the blocks the partial file's map is missing are asked for. Contiguous missing blocks go
 *   in one request: at most [PLAYING_REQUEST_BYTES] while playing, else the whole run (or the background session's
 *   limit). So a download resumes from the blocks it is missing, also after a restart or a crash.
 * - **Order:** by [DownloadPriority], then in the order asked for; at most [maxParallel] at a time. A download of a
 *   higher priority takes the slot of a lower one, which stops (keeping its blocks) and goes on later. A running
 *   download whose priority or start changes stops its request at the next piece and asks again ("reprioritised
 *   while it runs"). A download starts at its [enqueue]'s `from` and fetches to the end, then the file's start.
 * - **The length and `ETag`** come from the first `206`'s `Content-Range` (`bytes a-b/<total>`) and `ETag` header; the
 *   `ETag` is part of the block map's key. A later answer with another `ETag` or length starts the file over.
 * - **A version that is gone** (`404 file_not_found`): its partial file and map are dropped and the download moves to
 *   the item's current version ([MediaDownloadSource.currentVersion]), or stops ([DownloadPhase.GONE]) when the
 *   item is purged or has no newer one. It is never retried as a transient error. A complete local copy of an old
 *   version is never touched here (it plays in sync).
 * - **Networks** ([network]): nothing starts without one; an [DownloadPriority.OFFLINE] download waits for an unmetered
 *   one unless the cache settings say "Download on mobile data" ([settingsChanged] reads them again).
 * - **Failures:** no answer, `5xx`, `408` or `429` are retried after a growing pause (`Retry-After` when sent), at
 *   once when the network changes ([networkChanged]); a `401` waits for [signedIn]; anything else fails the download.
 * - **Survives restarts:** the queue is kept in the offline database ([OfflineStore.downloadJobs]); [start] picks it up
 *   again (a [DownloadPriority.PLAYING] one as [DownloadPriority.PRECACHE]), and a partial file resumes from its map
 *   (with the length and `ETag` its header names, [MediaStore.savedPartial]) without asking for a byte twice.
 * - **Never logs anything**, and no URL carries a `sig` (the bearer header is used).
 *
 * Its own state is kept on [control] (one thread at a time); the store's blocking calls and the writes run on
 * [io], which must run one at a time too (the media store isn't thread-safe). Call [start] once, after the media
 * store's [MediaStore.check] (which deletes the temporary files the maps are saved through).
 */
class MediaDownloads(
    private val store: MediaStore,
    private val index: OfflineStore,
    private val source: MediaDownloadSource,
    private val network: NetworkMonitor,
    parentScope: CoroutineScope,
    private val maxParallel: Int = DEFAULT_PARALLEL,
    private val playingRequestBytes: Long = PLAYING_REQUEST_BYTES,
    private val blockSize: Int = BlockMap.DEFAULT_BLOCK_SIZE,
    private val control: CoroutineContext = Dispatchers.Default.limitedParallelism(1),
    private val io: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val nowMs: () -> Long = { monotonicNanos() / 1_000_000 },
) : AutoCloseable {
    private class Job(val ref: MediaRef, var priority: DownloadPriority, var from: Long, val seq: Long) {
        var phase = DownloadPhase.QUEUED
        var worker: CoroutineJob? = null
        var stopping: CoroutineJob? = null
        var attempts = 0
        var retryAt = 0L
        var length: Long? = null
        var present = 0L
        var error: String? = null
        var replan = false
        var signedOut = false

        val runnable: Boolean get() = phase != DownloadPhase.FAILED && phase != DownloadPhase.GONE && !signedOut
        val rank: Int get() = priority.ordinal
    }

    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[CoroutineJob]) + control)

    /** Where the media store's blocking calls run (one at a time): others using the same store ([OfflinePlaylists]) run theirs here too. */
    val storeDispatcher: CoroutineDispatcher get() = io

    private val jobs = LinkedHashMap<MediaRef, Job>()
    private var seq = 0L
    private var started = false
    private var downloadOnMobileData = false
    private var net = network.state.value
    private var retryTimer: CoroutineJob? = null

    private val mutableState = MutableStateFlow<Map<MediaRef, DownloadStatus>>(emptyMap())

    /** Every download not yet complete (also failed ones, until asked for again or [cancel]led). */
    val state: StateFlow<Map<MediaRef, DownloadStatus>> = mutableState.asStateFlow()

    private val mutableEvents = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 64)

    /** Completed, moved and failed downloads, as they happen. */
    val events: SharedFlow<DownloadEvent> = mutableEvents.asSharedFlow()

    private val mutableBackground = MutableStateFlow(0)

    /**
     * How many offline-playlist downloads are waiting to run or running (not waiting for a network): Android keeps
     * the app in the foreground (a `dataSync` service) while this isn't 0.
     */
    val backgroundCount: StateFlow<Int> = mutableBackground.asStateFlow()

    /** Picks up the kept queue and starts downloading. */
    fun start() {
        scope.launch {
            if (started) return@launch
            started = true
            val kept = withContext(io) {
                downloadOnMobileData = index.cacheSettings.downloadOnMobileData
                index.downloadJobs()
            }
            for (k in kept) {
                val ref = try {
                    MediaRef(k.itemId, k.mediaVersion, k.fileName)
                } catch (_: IllegalArgumentException) {
                    withContext(io) { index.removeDownloadJob(k.itemId, k.mediaVersion, k.fileName) }
                    continue
                }
                if (ref in jobs) continue
                val priority = DownloadPriority.of(k.priority).let { if (it == DownloadPriority.PLAYING) DownloadPriority.PRECACHE else it }
                jobs[ref] = Job(ref, priority, k.fromOffset, seq++)
            }
            scope.launch {
                network.state.collect { st ->
                    val before = net
                    net = st
                    if (st != before) retryNow()
                    schedule()
                }
            }
            schedule()
        }
    }

    /**
     * Downloads [ref] with [priority], starting at [from] (the rest of the file follows, then its start). A file
     * already queued keeps the higher of the two priorities and takes the new start; a failed one starts over.
     * A complete local copy needs nothing ([Completed][DownloadEvent.Completed] comes at once).
     */
    fun enqueue(ref: MediaRef, priority: DownloadPriority, from: Long = 0) {
        scope.launch {
            val job = jobs[ref]
            if (job == null) {
                jobs[ref] = Job(ref, priority, maxOf(0, from), seq++)
            } else {
                val newPriority = if (priority.ordinal < job.priority.ordinal) priority else job.priority
                change(job, newPriority, maxOf(0, from))
                if (!job.runnable) {
                    job.phase = DownloadPhase.QUEUED
                    job.signedOut = false
                    job.error = null
                    job.attempts = 0
                    job.retryAt = 0
                }
            }
            persist(jobs.getValue(ref))
            schedule()
        }
    }

    /** Sets [ref]'s priority (lower too), e.g. a pre-cached entry that starts playing, or a playing one that stopped. */
    fun setPriority(ref: MediaRef, priority: DownloadPriority) {
        scope.launch {
            val job = jobs[ref] ?: return@launch
            change(job, priority, job.from)
            persist(job)
            schedule()
        }
    }

    /** Stops downloading [ref] and takes it out of the queue; its blocks stay (a later download goes on from them). */
    fun cancel(ref: MediaRef) {
        scope.launch {
            val job = jobs.remove(ref) ?: return@launch
            stop(job)
            withContext(io) { index.removeDownloadJob(ref.itemId, ref.mediaVersion, ref.fileName) }
            publish()
            schedule()
        }
    }

    /** The cache settings changed ("Download on mobile data"). */
    fun settingsChanged() {
        scope.launch {
            downloadOnMobileData = withContext(io) { index.cacheSettings.downloadOnMobileData }
            schedule()
        }
    }

    /** The network changed (or came back): what waits for a retry goes at once. */
    fun networkChanged() {
        scope.launch {
            retryNow()
            schedule()
        }
    }

    /** The account signed in again after a `401`: the downloads it stopped go on. */
    fun signedIn() {
        scope.launch {
            for (job in jobs.values) if (job.signedOut) {
                job.signedOut = false
                job.phase = DownloadPhase.QUEUED
            }
            schedule()
        }
    }

    /** Stops every download (their blocks are saved; the queue stays for the next [start]). */
    override fun close() {
        scope.cancel()
    }

    // ---- Scheduling (on control) ----

    private fun change(job: Job, priority: DownloadPriority, from: Long) {
        if (job.priority == priority && job.from == from) return
        job.priority = priority
        job.from = from
        if (job.worker != null) job.replan = true
    }

    private fun allowed(job: Job): Boolean =
        net.online && (job.priority != DownloadPriority.OFFLINE || !net.metered || downloadOnMobileData)

    private fun waitingPhase(job: Job): DownloadPhase = when {
        !net.online -> DownloadPhase.WAITING_FOR_NETWORK
        !allowed(job) -> DownloadPhase.WAITING_FOR_UNMETERED
        job.retryAt > nowMs() -> DownloadPhase.RETRYING
        else -> DownloadPhase.QUEUED
    }

    private fun order(a: Job): Long = a.rank.toLong() * (1L shl 40) + a.seq

    private fun schedule() {
        if (!started) return
        val now = nowMs()
        // Running downloads the network no longer allows stop (their blocks stay).
        for (job in jobs.values) if (job.worker != null && !allowed(job)) stop(job)
        val running = jobs.values.filter { it.worker != null }.toMutableList()
        val waiting = jobs.values
            .filter { it.worker == null && it.runnable && allowed(it) && it.retryAt <= now }
            .sortedBy { order(it) }
        for (job in waiting) {
            if (running.size < maxParallel) {
                launchWorker(job)
                running += job
                continue
            }
            val victim = running.maxByOrNull { order(it) } ?: break
            if (victim.rank <= job.rank) break
            stop(victim)
            running -= victim
            launchWorker(job)
            running += job
        }
        for (job in jobs.values) if (job.worker == null && job.runnable) job.phase = waitingPhase(job)
        armRetryTimer(now)
        publish()
    }

    private fun armRetryTimer(now: Long) {
        retryTimer?.cancel()
        val next = jobs.values.filter { it.worker == null && it.runnable && it.retryAt > now }.minOfOrNull { it.retryAt } ?: return
        retryTimer = scope.launch {
            delay(next - now)
            schedule()
        }
    }

    private fun retryNow() {
        for (job in jobs.values) if (job.phase == DownloadPhase.RETRYING || job.retryAt > 0) job.retryAt = 0
    }

    /** Stops [job]'s worker (it goes back to waiting); a new one waits until this one has closed its file. */
    private fun stop(job: Job) {
        val w = job.worker ?: return
        job.worker = null
        job.stopping = w
        job.replan = false
        w.cancel()
        job.phase = DownloadPhase.QUEUED
    }

    private fun launchWorker(job: Job) {
        val previous = job.stopping
        job.phase = DownloadPhase.RUNNING
        job.replan = false
        lateinit var self: CoroutineJob
        self = scope.launch {
            previous?.join()
            try {
                val file = download(job)
                if (job.worker !== self) return@launch
                job.worker = null
                jobs.remove(job.ref)
                withContext(io) { index.removeDownloadJob(job.ref.itemId, job.ref.mediaVersion, job.ref.fileName) }
                mutableEvents.tryEmit(DownloadEvent.Completed(job.ref, file))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (job.worker !== self) return@launch
                job.worker = null
                failed(job, e)
            }
            schedule()
        }
        job.worker = self
    }

    private suspend fun failed(job: Job, e: Exception) {
        when {
            e is NotFoundException && e.code == FILE_NOT_FOUND -> gone(job)
            e is ApiException && e.status == 416 && job.from > 0 -> {
                // The start was past the file's end: from its start then, at once.
                job.from = 0
                job.phase = DownloadPhase.QUEUED
                persist(job)
            }
            e is NotAuthenticatedException -> {
                job.signedOut = true
                job.phase = DownloadPhase.SIGNED_OUT
                job.error = e.message
            }
            transient(e) -> {
                job.attempts++
                val retryAfter = (e as? ApiException)?.retryAfterSeconds?.let { it * 1000 }
                job.retryAt = nowMs() + (retryAfter ?: backoffMs(job.attempts))
                job.phase = DownloadPhase.RETRYING
                job.error = e.message
            }
            else -> fail(job, DownloadPhase.FAILED, e.message ?: "The download failed")
        }
    }

    private suspend fun fail(job: Job, phase: DownloadPhase, error: String?) {
        job.phase = phase
        job.error = error
        withContext(io) { index.removeDownloadJob(job.ref.itemId, job.ref.mediaVersion, job.ref.fileName) }
        mutableEvents.tryEmit(DownloadEvent.Failed(job.ref, phase, error))
    }

    /** `404 file_not_found`: the version is gone; the partial file goes and the download moves to the current version. */
    private suspend fun gone(job: Job) {
        val ref = job.ref
        withContext(io) { store.discardPartial(ref) }
        job.length = null
        job.present = 0
        val current = try {
            source.currentVersion(ref.itemId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (transient(e)) {
                // Asked again later: the next try's 404 comes back here.
                job.attempts++
                job.retryAt = nowMs() + backoffMs(job.attempts)
                job.phase = DownloadPhase.RETRYING
                job.error = e.message
                return
            }
            null
        }
        if (current == null || ServerMediaDownloadSource.isGone(current.status) || current.mediaVersion <= ref.mediaVersion) {
            fail(job, DownloadPhase.GONE, null)
            return
        }
        val to = ref.copy(mediaVersion = current.mediaVersion)
        jobs.remove(ref)
        withContext(io) { index.removeDownloadJob(ref.itemId, ref.mediaVersion, ref.fileName) }
        val existing = jobs[to]
        if (existing == null) {
            val moved = Job(to, job.priority, job.from, seq++)
            jobs[to] = moved
            persist(moved)
        } else if (job.priority.ordinal < existing.priority.ordinal) {
            change(existing, job.priority, existing.from)
            persist(existing)
        }
        mutableEvents.tryEmit(DownloadEvent.Moved(ref, to))
    }

    private suspend fun persist(job: Job) {
        withContext(io) { index.putDownloadJob(StoredDownload(job.ref.itemId, job.ref.mediaVersion, job.ref.fileName, job.priority.wire, job.from)) }
    }

    private fun publish() {
        mutableState.value = jobs.values.associate { j ->
            j.ref to DownloadStatus(j.ref, j.priority, j.phase, j.present, j.length, j.error)
        }
        mutableBackground.value = jobs.values.count {
            it.priority == DownloadPriority.OFFLINE && it.runnable && (it.worker != null || allowed(it))
        }
    }

    // ---- One download (a worker, on control; blocking calls on io) ----

    /** The partial file a download has open and the `ETag` it was opened with. */
    private class Open {
        var partial: PartialFile? = null
        var etag: String? = null
    }

    /** Fetches [job]'s missing blocks until the file is complete; its final copy. */
    private suspend fun download(job: Job): LocalMediaFile {
        val ref = job.ref
        withContext(io) { store.local(ref) }?.let { return it }
        val open = Open()
        try {
            withContext(io) {
                store.savedPartial(ref)?.let { (length, etag) ->
                    open.etag = etag
                    open.partial = store.openPartial(ref, length, etag)
                }
            }
            while (true) {
                val p = open.partial
                if (p != null) {
                    job.length = p.length
                    job.present = p.presentBytes
                    if (p.isComplete) {
                        open.partial = null
                        return withContext(io) { store.completePartial(ref, p) }
                    }
                }
                publish()
                val background = job.priority == DownloadPriority.OFFLINE
                val limit = if (job.priority == DownloadPriority.PLAYING) playingRequestBytes else source.requestLimit(background)
                val (from, to) = if (p == null) {
                    job.from to limit?.let { job.from + it - 1 }
                } else {
                    val run = (p.missingRanges(job.from, p.length) + p.missingRanges(0, job.from)).first()
                    // A capped request still ends at a block's end, or its last block would never be complete.
                    val bs = p.map.blockSize.toLong()
                    val end = if (limit != null) minOf(run.last, ((run.first + limit - 1) / bs + 1) * bs - 1) else run.last
                    run.first to end
                }
                job.replan = false
                val presentBefore = p?.presentBytes
                val readable = source.fetch(ref, from, to, background) { response ->
                    // On this manager's thread, whatever context the transport hands the answer over in.
                    withContext(control) { take(job, response, open) }
                }
                if (!readable) throw ApiException(0, INVALID_RESPONSE, "The server's answer couldn't be read")
                // An answer that completed no block (and wasn't cut short for a new order) would be asked for again forever.
                if (presentBefore != null && open.partial === p && p.presentBytes == presentBefore && !job.replan) {
                    throw ApiException(0, INVALID_RESPONSE, "The server's answer brought nothing new")
                }
                job.attempts = 0
                job.error = null
            }
        } finally {
            val p = open.partial
            if (p != null) withContext(NonCancellable + io) { runCatching { p.close() } }
        }
    }

    /**
     * Writes [response] into [open]'s partial file, opened (again) first when there is none or the answer's length or
     * `ETag` differ from it (a changed file starts over); false when the answer can't be read.
     */
    private suspend fun take(job: Job, response: MediaResponse, open: Open): Boolean {
        val head = parseAnswer(response) ?: return false
        var current = open.partial
        if (current == null || current.length != head.total || open.etag != head.etag) {
            val old = current
            open.partial = null
            current = withContext(io) {
                if (old != null) {
                    old.closeQuietly()
                    store.discardPartial(job.ref)
                }
                store.openPartial(job.ref, head.total, head.etag, blockSize)
            }
            open.partial = current
            open.etag = head.etag
            job.length = head.total
        }
        write(job, current, response, head.start, head.end)
        return true
    }

    private class Head(val start: Long, val end: Long, val total: Long, val etag: String?)

    /** The bytes the answer carries: `206` with `Content-Range`, or a whole `200`; its strong `ETag`. */
    private fun parseAnswer(response: MediaResponse): Head? {
        val etag = response.header("ETag")?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("W/") }
        return when (response.status) {
            206 -> {
                val m = CONTENT_RANGE.matchEntire(response.header("Content-Range")?.trim() ?: return null) ?: return null
                val start = m.groupValues[1].toLongOrNull() ?: return null
                val end = m.groupValues[2].toLongOrNull() ?: return null
                val total = m.groupValues[3].toLongOrNull() ?: return null
                if (start < 0 || end < start || end >= total) return null
                Head(start, end, total, etag)
            }
            200 -> {
                val total = response.header("Content-Length")?.trim()?.toLongOrNull() ?: return null
                if (total <= 0) return null
                Head(0, total - 1, total, etag)
            }
            else -> null
        }
    }

    /** Writes the answer's body from [start] (to [end], inclusive) into [partial], piece by piece. */
    private suspend fun write(job: Job, partial: PartialFile, response: MediaResponse, start: Long, end: Long) {
        val buffer = ByteArray(READ_BYTES)
        var pos = start
        var lastPublish = nowMs()
        while (pos <= end) {
            val n = response.read(buffer, 0, minOf(buffer.size.toLong(), end - pos + 1).toInt())
            if (n < 0) break
            if (n == 0) continue
            val at = pos
            withContext(io) { partial.write(at, buffer, 0, n) }
            pos += n
            job.present = partial.presentBytes
            if (nowMs() - lastPublish >= PUBLISH_INTERVAL_MS) {
                lastPublish = nowMs()
                publish()
            }
            // Reprioritised (or moved): this request stops here and the next one follows the new order.
            if (job.replan) break
        }
        if (pos <= end && !job.replan) throw NetworkException("The download was cut off")
    }

    companion object {
        /** Downloads at a time. */
        const val DEFAULT_PARALLEL: Int = 3

        /** The largest request while a file plays: 8 MiB. */
        const val PLAYING_REQUEST_BYTES: Long = 8L * 1024 * 1024

        /** The longest pause before a retry. */
        const val MAX_BACKOFF_MS: Long = 60_000

        private const val READ_BYTES = 64 * 1024
        private const val PUBLISH_INTERVAL_MS = 250L
        private const val FILE_NOT_FOUND = "file_not_found"
        private const val INVALID_RESPONSE = "invalid_response"
        private val CONTENT_RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""")

        /** The pause before retry [attempt] (1, 2, …): 1 s doubling up to [MAX_BACKOFF_MS]. */
        fun backoffMs(attempt: Int): Long = minOf(MAX_BACKOFF_MS, 1000L shl minOf(attempt - 1, 16).coerceAtLeast(0))

        /** Failures worth trying again: no answer, a busy or failing server. */
        fun transient(e: Exception): Boolean = when (e) {
            is NetworkException -> true
            is ApiException -> e.status == 0 || e.status == 408 || e.status == 429 || e.status >= 500
            else -> false
        }
    }
}
