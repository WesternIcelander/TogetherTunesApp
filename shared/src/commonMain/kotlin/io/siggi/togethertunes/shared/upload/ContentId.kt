package io.siggi.togethertunes.shared.upload

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The content ID of a file for the upload pre-check (port of the web's `contentid.ts`;
 * `../plan/docs/library-and-ingest.md#content-id`): a chunked SHA-256, `sha256c8m:<size>:<hex>`. The file is
 * read in consecutive 8 MiB pieces, each piece is hashed, then the concatenation of those digests is hashed
 * again. The server computes the same ID (`library/ContentId.java`).
 */
object ContentId {
    const val PIECE_BYTES: Long = 8L * 1024 * 1024
    const val PREFIX = "sha256c8m:"

    /**
     * Whether the pre-check is used with the server at [baseUrl]: only an `https://` server honours a
     * `contentId` (`Main.uploadPrecheck`), so over plain HTTP every upload sends all its bytes, as on the web.
     */
    fun precheckAvailable(baseUrl: String): Boolean = baseUrl.trim().startsWith("https://", ignoreCase = true)

    /**
     * The content ID of [source]. [onProgress] gets the share done (0..1) after each piece. Cancelling the
     * calling coroutine stops between pieces (the web's `stopped`).
     */
    suspend fun of(source: UploadSource, onProgress: ((done: Double) -> Unit)? = null): String {
        val size = source.size
        require(size > 0) { "An empty file has no content ID" }
        val pieces = ((size + PIECE_BYTES - 1) / PIECE_BYTES).toInt()
        val digests = ByteArray(pieces * 32)
        for (i in 0 until pieces) {
            currentCoroutineContext().ensureActive()
            val start = i * PIECE_BYTES
            val data = source.read(start, minOf(size, start + PIECE_BYTES))
            platformSha256(data).copyInto(digests, i * 32)
            onProgress?.invoke((i + 1).toDouble() / pieces)
        }
        return PREFIX + size + ":" + hex(platformSha256(digests))
    }

    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            val v = b.toInt() and 0xff
            append(HEX[v ushr 4])
            append(HEX[v and 0x0f])
        }
    }

    private const val HEX = "0123456789abcdef"
}
