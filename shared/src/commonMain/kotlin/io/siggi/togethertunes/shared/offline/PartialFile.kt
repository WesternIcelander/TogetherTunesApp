package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.time.monotonicNanos
import kotlin.concurrent.Volatile

/**
 * A file being fetched (PLAN.md A10 "Partial files are sparse range files"): written at its real offsets into a
 * sparse file of its full length ([dataPath]), with the [BlockMap] of the blocks present next to it ([mapPath]).
 *
 * A block counts as present once every byte of it was written (in any order, in any number of writes); only then is
 * its bit set. The map is saved at most once every [saveIntervalMs] while writing, and on [flush] / [close], so after a
 * crash at most about that much is fetched again. [onSaved] hears the bytes present after each save (the media index's
 * size).
 *
 * One writer (the download of this file) at a time; [availableFrom], [missingBytes] and the map's bits may be read
 * from another thread meanwhile.
 */
class PartialFile private constructor(
    private val files: MediaFileSystem,
    val dataPath: String,
    val mapPath: String,
    val map: BlockMap,
    private val saveIntervalMs: Long,
    private val nowMs: () -> Long,
) : AutoCloseable {
    private var handle: MediaFileHandle? = null

    /** Closed ([close], or renamed / deleted): reads through this instance end; the file is opened again by whoever needs it. */
    var closed: Boolean = false
        private set

    /**
     * Written ranges of blocks not yet complete (block → sorted, merged `[start, end)` within the file). An immutable
     * snapshot, replaced on each write: the range reader asks [availableFrom] and [missingBytes] on its own thread while
     * the download writes on another (PLAN.md A10 "Play while downloading"), so readers take it once and never see it
     * change under them.
     */
    @Volatile
    private var partial: Map<Int, List<LongArray>> = emptyMap()
    private var dirty = false
    private var lastSave = nowMs()

    /** Hears the bytes present after each save of the map. */
    var onSaved: ((presentBytes: Long) -> Unit)? = null

    val key: String get() = map.key
    val length: Long get() = map.totalLength
    val isComplete: Boolean get() = map.isComplete
    val presentBytes: Long get() = map.presentBytes

    /** Every byte from [offset] for [length] bytes is present. */
    fun hasRange(offset: Long, length: Long): Boolean = map.hasRange(offset, length)

    /** The missing ranges between [from] and [to], as runs of whole blocks ([BlockMap.missingRanges]). */
    fun missingRanges(from: Long = 0, to: Long = length): List<LongRange> = map.missingRanges(from, to)

    /**
     * The end of the bytes that can be read from [offset] on without a gap: complete blocks plus what was written into
     * blocks not yet complete (by this instance, since it was opened). [offset] itself when its byte isn't here. What
     * the range reader hands to a waiting read as the bytes arrive (PLAN.md A10 "Play while downloading").
     */
    fun availableFrom(offset: Long): Long {
        val partial = partial
        var pos = offset
        while (pos < length) {
            val block = (pos / map.blockSize).toInt()
            val blockEnd = map.blockStart(block) + map.blockLength(block)
            if (map[block]) {
                pos = blockEnd
                continue
            }
            val r = partial[block]?.firstOrNull { it[0] <= pos && it[1] > pos } ?: break
            pos = r[1]
            if (pos < blockEnd) break
        }
        return pos
    }

    /**
     * The bytes missing between [from] and [to], exact to the byte: the missing blocks ([missingRanges]) less what was
     * already written into them, so a request cut short mid-block (reprioritised) doesn't ask for its bytes again.
     */
    fun missingBytes(from: Long = 0, to: Long = length): List<LongRange> {
        val partial = partial
        val out = ArrayList<LongRange>()
        for (run in map.missingRanges(from, to)) {
            var pos = run.first
            val end = run.last + 1
            var gap = -1L
            while (pos < end) {
                val block = (pos / map.blockSize).toInt()
                val blockEnd = map.blockStart(block) + map.blockLength(block)
                val ranges = partial[block]
                val covering = ranges?.firstOrNull { it[0] <= pos && it[1] > pos }
                if (covering != null) {
                    if (gap >= 0) {
                        out += gap until pos
                        gap = -1
                    }
                    pos = minOf(covering[1], end)
                } else {
                    if (gap < 0) gap = pos
                    val next = ranges?.filter { it[0] > pos }?.minOfOrNull { it[0] } ?: blockEnd
                    pos = minOf(next, blockEnd, end)
                }
            }
            if (gap >= 0) out += gap until end
        }
        val merged = ArrayList<LongRange>()
        for (r in out) {
            val prev = merged.lastOrNull()
            if (prev != null && prev.last + 1 == r.first) merged[merged.size - 1] = prev.first..r.last else merged += r
        }
        return merged
    }

    /** Writes [count] bytes of [data] from [offset] at [position], marking the blocks it completes. */
    fun write(position: Long, data: ByteArray, offset: Int = 0, count: Int = data.size) {
        require(position >= 0 && position + count <= length) { "write past the file's end" }
        if (closed) throw MediaFileException("The partial file is closed")
        if (count == 0) return
        handle().write(position, data, offset, count)
        val end = position + count
        var block = (position / map.blockSize).toInt()
        val last = ((end - 1) / map.blockSize).toInt()
        while (block <= last) {
            if (!map[block]) {
                val bStart = map.blockStart(block)
                val bEnd = bStart + map.blockLength(block)
                val s = maxOf(position, bStart)
                val e = minOf(end, bEnd)
                if (s == bStart && e == bEnd) {
                    // The bit first, then the ranges go: a reader in between sees the block both ways, never neither.
                    map.set(block)
                    if (block in partial) partial = partial - block
                    dirty = true
                } else if (cover(block, s, e, bStart, bEnd)) {
                    map.set(block)
                    if (block in partial) partial = partial - block
                    dirty = true
                }
            }
            block++
        }
        if (dirty && nowMs() - lastSave >= saveIntervalMs) save()
    }

    /** Reads up to [count] bytes at [position] (whether they are present is the map's to say). */
    fun read(position: Long, buffer: ByteArray, offset: Int = 0, count: Int = buffer.size): Int {
        if (closed) throw MediaFileException("The partial file is closed")
        if (position >= length) return 0
        return handle().read(position, buffer, offset, minOf(count.toLong(), length - position).toInt())
    }

    /** Saves the map when something changed since the last save. */
    fun flush() {
        if (dirty) save()
    }

    /** Saves the map and closes the file. */
    override fun close() {
        if (closed) return
        try {
            flush()
        } finally {
            closed = true
            handle?.close()
            handle = null
        }
    }

    /** Closes the file without saving the map (it is about to be deleted or renamed). */
    internal fun closeQuietly() {
        closed = true
        try {
            handle?.close()
        } catch (_: Exception) {
            // Gone anyway.
        }
        handle = null
    }

    private fun save() {
        files.writeBytesAtomically(mapPath, map.encode())
        dirty = false
        lastSave = nowMs()
        onSaved?.invoke(map.presentBytes)
    }

    private fun handle(): MediaFileHandle = handle ?: files.open(dataPath).also { handle = it }

    /** Adds `[s, e)` to [block]'s written ranges; true when they now cover the whole block (`[bStart, bEnd)`). */
    private fun cover(block: Int, s: Long, e: Long, bStart: Long, bEnd: Long): Boolean {
        val ranges = (partial[block] ?: emptyList()) + listOf(longArrayOf(s, e))
        val merged = ArrayList<LongArray>()
        for (r in ranges.sortedBy { it[0] }) {
            val prev = merged.lastOrNull()
            // New arrays only: the published ones are never changed.
            if (prev != null && r[0] <= prev[1]) prev[1] = maxOf(prev[1], r[1]) else merged += longArrayOf(r[0], r[1])
        }
        if (merged.size == 1 && merged[0][0] <= bStart && merged[0][1] >= bEnd) {
            // The caller sets the block's bit; the ranges go after it (see write).
            return true
        }
        partial = partial + (block to merged)
        return false
    }

    companion object {
        /** How often the map is saved at most while writing. */
        const val SAVE_INTERVAL_MS: Long = 1000

        /**
         * Opens the partial file at [dataPath] with its map at [mapPath] for the file [key] of [length] bytes: resumes
         * from the saved map when it matches (read with its own block size), else starts over with an empty file and
         * a map of [blockSize] (a missing, unreadable or mismatched map means "nothing present").
         */
        fun open(
            files: MediaFileSystem,
            dataPath: String,
            mapPath: String,
            key: String,
            length: Long,
            blockSize: Int = BlockMap.DEFAULT_BLOCK_SIZE,
            saveIntervalMs: Long = SAVE_INTERVAL_MS,
            nowMs: () -> Long = { monotonicNanos() / 1_000_000 },
        ): PartialFile {
            val saved = if (files.size(dataPath) == length) BlockMap.decode(files.readBytes(mapPath), key, length) else null
            if (saved != null) return PartialFile(files, dataPath, mapPath, saved, saveIntervalMs, nowMs)
            files.delete(dataPath)
            files.delete(mapPath)
            files.createSparse(dataPath, length)
            val map = BlockMap.empty(key, length, blockSize)
            files.writeBytesAtomically(mapPath, map.encode())
            return PartialFile(files, dataPath, mapPath, map, saveIntervalMs, nowMs)
        }

        /** The saved map of the partial file at [dataPath] / [mapPath] for [key] and [length], null when there is none that matches. */
        fun savedMap(files: MediaFileSystem, dataPath: String, mapPath: String, key: String, length: Long): BlockMap? =
            if (files.size(dataPath) == length) BlockMap.decode(files.readBytes(mapPath), key, length) else null
    }
}
