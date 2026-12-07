package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.offline.CachedCopy
import io.siggi.togethertunes.shared.offline.DownloadEvent
import io.siggi.togethertunes.shared.offline.DownloadPriority
import io.siggi.togethertunes.shared.offline.LocalMediaFile
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.sync.ChosenSource
import io.siggi.togethertunes.shared.sync.PlaySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** How an entry's file is on the device, for the debug overlay. */
enum class CacheKind {
    /** A complete copy on the device: played from it. */
    LOCAL,

    /** Partly in the cache (or queued for it): the rest is fetched as it plays or is pre-cached. */
    PARTIAL,

    /** Nothing on the device: streamed (or fetched as it plays). */
    STREAM,
}

/**
 * An entry of the playing room or alone mode as the cache sees it ([PlaybackCache.status]): [position] 0 is the
 * current entry, 1 the next, …; [fileName] is the chosen file (null: no source yet).
 */
data class EntryCacheStatus(
    val position: Int,
    val entryId: String,
    val fileName: String?,
    val kind: CacheKind,
    /** How much of the file is here (0..100), for [CacheKind.PARTIAL]. */
    val percent: Int = 0,
) {
    /** "local", "partial n %" or "stream". */
    val label: String
        get() = when (kind) {
            CacheKind.LOCAL -> "local"
            CacheKind.PARTIAL -> "partial $percent %"
            CacheKind.STREAM -> "stream"
        }

    /** The debug overlay's line, e.g. `Cache now: local (audio.m4a)` or `Cache +2: partial 40 % (mezz.mp4)`. */
    val line: String
        get() = "Cache " + (if (position == 0) "now" else "+$position") + ": " + label + (fileName?.let { " ($it)" } ?: "")
}

/**
 * Cache and pre-cache during playback (PLAN.md A10) for one room or local alone mode, over the account's download
 * manager ([downloads], read on every use; null while there is none):
 *
 * - **Sources** ([media]): a server file (`/media/{id}/v/{N}/<file>`) with a complete local copy plays from it
 *   ([MediaSource.File]; any version of the item with the same file name, since all versions share one timeline).
 *   Otherwise it is read through the range cache ([MediaSource.Cached]), so the playing entry is cached by playing
 *   it. What the device has is looked up once per file ([MediaDownloads.lookup], off the players' thread; the source
 *   is null meanwhile, and [onChange] tells when it is there) and kept while the file is in use, so a file that
 *   completes while it plays isn't swapped under the player (the reader reads the complete copy by then).
 * - **Pre-caching** ([update]): the next entries of the queue, as many as the cache settings say for the network
 *   (unmetered or metered; 0: none), are downloaded with [DownloadPriority.PRECACHE] from their start, through the
 *   same files the reader uses, so a pre-cached entry that becomes the playing one simply continues. An entry that
 *   leaves the window stops (its blocks stay); one that was an offline playlist's download goes back to that.
 * - The playing and pre-cached files are **held** from eviction ([MediaDownloads.hold]), and the playing one counts
 *   as just played for the cache's order ([MediaDownloads.played]).
 * - [status]: per entry (the current one and the pre-cache window) "local", "partial n %" or "stream", for the debug
 *   overlay.
 *
 * Runs on the players' thread ([scope]'s dispatcher): call every method from it.
 */
class PlaybackCache(
    private val baseUrl: String,
    private val downloads: () -> MediaDownloads?,
    private val scope: CoroutineScope,
) {
    /** A lookup was answered: a source may be there now (the caller asks for its sources again). */
    var onChange: (() -> Unit)? = null

    private sealed class Lookup {
        data object Pending : Lookup()

        class Local(val file: LocalMediaFile) : Lookup()

        class Remote(val presentBytes: Long, val length: Long?) : Lookup()
    }

    private class Row(val entryId: String, val media: MediaSource?)

    private var watched: MediaDownloads? = null
    private val watchJobs = ArrayList<Job>()
    private val lookups = HashMap<MediaRef, Lookup>()
    private val used = HashSet<MediaRef>()
    private val completed = HashSet<MediaRef>()

    /** The last progress seen of each download (bytes present, length): a stopped one keeps its blocks. */
    private val seen = HashMap<MediaRef, Pair<Long, Long?>>()

    /** The files this cache pre-caches, and whether each was an offline playlist's download before. */
    private val mine = LinkedHashMap<MediaRef, Boolean>()
    private var state: RoomState? = null
    private var sources: ((entryId: String, item: RoomItem) -> PlaySource?)? = null
    private var rows: List<Row> = emptyList()
    private var playedRef: MediaRef? = null
    private var closed = false

    private val mutableStatus = MutableStateFlow<List<EntryCacheStatus>>(emptyList())

    /** The current entry and the pre-cache window, as they are on the device. */
    val status: StateFlow<List<EntryCacheStatus>> = mutableStatus.asStateFlow()

    /** The files pre-cached now (for tests and the debug screen). */
    val precaching: Set<MediaRef> get() = mine.keys.toSet()

    /**
     * The source of a chosen file: its complete local copy, else read through the range cache; null while the device
     * is looked at; [fallback] (streamed) for anything that isn't one of the server's versioned files, and while
     * there is no download manager.
     */
    fun media(fallback: (RoomItem, ChosenSource) -> MediaSource?): (RoomItem, ChosenSource) -> MediaSource? = { item, chosen ->
        val d = if (closed) null else downloads()
        val ref = if (d != null) mediaRefOf(baseUrl, absoluteMediaUrl(baseUrl, chosen.url)) else null
        if (d == null || ref == null) fallback(item, chosen) else sourceOf(d, ref, chosen.video)
    }

    /** Whether a source of [itemId] is still being looked up (alone mode waits rather than skipping it). */
    fun waiting(itemId: String): Boolean = lookups.any { (ref, l) -> l === Lookup.Pending && ref.itemId == itemId }

    /** Whether [ref] was downloaded completely while this cache watched (it plays from the device from now on). */
    fun isComplete(ref: MediaRef): Boolean = ref in completed

    /** A player couldn't play [media]: a local copy is looked up again next time (it may be gone). */
    fun failed(media: MediaSource) {
        if (media !is MediaSource.File) return
        lookups.entries.removeAll { (_, l) -> l is Lookup.Local && l.file.path == media.path }
    }

    /**
     * The room (or alone mode) now: [state] null while nothing plays here (requests-only mode, another window holds
     * the sound, left). [sources] resolves an entry as the player would (the listener's audio-only choice).
     */
    fun update(state: RoomState?, sources: (entryId: String, item: RoomItem) -> PlaySource?) {
        if (closed) return
        this.state = state
        this.sources = sources
        refresh()
    }

    /** Stops pre-caching (the blocks stay) and lets the held files go. */
    fun close() {
        if (closed) return
        closed = true
        unwatch()
        state = null
        sources = null
        rows = emptyList()
        mutableStatus.value = emptyList()
    }

    // ---- Internals ----

    private fun sourceOf(d: MediaDownloads, ref: MediaRef, video: Boolean): MediaSource? {
        watch(d)
        used += ref
        return when (val l = lookups[ref]) {
            null -> {
                lookup(d, ref)
                null
            }
            Lookup.Pending -> null
            is Lookup.Local -> MediaSource.File(l.file.path, hasVideo = video)
            is Lookup.Remote -> MediaSource.Cached(ref, d, hasVideo = video)
        }
    }

    private fun lookup(d: MediaDownloads, ref: MediaRef) {
        lookups[ref] = Lookup.Pending
        scope.launch {
            val found: CachedCopy? = try {
                d.lookup(ref)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (closed || watched !== d || lookups[ref] !== Lookup.Pending) return@launch
            val local = found?.local
            lookups[ref] = if (local != null) Lookup.Local(local) else Lookup.Remote(found?.presentBytes ?: 0, found?.length)
            onChange?.invoke()
            refresh()
        }
    }

    private fun watch(d: MediaDownloads) {
        if (watched === d) return
        unwatch()
        watched = d
        watchJobs += scope.launch { d.state.drop(1).collect { publish() } }
        watchJobs += scope.launch { combine(d.networkState, d.settings) { n, s -> n to s }.drop(1).collect { refresh() } }
        watchJobs += scope.launch {
            d.events.collect { e ->
                when (e) {
                    is DownloadEvent.Completed -> {
                        completed += e.ref
                        publish()
                    }
                    is DownloadEvent.Removed -> removed(e.ref)
                    else -> Unit
                }
            }
        }
    }

    /**
     * [ref]'s cached copy was deleted: a local copy looked up before is forgotten (looked up again when asked for), so
     * no player is handed a path to a file that is gone (PLAN.md A12: after playback here was off, every stored file
     * failed to open once, its eviction meanwhile unseen).
     */
    private fun removed(ref: MediaRef) {
        completed -= ref
        val gone = lookups.entries.filter { (key, l) -> key == ref || (l is Lookup.Local && l.file.ref == ref) }.map { it.key }
        if (gone.isEmpty()) return
        for (key in gone) lookups.remove(key)
        onChange?.invoke()
        refresh()
    }

    /** Lets the previous download manager's files go (its pre-caches stop) and forgets what it said. */
    private fun unwatch() {
        val d = watched ?: return
        release(d, emptySet(), null)
        d.hold(this, emptySet())
        for (j in watchJobs) j.cancel()
        watchJobs.clear()
        watched = null
        lookups.clear()
        used.clear()
        completed.clear()
        seen.clear()
        playedRef = null
    }

    /** Stops pre-caching what isn't in [wanted] any more (an entry that became [current] goes on with its reader). */
    private fun release(d: MediaDownloads, wanted: Set<MediaRef>, current: MediaRef?) {
        // Copied as pairs: an entry of the map itself goes stale once the map changes (Kotlin/Native checks).
        for ((ref, wasOffline) in mine.map { (k, v) -> k to v }) {
            if (ref in wanted) continue
            mine.remove(ref)
            if (ref == current) continue
            if (wasOffline) d.setPriority(ref, DownloadPriority.OFFLINE) else d.cancel(ref)
        }
    }

    private fun refresh() {
        if (closed) return
        val d = downloads()
        val s = state
        val resolve = sources
        if (d == null || s == null || resolve == null) {
            // Nothing holds the files now, so they may be evicted meanwhile: each eviction is announced ([removed]).
            if (d == null) unwatch() else if (watched === d) {
                release(d, emptySet(), null)
                d.hold(this, emptySet())
            }
            rows = emptyList()
            mutableStatus.value = emptyList()
            return
        }
        watch(d)
        val net = d.networkState.value
        val settings = d.settings.value
        val count = (if (net.metered) settings.precacheMetered else settings.precacheUnmetered).coerceAtLeast(0)
        val cur = s.current?.takeIf { it.status == EntryStatus.READY && it.item.status == EntryStatus.READY }
        val upcoming = s.queue.filter {
            it.status == EntryStatus.READY && it.item.status == EntryStatus.READY && it.entryId != cur?.entryId
        }.take(maxOf(count, 1))

        val newRows = ArrayList<Row>()
        if (cur != null) newRows += Row(cur.entryId, resolve(cur.entryId, cur.item)?.media)
        for (e in upcoming) newRows += Row(e.entryId, resolve(e.entryId, e.item)?.media)
        val curRef = if (cur != null) newRows.first().media?.let(::refOf) else null

        val wanted = LinkedHashSet<MediaRef>()
        for (row in newRows.drop(if (cur != null) 1 else 0).take(count)) {
            val ref = (row.media as? MediaSource.Cached)?.ref ?: continue
            if (ref != curRef) wanted += ref
        }
        release(d, wanted, curRef)
        for (ref in wanted) {
            if (ref in mine || ref in completed) continue
            // From its start; an offline playlist's download keeps its place to go back to afterwards.
            mine[ref] = d.state.value[ref]?.priority == DownloadPriority.OFFLINE
            d.enqueue(ref, DownloadPriority.PRECACHE, 0)
        }
        d.hold(this, newRows.mapNotNull { it.media?.let(::refOf) }.toSet())
        if (curRef != null && curRef != playedRef) d.played(curRef)
        playedRef = curRef

        // Files no longer asked for are looked up again when they are (a copy may have come or gone meanwhile).
        lookups.keys.retainAll { it in used || lookups[it] === Lookup.Pending }
        seen.keys.retainAll { it in used }
        used.clear()
        for (row in newRows) (row.media as? MediaSource.Cached)?.ref?.let { used += it }
        for ((ref, l) in lookups) if (l is Lookup.Local && newRows.any { (it.media as? MediaSource.File)?.path == l.file.path }) used += ref

        rows = newRows
        publish()
    }

    /** The file a source plays (a local copy: the version it is), or null for a streamed one. */
    private fun refOf(media: MediaSource): MediaRef? = when (media) {
        is MediaSource.Cached -> media.ref
        is MediaSource.File -> lookups.values.firstNotNullOfOrNull { l -> (l as? Lookup.Local)?.file?.takeIf { it.path == media.path }?.ref }
        is MediaSource.Url -> null
    }

    private fun publish() {
        val d = watched
        val states = d?.state?.value.orEmpty()
        mutableStatus.value = rows.mapIndexed { i, row ->
            val position = if (state?.current?.entryId == rows.first().entryId) i else i + 1
            val media = row.media
            val name = when (media) {
                is MediaSource.Cached -> media.fileName
                is MediaSource.File -> media.path.substringAfterLast('/')
                is MediaSource.Url -> media.url.substringBefore('#').substringBefore('?').substringAfterLast('/')
                null -> null
            }
            when (media) {
                is MediaSource.File -> EntryCacheStatus(position, row.entryId, name, CacheKind.LOCAL, 100)
                is MediaSource.Cached -> {
                    val ref = media.ref
                    val st = states[ref]
                    if (st != null) seen[ref] = st.presentBytes to st.length
                    val remote = lookups[ref] as? Lookup.Remote
                    val (present, length) = seen[ref] ?: remote?.let { it.presentBytes to it.length } ?: (0L to null)
                    when {
                        ref in completed -> EntryCacheStatus(position, row.entryId, name, CacheKind.LOCAL, 100)
                        st != null || present > 0 -> EntryCacheStatus(position, row.entryId, name, CacheKind.PARTIAL, percent(present, length))
                        else -> EntryCacheStatus(position, row.entryId, name, CacheKind.STREAM)
                    }
                }
                else -> EntryCacheStatus(position, row.entryId, name, CacheKind.STREAM)
            }
        }
    }

    private fun percent(present: Long, length: Long?): Int =
        if (length == null || length <= 0) 0 else (present * 100 / length).toInt().coerceIn(0, 100)
}
