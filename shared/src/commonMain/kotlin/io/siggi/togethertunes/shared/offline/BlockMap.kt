package io.siggi.togethertunes.shared.offline

/**
 * Which blocks of a partial file are present (PLAN.md A10 "Partial files are sparse range files"): one bit per
 * [blockSize] bytes of a file of [totalLength] bytes, for the file [key] (its item, media version and file name, and
 * later the server's `ETag`).
 *
 * Saved next to the file as:
 * - the magic `TTBM` and the format version (2 bytes, big-endian, [FORMAT_VERSION]);
 * - the block size (4 bytes), the total length (8 bytes);
 * - the key (2 bytes of length, then UTF-8);
 * - the bitmap's length (4 bytes), then the bitmap (bit `i % 8` of byte `i / 8` is block `i`).
 *
 * A map is read with the block size of its own header, whatever the current default is, so the default can change
 * without breaking existing partial files. Only the map says what's present; the file's holes never count.
 */
class BlockMap private constructor(
    val key: String,
    val totalLength: Long,
    val blockSize: Int,
    private val bits: ByteArray,
) {
    /** How many blocks the file has (the last may be shorter). */
    val blockCount: Int = blockCount(totalLength, blockSize)

    /** Block [index] is present. */
    operator fun get(index: Int): Boolean = (bits[index ushr 3].toInt() and (1 shl (index and 7))) != 0

    /** Marks block [index] present. */
    fun set(index: Int) {
        bits[index ushr 3] = (bits[index ushr 3].toInt() or (1 shl (index and 7))).toByte()
    }

    /** Marks block [index] missing. */
    fun clear(index: Int) {
        bits[index ushr 3] = (bits[index ushr 3].toInt() and (1 shl (index and 7)).inv()).toByte()
    }

    /** The first byte of block [index]. */
    fun blockStart(index: Int): Long = index.toLong() * blockSize

    /** The length of block [index] (the last one may be shorter). */
    fun blockLength(index: Int): Int = minOf(blockSize.toLong(), totalLength - blockStart(index)).toInt()

    /** How many blocks are present. */
    val presentCount: Int get() = (0 until blockCount).count { get(it) }

    /** The bytes the present blocks hold (what a partial file counts toward the cache's size). */
    val presentBytes: Long get() = (0 until blockCount).sumOf { if (get(it)) blockLength(it).toLong() else 0L }

    /** Every block is present. */
    val isComplete: Boolean get() = (0 until blockCount).all { get(it) }

    /** Every byte from [offset] for [length] bytes is in present blocks. */
    fun hasRange(offset: Long, length: Long): Boolean {
        if (length <= 0) return true
        if (offset < 0 || offset + length > totalLength) return false
        val first = (offset / blockSize).toInt()
        val last = ((offset + length - 1) / blockSize).toInt()
        return (first..last).all { get(it) }
    }

    /**
     * The missing byte ranges between [from] and [to] (exclusive), each a run of whole missing blocks (the first and
     * last cut to [from] / [to] only when they fall inside a block that is missing).
     */
    fun missingRanges(from: Long = 0, to: Long = totalLength): List<LongRange> {
        val end = minOf(to, totalLength)
        if (from >= end) return emptyList()
        val out = ArrayList<LongRange>()
        var block = (from / blockSize).toInt()
        val lastBlock = ((end - 1) / blockSize).toInt()
        while (block <= lastBlock) {
            if (get(block)) {
                block++
                continue
            }
            val runStart = block
            while (block <= lastBlock && !get(block)) block++
            val start = maxOf(from, blockStart(runStart))
            val stop = minOf(end, blockStart(block - 1) + blockLength(block - 1))
            out += start until stop
        }
        return out
    }

    /** The saved form (see the class). */
    fun encode(): ByteArray {
        val keyBytes = key.encodeToByteArray()
        val out = ByteArray(HEADER_FIXED + keyBytes.size + 4 + bits.size)
        var p = 0
        for (b in MAGIC) out[p++] = b
        p = putInt(out, p, FORMAT_VERSION.toLong(), 2)
        p = putInt(out, p, blockSize.toLong(), 4)
        p = putInt(out, p, totalLength, 8)
        p = putInt(out, p, keyBytes.size.toLong(), 2)
        keyBytes.copyInto(out, p)
        p += keyBytes.size
        p = putInt(out, p, bits.size.toLong(), 4)
        bits.copyInto(out, p)
        return out
    }

    companion object {
        /** The block size new partial files get: 256 KiB (a 4 GB file's map is 2 KB). */
        const val DEFAULT_BLOCK_SIZE: Int = 256 * 1024

        /** The format the maps are written in. A map of another version counts as "nothing present". */
        const val FORMAT_VERSION: Int = 1

        /** The largest block size a map may have (larger: unreadable). */
        const val MAX_BLOCK_SIZE: Int = 64 * 1024 * 1024

        private val MAGIC = byteArrayOf('T'.code.toByte(), 'T'.code.toByte(), 'B'.code.toByte(), 'M'.code.toByte())

        /** Magic, version, block size, length and the key's length. */
        private const val HEADER_FIXED = 4 + 2 + 4 + 8 + 2

        /** A map of [totalLength] bytes in blocks of [blockSize] with nothing present. */
        fun empty(key: String, totalLength: Long, blockSize: Int = DEFAULT_BLOCK_SIZE): BlockMap {
            require(totalLength >= 0) { "negative length" }
            require(blockSize in 1..MAX_BLOCK_SIZE) { "bad block size $blockSize" }
            require(key.encodeToByteArray().size <= 0xffff) { "key too long" }
            val blocks = blockCount(totalLength, blockSize)
            return BlockMap(key, totalLength, blockSize, ByteArray((blocks + 7) / 8))
        }

        /**
         * Reads a saved map for the file [key] of [totalLength] bytes; null ("nothing present") when it is unreadable,
         * of an unknown version, or for another key or length.
         */
        fun decode(bytes: ByteArray?, key: String, totalLength: Long): BlockMap? {
            if (bytes == null || bytes.size < HEADER_FIXED) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            var p = 4
            val version = getInt(bytes, p, 2).toInt()
            p += 2
            if (version != FORMAT_VERSION) return null
            val blockSize = getInt(bytes, p, 4)
            p += 4
            val length = getInt(bytes, p, 8)
            p += 8
            val keyLength = getInt(bytes, p, 2).toInt()
            p += 2
            if (blockSize < 1 || blockSize > MAX_BLOCK_SIZE || length != totalLength) return null
            if (p + keyLength + 4 > bytes.size) return null
            if (bytes.decodeToString(p, p + keyLength) != key) return null
            p += keyLength
            val bitsLength = getInt(bytes, p, 4)
            p += 4
            val blocks = blockCount(length, blockSize.toInt())
            if (bitsLength != ((blocks + 7) / 8).toLong() || p + bitsLength != bytes.size.toLong()) return null
            val bits = bytes.copyOfRange(p, bytes.size)
            // Bits past the last block must be clear (a map that says otherwise is damaged).
            for (i in blocks until bits.size * 8) if ((bits[i ushr 3].toInt() and (1 shl (i and 7))) != 0) return null
            return BlockMap(key, length, blockSize.toInt(), bits)
        }

        /**
         * The key and total length a saved map names (null when it isn't a readable map of this format), without
         * checking it against a file: how a download that restarts finds the length and `ETag` it had.
         */
        fun header(bytes: ByteArray?): Pair<String, Long>? {
            if (bytes == null || bytes.size < HEADER_FIXED) return null
            for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
            if (getInt(bytes, 4, 2).toInt() != FORMAT_VERSION) return null
            val length = getInt(bytes, 10, 8)
            val keyLength = getInt(bytes, 18, 2).toInt()
            if (length < 0 || HEADER_FIXED + keyLength > bytes.size) return null
            val key = bytes.decodeToString(HEADER_FIXED, HEADER_FIXED + keyLength)
            // The whole map must still read as one (decode checks the bitmap's size and bits).
            return if (decode(bytes, key, length) != null) key to length else null
        }

        private fun blockCount(totalLength: Long, blockSize: Int): Int {
            val n = (totalLength + blockSize - 1) / blockSize
            require(n <= Int.MAX_VALUE) { "too many blocks" }
            return n.toInt()
        }

        private fun putInt(out: ByteArray, at: Int, value: Long, bytes: Int): Int {
            for (i in 0 until bytes) out[at + i] = (value ushr (8 * (bytes - 1 - i))).toByte()
            return at + bytes
        }

        private fun getInt(bytes: ByteArray, at: Int, count: Int): Long {
            var v = 0L
            for (i in 0 until count) v = (v shl 8) or (bytes[at + i].toLong() and 0xff)
            return v
        }
    }
}
