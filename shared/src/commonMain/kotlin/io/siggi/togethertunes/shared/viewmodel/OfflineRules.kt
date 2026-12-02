package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.offline.DownloadPhase
import io.siggi.togethertunes.shared.offline.LocalItemSet
import io.siggi.togethertunes.shared.offline.OfflineItemState
import io.siggi.togethertunes.shared.offline.OfflineItemStatus
import io.siggi.togethertunes.shared.offline.OfflinePlaylistStatus

// The offline parts of the lists (PLAN.md A10 "Offline UI"): the "Available offline" switch with its video option and
// progress in a playlist's header ([LibraryListViewModel.availableOffline]), and the rows' offline / cached badges, for
// the Compose and the SwiftUI screens.

/** What a row's badge says about its song on this device. */
enum class OfflineBadgeKind {
    /** In an offline playlist, and a copy plays offline. */
    OFFLINE,

    /** In an offline playlist, being downloaded. */
    DOWNLOADING,

    /** In an offline playlist, waiting for an unmetered network ("Download on mobile data" off). */
    WAITING,

    /** In an offline playlist, but it can't be downloaded (not ready on the server, or the download failed). */
    UNAVAILABLE,

    /** Not in an offline playlist, but a complete copy is in the cache. */
    CACHED,
}

/** A row's badge: [kind], its short [label] and its accessibility [description]; [progress] 0–1 while downloading. */
data class OfflineBadge(val kind: OfflineBadgeKind, val label: String, val description: String, val progress: Float? = null)

/** The texts and rules of the offline switch, its progress and the rows' badges. */
object OfflineRules {
    const val AVAILABLE_OFFLINE = "Available offline"
    const val VIDEO = "Videos too"
    const val OFFLINE = "Offline"
    const val OFFLINE_DESCRIPTION = "Available offline"
    const val CACHED = "Cached"
    const val CACHED_DESCRIPTION = "Cached on this device"
    const val WAITING = "Waiting for Wi-Fi"
    const val UNAVAILABLE = "Not available"
    const val UNAVAILABLE_DESCRIPTION = "Can't be made available offline"
    const val DOWNLOADING = "Downloading"
    const val PREPARING = "Preparing…"

    /** The badge of [itemId]'s row: from the offline playlists' [items], else [local]'s cached copies; null: none. */
    fun badge(itemId: String, items: Map<String, OfflineItemStatus>, local: LocalItemSet): OfflineBadge? {
        val status = items[itemId]
        if (status == null) return if (local.has(itemId)) OfflineBadge(OfflineBadgeKind.CACHED, CACHED, CACHED_DESCRIPTION) else null
        return when (status.state) {
            // An older copy plays while the newer one waits or downloads: the song is available offline.
            OfflineItemState.AVAILABLE, OfflineItemState.WAITING_FOR_WIFI -> offline()
            OfflineItemState.DOWNLOADING -> when {
                status.playable -> offline()
                status.phase == DownloadPhase.WAITING_FOR_UNMETERED -> OfflineBadge(OfflineBadgeKind.WAITING, WAITING, WAITING)
                else -> {
                    val p = fraction(status.presentBytes, status.totalBytes)
                    val pct = percent(status.presentBytes, status.totalBytes)
                    OfflineBadge(OfflineBadgeKind.DOWNLOADING, pct ?: DOWNLOADING, DOWNLOADING + (pct?.let { " $it" } ?: ""), p)
                }
            }
            OfflineItemState.UNAVAILABLE ->
                if (status.playable) offline() else OfflineBadge(OfflineBadgeKind.UNAVAILABLE, UNAVAILABLE, UNAVAILABLE_DESCRIPTION)
        }
    }

    private fun offline() = OfflineBadge(OfflineBadgeKind.OFFLINE, OFFLINE, OFFLINE_DESCRIPTION)

    /**
     * The line under the switch while it's on: "Downloading 3 of 12 songs · 40 MB of 120 MB", "12 songs available
     * offline", with " · 1 not available" when some can't be; null: nothing to say yet.
     */
    fun progressText(status: OfflinePlaylistStatus?): String? {
        status ?: return PREPARING
        val unavailable = if (status.unavailable > 0) " · ${status.unavailable} not available" else ""
        if (status.done) {
            return songs(status.playable) + " available offline" + unavailable
        }
        val bytes = status.totalBytes?.takeIf { it > 0 }?.let { " · " + StorageRules.bytesText(status.presentBytes) + " of " + StorageRules.bytesText(it) }.orEmpty()
        return "Downloading ${status.available} of ${songs(status.items)}" + bytes + unavailable
    }

    /** The switch's progress bar (0–1) while it downloads; null when done or not known. */
    fun progress(status: OfflinePlaylistStatus?): Float? {
        status ?: return null
        if (status.done) return null
        return fraction(status.presentBytes, status.totalBytes)
            ?: if (status.items > 0) status.available.toFloat() / status.items else null
    }

    private fun songs(n: Int): String = if (n == 1) "1 song" else "$n songs"

    private fun fraction(present: Long, total: Long?): Float? =
        if (total == null || total <= 0) null else (present.toDouble() / total).coerceIn(0.0, 1.0).toFloat()

    /** "42 %" (rounded down, so 100 % only once it's all here); null while the length isn't known. */
    private fun percent(present: Long, total: Long?): String? =
        if (total == null || total <= 0) null else "${(present.coerceIn(0, total) * 100 / total)} %"
}
