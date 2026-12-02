package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.offline.CacheSettings
import io.siggi.togethertunes.shared.offline.FakeMediaFileSystem
import io.siggi.togethertunes.shared.offline.FakeMediaServer
import io.siggi.togethertunes.shared.offline.FixedNetworkMonitor
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.offline.MediaStore
import io.siggi.togethertunes.shared.offline.MediaStoreKind
import io.siggi.togethertunes.shared.offline.OfflineStore
import io.siggi.togethertunes.shared.offline.testDatabasePath
import io.siggi.togethertunes.shared.offline.testDriverFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings → Storage (PLAN.md A10 "Offline UI"): the sizes, the cache settings and Clear cache, on a real download manager. */
@OptIn(ExperimentalCoroutinesApi::class)
class StorageViewModelTest {
    private fun download(media: MediaStore, ref: MediaRef, size: Int) {
        val partial = media.openPartial(ref, size.toLong(), blockSize = 1024)
        partial.write(0, ByteArray(size) { it.toByte() })
        media.completePartial(ref, partial)
    }

    @Test
    fun sizesSettingsAndClearCache() = runTest {
        val d = StandardTestDispatcher(testScheduler)
        val files = FakeMediaFileSystem()
        val index = OfflineStore(testDriverFactory().open(testDatabasePath()))
        val store = MediaStore(files, "/data/media/a", "/cache/media/a", index)
        val pinned = MediaRef("a", 1, "audio.m4a")
        val pinnedVideo = MediaRef("a", 1, "mezz.mp4")
        val cached = MediaRef("b", 1, "audio.m4a")
        download(store, pinned, 70_000)
        download(store, pinnedVideo, 5_000)
        download(store, cached, 30_000)
        index.pin("a", "p1")
        store.moveTo(pinned, MediaStoreKind.PINNED)

        val parent = CoroutineScope(SupervisorJob() + d)
        val downloads = MediaDownloads(store, index, FakeMediaServer(), FixedNetworkMonitor(), parent, control = d, io = d, nowMs = { testScheduler.currentTime })
        val source = MutableStateFlow<MediaDownloads?>(null)
        var cleared = 0
        val vm = StorageViewModel(source, CoroutineScope(SupervisorJob() + d)) { cleared++ }
        vm.start()
        advanceUntilIdle()
        assertFalse(vm.state.value.available, "no downloads yet")
        assertEquals(StorageRules.DASH, vm.state.value.pinnedText)

        downloads.start()
        source.value = downloads
        advanceUntilIdle()
        val s = vm.state.value
        assertTrue(s.available)
        assertEquals(70_000L, s.pinnedBytes)
        assertEquals(35_000L, s.cacheBytes)
        assertEquals("68 kB", s.pinnedText)
        assertEquals("34 kB of 2 GB", s.cacheText)
        assertEquals(CacheSettings(), s.settings)
        assertEquals("2147483648", s.cacheLimit)
        assertEquals("3", s.precacheUnmetered)
        assertEquals("1", s.precacheMetered)

        // Each change is stored and the downloads follow.
        vm.setCacheLimit((5L shl 30).toString())
        vm.setPrecacheUnmetered("0")
        vm.setPrecacheMetered("5")
        vm.setDownloadOnMobileData(true)
        advanceUntilIdle()
        val stored = CacheSettings(maxBytes = 5L shl 30, precacheUnmetered = 0, precacheMetered = 5, downloadOnMobileData = true)
        assertEquals(stored, index.cacheSettings)
        assertEquals(stored, downloads.settings.value)
        assertEquals(stored, vm.state.value.settings)
        assertEquals(StorageRules.SAVED, vm.state.value.status)
        assertEquals(StorageRules.OFF, vm.state.value.precacheUnmeteredOptions.first { it.value == "0" }.label)
        vm.setPrecacheMetered("x")
        vm.setCacheLimit("-1")
        advanceUntilIdle()
        assertEquals(stored, index.cacheSettings, "nonsense is ignored")

        // A cache limit below what the cache holds evicts at once (the least recently played first).
        vm.setCacheLimit("1")
        advanceUntilIdle()
        assertNull(store.local(cached), "evicted by the smaller limit")
        assertNotNull(store.local(pinnedVideo), "a pinned item's files are never evicted")
        vm.setCacheLimit((2L shl 30).toString())
        advanceUntilIdle()

        // Clear cache: the cache goes, never a pinned item (not even its file in the cache).
        download(store, cached, 30_000)
        vm.refresh()
        advanceUntilIdle()
        assertEquals(35_000L, vm.state.value.cacheBytes)
        vm.clearCache()
        assertTrue(vm.state.value.clearing)
        advanceUntilIdle()
        assertFalse(vm.state.value.clearing)
        assertEquals(StorageRules.CLEARED, vm.state.value.status)
        assertEquals(1, cleared, "what can play offline is read again")
        assertNull(store.local(cached))
        assertNotNull(store.local(pinned))
        assertNotNull(store.local(pinnedVideo))
        assertEquals(5_000L, vm.state.value.cacheBytes)
        assertEquals(70_000L, vm.state.value.pinnedBytes)

        // The account's downloads stop: Loading… again.
        source.value = null
        advanceUntilIdle()
        assertFalse(vm.state.value.available)

        vm.close()
        downloads.close()
        parent.cancel()
        index.close()
    }

    @Test
    fun theChoicesAndSizes() {
        assertEquals("512 MB", StorageRules.bytesText(512L shl 20))
        assertEquals("1.5 GB", StorageRules.bytesText(3L shl 29))
        assertEquals("2 GB", StorageRules.bytesText(2L shl 30))
        assertEquals("0 kB", StorageRules.bytesText(0))
        assertEquals(listOf("512 MB", "1 GB", "2 GB", "5 GB", "10 GB", "20 GB", "50 GB"), StorageRules.limitOptions(2L shl 30).map { it.label })
        assertEquals("3 GB", StorageRules.limitOptions(3L shl 30)[3].label, "a limit that isn't a choice is listed")
        assertEquals(listOf("Off", "1 song", "2 songs", "3 songs", "5 songs", "10 songs"), StorageRules.precacheOptions(3).map { it.label })
        assertEquals(listOf("0", "1", "2", "3", "4", "5", "10"), StorageRules.precacheOptions(4).map { it.value })
    }
}
