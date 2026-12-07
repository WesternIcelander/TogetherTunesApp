package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.CoverFiles
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Job as CoroutineJob

/** Where an item of an offline playlist is ([OfflinePlaylists.state]). */
enum class OfflineItemState {
    /** A copy plays offline and nothing more is fetched for it (also a kept copy of an item purged on the server). */
    AVAILABLE,

    /** A file of it is queued or downloading ([OfflineItemStatus.playable]: an older copy plays meanwhile). */
    DOWNLOADING,

    /** A newer version waits for an unmetered network (open question 5); the older copy plays meanwhile. */
    WAITING_FOR_WIFI,

    /**
     * No copy, and none can be downloaded: the item isn't ready on the server (purged, failed, still being made) or
     * its download failed. Not retried until the item changes or the playlist is made available offline again.
     */
    UNAVAILABLE,
}

/**
 * An item of an offline playlist: its [state], whether a complete copy of its audio plays offline ([playable]; of an
 * older version: [outdated]), and the progress of its downloads ([presentBytes] of [totalBytes], null: not known yet;
 * [phase]: the download manager's, e.g. waiting for an unmetered network).
 */
data class OfflineItemStatus(
    val state: OfflineItemState,
    val playable: Boolean,
    val outdated: Boolean = false,
    val presentBytes: Long = 0,
    val totalBytes: Long? = null,
    val phase: DownloadPhase? = null,
)

/**
 * A playlist available offline ([video]: its video items' `mezz.mp4` too): how many distinct [items] it has, how many
 * are [available] (nothing more to fetch), [playable] (a copy plays offline), [downloading] (or waiting for Wi-Fi), and
 * [unavailable]; the progress of its downloads ([presentBytes] of [totalBytes], null while a length isn't known).
 */
data class OfflinePlaylistStatus(
    val playlistId: String,
    val video: Boolean,
    val items: Int,
    val available: Int,
    val playable: Int,
    val downloading: Int,
    val unavailable: Int,
    val presentBytes: Long = 0,
    val totalBytes: Long? = 0,
) {
    /** Nothing is being fetched for it any more. */
    val done: Boolean get() = downloading == 0
}

/**
 * What [OfflinePlaylists] shows: the account's [storedPlaylists] (its own, Liked Songs too: those can be made available
 * offline), Liked Songs' id ([likedSongsId]), the playlists available offline ([playlists]) and their items ([items], by
 * item id). [loaded] once the first pass is done.
 */
data class OfflineState(
    val loaded: Boolean = false,
    val likedSongsId: String? = null,
    val storedPlaylists: Set<String> = emptySet(),
    val playlists: Map<String, OfflinePlaylistStatus> = emptyMap(),
    val items: Map<String, OfflineItemStatus> = emptyMap(),
)

/**
 * "Available offline" (PLAN.md A10) for one account: playlists (and Liked Songs) made available offline, with their
 * video option, kept on the device.
 *
 * - **Pins** the items of each offline playlist ([OfflineStore.pin]) and keeps their files in the pinned store:
 *   `audio.m4a`, `cover.jpg` and `cover-thumb.jpg`, plus `mezz.mp4` of video items when the playlist's video option is on (open question
 *   5). Every other file (and every file of an item no offline playlist holds any more) goes back to the cache, where
 *   it is purgeable, by a rename ([MediaStore.moveTo]); nothing is deleted or fetched again.
 * - **Downloads what's missing** with [DownloadPriority.OFFLINE] (waiting for an unmetered network unless "Download on
 *   mobile data" is on: [MediaDownloads]), and cancels the offline downloads nothing wants any more.
 * - **Follows the playlists:** [reconcile] after each offline sync ([OfflineSync]) downloads new entries and unpins
 *   removed ones unless another offline playlist holds them; a playlist deleted on the server loses its pins.
 * - **Outdated copies** (the synced item's `mediaVersion` is newer): the new version is downloaded on an unmetered
 *   network only (open question 5: replaced on Wi-Fi), the old copy keeps playing until the new one is complete, and
 *   only then is the old file deleted.
 * - **Items that can't be downloaded** (not `ready` on the server, e.g. `purged`; or a download that failed or found
 *   the file gone): a copy already there is kept (Q5); one without a copy shows as [OfflineItemState.UNAVAILABLE] and
 *   isn't retried (until its version changes, or the playlist is made available offline again).
 *
 * Its state is kept on [control]; the store's blocking calls run on [io], which must be the download manager's
 * ([MediaDownloads.storeDispatcher]), since the media store is used from one thread at a time.
 */
class OfflinePlaylists(
    private val store: MediaStore,
    private val index: OfflineStore,
    private val downloads: MediaDownloads,
    private val network: NetworkMonitor,
    parentScope: CoroutineScope,
    private val control: CoroutineContext = Dispatchers.Default.limitedParallelism(1),
    private val io: CoroutineDispatcher = downloads.storeDispatcher,
) : AutoCloseable {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[CoroutineJob]) + control)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var started = false

    /** Files whose download failed for good (or found them gone): not asked for again by [reconcile]. */
    private val failed = HashSet<MediaRef>()

    /** Versions the download manager moved on from (gone on the server) to the newer one it fetches instead. */
    private val moved = HashMap<MediaRef, MediaRef>()

    /** The last pass's result, for the state (combined with the downloads' progress). */
    private var plan: Plan = Plan()

    private val mutableState = MutableStateFlow(OfflineState())

    /** The playlists available offline and their items, kept up to date. */
    val state: StateFlow<OfflineState> = mutableState.asStateFlow()

    /** Starts following the downloads and the network, and makes a first pass. */
    fun start() {
        scope.launch {
            if (started) return@launch
            started = true
            scope.launch { for (x in wake) pass() }
            scope.launch {
                downloads.events.collect { e ->
                    when (e) {
                        is DownloadEvent.Completed -> if (e.ref.itemId in plan.pinned) reconcile()
                        is DownloadEvent.Moved -> {
                            moved[e.ref] = e.to
                            if (e.ref.itemId in plan.pinned) reconcile()
                        }
                        is DownloadEvent.Failed -> {
                            failed += e.ref
                            if (e.ref.itemId in plan.pinned) reconcile()
                        }
                        // Only cached files of items no offline playlist pins are evicted or cleared.
                        is DownloadEvent.Removed -> Unit
                    }
                }
            }
            scope.launch {
                downloads.state.collect { publish() }
            }
            scope.launch {
                var last: NetworkState? = null
                network.state.collect { st ->
                    val before = last
                    last = st
                    // Metered ↔ unmetered decides whether outdated copies are replaced.
                    if (before != null && before.metered != st.metered) reconcile()
                }
            }
            reconcile()
        }
    }

    /**
     * Makes playlist [playlistId] available offline ([on], with [video]: the video items' `mezz.mp4` too), or not (its
     * items are unpinned, their files moved back to the cache, unless another offline playlist holds them). Making it
     * available again asks again for files whose download failed before.
     */
    fun setAvailableOffline(playlistId: String, on: Boolean, video: Boolean = false) {
        scope.launch {
            val items = withContext(io) {
                index.setAvailableOffline(playlistId, on, video)
                index.playlistEntries(playlistId).map { it.item.id }.toSet()
            }
            if (on) failed.removeAll { it.itemId in items }
            reconcile()
        }
    }

    /**
     * Brings the pins, the stores and the downloads in line with the offline playlists as stored now: after an offline
     * sync (new or removed entries, new media versions), and whenever something changed. Passes asked for while one
     * runs make one more pass.
     */
    fun reconcile() {
        wake.trySend(Unit)
    }

    override fun close() {
        scope.cancel()
    }

    // ---- One pass (on control; blocking calls on io) ----

    private enum class FileState { DONE, DOWNLOAD, WAIT_WIFI, BLOCKED }

    private class ItemPlan(
        val playable: Boolean,
        val outdated: Boolean,
        /** The essential files (audio, and the video when wanted): what decides the item's state. */
        val essential: Map<MediaRef, FileState>,
    )

    private class Plan(
        val loaded: Boolean = false,
        val likedSongsId: String? = null,
        val storedPlaylists: Set<String> = emptySet(),
        val pinned: Set<String> = emptySet(),
        val playlists: List<Pair<OfflinePlaylistSetting, List<String>>> = emptyList(),
        val items: Map<String, ItemPlan> = emptyMap(),
        val enqueue: List<MediaRef> = emptyList(),
    )

    private suspend fun pass() {
        val failedNow = HashSet(failed)
        // Downloads the manager gave up on (also before this pass followed its events).
        for ((ref, st) in downloads.state.value) {
            if (st.phase == DownloadPhase.FAILED || st.phase == DownloadPhase.GONE) failedNow += ref
        }
        failed.addAll(failedNow)
        val movedNow = HashMap(moved)
        val metered = network.state.value.let { !it.online || it.metered }
        val next = try {
            withContext(io) { plan(failedNow, movedNow, metered) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The database or the stores failed: the next pass tries again.
            return
        }
        plan = next
        val wanted = next.enqueue.toSet()
        for (ref in next.enqueue) {
            if (ref !in downloads.state.value && ref !in failed) downloads.enqueue(ref, DownloadPriority.OFFLINE)
        }
        // Offline downloads nothing wants any more (unpinned, video off, a replacement on a metered network).
        for ((ref, st) in downloads.state.value) {
            if (st.priority == DownloadPriority.OFFLINE && ref !in wanted) downloads.cancel(ref)
        }
        publish()
    }

    /** The blocking part of a pass: pins, stores, old versions; what to download and each item's files. */
    private fun plan(failed: Set<MediaRef>, moved: Map<MediaRef, MediaRef>, metered: Boolean): Plan {
        val settings = index.offlinePlaylists()
        val stored = index.playlists()
        val offlineIds = settings.map { it.playlistId }.toSet()
        val video = HashMap<String, Boolean>()
        val playlists = ArrayList<Pair<OfflinePlaylistSetting, List<String>>>()
        index.transaction {
            for (s in settings) {
                val items = index.playlistEntries(s.playlistId).map { it.item.id }.distinct()
                playlists += s to items
                val have = index.pinsOf(s.playlistId).toSet()
                val now = items.toSet()
                for (id in items) {
                    if (id !in have) index.pin(id, s.playlistId)
                    video[id] = (video[id] ?: false) || s.video
                }
                for (id in have - now) index.unpin(id, s.playlistId)
            }
            // Pins of a playlist that is no longer offline (nothing should leave them, but they'd pin forever).
            for (id in index.pinnedItems()) {
                for (p in index.pinnedBy(id)) if (p !in offlineIds) index.unpin(id, p)
            }
        }
        val pinned = index.pinnedItems().toSet()

        // Each complete file in the store its pins say.
        for (row in index.allMediaFiles()) {
            if (!row.complete) continue
            val ref = refOrNull(row.itemId, row.mediaVersion, row.fileName) ?: continue
            val target = if (row.itemId in pinned && pinnedFile(row.fileName, video[row.itemId] == true)) MediaStoreKind.PINNED else MediaStoreKind.CACHE
            if (row.store != target) attempt { store.moveTo(ref, target) }
        }

        val enqueue = ArrayList<MediaRef>()
        val items = HashMap<String, ItemPlan>()
        for (id in pinned) {
            val item = index.item(id) ?: continue
            val essential = LinkedHashMap<MediaRef, FileState>()
            var playable = false
            var outdated = false
            for (name in wantedFiles(item, video[id] == true)) {
                val first = refOrNull(id, item.mediaVersion, name) ?: continue
                var ref = first
                while (true) ref = moved[ref]?.takeIf { it.mediaVersion > ref.mediaVersion } ?: break
                val current = store.local(ref)
                val older = index.mediaFiles(id).filter { it.fileName == name && it.complete && it.mediaVersion != ref.mediaVersion }
                    .mapNotNull { refOrNull(it.itemId, it.mediaVersion, it.fileName) }
                val state = if (current != null) {
                    // The new version is complete: only now do the old ones go.
                    for (old in older) attempt { store.delete(old) }
                    FileState.DONE
                } else {
                    val olderCopy = older.any { attempt { store.local(it) } != null }
                    if (name == AUDIO && olderCopy) {
                        playable = true
                        outdated = true
                    }
                    when {
                        item.status != ItemStatus.READY || ref in failed -> FileState.BLOCKED
                        olderCopy && metered -> FileState.WAIT_WIFI
                        else -> {
                            enqueue += ref
                            FileState.DOWNLOAD
                        }
                    }
                }
                if (name == AUDIO && state == FileState.DONE) playable = true
                if (name != COVER && name != COVER_THUMB) essential[ref] = state
            }
            items[id] = ItemPlan(playable, outdated && essential.entries.none { it.key.fileName == AUDIO && it.value == FileState.DONE }, essential)
        }
        return Plan(
            loaded = true,
            likedSongsId = stored.firstOrNull { it.playlist.builtin == PlaylistBuiltin.LIKES }?.playlist?.id,
            storedPlaylists = stored.map { it.playlist.id }.toSet(),
            pinned = pinned,
            playlists = playlists,
            items = items,
            enqueue = enqueue,
        )
    }

    private fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (_: Exception) {
        // A file in use (Windows) or a store error: the next pass tries again.
        null
    }

    /** The state from the last pass and the downloads' progress now. */
    private fun publish() {
        val p = plan
        val progress = downloads.state.value
        val items = HashMap<String, OfflineItemStatus>()
        for ((id, ip) in p.items) {
            var present = 0L
            var total: Long? = 0L
            var phase: DownloadPhase? = null
            for ((ref, fs) in ip.essential) {
                if (fs != FileState.DOWNLOAD) continue
                val st = progress[ref]
                present += st?.presentBytes ?: 0
                total = if (total == null || st?.length == null) null else total + st.length
                if (phase == null) phase = st?.phase
            }
            val states = ip.essential.values
            val state = when {
                states.any { it == FileState.DOWNLOAD } -> OfflineItemState.DOWNLOADING
                states.any { it == FileState.WAIT_WIFI } -> OfflineItemState.WAITING_FOR_WIFI
                ip.playable -> OfflineItemState.AVAILABLE
                else -> OfflineItemState.UNAVAILABLE
            }
            val downloading = state == OfflineItemState.DOWNLOADING
            items[id] = OfflineItemStatus(
                state = state,
                playable = ip.playable,
                outdated = ip.outdated,
                presentBytes = if (downloading) present else 0,
                totalBytes = if (downloading) total else 0,
                phase = if (downloading) phase else null,
            )
        }
        val playlists = LinkedHashMap<String, OfflinePlaylistStatus>()
        for ((s, ids) in p.playlists) {
            val its = ids.mapNotNull { items[it] }
            var total: Long? = 0L
            for (i in its) total = if (total == null || i.totalBytes == null) null else total + i.totalBytes
            playlists[s.playlistId] = OfflinePlaylistStatus(
                playlistId = s.playlistId,
                video = s.video,
                items = ids.size,
                available = its.count { it.state == OfflineItemState.AVAILABLE },
                playable = its.count { it.playable },
                downloading = its.count { it.state == OfflineItemState.DOWNLOADING || it.state == OfflineItemState.WAITING_FOR_WIFI },
                unavailable = its.count { it.state == OfflineItemState.UNAVAILABLE } + (ids.size - its.size),
                presentBytes = its.sumOf { it.presentBytes },
                totalBytes = total,
            )
        }
        mutableState.value = OfflineState(p.loaded, p.likedSongsId, p.storedPlaylists, playlists, items)
    }

    companion object {
        const val AUDIO = "audio.m4a"
        const val VIDEO = "mezz.mp4"
        const val COVER = CoverFiles.COVER
        const val COVER_THUMB = CoverFiles.THUMB

        /**
         * The files an offline playlist keeps of [item]: `audio.m4a`, the cover and its thumbnail (for lists), plus
         * `mezz.mp4` with the video option for a video item that isn't presented as audio.
         */
        fun wantedFiles(item: ItemSummary, video: Boolean): List<String> =
            if (video && item.kind == ItemKind.VIDEO && !item.presentAsAudio) listOf(AUDIO, VIDEO, COVER, COVER_THUMB)
            else listOf(AUDIO, COVER, COVER_THUMB)

        /** Whether [fileName] of a pinned item belongs in the pinned store ([video]: the video option is on). */
        fun pinnedFile(fileName: String, video: Boolean): Boolean =
            fileName == AUDIO || fileName == COVER || fileName == COVER_THUMB || (video && fileName == VIDEO)

        private fun refOrNull(itemId: String, mediaVersion: Int, fileName: String): MediaRef? = try {
            MediaRef(itemId, mediaVersion, fileName)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
