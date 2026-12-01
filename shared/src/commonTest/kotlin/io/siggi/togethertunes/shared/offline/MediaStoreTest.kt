package io.siggi.togethertunes.shared.offline

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The media stores (PLAN.md A10) on a fake file system with a real offline database as the index: the two stores and
 * moving between them, the size and existence checks (files deleted behind the app's back), partial files becoming
 * complete, eviction (LRU, size limit, free-space floor, the OS's cache quota) and the sign-out deletion.
 */
class MediaStoreTest {
    private val opened = ArrayList<OfflineStore>()
    private var now = 1_000L

    @AfterTest
    fun closeAll() = opened.forEach { it.close() }

    private fun index(): OfflineStore = OfflineStore(testDriverFactory().open(testDatabasePath())).also { opened += it }

    private class Setup(val files: FakeMediaFileSystem, val stores: MediaStores, val index: OfflineStore, val media: MediaStore)

    private fun setup(
        files: FakeMediaFileSystem = FakeMediaFileSystem(),
        quota: Long? = null,
        user: String = "u1",
    ): Setup {
        val stores = MediaStores(MediaRoots("/data/media", "/cache/media", cacheQuotaBytes = { quota }), files)
        val index = index()
        val media = MediaStore(
            files, stores.accountDir(MediaStoreKind.PINNED, "s1", user), stores.accountDir(MediaStoreKind.CACHE, "s1", user),
            index, stores.roots.cacheQuotaBytes, nowMs = { now },
        )
        return Setup(files, stores, index, media)
    }

    private fun bytes(n: Int, seed: Int = 3) = ByteArray(n) { ((it * 13 + seed) and 0xff).toByte() }

    /** Fetches [ref] completely ([size] bytes) through a partial file, as the download manager will. */
    private fun download(media: MediaStore, ref: MediaRef, size: Int, seed: Int = 3): LocalMediaFile {
        val partial = media.openPartial(ref, size.toLong(), blockSize = 1024)
        partial.write(0, bytes(size, seed))
        return media.completePartial(ref, partial)
    }

    @Test
    fun aFinishedDownloadIsRenamedIntoTheCacheOrThePinnedStore() {
        val s = setup()
        val ref = MediaRef("item-a", 2, "audio.m4a")
        val partial = s.media.openPartial(ref, 5000, etag = "\"e1\"", blockSize = 1024)
        assertTrue(s.files.exists(s.media.partialPath(ref)))
        assertTrue(s.files.exists(s.media.mapPath(ref)))
        assertNull(s.media.local(ref), "a partial file isn't a local copy")
        partial.write(0, bytes(3000))
        partial.flush()
        assertEquals(2048, s.index.mediaFile("item-a", 2, "audio.m4a")!!.size, "the whole blocks present count (3000 bytes: 2 of 1 KiB)")
        assertEquals(2048, s.media.partialMap(ref, 5000, "\"e1\"")!!.presentBytes)
        assertNull(s.media.partialMap(ref, 5000, "\"e2\""), "another ETag: nothing present")
        partial.write(3000, bytes(5000).copyOfRange(3000, 5000), 0, 2000)
        val local = s.media.completePartial(ref, partial)
        assertEquals(MediaStoreKind.CACHE, local.store)
        assertEquals("/cache/media/${OfflineDatabases.accountKey("s1", "u1")}/item-a/2/audio.m4a", local.path)
        assertContentEquals(bytes(5000), s.files.bytes(local.path))
        assertFalse(s.files.exists(s.media.partialPath(ref)))
        assertFalse(s.files.exists(s.media.mapPath(ref)))
        val row = s.index.mediaFile("item-a", 2, "audio.m4a")!!
        assertTrue(row.complete)
        assertEquals(5000, row.size)
        assertFailsWith<IllegalStateException> { s.media.completePartial(MediaRef("b", 1, "audio.m4a"), s.media.openPartial(MediaRef("b", 1, "audio.m4a"), 10)) }

        // An item an offline playlist pins goes straight to the pinned store.
        s.index.pin("item-p", "playlist-1")
        val pinned = download(s.media, MediaRef("item-p", 1, "audio.m4a"), 2048)
        assertEquals(MediaStoreKind.PINNED, pinned.store)
        assertTrue(pinned.path.startsWith("/data/media/"))
        assertEquals(2048, s.media.size(MediaStoreKind.PINNED))
        assertEquals(5000, s.media.size(MediaStoreKind.CACHE), "b's empty partial counts nothing")
    }

    @Test
    fun pinningMovesTheCachedFileAndUnpinningMovesItBack() {
        val s = setup()
        val ref = MediaRef("item-a", 1, "audio.m4a")
        download(s.media, ref, 4096)
        s.index.pin("item-a", "p1")
        s.media.placeItem("item-a")
        val local = assertNotNull(s.media.local(ref))
        assertEquals(MediaStoreKind.PINNED, local.store)
        assertEquals(1, s.files.renames - 1, "a rename (after the download's own), nothing fetched or copied")
        assertEquals(0, s.files.copies)
        assertFalse(s.files.exists(s.media.path(ref, MediaStoreKind.CACHE)))
        assertEquals(MediaStoreKind.PINNED, s.index.mediaFile("item-a", 1, "audio.m4a")!!.store)

        // Still pinned by another playlist: stays.
        s.index.pin("item-a", "p2")
        s.index.unpin("item-a", "p1")
        s.media.placeItem("item-a")
        assertEquals(MediaStoreKind.PINNED, s.media.local(ref)!!.store)
        // The last pin goes: back to the cache (purgeable), not deleted.
        s.index.unpin("item-a", "p2")
        s.media.placeItem("item-a")
        assertEquals(MediaStoreKind.CACHE, s.media.local(ref)!!.store)
        assertContentEquals(bytes(4096), s.files.bytes(s.media.path(ref, MediaStoreKind.CACHE)))
        assertFalse(s.media.moveTo(MediaRef("none", 1, "audio.m4a"), MediaStoreKind.PINNED))
    }

    @Test
    fun movingAcrossVolumesCopiesThenRenames() {
        val s = setup(FakeMediaFileSystem(volumes = listOf("/data", "/cache")))
        val ref = MediaRef("item-a", 1, "mezz.mp4")
        download(s.media, ref, 3000)
        assertTrue(s.media.moveTo(ref, MediaStoreKind.PINNED))
        assertEquals(1, s.files.copies)
        val local = s.media.local(ref)!!
        assertEquals(MediaStoreKind.PINNED, local.store)
        assertContentEquals(bytes(3000), s.files.bytes(local.path))
        assertFalse(s.files.exists(s.media.path(ref, MediaStoreKind.CACHE)))
        assertFalse(s.files.exists(local.path + ".tmp"))
    }

    @Test
    fun filesDeletedOrChangedBehindTheAppsBackCountAsNotCached() {
        val s = setup()
        val a = MediaRef("item-a", 1, "audio.m4a")
        val b = MediaRef("item-b", 1, "audio.m4a")
        download(s.media, a, 2000)
        download(s.media, b, 2000)
        // The OS cleared a (low storage): not cached, its row goes.
        s.files.delete(s.media.path(a, MediaStoreKind.CACHE))
        assertNull(s.media.local(a))
        assertNull(s.index.mediaFile("item-a", 1, "audio.m4a"))
        // b was cut short: deleted, fetched again later.
        s.files.writeBytesAtomically(s.media.path(b, MediaStoreKind.CACHE), bytes(100))
        assertNull(s.media.local(b))
        assertFalse(s.files.exists(s.media.path(b, MediaStoreKind.CACHE)))
        assertEquals(0, s.media.size(MediaStoreKind.CACHE))
        // A whole store folder gone: nothing local, nothing breaks.
        val c = MediaRef("item-c", 3, "audio.m4a")
        download(s.media, c, 500)
        s.files.deleteRecursively(s.media.cacheDir)
        assertEquals(emptyList(), s.media.localCopies("item-c"))
        // A partial file opened again after the OS cleared it starts over.
        val partial = s.media.openPartial(c, 500, blockSize = 100)
        assertEquals(0, partial.map.presentCount)
    }

    @Test
    fun theCheckDropsLostRowsAdoptsUnknownFilesAndDeletesLeftovers() {
        val s = setup()
        val kept = MediaRef("item-k", 1, "audio.m4a")
        val lost = MediaRef("item-l", 1, "audio.m4a")
        val going = MediaRef("item-g", 1, "audio.m4a")
        download(s.media, kept, 1000)
        download(s.media, lost, 1000)
        s.media.openPartial(going, 3000, blockSize = 1000).apply { write(0, bytes(1000)); close() }
        s.files.delete(s.media.path(lost, MediaStoreKind.CACHE))
        // A complete file the index doesn't know (its row was lost), and leftovers.
        val unknown = MediaRef("item-u", 4, "mezz.mp4")
        s.files.put(s.media.path(unknown, MediaStoreKind.PINNED), bytes(700))
        s.files.put(s.media.cacheDir + "/item-x/1/audio.m4a.part", bytes(10)) // no row, no map
        s.files.put(s.media.cacheDir + "/item-x/1/audio.m4a.map.tmp", bytes(10))
        s.files.put(s.media.pinnedDir + "/item-y/2/audio.m4a.map", bytes(10)) // partial files never live there
        s.files.createDirectories(s.media.cacheDir + "/item-empty/1")

        val result = s.media.check()
        assertEquals(listOf(lost), result.dropped)
        assertEquals(listOf(unknown), result.adopted)
        assertEquals(3, result.leftovers)
        assertEquals(MediaStoreKind.PINNED, s.index.mediaFile("item-u", 4, "mezz.mp4")!!.store)
        assertEquals(700, s.media.size(MediaStoreKind.PINNED))
        assertNotNull(s.media.local(kept))
        assertNotNull(s.media.partialMap(going, 3000), "a partial file with its row and map stays")
        assertFalse(s.files.exists(s.media.cacheDir + "/item-x"))
        assertFalse(s.files.exists(s.media.cacheDir + "/item-empty"))
        assertFalse(s.files.exists(s.media.pinnedDir + "/item-y"))
        // The partial file's map deleted behind the app's back: its row goes with the file.
        s.files.delete(s.media.mapPath(going))
        assertEquals(listOf(going), s.media.check().dropped)
        assertFalse(s.files.exists(s.media.partialPath(going)))
        assertNull(s.index.mediaFile("item-g", 1, "audio.m4a"))
        assertEquals(MediaCheck(emptyList(), emptyList(), 0), s.media.check())
    }

    @Test
    fun evictionDeletesTheLeastRecentlyPlayedWhileOverTheLimit() {
        val s = setup()
        s.index.cacheSettings = CacheSettings(maxBytes = 5000, freeSpaceFloorBytes = 0)
        val refs = (1..5).map { MediaRef("item-$it", 1, "audio.m4a") }
        for ((i, ref) in refs.withIndex()) {
            now = 1000L + i
            download(s.media, ref, 2000)
        }
        // Played: 1 long ago, 3 just now; 2, 4, 5 never (by when they came).
        s.media.played(refs[0], 5000)
        s.media.played(refs[2], 9000)
        // 5 is playing (a partial counts too), 4's item is pinned (a download for an offline playlist).
        s.index.pin("item-4", "p")
        val evicted = s.media.evict(keep = setOf(refs[4]))
        // 10000 bytes over a 5000 limit: 2 (oldest, never played) and 1 go; 4 is pinned, 5 kept → 3 must go too.
        assertEquals(listOf(refs[1], refs[0], refs[2]), evicted)
        assertEquals(4000, s.media.size(MediaStoreKind.CACHE))
        assertNotNull(s.media.local(refs[3]))
        assertNotNull(s.media.local(refs[4]))
        assertEquals(emptyList(), s.media.evict(keep = setOf(refs[4])), "under the limit: nothing more")

        // A partial file counts its present blocks.
        val partial = s.media.openPartial(MediaRef("item-6", 1, "audio.m4a"), 100_000, blockSize = 1000)
        partial.write(0, bytes(3000))
        partial.flush()
        assertEquals(7000, s.media.size(MediaStoreKind.CACHE))
    }

    @Test
    fun evictionKeepsTheFreeSpaceFloorAndTheOsQuota() {
        val files = FakeMediaFileSystem(capacity = 21_000)
        val s = setup(files)
        s.index.cacheSettings = CacheSettings(maxBytes = 1_000_000, freeSpaceFloorBytes = 10_000)
        val refs = (1..4).map { MediaRef("item-$it", 1, "audio.m4a") }
        for ((i, ref) in refs.withIndex()) {
            now = 1000L + i
            download(s.media, ref, 4096)
        }
        // 4 × 4 KiB used (the maps went with their partial files): under 10000 free, so the oldest go.
        assertTrue(s.media.freeSpace() < 10_000)
        val evicted = s.media.evict()
        assertEquals(listOf(refs[0], refs[1]), evicted)
        assertTrue(s.media.freeSpace() >= 10_000)
        // Pinned files are never evicted, even under the floor.
        s.index.pin("item-3", "p")
        s.index.pin("item-4", "p")
        s.media.placeItem("item-3")
        s.media.placeItem("item-4")
        files.capacity = 9000
        assertEquals(emptyList(), s.media.evict())
        assertNotNull(s.media.local(refs[2]))

        // Android's cache quota below the setting: the smaller one is the limit.
        val q = setup(FakeMediaFileSystem(), quota = 3000)
        q.index.cacheSettings = CacheSettings(maxBytes = 10_000, freeSpaceFloorBytes = 0)
        assertEquals(3000, q.media.cacheLimit())
        download(q.media, MediaRef("x", 1, "audio.m4a"), 2000)
        now++
        download(q.media, MediaRef("y", 1, "audio.m4a"), 2000)
        assertEquals(listOf(MediaRef("x", 1, "audio.m4a")), q.media.evict())
    }

    @Test
    fun clearCacheNeverTouchesPinnedFiles() {
        val s = setup()
        val cached = MediaRef("item-c", 1, "audio.m4a")
        val pinned = MediaRef("item-p", 1, "audio.m4a")
        val playing = MediaRef("item-n", 1, "audio.m4a")
        download(s.media, cached, 100)
        download(s.media, playing, 100)
        s.index.pin("item-p", "p")
        download(s.media, pinned, 100)
        assertEquals(listOf(cached), s.media.clearCache(keep = setOf(playing)))
        assertNotNull(s.media.local(pinned))
        assertNotNull(s.media.local(playing))
        assertNull(s.media.local(cached))
    }

    @Test
    fun eachAccountHasItsOwnFoldersAndSigningOutDeletesThem() {
        val files = FakeMediaFileSystem()
        val a = setup(files, user = "u1")
        val b = setup(files, user = "u2")
        assertNotEquals(a.media.cacheDir, b.media.cacheDir)
        assertNotEquals(a.media.pinnedDir, b.media.pinnedDir)
        val ref = MediaRef("item", 1, "audio.m4a")
        download(a.media, ref, 100)
        a.index.pin("item-p", "p")
        download(a.media, MediaRef("item-p", 1, "audio.m4a"), 100)
        a.media.openPartial(MediaRef("item-q", 1, "audio.m4a"), 1000, blockSize = 100)
        assertNull(b.media.local(ref), "another account starts empty")
        download(b.media, ref, 100)

        a.stores.delete("s1", "u1")
        assertEquals(emptyList(), files.under(a.media.cacheDir))
        assertEquals(emptyList(), files.under(a.media.pinnedDir))
        assertFalse(files.exists(a.media.cacheDir))
        assertFalse(files.exists(a.media.pinnedDir))
        assertNotNull(b.media.local(ref), "the other account keeps its files")
        a.stores.delete("s1", "nobody") // nothing there: no error
    }

    @Test
    fun refsAreSafeFileNames() {
        assertFailsWith<IllegalArgumentException> { MediaRef("../x", 1, "audio.m4a") }
        assertFailsWith<IllegalArgumentException> { MediaRef("a/b", 1, "audio.m4a") }
        assertFailsWith<IllegalArgumentException> { MediaRef("a", -1, "audio.m4a") }
        assertFailsWith<IllegalArgumentException> { MediaRef("a", 1, ".hidden") }
        assertFailsWith<IllegalArgumentException> { MediaRef("a", 1, "audio.m4a.part") }
        assertFailsWith<IllegalArgumentException> { MediaRef("a", 1, "") }
        assertEquals("0190a1b2-c3d4-7e5f/v3/mezz.mp4", MediaRef("0190a1b2-c3d4-7e5f", 3, "mezz.mp4").key)
    }
}
