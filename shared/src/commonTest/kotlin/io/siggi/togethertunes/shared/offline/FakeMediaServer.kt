package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.MediaResponse
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.ItemStatus
import kotlinx.coroutines.delay

/**
 * The server's media files for the download manager's tests ([MediaDownloadSource]): Range answers (`206` with
 * `Content-Range` and a strong `ETag`) sent in pieces of [pieceBytes] with [pieceDelayMs] (virtual time) between them,
 * counting every byte served per file, with failures to plant.
 */
internal class FakeMediaServer(
    var pieceBytes: Int = 64 * 1024,
    var pieceDelayMs: Long = 10,
) : MediaDownloadSource {
    class File(var bytes: ByteArray, var etag: String?)

    data class Request(val ref: MediaRef, val from: Long, val to: Long?, val background: Boolean)

    val files = HashMap<MediaRef, File>()
    val requests = ArrayList<Request>()
    val served = HashMap<MediaRef, Long>()
    val versions = HashMap<String, ItemVersion>()
    var versionLookups = 0

    /** The next answers: thrown instead of answering (one each). */
    val failures = ArrayDeque<ApiException>()

    /** Cuts the next answer off after this many bytes (then a network error), null: no cut. */
    var cutAfter: Long? = null

    /** The limit of a background request (as iOS's background session has). */
    var backgroundLimit: Long? = null

    fun put(ref: MediaRef, bytes: ByteArray, etag: String? = "\"e${ref.mediaVersion}\"") {
        files[ref] = File(bytes, etag)
    }

    fun servedBytes(ref: MediaRef): Long = served[ref] ?: 0

    override fun requestLimit(background: Boolean): Long? = if (background) backgroundLimit else null

    override suspend fun <R> fetch(ref: MediaRef, from: Long, to: Long?, background: Boolean, handle: suspend (MediaResponse) -> R): R {
        requests += Request(ref, from, to, background)
        delay(pieceDelayMs)
        failures.removeFirstOrNull()?.let { throw it }
        val file = files[ref] ?: throw ApiException.of(404, io.siggi.togethertunes.shared.api.model.ApiError("file_not_found", "Not found"), null)
        val total = file.bytes.size.toLong()
        if (from >= total) throw ApiException.of(416, null, null, "Range Not Satisfiable")
        val end = minOf(to ?: (total - 1), total - 1)
        var pos = from
        var sent = 0L
        val cut = cutAfter
        cutAfter = null
        val response = object : MediaResponse {
            override val status: Int = 206

            override fun header(name: String): String? = when (name.lowercase()) {
                "content-range" -> "bytes $from-$end/$total"
                "etag" -> file.etag
                "content-length" -> (end - from + 1).toString()
                else -> null
            }

            override suspend fun read(buffer: ByteArray, offset: Int, count: Int): Int {
                if (pos > end) return -1
                if (cut != null && sent >= cut) throw NetworkException("cut off")
                delay(pieceDelayMs)
                var n = minOf(count.toLong(), pieceBytes.toLong(), end - pos + 1)
                if (cut != null) n = minOf(n, cut - sent)
                file.bytes.copyInto(buffer, offset, pos.toInt(), (pos + n).toInt())
                pos += n
                sent += n
                served[ref] = (served[ref] ?: 0) + n
                return n.toInt()
            }
        }
        return handle(response)
    }

    override suspend fun currentVersion(itemId: String): ItemVersion? {
        versionLookups++
        return versions[itemId]
    }

    companion object {
        fun purged(version: Int) = ItemVersion(version, ItemStatus.PURGED)
        fun ready(version: Int) = ItemVersion(version, ItemStatus.READY)
    }
}
