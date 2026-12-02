package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.offline.CacheSettings
import io.siggi.togethertunes.shared.offline.DownloadEvent
import io.siggi.togethertunes.shared.offline.MediaDownloads
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

// Settings → Storage (PLAN.md A10 "Offline UI"): what the pinned store (offline playlists) and the cache take, the
// cache's size limit, the two pre-cache counts, "Download on mobile data" and Clear cache, for the Compose and the
// SwiftUI screens. The app's own tab (the web has none); everything is this device's, per account.

/** Settings → Storage. */
data class StoragePane(
    /** The account's downloads run (the controls work); false: "Loading…". */
    val available: Boolean = false,
    /** Bytes the offline playlists' files take (null: not read yet). */
    val pinnedBytes: Long? = null,
    /** Bytes the cache takes (null: not read yet). */
    val cacheBytes: Long? = null,
    val settings: CacheSettings = CacheSettings(),
    /** Clear cache is running (its button is disabled). */
    val clearing: Boolean = false,
    /** "Cache cleared." / "Saved." */
    val status: String? = null,
    val error: String? = null,
) {
    val pinnedText: String get() = pinnedBytes?.let { StorageRules.bytesText(it) } ?: StorageRules.DASH
    val cacheText: String get() = cacheBytes?.let { StorageRules.bytesText(it) + StorageRules.OF + StorageRules.bytesText(settings.maxBytes) } ?: StorageRules.DASH
    val cacheLimit: String get() = settings.maxBytes.toString()
    val cacheLimitOptions: List<PrefOption> get() = StorageRules.limitOptions(settings.maxBytes)
    val precacheUnmetered: String get() = settings.precacheUnmetered.toString()
    val precacheMetered: String get() = settings.precacheMetered.toString()
    val precacheUnmeteredOptions: List<PrefOption> get() = StorageRules.precacheOptions(settings.precacheUnmetered)
    val precacheMeteredOptions: List<PrefOption> get() = StorageRules.precacheOptions(settings.precacheMetered)
}

/** The texts and choices of Settings → Storage. */
object StorageRules {
    const val TAB = "Storage"
    const val OFFLINE = "Available offline"
    const val OFFLINE_HINT = "Songs in playlists made available offline. They stay on this device until you turn it off."
    const val CACHE = "Cache"
    const val CACHE_HINT = "Songs kept as they play, and the next songs in the queue. The least recently played are deleted first when the cache is full."
    const val CACHE_LIMIT = "Cache size"
    const val PRECACHE_UNMETERED = "Songs to download ahead (Wi-Fi)"
    const val PRECACHE_METERED = "Songs to download ahead (mobile data)"
    const val PRECACHE_HINT = "The next songs in the queue are downloaded before they play, so they keep playing without a connection."
    const val DOWNLOAD_ON_MOBILE_DATA = "Download on mobile data"
    const val DOWNLOAD_ON_MOBILE_DATA_HINT = "Playlists made available offline download on mobile data too, not only on Wi-Fi."
    const val CLEAR_CACHE = "Clear cache"
    const val CLEAR_CACHE_HINT = "Deletes the cache. Songs available offline are kept."
    const val CLEARED = "Cache cleared."
    const val SAVED = "Saved."
    const val OFF = "Off"
    const val DASH = "–"
    const val OF = " of "

    private const val MIB = 1024L * 1024
    private const val GIB = 1024L * MIB

    /** The cache size choices. */
    val LIMITS: List<Long> = listOf(512 * MIB, 1 * GIB, 2 * GIB, 5 * GIB, 10 * GIB, 20 * GIB, 50 * GIB)

    /** The pre-cache counts (0: off). */
    val PRECACHE_COUNTS: List<Int> = listOf(0, 1, 2, 3, 5, 10)

    /** "1.5 GB", "820 MB", "12 kB", "0 kB" (binary units, as the limits). */
    fun bytesText(bytes: Long): String = when {
        bytes >= GIB -> {
            val tenths = (bytes * 10.0 / GIB).roundToLong()
            if (tenths % 10 == 0L || tenths >= 1000) "${(bytes.toDouble() / GIB).roundToLong()} GB" else "${tenths / 10}.${tenths % 10} GB"
        }
        bytes >= MIB -> "${(bytes.toDouble() / MIB).roundToLong()} MB"
        else -> "${(maxOf(0L, bytes).toDouble() / 1024).roundToLong()} kB"
    }

    /** The cache size choices, with [current] among them when it isn't one. */
    fun limitOptions(current: Long): List<PrefOption> =
        (if (current in LIMITS) LIMITS else (LIMITS + current).sorted()).map { PrefOption(it.toString(), bytesText(it)) }

    /** "Off", "1 song", "3 songs", with [current] among them when it isn't one. */
    fun precacheOptions(current: Int): List<PrefOption> =
        (if (current in PRECACHE_COUNTS) PRECACHE_COUNTS else (PRECACHE_COUNTS + current).sorted()).map { PrefOption(it.toString(), countText(it)) }

    fun countText(n: Int): String = when (n) {
        0 -> OFF
        1 -> "1 song"
        else -> "$n songs"
    }
}

/**
 * Settings → Storage for one account: [downloads] is the account's download manager (null until it starts, or without
 * offline storage). [refresh] reads the sizes (the tab does it when it shows); a change is stored at once.
 * [cleared] runs after Clear cache (what can play offline is read again). Runs on [scope] (the main thread).
 */
class StorageViewModel(
    private val downloads: StateFlow<MediaDownloads?>,
    private val scope: CoroutineScope,
    private val cleared: () -> Unit = {},
) {
    private val mutable = MutableStateFlow(StoragePane())

    /** What the Storage tab shows. */
    val state: StateFlow<StoragePane> = mutable.asStateFlow()

    private var watchJob: Job? = null

    /** Follows the downloads (their settings, and the sizes as files complete) while the tab may show. */
    fun start() {
        if (watchJob != null) return
        watchJob = scope.launch {
            downloads.collectLatest { d ->
                mutable.value = mutable.value.copy(available = d != null)
                if (d == null) return@collectLatest
                refresh()
                coroutineScope {
                    launch { d.settings.collect { s -> mutable.value = mutable.value.copy(settings = s) } }
                    d.events.collect { e -> if (e is DownloadEvent.Completed) refresh() }
                }
            }
        }
    }

    /** Reads what the stores take now. */
    fun refresh() {
        val d = downloads.value ?: return
        scope.launch {
            try {
                val sizes = d.storeSizes()
                mutable.value = mutable.value.copy(pinnedBytes = sizes.pinned, cacheBytes = sizes.cache)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The sizes stay as they were.
            }
        }
    }

    /** The cache size: [value] is a choice's value (bytes). */
    fun setCacheLimit(value: String) {
        val bytes = value.toLongOrNull()?.takeIf { it > 0 } ?: return
        change { it.copy(maxBytes = bytes) }
    }

    /** Songs downloaded ahead on unmetered networks (0: off). */
    fun setPrecacheUnmetered(value: String) {
        val n = value.toIntOrNull()?.takeIf { it >= 0 } ?: return
        change { it.copy(precacheUnmetered = n) }
    }

    /** Songs downloaded ahead on metered networks (0: off). */
    fun setPrecacheMetered(value: String) {
        val n = value.toIntOrNull()?.takeIf { it >= 0 } ?: return
        change { it.copy(precacheMetered = n) }
    }

    fun setDownloadOnMobileData(on: Boolean) = change { it.copy(downloadOnMobileData = on) }

    /** Clear cache: deletes the cache (never what's available offline). */
    fun clearCache() {
        val d = downloads.value ?: return
        if (mutable.value.clearing) return
        mutable.value = mutable.value.copy(clearing = true, status = null, error = null)
        scope.launch {
            try {
                d.clearCache()
                mutable.value = mutable.value.copy(clearing = false, status = StorageRules.CLEARED)
                cleared()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(clearing = false, error = e.message ?: FrameViewModel.ERROR)
            }
            refresh()
        }
    }

    private fun change(f: (CacheSettings) -> CacheSettings) {
        val d = downloads.value ?: return
        // Shown at once; the stored settings come back through the downloads' settings.
        mutable.value = mutable.value.copy(settings = f(mutable.value.settings), status = null, error = null)
        scope.launch {
            try {
                d.updateSettings(f)
                mutable.value = mutable.value.copy(status = StorageRules.SAVED)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutable.value = mutable.value.copy(error = e.message ?: FrameViewModel.ERROR)
            }
            refresh()
        }
    }

    fun close() {
        watchJob?.cancel()
        watchJob = null
    }
}
