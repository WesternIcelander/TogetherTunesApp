package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.MediaResponse
import io.siggi.togethertunes.shared.api.MediaTransport
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/** An item's current media version and status (`ItemStatus`), for a download whose version is gone. */
data class ItemVersion(val mediaVersion: Int, val status: String)

/** Where the download manager ([MediaDownloads]) gets the files from: the server, or the tests' fake. */
interface MediaDownloadSource {
    /**
     * The largest request for a background download ([background]), null: no limit (the whole missing run in one).
     * A background session (iOS) only hands over a request's bytes once it is through, so it asks in pieces.
     */
    fun requestLimit(background: Boolean): Long? = null

    /**
     * `GET` [ref] for the bytes [from] to [to] (inclusive; null: to the end) with `Range`, handing a `2xx` answer to
     * [handle] as it arrives. [background]: an offline playlist's download (the background session on iOS). Errors
     * as [ApiClient.getMedia] throws them.
     */
    suspend fun <R> fetch(ref: MediaRef, from: Long, to: Long?, background: Boolean, handle: suspend (MediaResponse) -> R): R

    /** [itemId]'s current media version and status, null when it is gone (or not visible any more). */
    suspend fun currentVersion(itemId: String): ItemVersion?
}

/**
 * The server as [MediaDownloadSource]: `/media/{id}/v/{N}/<file>` with the account's bearer header (never a signed
 * URL), through [api]'s connection or, for background downloads, [backgroundTransport] (iOS's background session).
 * A gone version's current one comes from the synced entry in [offline] when it is newer, else from
 * `GET /api/items/{id}`.
 */
class ServerMediaDownloadSource(
    private val api: ApiClient,
    private val offline: OfflineStore?,
    private val backgroundTransport: MediaTransport? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MediaDownloadSource {
    override fun requestLimit(background: Boolean): Long? =
        if (background && backgroundTransport != null) BACKGROUND_REQUEST_LIMIT else null

    override suspend fun <R> fetch(ref: MediaRef, from: Long, to: Long?, background: Boolean, handle: suspend (MediaResponse) -> R): R =
        api.getMedia(
            path = mediaPath(ref),
            headers = mapOf("Range" to "bytes=$from-" + (to?.toString() ?: "")),
            transport = if (background) backgroundTransport else null,
            handle = handle,
        )

    override suspend fun currentVersion(itemId: String): ItemVersion? {
        val stored = offline?.let { withContext(io) { it.item(itemId) } }
        val details = try {
            api.get<ItemDetails>("/api/items/$itemId")
        } catch (e: NotFoundException) {
            return null
        }
        // The server knows best; the synced copy may be older.
        return if (stored != null && stored.mediaVersion > details.mediaVersion) {
            ItemVersion(stored.mediaVersion, stored.status)
        } else {
            ItemVersion(details.mediaVersion, details.status)
        }
    }

    companion object {
        /** A background session's request: 16 MiB, so a reprioritised one loses little. */
        const val BACKGROUND_REQUEST_LIMIT: Long = 16L * 1024 * 1024

        /** The path of [ref] on the server. */
        fun mediaPath(ref: MediaRef): String = "/media/${ref.itemId}/v/${ref.mediaVersion}/${ref.fileName}"

        /** The item can't be downloaded: purged. */
        fun isGone(status: String): Boolean = status == ItemStatus.PURGED
    }
}
