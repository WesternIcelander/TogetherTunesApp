package io.siggi.togethertunes.shared.offline

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The block maps and sparse partial files (PLAN.md A10 "Partial files are sparse range files"). */
class PartialFileTest {
    private val kib = 1024
    private val mib = 1024 * 1024

    private fun pattern(length: Int, seed: Int = 7): ByteArray = ByteArray(length) { ((it * 31 + seed) and 0xff).toByte() }

    private class Clock(var now: Long = 0)

    private fun open(
        files: FakeMediaFileSystem,
        length: Long,
        key: String = "item/v1/audio.m4a",
        blockSize: Int = BlockMap.DEFAULT_BLOCK_SIZE,
        clock: Clock = Clock(),
    ): PartialFile {
        files.createDirectories("/c")
        return PartialFile.open(files, "/c/a.part", "/c/a.map", key, length, blockSize, nowMs = { clock.now })
    }

    @Test
    fun theMapRoundTripsWithItsHeader() {
        val map = BlockMap.empty("i/v3/mezz.mp4", 10L * mib + 5, 256 * kib)
        assertEquals(41, map.blockCount)
        map.set(0)
        map.set(40)
        val bytes = map.encode()
        assertEquals("TTBM", bytes.copyOfRange(0, 4).decodeToString())
        val back = assertNotNull(BlockMap.decode(bytes, "i/v3/mezz.mp4", 10L * mib + 5))
        assertEquals(256 * kib, back.blockSize)
        assertTrue(back[0] && back[40] && !back[1])
        assertEquals(256L * kib + 5, back.presentBytes, "the last block is 5 bytes")
        // A 4 GB file's bitmap is 2 KB.
        assertEquals(2048, BlockMap.empty("k", 4L * 1024 * mib).encode().size - (4 + 2 + 4 + 8 + 2 + 1 + 4))
    }

    @Test
    fun mapsWrittenWithAnotherBlockSizeAreReadWithTheirOwn() {
        for (size in listOf(64 * kib, 1 * mib)) {
            val files = FakeMediaFileSystem()
            val length = 3L * mib + 100
            val data = pattern(length.toInt())
            val first = open(files, length, blockSize = size)
            first.write(0, data, 0, size) // block 0
            first.write(2L * mib, data, 2 * mib, mib + 100) // up to the end
            first.close()
            // Reopened with the default (256 KiB) as the current block size: the map's own size is used.
            val again = open(files, length)
            assertEquals(size, again.map.blockSize)
            assertTrue(again.hasRange(0, size.toLong()))
            assertFalse(again.hasRange(size.toLong(), 1))
            assertTrue(again.hasRange(2L * mib, mib + 100L))
            assertEquals(listOf(size.toLong() until 2L * mib), again.missingRanges())
            val read = ByteArray(100)
            again.read(3L * mib, read)
            assertContentEquals(data.copyOfRange(3 * mib, 3 * mib + 100), read)
            again.close()
        }
    }

    @Test
    fun aMismatchedOrUnknownMapCountsAsNothingPresent() {
        val files = FakeMediaFileSystem()
        val length = 1L * mib
        val p = open(files, length, key = "a/v1/audio.m4a")
        p.write(0, pattern(mib))
        p.close()
        val good = files.bytes("/c/a.map")
        assertNotNull(BlockMap.decode(good, "a/v1/audio.m4a", length))
        assertNull(BlockMap.decode(good, "a/v2/audio.m4a", length), "another key (media version)")
        assertNull(BlockMap.decode(good, "a/v1/audio.m4a", length + 1), "another length")
        assertNull(BlockMap.decode(good.copyOf().also { it[5] = 2 }, "a/v1/audio.m4a", length), "an unknown version")
        assertNull(BlockMap.decode(good.copyOf().also { it[0] = 'X'.code.toByte() }, "a/v1/audio.m4a", length), "no magic")
        assertNull(BlockMap.decode(good.copyOf(good.size - 1), "a/v1/audio.m4a", length), "cut short")
        assertNull(BlockMap.decode(byteArrayOf(), "a/v1/audio.m4a", length))
        assertNull(BlockMap.decode(null, "a/v1/audio.m4a", length))
        // A bit past the last block: damaged.
        val oneBlock = BlockMap.empty("k", 10, 64 * kib).encode()
        assertNull(BlockMap.decode(oneBlock.copyOf().also { it[it.size - 1] = 0x02 }, "k", 10))

        // Opened for another key (a new version or ETag): starts over, nothing present.
        val other = open(files, length, key = "a/v1/audio.m4a#\"etag2\"")
        assertEquals(0, other.map.presentCount)
        other.close()
        // A missing map: nothing present either.
        val p2 = open(files, length, key = "k2")
        p2.write(0, pattern(mib))
        p2.close()
        files.delete("/c/a.map")
        assertEquals(0, open(files, length, key = "k2").map.presentCount)
    }

    @Test
    fun blocksArePresentOnlyWhenEveryByteIsWrittenInAnyOrder() {
        val files = FakeMediaFileSystem()
        val bs = 64 * kib
        val length = 3L * bs - 10
        val data = pattern(length.toInt())
        val p = open(files, length, blockSize = bs)
        // Block 1 in three uneven pieces, out of order.
        p.write(bs + 1000L, data, bs + 1000, 5000)
        p.write(bs.toLong(), data, bs, 1000)
        assertFalse(p.hasRange(bs.toLong(), bs.toLong()))
        p.write(bs + 6000L, data, bs + 6000, bs - 6000)
        assertTrue(p.hasRange(bs.toLong(), bs.toLong()))
        assertFalse(p.hasRange(0, 1))
        // Overlapping pieces across blocks 0 and 2 (the last, shorter).
        p.write(0, data, 0, bs / 2)
        p.write(bs / 4L, data, bs / 4, bs)
        p.write(2L * bs, data, 2 * bs, bs - 10)
        assertTrue(p.isComplete)
        assertEquals(length, p.presentBytes)
        val back = ByteArray(length.toInt())
        assertEquals(length.toInt(), p.read(0, back))
        assertContentEquals(data, back)
        p.close()
    }

    @Test
    fun theMapIsSavedAtMostOnceASecondSoACrashLosesAboutASecond() {
        val files = FakeMediaFileSystem()
        val clock = Clock(1000)
        val bs = 64 * kib
        val data = pattern(8 * bs)
        val saves = ArrayList<Long>()
        val p = open(files, 8L * bs, blockSize = bs, clock = clock)
        p.onSaved = { saves += it }
        p.write(0, data, 0, bs)
        clock.now += 400
        p.write(bs.toLong(), data, bs, bs)
        assertTrue(saves.isEmpty(), "not yet a second")
        clock.now += 600
        p.write(2L * bs, data, 2 * bs, bs)
        assertEquals(listOf(3L * bs), saves)
        clock.now += 100
        p.write(3L * bs, data, 3 * bs, bs)
        // A crash now (no close): what was saved stays, the last block is fetched again.
        val after = PartialFile.open(files, "/c/a.part", "/c/a.map", "item/v1/audio.m4a", 8L * bs, nowMs = { clock.now })
        assertEquals(3, after.map.presentCount)
        assertEquals(listOf(3L * bs until 8L * bs), after.missingRanges())
        // A stop saves.
        after.write(3L * bs, data, 3 * bs, bs)
        after.close()
        val again = PartialFile.open(files, "/c/a.part", "/c/a.map", "item/v1/audio.m4a", 8L * bs, nowMs = { clock.now })
        assertEquals(4, again.map.presentCount)
        // The data file is checked too: one of another length starts over.
        again.close()
        files.delete("/c/a.part")
        files.createSparse("/c/a.part", 5)
        assertEquals(0, PartialFile.open(files, "/c/a.part", "/c/a.map", "item/v1/audio.m4a", 8L * bs).map.presentCount)
    }

    @Test
    fun missingBlocksTakeNoSpace() {
        val files = FakeMediaFileSystem()
        val p = open(files, 200L * mib)
        p.write(100L * mib, pattern(256 * kib))
        p.close()
        assertEquals(200L * mib, files.size("/c/a.part"))
        assertTrue(files.used < mib, "only the written block and the map: ${files.used}")
        assertEquals(256L * kib, p.presentBytes)
    }

    @Test
    fun missingRangesAreRunsOfWholeBlocks() {
        val map = BlockMap.empty("k", 10L * 100, 100)
        map.set(2)
        map.set(3)
        map.set(7)
        assertEquals(listOf(0L until 200L, 400L until 700L, 800L until 1000L), map.missingRanges())
        assertEquals(listOf(150L until 200L, 400L until 450L), map.missingRanges(150, 450))
        assertEquals(emptyList(), map.missingRanges(200, 400))
        assertTrue(map.hasRange(200, 200))
        assertFalse(map.hasRange(199, 2))
    }
}
