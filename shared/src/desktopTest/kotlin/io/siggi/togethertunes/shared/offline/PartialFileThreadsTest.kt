package io.siggi.togethertunes.shared.offline

import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The range reader asks a [PartialFile] what is here ([PartialFile.availableFrom], [PartialFile.missingBytes]) on its
 * control thread while the download writes on its io thread (PLAN.md A10 "Play while downloading"). Before the
 * written ranges became an immutable snapshot, that threw `NoSuchElementException` now and then, which failed a
 * player's read in the middle of a song.
 */
class PartialFileThreadsTest {
    @Test
    fun readingWhatIsHereWhileWritingIsSafe() {
        val dir = Files.createTempDirectory("partial-threads").toString()
        val block = 16 * 1024
        val length = 256L * block
        val p = PartialFile.open(JvmMediaFileSystem, "$dir/f.part", "$dir/f.map", "k", length, blockSize = block)
        val failure = AtomicReference<Throwable?>()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val reader = thread {
            try {
                while (!done.get()) {
                    val missing = p.missingBytes(0, length)
                    val here = p.availableFrom(0)
                    assertTrue(missing.all { it.first >= 0 && it.last < length })
                    assertTrue(here in 0..length)
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }
        // Small, scattered pieces, so blocks gather written ranges before they complete.
        val piece = ByteArray(1000) { it.toByte() }
        var pos = 0L
        while (pos < length && failure.get() == null) {
            val n = minOf(piece.size.toLong(), length - pos).toInt()
            p.write(pos, piece, 0, n)
            pos += n
        }
        done.set(true)
        reader.join()
        p.close()
        assertNull(failure.get())
        assertTrue(p.isComplete)
    }
}
