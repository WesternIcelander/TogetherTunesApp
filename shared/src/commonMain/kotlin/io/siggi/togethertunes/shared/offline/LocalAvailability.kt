package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.RoomItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What adding or playing a song says that can't play here (offline, no local copy). */
const val NOT_ON_DEVICE = "This song isn't on this device."

/**
 * The items with a complete copy on the device, by the files local alone mode plays: [audio] (`audio.m4a`, any
 * version) and [video] (`mezz.mp4`, any version). Read from the media index ([localItemsOf]); the file system stays the
 * truth, so a copy the OS deleted behind the app's back still counts here until the index is checked, and the player
 * then skips it (its read fails).
 */
data class LocalItemSet(val audio: Set<String> = emptySet(), val video: Set<String> = emptySet()) {
    /** [itemId] has a complete copy of a file alone mode can play. */
    fun has(itemId: String): Boolean = itemId in audio || itemId in video

    /** With [ref]'s file counted (a download just completed). */
    fun with(ref: MediaRef): LocalItemSet = when (ref.fileName) {
        AUDIO_FILE -> if (ref.itemId in audio) this else copy(audio = audio + ref.itemId)
        VIDEO_FILE -> if (ref.itemId in video) this else copy(video = video + ref.itemId)
        else -> this
    }

    companion object {
        const val AUDIO_FILE = "audio.m4a"
        const val VIDEO_FILE = "mezz.mp4"
    }
}

/** The complete [files] of the media index as a [LocalItemSet]. */
fun localItemsOf(files: List<MediaFile>): LocalItemSet {
    val audio = HashSet<String>()
    val video = HashSet<String>()
    for (f in files) {
        if (!f.complete) continue
        when (f.fileName) {
            LocalItemSet.AUDIO_FILE -> audio += f.itemId
            LocalItemSet.VIDEO_FILE -> video += f.itemId
        }
    }
    return LocalItemSet(audio, video)
}

/**
 * What can play on this device now (PLAN.md A10 "Alone mode offline"): while the server can be reached ([offline]
 * false) everything can (streamed, cached as it plays); while it can't, only items with a complete local copy
 * ([local]). The lists grey out the rest ([greyed]), and alone mode neither plays, queues nor autoplays it.
 */
data class Availability(val offline: Boolean = false, val local: LocalItemSet = LocalItemSet()) {
    /** [itemId] can be played or queued here now. */
    fun playable(itemId: String): Boolean = !offline || local.has(itemId)

    /** [itemId] is shown greyed out (offline, no local copy). */
    fun greyed(itemId: String): Boolean = !playable(itemId)

    /**
     * Whether [item] has to play as audio here now: offline, a video item whose video isn't on the device but whose
     * audio is (offline playlists keep `audio.m4a`, and `mezz.mp4` only with their video option).
     */
    fun audioOnly(item: RoomItem): Boolean =
        offline && item.kind == ItemKind.VIDEO && item.id !in local.video && item.id in local.audio

    companion object {
        /** Online: everything can play. */
        val ONLINE = Availability()
    }
}

/**
 * Keeps [state] (the [Availability] of one account) current: [offline] as the server's reachability says, and the
 * local copies read from the media index ([read], off the main thread) at [start], whenever the app goes offline (what
 * the cache evicted or the user unpinned meanwhile drops out), on [refresh], and a download completing ([watch]) adds
 * its item at once.
 */
class LocalAvailability(
    private val offline: StateFlow<Boolean>,
    private val read: suspend () -> List<MediaFile>?,
    parentScope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : AutoCloseable {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    private val mutableState = MutableStateFlow(Availability(offline.value))
    private var readJob: Job? = null
    private var again = false
    private var downloadsJob: Job? = null
    private var watched: MediaDownloads? = null

    /** What can play here now. */
    val state: StateFlow<Availability> = mutableState.asStateFlow()

    /** Starts following [offline] and reads the index. */
    fun start() {
        scope.launch {
            offline.collect { off ->
                mutableState.update { it.copy(offline = off) }
                if (off) refresh()
            }
        }
        refresh()
    }

    /** Reads the media index again (a read already running reads once more after it). */
    fun refresh() {
        if (readJob?.isActive == true) {
            again = true
            return
        }
        readJob = scope.launch {
            do {
                again = false
                val files = try {
                    withContext(io) { read() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (files != null) {
                    val set = localItemsOf(files)
                    mutableState.update { it.copy(local = set) }
                }
            } while (again)
        }
    }

    /** Follows [downloads]' completed and evicted files (null: none, the account's downloads stopped). */
    fun watch(downloads: MediaDownloads?) {
        if (watched === downloads) return
        downloadsJob?.cancel()
        downloadsJob = null
        watched = downloads
        if (downloads == null) return
        downloadsJob = scope.launch {
            downloads.events.collect { e ->
                when (e) {
                    is DownloadEvent.Completed -> mutableState.update { it.copy(local = it.local.with(e.ref)) }
                    // An evicted file: the index says what is still here.
                    is DownloadEvent.Removed -> refresh()
                    else -> Unit
                }
            }
        }
        refresh()
    }

    override fun close() {
        scope.cancel()
    }
}
