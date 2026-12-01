package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.servers.testTempDir
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The platform's file system ([platformMediaFileSystem]) on a real folder: what the media store relies on. */
class PlatformMediaFileSystemTest {
    private val files = platformMediaFileSystem()
    private val root = testTempDir() + "/media-" + Random.nextLong(Long.MAX_VALUE)
    private val opened = ArrayList<OfflineStore>()

    @AfterTest
    fun cleanUp() {
        opened.forEach { it.close() }
        files.deleteRecursively(root)
    }

    @Test
    fun filesFoldersRenamesAndCopies() {
        files.createDirectories("$root/a/b")
        assertTrue(files.isDirectory("$root/a/b"))
        assertEquals(-1, files.size("$root/a/b"), "a folder has no file size")
        files.writeBytesAtomically("$root/a/b/x.map", byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3), files.readBytes("$root/a/b/x.map"))
        files.writeBytesAtomically("$root/a/b/x.map", byteArrayOf(4))
        assertContentEquals(byteArrayOf(4), files.readBytes("$root/a/b/x.map"))
        assertEquals(listOf("x.map"), files.list("$root/a/b"), "no temporary file left")
        assertNull(files.readBytes("$root/a/b/none"))
        assertTrue(files.rename("$root/a/b/x.map", "$root/a/y.map"))
        assertEquals(listOf("b", "y.map"), files.list("$root/a"))
        files.copy("$root/a/y.map", "$root/a/b/z.map")
        assertContentEquals(byteArrayOf(4), files.readBytes("$root/a/b/z.map"))
        assertFalse(files.delete("$root/a/b"), "not empty")
        assertTrue(files.delete("$root/a/b/z.map"))
        assertTrue(files.delete("$root/a/b"))
        assertFalse(files.exists("$root/a/b"))
        assertTrue(files.freeSpace("$root/a/not/yet") > 0)
        files.deleteRecursively("$root/a")
        assertFalse(files.exists("$root/a"))
        assertEquals(emptyList(), files.list("$root/a"))
    }

    @Test
    fun sparseFilesAreWrittenAndReadAtTheirOffsets() {
        files.createDirectories(root)
        val path = "$root/big.part"
        val length = 64L * 1024 * 1024
        files.createSparse(path, length)
        assertEquals(length, files.size(path))
        assertFailsWith<MediaFileException> { files.createSparse(path, 10) }
        val data = ByteArray(5000) { (it % 251).toByte() }
        files.open(path).use { h ->
            h.write(length - 5000, data)
            h.write(1000, data, 10, 100)
            val back = ByteArray(5000)
            assertEquals(5000, h.read(length - 5000, back))
            assertContentEquals(data, back)
            val some = ByteArray(100)
            assertEquals(100, h.read(1000, some))
            assertContentEquals(data.copyOfRange(10, 110), some)
            assertEquals(0, h.read(length, ByteArray(10)), "the end")
            assertEquals(10, h.read(length - 10, ByteArray(100)))
        }
        assertEquals(length, files.size(path))
        files.createSparse("$root/empty.part", 0)
        assertEquals(0, files.size("$root/empty.part"))
    }

    @Test
    fun aDownloadThroughTheMediaStoreOnTheRealFileSystem() {
        val stores = MediaStores(MediaRoots("$root/pinned", "$root/cache"), files)
        val index = OfflineStore(testDriverFactory().open(testDatabasePath())).also { opened += it }
        val media = stores.open("s", "u", index)
        val ref = MediaRef("item", 1, "audio.m4a")
        val data = ByteArray(300_000) { (it * 7).toByte() }
        val partial = media.openPartial(ref, data.size.toLong(), blockSize = 64 * 1024)
        partial.write(200_000, data, 200_000, 100_000)
        partial.close()
        val resumed = media.openPartial(ref, data.size.toLong())
        assertEquals(64 * 1024, resumed.map.blockSize)
        assertEquals(listOf(0L until 262_144L), resumed.missingRanges(), "the block cut by the write's start is missing")
        resumed.write(0, data, 0, 262_144)
        val local = media.completePartial(ref, resumed)
        assertContentEquals(data, files.readBytes(local.path))
        index.pin("item", "p")
        media.placeItem("item")
        val pinned = assertNotNull(media.local(ref))
        assertEquals(MediaStoreKind.PINNED, pinned.store)
        assertContentEquals(data, files.readBytes(pinned.path))
        stores.delete("s", "u")
        assertFalse(files.exists(stores.accountDir(MediaStoreKind.PINNED, "s", "u")))
        assertNull(media.local(ref))
    }
}
