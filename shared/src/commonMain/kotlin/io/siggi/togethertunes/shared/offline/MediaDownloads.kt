package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.MediaResponse
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.NotAuthenticatedException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.sync.SyncLog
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

/** The bytes the [pinned] and [cache] stores take, and the cache's limit now ([MediaStore.cacheLimit]). */
data class StoreSizes(val pinned: Long, val cache: Long, val cacheLimit: Long)

/** A download in [MediaDownloads.state]: [presentBytes] of [length] (null: not known yet) are on the device. */
data class DownloadStatus(
    val ref: MediaRef,
    val priority: DownloadPriority,
    val phase: DownloadPhase,
    val presentBytes: Long = 0,
    val length: Long? = null,
    /** Why it failed ([DownloadPhase.FAILED], [DownloadPhase.RETRYING]): the server's message or the app's own. */
    val error: String? = null,
    /** A player waits for its bytes or its read-ahead ([MediaReader]): first in the queue, whatever [priority] says. */
    val urgent: Boolean = false,
)

/**
 * What the device has of a file ([MediaDownloads.lookup]): a complete copy ([local], possibly of another version of
 * the item), else [presentBytes] of [length] (null: not known) in the cache's partial file.
 */
data class CachedCopy(val local: LocalMediaFile?, val presentBytes: Long = 0, val length: Long? = null)

/** What happened to a download ([MediaDownloads.events]). */
sealed interface DownloadEvent {
    val ref: MediaRef

    /** Complete, renamed to its final name ([file]). */
    data class Completed(override val ref: MediaRef, val file: LocalMediaFile) : DownloadEvent

    /** [ref]'s version is gone on the server: the download moved to the item's current version [to]. */
    data class Moved(override val ref: MediaRef, val to: MediaRef) : DownloadEvent

    /** Stopped for good ([DownloadPhase.FAILED] or [DownloadPhase.GONE]). */
    data class Failed(override val ref: MediaRef, val phase: DownloadPhase, val error: String?) : DownloadEvent

    /**
     * [ref]'s cached copy was deleted (evicted, or Clear cache): a path to it handed out earlier leads nowhere now
     * (PLAN.md A12, the stored files that stopped opening).
     */
    data class Removed(override val ref: MediaRef) : DownloadEvent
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
 * - **Logs only failures** (to [SyncLog]: the file name, the failure's kind and status, the retry), never a URL or a
 *   message, and no URL carries a `sig` (the bearer header is used).
 *
 * - **Play while downloading** (PLAN.md A10): players read through [openReader] ([MediaReader]) instead of streaming
 *   from the server, so a file is fetched once and whatever plays is stored at the same time. A read of bytes that
 *   aren't here yet waits: its range goes to the front of the queue ("urgent", above every priority) and is handed to
 *   the read as the bytes arrive, not after the whole block or request. With no read waiting, the [readAheadBytes]
 *   after the last read are urgent; once they are here, the rest of the file follows in background order (from the
 *   position to the end, then the start). A read fails after [readTimeoutMs], or at once when the device is offline
 *   or the download failed for good.
 * - **Eviction** ([evict]) runs after each completed download, when a reader opens and every [EVICT_EVERY_BYTES]
 *   written; it never deletes a file that is downloading (or queued), read or held ([hold]). Each deleted file is
 *   announced ([DownloadEvent.Removed]) and logged to [SyncLog] (its name, and the cache's size and limit and the free
 *   space against its floor: why it went).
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
    private val readAheadBytes: Long = READ_AHEAD_BYTES,
    private val readTimeoutMs: Long = READ_TIMEOUT_MS,
) : AutoCloseable {
    private class Job(val ref: MediaRef, var priority: DownloadPriority, var from: Long, val seq: Long) {
        var phase = DownloadPhase.QUEUED
        var worker: CoroutineJob? = null
        var stopping: CoroutineJob? = null
        var attempts = 0
        var retryAt = 0L

        /** [retryAt] is the server's `Retry-After` (kept also while a reader waits). */
        var serverRetry = false

        /** When the last attempt failed ([nowMs]). */
        var failedAt = 0L
        var length: Long? = null
        var present = 0L
        var error: String? = null
        var replan = false
        var signedOut = false

        /** A reader waits for its bytes or read-ahead: first in the queue, in playing-sized requests. */
        var urgent = false

        /** The running request's next byte (null: none running) and its last (null: to the end). */
        var reqPos: Long? = null
        var reqEnd: Long? = null

        /** The bytes the running (or last) request wrote. */
        var reqWritten = 0L

        val runnable: Boolean get() = phase != DownloadPhase.FAILED && phase != DownloadPhase.GONE && !signedOut
        val rank: Int get() = if (urgent) DownloadPriority.PLAYING.ordinal else priority.ordinal
        val playing: Boolean get() = urgent || priority == DownloadPriority.PLAYING
    }

    /**
     * A file in use, by its download and its readers (one per file, so they share one [PartialFile] and the bytes
     * written into blocks not yet complete): [partial] while it is fetched, [local] once it is complete. On control.
     */
    internal class SharedFile(val ref: MediaRef) {
        var partial: PartialFile? = null
        var etag: String? = null
        var contentType: String? = null
        var local: LocalMediaFile? = null
        var users = 0
        val opening = Mutex()
        val readers = ArrayList<MediaReader>()
        val waits = ArrayList<ReadWait>()

        /** Counts changes (bytes written, completed, failed, the network): waiting reads look again. */
        val changed = MutableStateFlow(0L)

        /** Reads of this file end with this (the version is gone on the server). */
        var gone: String? = null

        fun tick() {
            changed.value = changed.value + 1
        }
    }

    /** A read waiting for its bytes; [seq] orders it among the readers' reads ([MediaReader.lastRead]). */
    internal class ReadWait(val reader: MediaReader, val offset: Long, val seq: Long)

    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[CoroutineJob]) + control)

    /** Where the media store's blocking calls run (one at a time): others using the same store ([OfflinePlaylists]) run theirs here too. */
    val storeDispatcher: CoroutineDispatcher get() = io

    private val jobs = LinkedHashMap<MediaRef, Job>()
    private val shared = HashMap<MediaRef, SharedFile>()
    private val closing = HashMap<MediaRef, CoroutineJob>()
    private val closedState = MutableStateFlow(false)
    private var readSeq = 0L
    private var openSeq = 0L
    private var evicting = false
    private var evictAgain = false
    private var writtenSinceEvict = 0L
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

    /** Files players and pre-caches hold ([hold]) by their owner: never evicted. On control. */
    private val held = HashMap<Any, Set<MediaRef>>()

    private val mutableSettings = MutableStateFlow(CacheSettings())

    /** The cache settings (the pre-cache counts, "Download on mobile data"), read at [start] and on [settingsChanged]. */
    val settings: StateFlow<CacheSettings> = mutableSettings.asStateFlow()

    /** The device's network, as the downloads follow it. */
    val networkState: StateFlow<NetworkState> get() = network.state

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
                val settings = index.cacheSettings
                mutableSettings.value = settings
                downloadOnMobileData = settings.downloadOnMobileData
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
                    for (f in shared.values) if (f.waits.isNotEmpty()) f.tick()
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
            enqueueNow(ref, priority, from)
            schedule()
        }
    }

    private suspend fun enqueueNow(ref: MediaRef, priority: DownloadPriority, from: Long): Job {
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
        val done = jobs.getValue(ref)
        persist(done)
        return done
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

    /**
     * Stops downloading [ref] and takes it out of the queue; its blocks stay (a later download goes on from them). A
     * file a player reads ([openReader]) goes on in background order instead (it plays).
     */
    fun cancel(ref: MediaRef) {
        scope.launch {
            val reading = jobs[ref]
            if (reading != null && shared[ref]?.readers?.isNotEmpty() == true) {
                if (reading.priority == DownloadPriority.OFFLINE) {
                    change(reading, DownloadPriority.PRECACHE, reading.from)
                    persist(reading)
                }
                schedule()
                return@launch
            }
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
            val settings = withContext(io) { index.cacheSettings }
            mutableSettings.value = settings
            downloadOnMobileData = settings.downloadOnMobileData
            schedule()
        }
    }

    /**
     * The files [owner] (a room's or alone mode's playback cache) plays or pre-caches: kept by eviction, partial or
     * complete, until [owner] holds others (an empty set lets them go).
     */
    fun hold(owner: Any, refs: Set<MediaRef>) {
        scope.launch {
            if (refs.isEmpty()) held.remove(owner) else held[owner] = refs
        }
    }

    /** [ref] starts playing: the cache's least-recently-played order counts it as just played. */
    fun played(ref: MediaRef) {
        scope.launch {
            withContext(io) {
                try {
                    store.played(ref)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Only the eviction order.
                }
            }
        }
    }

    /**
     * What the device has of [ref]: its complete copy, else a complete copy of another version of the item with the
     * same file name (newest first; every version shares one timeline), else how much of it the cache holds.
     */
    suspend fun lookup(ref: MediaRef): CachedCopy = withContext(control) {
        shared[ref]?.local?.let { return@withContext CachedCopy(it, it.size, it.size) }
        val job = jobs[ref]
        val local = withContext(io) {
            store.local(ref) ?: store.localCopies(ref.itemId).firstOrNull { it.ref.fileName == ref.fileName }
        }
        when {
            local != null -> CachedCopy(local, local.size, local.size)
            job != null && job.length != null -> CachedCopy(null, job.present, job.length)
            else -> {
                val open = shared[ref]?.partial
                if (open != null) {
                    CachedCopy(null, open.presentBytes, open.length)
                } else {
                    withContext(io) {
                        val (length, etag) = store.savedPartial(ref) ?: return@withContext CachedCopy(null)
                        CachedCopy(null, store.partialMap(ref, length, etag)?.presentBytes ?: 0, length)
                    }
                }
            }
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

    /** Stops every download (their blocks are saved; the queue stays for the next [start]); open readers fail. */
    override fun close() {
        closedState.value = true
        scope.cancel()
        // Files readers still hold save their maps now (the downloads' own do as their workers stop).
        CoroutineScope(control).launch {
            for (file in shared.values.toList()) {
                val p = file.partial ?: continue
                file.partial = null
                withContext(io) { runCatching { p.close() } }
            }
        }
    }

    /** What the two stores take on the device now (Settings → Storage), by the index. */
    suspend fun storeSizes(): StoreSizes = withContext(io) {
        StoreSizes(pinned = store.size(MediaStoreKind.PINNED), cache = store.size(MediaStoreKind.CACHE), cacheLimit = store.cacheLimit())
    }

    /**
     * Changes the cache settings (Settings → Storage) with [change]: stored, published ([settings]: the pre-cache
     * counts follow), "Download on mobile data" applied to the queue, and the cache evicted when its limit shrank.
     */
    suspend fun updateSettings(change: (CacheSettings) -> CacheSettings): CacheSettings {
        val settings = withContext(io) {
            val next = change(index.cacheSettings)
            index.cacheSettings = next
            next
        }
        withContext(control) {
            mutableSettings.value = settings
            downloadOnMobileData = settings.downloadOnMobileData
            schedule()
            requestEvict()
        }
        return settings
    }

    /**
     * Clear cache (Settings → Storage): deletes every cached file but those downloading (queued too), read or held by a
     * playback, and never anything of a pinned item or in the pinned store. Returns what was deleted.
     */
    suspend fun clearCache(): List<MediaRef> = withContext(control) {
        val keep = jobs.keys + shared.keys + held.values.flatten()
        val cleared = withContext(io) { store.clearCache(keep) }
        for (ref in cleared) mutableEvents.tryEmit(DownloadEvent.Removed(ref))
        cleared
    }

    /**
     * Deletes cached files while the cache is over its limit or the volume short of space ([MediaStore.evict]), never
     * one that is downloading (queued too) or read.
     */
    fun evict() {
        scope.launch { requestEvict() }
    }

    private fun requestEvict() {
        if (evicting) {
            evictAgain = true
            return
        }
        evicting = true
        writtenSinceEvict = 0
        scope.launch {
            try {
                do {
                    evictAgain = false
                    val keep = jobs.keys + shared.keys + held.values.flatten()
                    val evicted = withContext(io) {
                        try {
                            val why = if (SyncLog.enabled) evictionText() else ""
                            store.evict(keep).also { gone ->
                                if (gone.isNotEmpty()) SyncLog.log { "cache evicted ${gone.joinToString(",") { it.itemId + "/" + it.fileName }} ($why)" }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList() // Tried again with the next one.
                        }
                    }
                    for (ref in evicted) mutableEvents.tryEmit(DownloadEvent.Removed(ref))
                } while (evictAgain)
            } finally {
                evicting = false
            }
        }
    }

    /** Why an eviction runs, for the sync log (on io): the cache against its limit, the free space against its floor. */
    private fun evictionText(): String {
        val mb = 1024 * 1024
        val floor = index.cacheSettings.freeSpaceFloorBytes
        return "cache ${store.size(MediaStoreKind.CACHE) / mb} MB of ${store.cacheLimit() / mb} MB, free ${store.freeSpace() / mb} MB, floor ${floor / mb} MB"
    }

    // ---- Scheduling (on control) ----

    private fun change(job: Job, priority: DownloadPriority, from: Long) {
        if (job.priority == priority && job.from == from) return
        job.priority = priority
        job.from = from
        if (job.worker != null) job.replan = true
    }

    private fun allowed(job: Job): Boolean =
        net.online && (job.urgent || job.priority != DownloadPriority.OFFLINE || !net.metered || downloadOnMobileData)

    private fun waitingPhase(job: Job): DownloadPhase = when {
        !net.online -> DownloadPhase.WAITING_FOR_NETWORK
        !allowed(job) -> DownloadPhase.WAITING_FOR_UNMETERED
        retryAt(job) > nowMs() -> DownloadPhase.RETRYING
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
            .filter { it.worker == null && it.runnable && allowed(it) && retryAt(it) <= now }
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

    /**
     * When [job] may run again after a failure: its backoff, but at most [URGENT_RETRY_MS] after the failure while a
     * player waits for its bytes (a growing pause of up to a minute left a freshly started item silent for minutes,
     * PLAN.md A12), unless the server asked for the pause (`Retry-After`).
     */
    private fun retryAt(job: Job): Long =
        if (job.urgent && !job.serverRetry && job.retryAt > 0) minOf(job.retryAt, job.failedAt + URGENT_RETRY_MS) else job.retryAt

    private fun armRetryTimer(now: Long) {
        retryTimer?.cancel()
        val next = jobs.values.filter { it.worker == null && it.runnable && retryAt(it) > now }.minOfOrNull { retryAt(it) } ?: return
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
                requestEvict()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (job.worker !== self) return@launch
                job.worker = null
                failed(job, e)
                shared[job.ref]?.tick()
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
                job.failedAt = nowMs()
                job.serverRetry = retryAfter != null
                job.retryAt = job.failedAt + (retryAfter ?: backoffMs(job.attempts))
                job.phase = DownloadPhase.RETRYING
                job.error = e.message
                SyncLog.log {
                    "download ${job.ref.fileName} failed (${failureKind(e)}) attempt=${job.attempts} urgent=${job.urgent} " +
                        "retryIn=${retryAt(job) - job.failedAt}"
                }
            }
            else -> {
                SyncLog.log { "download ${job.ref.fileName} failed for good (${failureKind(e)})" }
                fail(job, DownloadPhase.FAILED, e.message ?: "The download failed")
            }
        }
    }

    /** A failure for the sync log: its class and HTTP status or code, never its message (it could name a URL). */
    private fun failureKind(e: Exception): String = when (e) {
        is NetworkException -> "network ${e.cause?.let { it::class.simpleName } ?: ""}".trim()
        is ApiException -> "${e::class.simpleName} ${e.status} ${e.code}"
        else -> e::class.simpleName ?: "error"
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
        val file = shared[ref]
        if (file != null) {
            val p = file.partial
            file.partial = null
            if (p != null) withContext(io) { p.closeQuietly() }
        }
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
                job.failedAt = nowMs()
                job.serverRetry = false
                job.retryAt = job.failedAt + backoffMs(job.attempts)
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
        if (file != null) {
            file.gone = "The file was replaced by a newer version"
            file.tick()
        }
    }

    private suspend fun persist(job: Job) {
        withContext(io) { index.putDownloadJob(StoredDownload(job.ref.itemId, job.ref.mediaVersion, job.ref.fileName, job.priority.wire, job.from)) }
    }

    private fun publish() {
        mutableState.value = jobs.values.associate { j ->
            j.ref to DownloadStatus(j.ref, j.priority, j.phase, j.present, j.length, j.error, j.urgent)
        }
        mutableBackground.value = jobs.values.count {
            it.priority == DownloadPriority.OFFLINE && it.runnable && (it.worker != null || allowed(it))
        }
    }

    // ---- One download (a worker, on control; blocking calls on io) ----

    /** Fetches [job]'s missing blocks until the file is complete; its final copy. */
    private suspend fun download(job: Job): LocalMediaFile {
        val ref = job.ref
        val file = acquire(ref)
        try {
            ensureOpen(file)
            file.local?.let { return it }
            while (true) {
                val p = file.partial
                if (p != null) {
                    job.length = p.length
                    job.present = p.presentBytes
                    if (p.isComplete) {
                        file.partial = null
                        val done = withContext(io) { store.completePartial(ref, p) }
                        file.local = done
                        file.tick()
                        return done
                    }
                }
                publish()
                val background = job.priority == DownloadPriority.OFFLINE && !job.urgent
                val limit = if (job.playing) playingRequestBytes else source.requestLimit(background)
                val (from, to) = if (p == null) {
                    job.from to limit?.let { job.from + it - 1 }
                } else {
                    // Exact to the byte: what a request cut short (reprioritised) already wrote isn't asked for again.
                    val run = (p.missingBytes(job.from, p.length) + p.missingBytes(0, job.from)).first()
                    // A capped request still ends at a block's end, or its last block would never be complete.
                    val bs = p.map.blockSize.toLong()
                    val end = if (limit != null) minOf(run.last, ((run.first + limit - 1) / bs + 1) * bs - 1) else run.last
                    run.first to end
                }
                job.replan = false
                job.reqWritten = 0
                job.reqPos = from
                job.reqEnd = to
                val readable = try {
                    source.fetch(ref, from, to, background) { response ->
                        // On this manager's thread, whatever context the transport hands the answer over in.
                        withContext(control) { take(job, response, file) }
                    }
                } finally {
                    job.reqPos = null
                    job.reqEnd = null
                }
                if (!readable) throw ApiException(0, INVALID_RESPONSE, "The server's answer couldn't be read")
                // An answer that brought no byte (and wasn't cut short for a new order) would be asked for again forever.
                // (One that wrote bytes but completed no block is fine: requests are exact to the byte, so the part of
                // a block a moov at the end or an earlier cut-short request left is asked for on its own.)
                if (p != null && file.partial === p && job.reqWritten == 0L && !job.replan) {
                    throw ApiException(0, INVALID_RESPONSE, "The server's answer brought nothing new")
                }
                job.attempts = 0
                job.error = null
            }
        } finally {
            release(file)
        }
    }

    /**
     * Writes [response] into [file]'s partial file, opened (again) first when there is none or the answer's length or
     * `ETag` differ from it (a changed file starts over); false when the answer can't be read.
     */
    private suspend fun take(job: Job, response: MediaResponse, file: SharedFile): Boolean {
        val head = parseAnswer(response) ?: return false
        response.header("Content-Type")?.trim()?.takeIf { it.isNotEmpty() }?.let { file.contentType = it }
        var current = file.partial
        if (current == null || current.length != head.total || file.etag != head.etag) {
            val old = current
            file.partial = null
            current = withContext(io) {
                if (old != null) {
                    old.closeQuietly()
                    store.discardPartial(job.ref)
                }
                store.openPartial(job.ref, head.total, head.etag, blockSize)
            }
            file.partial = current
            file.etag = head.etag
            job.length = head.total
            file.tick()
        }
        write(job, file, current, response, head.start, head.end)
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

    /**
     * Writes the answer's body from [start] (to [end], inclusive) into [partial], piece by piece; each piece goes to
     * the waiting reads at once ([SharedFile.tick]).
     */
    private suspend fun write(job: Job, file: SharedFile, partial: PartialFile, response: MediaResponse, start: Long, end: Long) {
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
            job.reqPos = pos
            job.reqWritten += n
            job.present = partial.presentBytes
            file.tick()
            writtenSinceEvict += n
            if (writtenSinceEvict >= EVICT_EVERY_BYTES) requestEvict()
            if (nowMs() - lastPublish >= PUBLISH_INTERVAL_MS) {
                lastPublish = nowMs()
                publish()
            }
            // Reprioritised (or moved): this request stops here and the next one follows the new order.
            if (job.replan) break
        }
        if (pos <= end && !job.replan) throw NetworkException("The download was cut off")
    }

    // ---- Files in use (on control) ----

    private fun acquire(ref: MediaRef): SharedFile = shared.getOrPut(ref) { SharedFile(ref) }.also { it.users++ }

    /** One user less; the last one closes the partial file (saving its map). */
    private suspend fun release(file: SharedFile) {
        withContext(NonCancellable) {
            file.users--
            if (file.users > 0) return@withContext
            if (shared[file.ref] === file) shared.remove(file.ref)
            val p = file.partial ?: return@withContext
            file.partial = null
            // Not a child of the scope: it runs also when the downloads close. A new opening of the file waits for it.
            val done = CoroutineScope(io).launch { runCatching { p.close() } }
            closing[file.ref] = done
            done.invokeOnCompletion { scope.launch { if (closing[file.ref] === done) closing.remove(file.ref) } }
        }
    }

    /** Opens [file]: its complete copy, else the partial file its saved map names (none: nothing fetched yet). */
    private suspend fun ensureOpen(file: SharedFile) {
        file.opening.withLock {
            if (file.partial != null || file.local != null) return
            closing[file.ref]?.join()
            val ref = file.ref
            val (local, partial, etag) = withContext(io) {
                val local = store.local(ref)
                if (local != null) return@withContext Triple(local, null, null)
                val (length, etag) = store.savedPartial(ref) ?: return@withContext Triple(null, null, null)
                Triple(null, store.openPartial(ref, length, etag), etag)
            }
            file.local = local
            file.partial = partial
            file.etag = etag
        }
    }

    // ---- Readers (PLAN.md A10 "Play while downloading") ----

    /**
     * A reader of [ref] for a player: reads its bytes from the device, fetching what's missing first. The file is
     * queued in background order (a pre-cache) so it becomes complete; its reads and read-ahead go first.
     */
    @Throws(Exception::class)
    suspend fun openReader(ref: MediaRef): MediaReader = withContext(control) {
        if (closedState.value) throw MediaReadException("The downloads are stopped")
        val file = acquire(ref)
        try {
            ensureOpen(file)
        } catch (e: CancellationException) {
            release(file)
            throw e
        } catch (e: Exception) {
            release(file)
            throw MediaReadException("The file couldn't be opened", e)
        }
        val reader = MediaReader(this@MediaDownloads, ref, file)
        reader.opened = openSeq++
        file.readers += reader
        // A download that failed for good starts over (the player's retry). A new one starts with the first read, at
        // what the player asks for first.
        val job = jobs[ref]
        if (file.local == null && job != null && !job.runnable) {
            enqueueNow(ref, DownloadPriority.PRECACHE, job.from)
            schedule()
        }
        requestEvict()
        reader
    }

    internal fun contentTypeOf(reader: MediaReader): String? = reader.file.contentType

    internal suspend fun length(reader: MediaReader): Long = withContext(control) {
        awaitData(reader, reader.position ?: 0) { file -> file.local?.size ?: file.partial?.length }.also { updateUrgency(reader.file) }
    }

    internal suspend fun read(reader: MediaReader, offset: Long, buffer: ByteArray, at: Int, count: Int): Int {
        require(offset >= 0 && at >= 0 && count >= 0 && at + count <= buffer.size) { "bad read" }
        if (count == 0) return 0
        return withContext(control) {
            val n = awaitData(reader, offset) { file -> tryRead(reader, file, offset, buffer, at, count) }
            reader.position = offset + maxOf(n, 0)
            reader.lastRead = readSeq++
            // What's read is here; the rest of the file follows in background order, from the position.
            if (reader.file.local == null && jobs[reader.ref] == null) {
                enqueueNow(reader.ref, DownloadPriority.PRECACHE, offset)
                schedule()
            }
            updateUrgency(reader.file)
            n
        }
    }

    /**
     * Runs [attempt] (on control) until it has an answer, waiting for the bytes at [offset] in between: the wait goes
     * to the front of the queue, and ends with [MediaReadException] after [readTimeoutMs], at once when the device is
     * offline or the download failed for good, or with [MediaReadCancelledException] when the reader is cancelled or
     * closed.
     */
    private suspend fun <T : Any> awaitData(reader: MediaReader, offset: Long, attempt: suspend (SharedFile) -> T?): T {
        val file = reader.file
        if (reader.closed) throw MediaReadCancelledException()
        val generation = reader.generation
        val wait = ReadWait(reader, offset, readSeq++)
        val deadline = nowMs() + readTimeoutMs
        var answered = false
        try {
            while (true) {
                if (reader.closed || reader.generation != generation) throw MediaReadCancelledException()
                val tick = file.changed.value
                attempt(file)?.let {
                    answered = true
                    return it
                }
                file.gone?.let { throw MediaReadException(it) }
                if (closedState.value) throw MediaReadException("The downloads are stopped")
                if (!net.online) throw MediaReadException(OFFLINE_MESSAGE)
                val job = jobs[file.ref] ?: enqueueNow(file.ref, DownloadPriority.PRECACHE, offset).also { schedule() }
                if (!job.runnable) throw MediaReadException(job.error ?: "The download failed")
                if (wait !in file.waits) file.waits += wait
                updateUrgency(file)
                val left = deadline - nowMs()
                val woke = left > 0 && withTimeoutOrNull(left) {
                    combine(file.changed, closedState) { t, c -> t != tick || c }.first { it }
                } != null
                if (!woke) throw MediaReadException(TIMEOUT_MESSAGE)
            }
        } finally {
            // Answered: the caller moves the reader's position first, then puts the urgency where it now belongs.
            if (file.waits.remove(wait) && !answered) updateUrgency(file)
        }
    }

    /** Reads what's here at [offset] (up to [count] bytes; -1 at the end), null when its first byte isn't. */
    private suspend fun tryRead(reader: MediaReader, file: SharedFile, offset: Long, buffer: ByteArray, at: Int, count: Int): Int? {
        val local = file.local
        if (local != null) {
            if (offset >= local.size) return -1
            val n = minOf(count.toLong(), local.size - offset).toInt()
            return withContext(io) {
                val h = reader.handle ?: store.openFile(local).also { reader.handle = it }
                h.read(offset, buffer, at, n)
            }.takeIf { it > 0 }
        }
        val p = file.partial ?: return null
        if (offset >= p.length) return -1
        val available = p.availableFrom(offset)
        if (available <= offset) return null
        val n = minOf(count.toLong(), available - offset).toInt()
        // Null when it was closed meanwhile (completed, renamed): looked at again.
        return withContext(io) { if (p.closed) null else p.read(offset, buffer, at, n) }?.takeIf { it > 0 }
    }

    /**
     * Puts [file]'s download where its readers need it. The newest reader that needs bytes leads (a player opens a
     * reader per request: AVPlayer asks for a seek's bytes in a new request while an older one, to the end of the
     * file, stays open and keeps reading and waiting from the start; following that one left the seek waiting until
     * the download had filled the file up to it, PLAN.md A12). Within a reader: urgent at its newest waiting read when
     * it hasn't read since; else at the first missing byte of the read-ahead after its latest read; else at its
     * waiting read. With no reader needing anything: background order from where it is.
     */
    private fun updateUrgency(file: SharedFile) {
        val job = jobs[file.ref] ?: return
        val p = file.partial
        val target: Long? = if (file.local != null) {
            null
        } else {
            file.readers.filter { !it.closed }.sortedByDescending { it.opened }.firstNotNullOfOrNull { r ->
                val wait = file.waits.filter { it.reader === r }.maxByOrNull { it.seq }
                val pos = r.position
                val ahead = when {
                    pos == null -> null
                    p == null -> pos
                    pos >= p.length -> null
                    else -> p.missingBytes(pos, minOf(p.length, pos + readAheadBytes)).firstOrNull()?.first
                }
                if (wait != null && (pos == null || wait.seq > r.lastRead)) wait.offset else ahead ?: wait?.offset
            }
        }
        urge(job, target)
    }

    /** Makes [job] urgent from [from] (null: back to its own priority). A running request that reaches it soon goes on. */
    private fun urge(job: Job, from: Long?) {
        if (from == null) {
            if (job.urgent) {
                job.urgent = false
                schedule()
            }
            return
        }
        val pos = job.reqPos
        val end = job.reqEnd
        val covered = job.worker != null && pos != null && from >= pos && from <= pos + blockSize && (end == null || from <= end)
        val was = job.urgent
        job.urgent = true
        if (covered) {
            // The running request gets there: it goes on (also when an earlier call asked it to stop), and the next
            // one starts from here.
            job.from = from
            job.replan = false
        } else {
            job.from = from
            if (job.worker != null) job.replan = true
        }
        if (!was || !covered) schedule()
    }

    internal fun cancelReads(reader: MediaReader) {
        scope.launch {
            reader.generation++
            val file = reader.file
            file.waits.removeAll { it.reader === reader }
            file.tick()
            updateUrgency(file)
        }
    }

    internal fun closeReader(reader: MediaReader) {
        if (!scope.isActive) {
            reader.closed = true
            reader.handle?.let { h -> runCatching { h.close() } }
            reader.handle = null
            return
        }
        scope.launch {
            if (reader.closed) return@launch
            reader.closed = true
            reader.generation++
            val file = reader.file
            file.readers.remove(reader)
            file.waits.removeAll { it.reader === reader }
            file.tick()
            updateUrgency(file)
            withContext(NonCancellable + io) {
                reader.handle?.let { h -> runCatching { h.close() } }
                reader.handle = null
            }
            release(file)
        }
    }

    companion object {
        /** Downloads at a time. */
        const val DEFAULT_PARALLEL: Int = 3

        /** The largest request while a file plays: 8 MiB. */
        const val PLAYING_REQUEST_BYTES: Long = 8L * 1024 * 1024

        /** The longest pause before a retry while a player waits for the file's bytes (no `Retry-After`). */
        const val URGENT_RETRY_MS: Long = 1000

        /** The longest pause before a retry. */
        const val MAX_BACKOFF_MS: Long = 60_000

        /** The read-ahead kept after a player's latest read: 4 MiB. */
        const val READ_AHEAD_BYTES: Long = 4L * 1024 * 1024

        /** How long a read waits for bytes that aren't here before it fails. */
        const val READ_TIMEOUT_MS: Long = 20_000

        /** Eviction runs after this many bytes written (a long file growing the cache while it plays). */
        const val EVICT_EVERY_BYTES: Long = 64L * 1024 * 1024

        internal const val OFFLINE_MESSAGE = "You're offline"
        internal const val TIMEOUT_MESSAGE = "The server didn't send the file in time"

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
