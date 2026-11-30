package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.JobView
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
}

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
