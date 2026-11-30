package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.LookupResult
import io.siggi.togethertunes.shared.api.model.MediaUrls
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.api.model.VideoPickResult
import io.siggi.togethertunes.shared.api.model.VideoSearchResult
import io.siggi.togethertunes.shared.listen.mediaUrls
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The server calls of the item page (one signed-in account); the apps use [SessionItemApi], the tests fakes. */
interface ItemApi {
    /** `GET /api/items/{id}`. */
    suspend fun item(id: String): ItemDetails

    /** `GET /api/items/{id}/job`: the latest job, null when the item has none (`404 job_not_found`). */
    suspend fun job(id: String): JobView?

    /** `PATCH /api/items/{id}` with [body] → the item. */
    suspend fun update(id: String, body: JsonObject): ItemDetails

    /** `POST /api/items/{id}/retry`: fetch a failed item again. */
    suspend fun retry(id: String)

    /** `PUT` (pin) or `DELETE` (unpin) `/api/items/{id}/pin` → the item. */
    suspend fun setPinned(id: String, pinned: Boolean): ItemDetails

    /** `DELETE /api/items/{id}`: purge the item's media now. */
    suspend fun purge(id: String)

    /** `PUT /api/library/{id}` (with the media type an uncategorized video needs). */
    suspend fun addToLibrary(id: String, mediaType: String? = null, show: ShowInfo? = null)

    /** `DELETE /api/library/{id}` (also from the user's playlists). */
    suspend fun removeFromLibrary(id: String)

    /** `GET /api/library/{id}/playlists`: the user's playlists holding the item, in list order. */
    suspend fun playlistsHolding(id: String): List<Playlist>

    /** `POST /api/playlists/{playlistId}/entries {itemId, mediaType?, show?}`: at the playlist's end (and into the library). */
    suspend fun addToPlaylist(playlistId: String, itemId: String, mediaType: String? = null, show: ShowInfo? = null)

    /** The absolute URL of a server path (the cover, Copy link). */
    fun absoluteUrl(path: String): String

    // ---- The item tools (each defaults to "not available" so fakes only implement what they test) ----

    /** `POST /api/items/{id}/trim` with [body] (the video and / or audio trim) → the item. */
    suspend fun trim(id: String, body: JsonObject): ItemDetails = unsupported()

    /** `POST /api/items/{id}/undo`: back to the previous media version → the item. */
    suspend fun undo(id: String): ItemDetails = unsupported()

    /** `DELETE /api/admin/items/{id}`: Delete record (admins). */
    suspend fun deleteRecord(id: String): Unit = unsupported()

    /** `PUT /api/items/{id}/links` with [body] (`{links: [...]}`) → the item. */
    suspend fun setLinks(id: String, body: JsonObject): ItemDetails = unsupported()

    /** `GET /api/library?q=…&limit=10`: the user's library items matching [query], for the linked media editor. */
    suspend fun searchLibrary(query: String): List<LinkedItem> = unsupported()

    /** `POST /api/items/{id}/video-search`: Find a music video's candidates. */
    suspend fun videoSearch(id: String): List<VideoCandidate> = unsupported()

    /** `POST /api/items/{id}/video-search/pick {videoId}`: imports and links the picked video. */
    suspend fun videoPick(id: String, videoId: String): VideoPickResult = unsupported()

    /** `POST /api/items/{id}/lookup` with [body] (`{}` or a picked album). */
    suspend fun lookup(id: String, body: JsonObject): LookupResult = unsupported()

    /** `PUT /api/items/{id}/cover {lookupToken}`: the lookup's cover becomes the item's → the item. */
    suspend fun applyLookupCover(id: String, lookupToken: String): ItemDetails = unsupported()

    /** `PUT /api/items/{id}/cover` with an image (JPEG, PNG or WebP) → the item. */
    suspend fun uploadCover(id: String, bytes: ByteArray, contentType: String): ItemDetails = unsupported()

    /** `POST /api/items/{id}/media-urls`: signed URLs of the current version (the preview player needs no headers). */
    suspend fun mediaUrls(id: String): MediaUrls = unsupported()
}

private fun unsupported(): Nothing = throw UnsupportedOperationException("not available") // not-ui

/** [ItemApi] over an account's API client ([AccountSession.api]). */
class SessionItemApi(private val api: ApiClient) : ItemApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun item(id: String): ItemDetails =
        api.request(HttpMethod.Get, ITEMS_PATH + id.encodeURLPathPart(), ItemDetails.serializer())

    override suspend fun job(id: String): JobView? = try {
        api.request(HttpMethod.Get, ITEMS_PATH + id.encodeURLPathPart() + "/job", JobView.serializer())
    } catch (e: ApiException) {
        if (e.code == JOB_NOT_FOUND) null else throw e
    }

    override suspend fun update(id: String, body: JsonObject): ItemDetails =
        api.request(HttpMethod.Patch, ITEMS_PATH + id.encodeURLPathPart(), ItemDetails.serializer(), body)

    override suspend fun retry(id: String) = api.send(HttpMethod.Post, ITEMS_PATH + id.encodeURLPathPart() + "/retry")

    override suspend fun setPinned(id: String, pinned: Boolean): ItemDetails = api.request(
        if (pinned) HttpMethod.Put else HttpMethod.Delete,
        ITEMS_PATH + id.encodeURLPathPart() + "/pin",
        ItemDetails.serializer(),
    )

    override suspend fun purge(id: String) = api.delete(ITEMS_PATH + id.encodeURLPathPart())

    override suspend fun addToLibrary(id: String, mediaType: String?, show: ShowInfo?) =
        api.send(HttpMethod.Put, LIBRARY_PATH + id.encodeURLPathPart(), typeBody(emptyMap(), mediaType, show))

    override suspend fun removeFromLibrary(id: String) = api.delete(LIBRARY_PATH + id.encodeURLPathPart())

    override suspend fun playlistsHolding(id: String): List<Playlist> =
        api.request(HttpMethod.Get, LIBRARY_PATH + id.encodeURLPathPart() + "/playlists", Holding.serializer()).playlists

    override suspend fun addToPlaylist(playlistId: String, itemId: String, mediaType: String?, show: ShowInfo?) = api.send(
        HttpMethod.Post,
        "/api/playlists/" + playlistId.encodeURLPathPart() + "/entries",
        typeBody(mapOf("itemId" to JsonPrimitive(itemId)), mediaType, show),
    )

    override fun absoluteUrl(path: String): String = api.absoluteUrl(path)

    private fun itemPath(id: String): String = ITEMS_PATH + id.encodeURLPathPart()

    override suspend fun trim(id: String, body: JsonObject): ItemDetails =
        api.request(HttpMethod.Post, itemPath(id) + "/trim", ItemDetails.serializer(), body)

    override suspend fun undo(id: String): ItemDetails = api.request(HttpMethod.Post, itemPath(id) + "/undo", ItemDetails.serializer())

    override suspend fun deleteRecord(id: String) = api.delete("/api/admin/items/" + id.encodeURLPathPart())

    override suspend fun setLinks(id: String, body: JsonObject): ItemDetails =
        api.request(HttpMethod.Put, itemPath(id) + "/links", ItemDetails.serializer(), body)

    override suspend fun searchLibrary(query: String): List<LinkedItem> =
        api.page(LIBRARY_PATH.trimEnd('/') + "?q=" + query.encodeURLParameter(), LibraryEntry.serializer(), limit = 10).items.map { e ->
            LinkedItem(e.item.id, e.item.title, e.item.artist, status = e.item.status, mediaType = e.item.mediaType)
        }

    override suspend fun videoSearch(id: String): List<VideoCandidate> =
        api.request(HttpMethod.Post, itemPath(id) + "/video-search", VideoSearchResult.serializer()).candidates

    override suspend fun videoPick(id: String, videoId: String): VideoPickResult = api.request(
        HttpMethod.Post,
        itemPath(id) + "/video-search/pick",
        VideoPickResult.serializer(),
        JsonObject(mapOf("videoId" to JsonPrimitive(videoId))),
    )

    override suspend fun lookup(id: String, body: JsonObject): LookupResult =
        api.request(HttpMethod.Post, itemPath(id) + "/lookup", LookupResult.serializer(), body)

    override suspend fun applyLookupCover(id: String, lookupToken: String): ItemDetails = api.request(
        HttpMethod.Put,
        itemPath(id) + "/cover",
        ItemDetails.serializer(),
        JsonObject(mapOf("lookupToken" to JsonPrimitive(lookupToken))),
    )

    override suspend fun uploadCover(id: String, bytes: ByteArray, contentType: String): ItemDetails =
        api.requestBytes(HttpMethod.Put, itemPath(id) + "/cover", ItemDetails.serializer(), bytes, contentType.ifEmpty { "application/octet-stream" }) // not-ui

    override suspend fun mediaUrls(id: String): MediaUrls = api.mediaUrls(id)

    @Serializable
    private data class Holding(val playlists: List<Playlist> = emptyList())

    companion object {
        const val ITEMS_PATH = "/api/items/"
        const val LIBRARY_PATH = "/api/library/"
        const val JOB_NOT_FOUND = "job_not_found"

        /** [base] with `mediaType` and `show` when given. */
        fun typeBody(base: Map<String, JsonElement>, mediaType: String?, show: ShowInfo?): JsonObject {
            val m = LinkedHashMap(base)
            if (mediaType != null) m["mediaType"] = JsonPrimitive(mediaType)
            if (show != null) m["show"] = ApiJson.encodeToJsonElement(ShowInfo.serializer(), show)
            return JsonObject(m)
        }
    }
}

/** The page of the item's source in the system browser ("Open in browser"), for an item fetched from a link; else null. */
fun sourcePageUrl(source: String, sourceId: String?): String? =
    if (source == io.siggi.togethertunes.shared.api.model.ItemSource.YOUTUBE && !sourceId.isNullOrEmpty()) {
        "https://www.youtube.com/watch?v=" + sourceId.encodeURLParameter()
    } else {
        null
    }
