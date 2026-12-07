package io.siggi.togethertunes.shared.offline

/** A read of a media file failed: offline, timed out, or the download failed for good ([message] says which). */
open class MediaReadException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The read was cancelled ([MediaReader.cancel] or [MediaReader.close]): a seek away, a file switch or an unload. */
class MediaReadCancelledException : MediaReadException("The read was cancelled")

/**
 * A player's view of one media file (PLAN.md A10 "Play while downloading"), from [MediaDownloads.openReader]: the
 * player reads through the app's own range cache instead of streaming from the server, so whatever it plays is stored
 * at the same time and no byte is fetched twice.
 *
 * - [read] returns the bytes at an offset once they are on the device. Bytes that aren't wait, like a slow stream:
 *   their range goes to the front of the download queue and is handed over as it arrives. Each read moves the
 *   read-ahead (a few MB after it, fetched first while the player plays); a seek is just a read elsewhere, and the
 *   blocks already fetched stay.
 * - A waiting read never hangs: it fails with [MediaReadException] after a timeout, or at once when the device is
 *   offline or the download failed for good.
 * - [cancel] ends the pending reads ([MediaReadCancelledException]) and their urgency (ExoPlayer's `close()`, mpv's
 *   `cancel_fn`, the resource loader's `didCancel`); [close] also lets the file go. The download then goes on in
 *   background order until the file is complete.
 *
 * Every call can be made from any thread.
 */
class MediaReader internal constructor(
    private val downloads: MediaDownloads,
    val ref: MediaRef,
    internal val file: MediaDownloads.SharedFile,
) : AutoCloseable {
    // On the downloads' control thread.
    internal var position: Long? = null
    internal var lastRead = 0L

    /** When it was opened among the file's readers (the newest one that needs bytes leads the download). */
    internal var opened = 0L
    internal var generation = 0
    internal var closed = false

    // On the downloads' io thread.
    internal var handle: MediaFileHandle? = null

    /** The file's length in bytes: known at once when it is (partly) here, else after the server's first answer. */
    @Throws(Exception::class)
    suspend fun length(): Long = downloads.length(this)

    /**
     * The file's media type: the server's `Content-Type` when an answer brought one, else by its name (`.m4a` →
     * `audio/mp4`, `.mp4` → `video/mp4`, `.jpg` → `image/jpeg`).
     */
    val contentType: String
        get() = downloads.contentTypeOf(this) ?: byName(ref.fileName)

    /**
     * Reads up to [count] bytes at [offset] into [buffer] from [bufferOffset]: at least one, once it is here; -1 at
     * the end of the file.
     */
    @Throws(Exception::class)
    suspend fun read(offset: Long, buffer: ByteArray, bufferOffset: Int = 0, count: Int = buffer.size - bufferOffset): Int =
        downloads.read(this, offset, buffer, bufferOffset, count)

    /** Ends the reads waiting now (they throw [MediaReadCancelledException]); later reads work as before. */
    fun cancel() = downloads.cancelReads(this)

    /** Ends the waiting reads and lets the file go; the download goes on in background order. */
    override fun close() = downloads.closeReader(this)

    companion object {
        /** The media type of a file named [fileName]. */
        fun byName(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
            "m4a" -> "audio/mp4"
            "mp4", "m4v" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "flac" -> "audio/flac"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            else -> "application/octet-stream"
        }
    }
}
