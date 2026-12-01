package io.siggi.togethertunes.shared.upload

/**
 * A file to upload, read piece by piece so memory stays bounded for multi-GB files (the web's `File` /
 * `Blob.slice`). The platforms wrap their own files (a `java.io.File` on desktop, the next steps' document
 * picker and Storage Access Framework files); [ByteArrayUploadSource] holds one in memory.
 */
interface UploadSource {
    /** The file name sent to the server (`filename`; the title falls back to it). */
    val name: String

    /** The size in bytes. */
    val size: Long

    /** The modification time (epoch ms; 0 when unknown). Part of the key the upload id is remembered under. */
    val lastModified: Long

    /** Bytes [start] until [end] (exclusive), `0 <= start < end <= size`. */
    suspend fun read(start: Long, end: Long): ByteArray
}

/** An [UploadSource] in memory (tests, and small files a platform already holds as bytes). */
class ByteArrayUploadSource(
    override val name: String,
    private val bytes: ByteArray,
    override val lastModified: Long = 0,
) : UploadSource {
    override val size: Long get() = bytes.size.toLong()

    override suspend fun read(start: Long, end: Long): ByteArray {
        require(start in 0..end && end <= size) { "Bad range $start-$end of $size" }
        return bytes.copyOfRange(start.toInt(), end.toInt())
    }

    override fun toString(): String = "ByteArrayUploadSource($name, $size bytes)"
}
