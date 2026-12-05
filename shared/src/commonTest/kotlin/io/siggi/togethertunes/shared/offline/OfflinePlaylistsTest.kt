package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Available offline" (PLAN.md A10): pins and the pinned store, downloads of what's missing (with the video option),
 * following the playlists' changes, outdated copies replaced on unmetered networks only (the old one kept until the
 * new one is complete), and items that can't be downloaded (purged, not ready, gone) kept or shown as unavailable
 * without retries. Against the fake media server and file system with a real offline database.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflinePlaylistsTest {
    private val opened = ArrayList<OfflineStore>()

    @AfterTest
    fun closeAll() = opened.forEach { it.close() }

    private class Env(
        val files: FakeMediaFileSystem,
        val index: OfflineStore,
        val store: MediaStore,
        val server: FakeMediaServer,
        val net: FixedNetworkMonitor,
    ) {
        lateinit var downloads: MediaDownloads
        lateinit var offline: OfflinePlaylists
    }

    private fun TestScope.env(net: NetworkState = NetworkState()): Env {
        val files = FakeMediaFileSystem()
        val index = OfflineStore(testDriverFactory().open(testDatabasePath())).also { opened += it }
        val store = MediaStore(files, "/data/media/a", "/cache/media/a", index)
        val e = Env(files, index, store, FakeMediaServer(pieceBytes = BLOCK), FixedNetworkMonitor(net))
        val d: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
        val parent = CoroutineScope(SupervisorJob() + d)
        e.downloads = MediaDownloads(e.store, e.index, e.server, e.net, parent, blockSize = BLOCK, control = d, io = d, nowMs = { testScheduler.currentTime })
        e.offline = OfflinePlaylists(e.store, e.index, e.downloads, e.net, parent, control = d, io = d)
        return e
    }

    private fun Env.start() {
        downloads.start()
        offline.start()
    }

    private fun Env.close() {
        offline.close()
        downloads.close()
    }

    private fun bytes(n: Int, seed: Int = 7) = ByteArray(n) { ((it * 31 + seed) and 0xff).toByte() }

    private fun song(id: String, version: Int = 1, status: String = ItemStatus.READY) =
        ItemSummary(id = id, kind = ItemKind.AUDIO, title = id, status = status, mediaType = MediaType.AUDIO, mediaVersion = version)

    private fun video(id: String, version: Int = 1) =
        ItemSummary(id = id, kind = ItemKind.VIDEO, title = id, status = ItemStatus.READY, mediaType = MediaType.MUSIC_VIDEO, mediaVersion = version)

    /** The server has [item]'s files (audio, cover and its thumbnail, and the video of a video item) at its version. */
    private fun Env.serve(item: ItemSummary, seed: Int = 1) {
        val v = item.mediaVersion
        server.put(MediaRef(item.id, v, "audio.m4a"), bytes(2 * BLOCK, seed))
        server.put(MediaRef(item.id, v, "cover.jpg"), bytes(BLOCK / 2, seed + 1))
        server.put(MediaRef(item.id, v, "cover-thumb.jpg"), bytes(BLOCK / 8, seed + 3))
        if (item.kind == ItemKind.VIDEO) server.put(MediaRef(item.id, v, "mezz.mp4"), bytes(4 * BLOCK, seed + 2))
        server.versions[item.id] = ItemVersion(v, item.status)
    }

    /** Playlist [id] as the offline sync stores it, with [items] in order. */
    private fun Env.playlist(id: String, vararg items: ItemSummary, builtin: String? = null) {
        val list = index.playlists().map { it.playlist }.filter { it.id != id } + Playlist(id, id, builtin = builtin, version = 1)
        index.replacePlaylistList(list)
        index.storePlaylistEntries(
            PlaylistWithEntries(id, id, builtin = builtin, version = 1, entries = items.mapIndexed { i, it -> PlaylistEntry("$id-e$i", it) }),
            null,
        )
    }

    /** A complete copy of [ref] in the cache already (played before). */
    private fun Env.cached(ref: MediaRef, data: ByteArray) {
        val p = store.openPartial(ref, data.size.toLong(), null, BLOCK)
        p.write(0, data)
        store.completePartial(ref, p)
    }

    private fun Env.where(ref: MediaRef): MediaStoreKind? = store.local(ref)?.store

    @Test
    fun aPlaylistMadeAvailableOfflineIsPinnedAndDownloadedWithTheVideoOption() = runTest {
        val e = env()
        val a = song("a")
        val v = video("v")
        e.serve(a, 1)
        e.serve(v, 5)
        e.playlist("p", a, v, a)
        e.start()
        advanceUntilIdle()
        assertTrue(e.offline.state.value.loaded)
        assertTrue(e.offline.state.value.playlists.isEmpty())
        assertEquals(setOf("p"), e.offline.state.value.storedPlaylists)
        assertTrue(e.server.requests.isEmpty(), "nothing is downloaded before a playlist is offline")

        e.offline.setAvailableOffline("p", on = true)
        advanceUntilIdle()
        for (ref in listOf(MediaRef("a", 1, "audio.m4a"), MediaRef("a", 1, "cover.jpg"), MediaRef("a", 1, "cover-thumb.jpg"), MediaRef("v", 1, "audio.m4a"), MediaRef("v", 1, "cover.jpg"), MediaRef("v", 1, "cover-thumb.jpg"))) {
            assertEquals(MediaStoreKind.PINNED, e.where(ref), "$ref is pinned")
        }
        assertTrue(e.server.requests.none { it.ref.fileName == "mezz.mp4" }, "no video without the video option")
        assertTrue(e.server.requests.all { it.background })
        assertEquals(setOf("a", "v"), e.index.pinsOf("p").toSet())
        val st = e.offline.state.value.playlists.getValue("p")
        assertEquals(OfflinePlaylistStatus("p", false, items = 2, available = 2, playable = 2, downloading = 0, unavailable = 0), st)
        assertEquals(OfflineItemState.AVAILABLE, e.offline.state.value.items.getValue("v").state)

        // The video option: the video item's mezz.mp4 too, pinned.
        e.offline.setAvailableOffline("p", on = true, video = true)
        advanceUntilIdle()
        val mezz = MediaRef("v", 1, "mezz.mp4")
        assertEquals(MediaStoreKind.PINNED, e.where(mezz))
        assertContentEquals(bytes(4 * BLOCK, 7), e.files.bytes(e.store.local(mezz)!!.path))
        assertTrue(e.offline.state.value.playlists.getValue("p").video)

        // Video off again: the video goes back to the cache (purgeable), not deleted; the audio stays pinned.
        e.offline.setAvailableOffline("p", on = true, video = false)
        advanceUntilIdle()
        assertEquals(MediaStoreKind.CACHE, e.where(mezz))
        assertEquals(MediaStoreKind.PINNED, e.where(MediaRef("v", 1, "audio.m4a")))
        assertEquals(1, e.server.requests.count { it.ref == mezz }, "each file is fetched once")
        e.close()
    }

    @Test
    fun cachedFilesMoveIntoThePinnedStoreWithoutDownloadingAndBackWhenUnpinned() = runTest {
        val e = env()
        val a = song("a")
        e.serve(a)
        val audio = MediaRef("a", 1, "audio.m4a")
        e.cached(audio, bytes(2 * BLOCK, 1))
        e.playlist("p", a)
        e.start()
        e.offline.setAvailableOffline("p", on = true)
        advanceUntilIdle()
        assertEquals(MediaStoreKind.PINNED, e.where(audio))
        assertTrue(e.server.requests.none { it.ref == audio }, "a cached copy is moved, not fetched again")

        e.offline.setAvailableOffline("p", on = false)
        advanceUntilIdle()
        assertEquals(MediaStoreKind.CACHE, e.where(audio), "unpinned: back in the cache")
        assertEquals(MediaStoreKind.CACHE, e.where(MediaRef("a", 1, "cover.jpg")))
        assertEquals(MediaStoreKind.CACHE, e.where(MediaRef("a", 1, "cover-thumb.jpg")))
        assertTrue(e.index.pinnedItems().isEmpty())
        assertTrue(e.offline.state.value.playlists.isEmpty())
        assertTrue(e.offline.state.value.items.isEmpty())
        e.close()
    }

    @Test
    fun changesToThePlaylistAreFollowedAndAnItemStaysPinnedWhileAnotherOfflinePlaylistHoldsIt() = runTest {
        val e = env()
        val a = song("a")
        val b = song("b")
        val c = song("c")
        for ((i, s) in listOf(a, b, c).withIndex()) e.serve(s, i * 10)
        e.playlist("p1", a, b)
        e.playlist("p2", b)
        e.start()
        e.offline.setAvailableOffline("p1", on = true)
        e.offline.setAvailableOffline("p2", on = true)
        advanceUntilIdle()
        assertEquals(setOf("a", "b"), e.index.pinnedItems().toSet())

        // The offline sync brings p1 without a and b, with c: c is downloaded, a unpinned, b still pinned by p2.
        e.playlist("p1", c)
        e.offline.reconcile()
        advanceUntilIdle()
        assertEquals(MediaStoreKind.CACHE, e.where(MediaRef("a", 1, "audio.m4a")))
        assertEquals(MediaStoreKind.PINNED, e.where(MediaRef("b", 1, "audio.m4a")))
        assertEquals(MediaStoreKind.PINNED, e.where(MediaRef("c", 1, "audio.m4a")))
        assertEquals(listOf("p2"), e.index.pinnedBy("b"))
        assertEquals(setOf("b", "c"), e.offline.state.value.items.keys)

        // p2 deleted on the server (the sync removes it with its pins and offline setting): b goes to the cache.
        e.index.removePlaylist("p2")
        e.offline.reconcile()
        advanceUntilIdle()
        assertEquals(MediaStoreKind.CACHE, e.where(MediaRef("b", 1, "audio.m4a")))
        assertEquals(setOf("p1"), e.offline.state.value.playlists.keys)
        assertEquals(1, e.server.requests.count { it.ref == MediaRef("b", 1, "audio.m4a") })
        e.close()
    }

    @Test
    fun anUnpinnedItemsOfflineDownloadIsCancelledKeepingItsBlocks() = runTest {
        val e = env()
        val a = song("a")
        e.server.pieceDelayMs = 100
        e.serve(a)
        e.playlist("p", a)
        e.start()
        e.offline.setAvailableOffline("p", on = true)
        advanceTimeBy(250)
        val audio = MediaRef("a", 1, "audio.m4a")
        assertNotNull(e.downloads.state.value[audio])
        assertEquals(OfflineItemState.DOWNLOADING, e.offline.state.value.items.getValue("a").state)
        e.offline.setAvailableOffline("p", on = false)
        advanceUntilIdle()
        assertNull(e.downloads.state.value[audio], "nothing wants it offline any more")
        assertNull(e.store.local(audio))
        assertTrue(e.index.downloadJobs().isEmpty())
        e.close()
    }

    @Test
    fun anOutdatedCopyIsReplacedOnUnmeteredNetworksOnlyAndDeletedOnlyOnceTheNewOneIsComplete() = runTest {
        val e = env(NetworkState(online = true, metered = true))
        e.index.cacheSettings = CacheSettings(downloadOnMobileData = true)
        val a1 = song("a", 1)
        e.serve(a1, 1)
        e.playlist("p", a1)
        e.start()
        e.offline.setAvailableOffline("p", on = true)
        advanceUntilIdle()
        val old = MediaRef("a", 1, "audio.m4a")
        assertEquals(MediaStoreKind.PINNED, e.where(old), "a missing file downloads on mobile data with the setting on")

        // A re-encode: the sync brings version 2.
        val a2 = song("a", 2)
        e.serve(a2, 50)
        e.playlist("p", a2)
        e.offline.reconcile()
        advanceUntilIdle()
        val new = MediaRef("a", 2, "audio.m4a")
        assertTrue(e.server.requests.none { it.ref.mediaVersion == 2 }, "an outdated copy isn't replaced on a metered network")
        val waiting = e.offline.state.value.items.getValue("a")
        assertEquals(OfflineItemState.WAITING_FOR_WIFI, waiting.state)
        assertTrue(waiting.playable)
        assertTrue(waiting.outdated)
        assertEquals(MediaStoreKind.PINNED, e.where(old), "the old copy keeps playing")

        // Unmetered: the new version is downloaded; the old one stays until it is complete.
        e.server.pieceDelayMs = 100
        e.net.set(NetworkState(online = true, metered = false))
        advanceTimeBy(250)
        assertNotNull(e.downloads.state.value[new])
        assertNull(e.store.local(new))
        assertEquals(MediaStoreKind.PINNED, e.where(old), "kept while the new version downloads")
        assertEquals(OfflineItemState.DOWNLOADING, e.offline.state.value.items.getValue("a").state)
        assertTrue(e.offline.state.value.items.getValue("a").playable)
        advanceUntilIdle()
        assertEquals(MediaStoreKind.PINNED, e.where(new))
        assertNull(e.store.local(old), "deleted once the new one is complete")
        assertTrue(e.index.mediaFiles("a").none { it.mediaVersion == 1 })
        val done = e.offline.state.value.items.getValue("a")
        assertEquals(OfflineItemState.AVAILABLE, done.state)
        assertFalse(done.outdated)
        e.close()
    }

    @Test
    fun missingFilesWaitForAnUnmeteredNetworkWithoutDownloadOnMobileData() = runTest {
        val e = env(NetworkState(online = true, metered = true))
        val a = song("a")
        e.serve(a)
        e.playlist("p", a)
        e.start()
        e.offline.setAvailableOffline("p", on = true)
        advanceUntilIdle()
        assertTrue(e.server.requests.isEmpty())
        val st = e.offline.state.value.items.getValue("a")
        assertEquals(OfflineItemState.DOWNLOADING, st.state)
        assertEquals(DownloadPhase.WAITING_FOR_UNMETERED, st.phase)
        assertEquals(1, e.offline.state.value.playlists.getValue("p").downloading)
        e.net.set(NetworkState(online = true, metered = false))
        advanceUntilIdle()
        assertEquals(OfflineItemState.AVAILABLE, e.offline.state.value.items.getValue("a").state)
        e.close()
    }

    @Test
    fun itemsThatCantBeDownloadedKeepTheirCopyOrShowAsUnavailableWithoutRetries() = runTest {
        val e = env()
        // kept: purged on the server, a pinned copy is there. gone: purged, no copy. pending: still being made.
        // missing: ready, but its file is gone on the server (404, no newer version).
        val kept = song("kept", 1, ItemStatus.PURGED)
        val gone = song("gone", 1, ItemStatus.PURGED)
        val pending = song("pending", 0, ItemStatus.PENDING)
        val missing = song("missing", 1)
        e.server.versions["missing"] = FakeMediaServer.ready(1)
        e.cached(MediaRef("kept", 1, "audio.m4a"), bytes(BLOCK))
        e.playlist("p", kept, gone, pending, missing)
        e.start()
        e.offline.setAvailableOffline("p", on = true)
        advanceUntilIdle()
        val items = e.offline.state.value.items
        assertEquals(OfflineItemState.AVAILABLE, items.getValue("kept").state)
        assertTrue(items.getValue("kept").playable)
        assertEquals(MediaStoreKind.PINNED, e.where(MediaRef("kept", 1, "audio.m4a")))
        assertEquals(OfflineItemState.UNAVAILABLE, items.getValue("gone").state)
        assertEquals(OfflineItemState.UNAVAILABLE, items.getValue("pending").state)
        assertEquals(OfflineItemState.UNAVAILABLE, items.getValue("missing").state)
        assertTrue(e.server.requests.none { it.ref.itemId in setOf("kept", "gone", "pending") }, "not-ready items aren't asked for")
        val asked = e.server.requests.count { it.ref == MediaRef("missing", 1, "audio.m4a") }
        assertEquals(1, asked)
        val p = e.offline.state.value.playlists.getValue("p")
        assertEquals(1, p.available)
        assertEquals(3, p.unavailable)
        assertTrue(p.done)

        // Later passes (each sync) don't retry.
        e.offline.reconcile()
        advanceUntilIdle()
        e.offline.reconcile()
        advanceUntilIdle()
        assertEquals(asked, e.server.requests.count { it.ref == MediaRef("missing", 1, "audio.m4a") })

        // The item comes back (pending becomes ready at a version): it downloads.
        val ready = song("pending", 1)
        e.serve(ready)
        e.playlist("p", kept, gone, ready, missing)
        e.offline.reconcile()
        advanceUntilIdle()
        assertEquals(OfflineItemState.AVAILABLE, e.offline.state.value.items.getValue("pending").state)

        // Making the playlist available offline again asks once more for what failed.
        e.serve(missing)
        e.offline.setAvailableOffline("p", on = true)
        advanceUntilIdle()
        assertEquals(OfflineItemState.AVAILABLE, e.offline.state.value.items.getValue("missing").state)
        e.close()
    }

    @Test
    fun aVersionGoneOnTheServerFollowsTheDownloadToTheNewerOne() = runTest {
        val e = env()
        // The synced entry still says version 1; the server re-encoded to 2 and deleted 1.
        val a1 = song("a", 1)
        val a2 = song("a", 2)
        e.serve(a2, 3)
        e.playlist("p", a1)
        e.start()
        e.offline.setAvailableOffline("p", on = true)
        advanceUntilIdle()
        assertEquals(MediaStoreKind.PINNED, e.where(MediaRef("a", 2, "audio.m4a")))
        assertEquals(OfflineItemState.AVAILABLE, e.offline.state.value.items.getValue("a").state)
        val before = e.server.requests.size
        e.offline.reconcile()
        advanceUntilIdle()
        assertEquals(before, e.server.requests.size, "the old version isn't asked for again")
        e.close()
    }

    @Test
    fun likedSongsCanBeMadeAvailableOffline() = runTest {
        val e = env()
        val a = song("a")
        e.serve(a)
        e.playlist("likes-id", a, builtin = PlaylistBuiltin.LIKES)
        e.playlist("p")
        e.start()
        advanceUntilIdle()
        assertEquals("likes-id", e.offline.state.value.likedSongsId)
        e.offline.setAvailableOffline("likes-id", on = true)
        advanceUntilIdle()
        assertEquals(MediaStoreKind.PINNED, e.where(MediaRef("a", 1, "audio.m4a")))
        assertEquals(1, e.offline.state.value.playlists.getValue("likes-id").available)
        e.close()
    }

    @Test
    fun theWantedFiles() {
        assertEquals(listOf("audio.m4a", "cover.jpg", "cover-thumb.jpg"), OfflinePlaylists.wantedFiles(song("a"), video = true))
        assertEquals(listOf("audio.m4a", "cover.jpg", "cover-thumb.jpg"), OfflinePlaylists.wantedFiles(video("v"), video = false))
        assertEquals(listOf("audio.m4a", "mezz.mp4", "cover.jpg", "cover-thumb.jpg"), OfflinePlaylists.wantedFiles(video("v"), video = true))
        assertEquals(listOf("audio.m4a", "cover.jpg", "cover-thumb.jpg"), OfflinePlaylists.wantedFiles(video("v").copy(presentAsAudio = true), video = true))
    }

    companion object {
        const val BLOCK = 16 * 1024
    }
}
