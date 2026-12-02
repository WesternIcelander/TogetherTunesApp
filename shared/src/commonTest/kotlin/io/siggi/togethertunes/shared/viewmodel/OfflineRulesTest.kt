package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.offline.DownloadPhase
import io.siggi.togethertunes.shared.offline.LocalItemSet
import io.siggi.togethertunes.shared.offline.OfflineItemState
import io.siggi.togethertunes.shared.offline.OfflineItemStatus
import io.siggi.togethertunes.shared.offline.OfflinePlaylistStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The rows' offline / cached badges and the "Available offline" switch's progress (PLAN.md A10 "Offline UI"). */
class OfflineRulesTest {
    @Test
    fun badges() {
        val items = mapOf(
            "on" to OfflineItemStatus(OfflineItemState.AVAILABLE, playable = true),
            "newer" to OfflineItemStatus(OfflineItemState.WAITING_FOR_WIFI, playable = true, outdated = true),
            "updating" to OfflineItemStatus(OfflineItemState.DOWNLOADING, playable = true, outdated = true, presentBytes = 5, totalBytes = 10),
            "half" to OfflineItemStatus(OfflineItemState.DOWNLOADING, playable = false, presentBytes = 421, totalBytes = 1000),
            "queued" to OfflineItemStatus(OfflineItemState.DOWNLOADING, playable = false),
            "wifi" to OfflineItemStatus(OfflineItemState.DOWNLOADING, playable = false, phase = DownloadPhase.WAITING_FOR_UNMETERED),
            "purgedKept" to OfflineItemStatus(OfflineItemState.UNAVAILABLE, playable = true),
            "purged" to OfflineItemStatus(OfflineItemState.UNAVAILABLE, playable = false),
        )
        val local = LocalItemSet(audio = setOf("cached", "on"), video = setOf("video"))
        fun b(id: String) = OfflineRules.badge(id, items, local)
        for (id in listOf("on", "newer", "updating", "purgedKept")) {
            assertEquals(OfflineBadge(OfflineBadgeKind.OFFLINE, "Offline", "Available offline"), b(id), id)
        }
        assertEquals(OfflineBadge(OfflineBadgeKind.DOWNLOADING, "42 %", "Downloading 42 %", 0.421f), b("half"))
        assertEquals(OfflineBadge(OfflineBadgeKind.DOWNLOADING, "Downloading", "Downloading"), b("queued"))
        assertEquals(OfflineBadgeKind.WAITING, b("wifi")!!.kind)
        assertEquals("Waiting for Wi-Fi", b("wifi")!!.label)
        assertEquals(OfflineBadge(OfflineBadgeKind.UNAVAILABLE, "Not available", "Can't be made available offline"), b("purged"))
        assertEquals(OfflineBadge(OfflineBadgeKind.CACHED, "Cached", "Cached on this device"), b("cached"))
        assertEquals(OfflineBadgeKind.CACHED, b("video")!!.kind)
        assertNull(b("nothing"))
    }

    @Test
    fun theSwitchsProgress() {
        assertEquals("Preparing…", OfflineRules.progressText(null))
        assertNull(OfflineRules.progress(null))
        val running = OfflinePlaylistStatus("p", false, items = 12, available = 3, playable = 3, downloading = 9, unavailable = 0,
            presentBytes = 40L shl 20, totalBytes = 120L shl 20)
        assertEquals("Downloading 3 of 12 songs · 40 MB of 120 MB", OfflineRules.progressText(running))
        assertEquals(1f / 3, OfflineRules.progress(running)!!, 0.001f)
        val unknownSize = running.copy(totalBytes = null, unavailable = 1)
        assertEquals("Downloading 3 of 12 songs · 1 not available", OfflineRules.progressText(unknownSize))
        assertEquals(0.25f, OfflineRules.progress(unknownSize)!!, 0.001f)
        val done = running.copy(available = 11, playable = 11, downloading = 0, unavailable = 1)
        assertEquals("11 songs available offline · 1 not available", OfflineRules.progressText(done))
        assertNull(OfflineRules.progress(done))
        assertEquals("1 song available offline", OfflineRules.progressText(done.copy(items = 1, playable = 1, unavailable = 0)))
    }
}
