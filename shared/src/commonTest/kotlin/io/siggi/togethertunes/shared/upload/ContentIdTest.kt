package io.siggi.togethertunes.shared.upload

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The cases of the web's `contentid.test.mjs`, with the IDs the server's `ContentIdTest` checks. */
class ContentIdTest {
    private val piece = ContentId.PIECE_BYTES.toInt()

    private fun fixture(size: Int) = ByteArray(size) { i -> ((i * 31 + 7) and 0xff).toByte() }

    @Test
    fun twoFullPiecesAndAShortLastOneGiveTheServersId() = runTest {
        val seen = mutableListOf<Double>()
        val id = ContentId.of(ByteArrayUploadSource("f", fixture(2 * piece + 12345))) { seen += it }
        assertEquals("sha256c8m:16789561:b9d119c9f7078bd2a9ea80d853d0914f1946eabaa46a77c6657f01015932528e", id)
        assertEquals(listOf(1.0 / 3, 2.0 / 3, 1.0), seen)
    }

    @Test
    fun smallAndExactlyOnePieceFiles() = runTest {
        assertEquals("sha256c8m:3:4f8b42c22dd3729b519ba6f68d2da7cc5b2d606d05daed5ad5128cc03e6c6358",
            ContentId.of(ByteArrayUploadSource("abc", "abc".encodeToByteArray())))
        assertEquals("sha256c8m:8388608:b179ca4324dda9576602c8bb5c78905e25575c145a67013b2468ccecf91f7832",
            ContentId.of(ByteArrayUploadSource("p", fixture(piece))))
        assertFailsWith<IllegalArgumentException> { ContentId.of(ByteArrayUploadSource("empty", ByteArray(0))) }
    }

    @Test
    fun readsTheFilePieceByPieceAndStopsWhenCancelled() = runTest {
        val bytes = ByteArrayUploadSource("f", fixture(2 * piece + 1))
        val reads = mutableListOf<Pair<Long, Long>>()
        val spy = object : UploadSource by bytes {
            override suspend fun read(start: Long, end: Long): ByteArray {
                reads += start to end
                return bytes.read(start, end)
            }
        }
        ContentId.of(spy)
        val p = piece.toLong()
        assertEquals(listOf(0L to p, p to 2 * p, 2 * p to 2 * p + 1), reads)
        // Cancelled after the first piece: no more reads.
        reads.clear()
        var job: Job? = null
        job = launch {
            try {
                ContentId.of(spy) { job?.cancel() }
            } catch (_: CancellationException) {
            }
        }
        job.join()
        assertEquals(1, reads.size)
    }

    @Test
    fun thePrecheckNeedsAnHttpsServer() {
        assertTrue(ContentId.precheckAvailable("https://tt.example"))
        assertTrue(ContentId.precheckAvailable("HTTPS://tt.example/"))
        assertFalse(ContentId.precheckAvailable("http://localhost:8080"), "plain http, even localhost")
        assertFalse(ContentId.precheckAvailable("http://tt.example"))
    }

    @Test
    fun thePlatformDigestIsSha256() {
        // FIPS 180-4's "abc" and the empty input.
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hex(platformSha256("abc".encodeToByteArray())))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", hex(platformSha256(ByteArray(0))))
    }

    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}
