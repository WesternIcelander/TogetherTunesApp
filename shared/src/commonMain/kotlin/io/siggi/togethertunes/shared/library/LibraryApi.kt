package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The server calls the library lists make (one signed-in account); the apps use [SessionLibraryApi], the tests fakes. */
interface LibraryApi {
    /**
     * One page of a paged library list: [path] (`/api/library`, `/api/library/uncategorized`) with [params]
     * (`type`, `sort`, `order`), [cursor] (null: the first page) and [limit].
     */
    suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry>

    /** `GET /api/library/shows`, or only the show [name]. */
    suspend fun shows(name: String? = null): ShowsResponse

    /** `GET /api/me/likes`: Liked Songs with its entries. */
    suspend fun likes(): PlaylistWithEntries

    /** `GET /api/playlists/{id}`: one of the user's playlists with its entries. */
    suspend fun playlist(id: String): PlaylistWithEntries

    /** `GET /api/rooms/{room}/autoplay/playlists/{id}`: another person's playlist while it is selected for autoplay in [room]. */
    suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist

    /** The absolute URL of a server path (covers, the item links Copy link copies). */
    fun absoluteUrl(path: String): String

    // ---- The song interactions (SongInteractions) ----

    /** An item's linked media (`GET /api/items/{id}`'s `links`), for its song menu. */
    suspend fun itemLinks(itemId: String): List<ItemLink>

    /** The user setting `doubleClickAlone` (`GET /api/me/settings`). */
    suspend fun doubleClickAlone(): String?

    /** `DELETE /api/playlists/{id}/entries/{entryId}`: Remove from playlist. */
    suspend fun removePlaylistEntry(playlistId: String, entryId: String)

    /** `DELETE /api/me/likes/{itemId}`: Remove from Liked Songs. */
    suspend fun unlike(itemId: String)

    /** The names of the user's playlists holding [itemId] (`GET /api/library/{id}/playlists`), for the confirmation. */
    suspend fun playlistsHolding(itemId: String): List<String>

    /** `DELETE /api/library/{itemId}`: Remove from library (also from the user's playlists). */
    suspend fun removeFromLibrary(itemId: String)

    // ---- The playlist screen ----

    /**
     * `POST /api/playlists/{id}/entries/move {entryIds, beforeEntryId}`: [entryIds] go, in that order, before
     * [before] (null: to the end) → the playlist with its entries.
     */
    suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries

    /**
     * Sends an edit of the playlist [playlistId] (Liked Songs: [likes]) with its `expectHash` (PlaylistEdits): an add
     * (`POST …/entries {itemIds, beforeEntryId?, expectHash}`), a move (`POST …/entries/move`) or a remove (`DELETE
     * …/entries/{entryId}?expectHash=`, Liked Songs `DELETE /api/me/likes/{itemId}?expectHash=`) → the order-hash
     * answer. The default (fakes) sends a move or a remove without the hash and answers with the playlist as it is
     * then (`match: false`); adds need the real call.
     */
    suspend fun playlistEdit(playlistId: String, likes: Boolean, request: EditRequest<*>): OrderHashAnswer = when (request) {
        is EditRequest.Move -> OrderHashAnswer(match = false, playlist = moveEntries(playlistId, request.entryIds, request.beforeEntryId))
        is EditRequest.Remove -> {
            if (likes) unlike(request.itemId) else removePlaylistEntry(playlistId, request.entryId)
            OrderHashAnswer(match = false, playlist = if (likes) likes() else playlist(playlistId))
        }
        is EditRequest.Add -> throw UnsupportedOperationException("add")
    }
}

/** [LibraryApi] over an account's API client ([AccountSession.api]). */
class SessionLibraryApi(private val api: ApiClient) : LibraryApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun libraryPage(
        path: String,
        params: List<Pair<String, String>>,
        cursor: String?,
        limit: Int,
    ): CursorPage<LibraryEntry> = api.page(withParams(path, params), LibraryEntry.serializer(), cursor, limit)

    override suspend fun shows(name: String?): ShowsResponse =
        api.request(HttpMethod.Get, withParams(SHOWS_PATH, listOfNotNull(name?.let { "name" to it })), ShowsResponse.serializer())

    override suspend fun likes(): PlaylistWithEntries =
        api.request(HttpMethod.Get, LIKES_PATH, PlaylistWithEntries.serializer())

    override suspend fun playlist(id: String): PlaylistWithEntries =
        api.request(HttpMethod.Get, "/api/playlists/" + id.encodeURLPathPart(), PlaylistWithEntries.serializer())

    override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = api.request(
        HttpMethod.Get,
        "/api/rooms/" + room.encodeURLPathPart() + "/autoplay/playlists/" + id.encodeURLPathPart(),
        AutoplayPlaylist.serializer(),
    )

    override fun absoluteUrl(path: String): String = api.absoluteUrl(path)

    override suspend fun itemLinks(itemId: String): List<ItemLink> =
        api.request(HttpMethod.Get, ITEMS_PATH + itemId.encodeURLPathPart(), ItemLinks.serializer()).links

    override suspend fun doubleClickAlone(): String? =
        api.request(HttpMethod.Get, SETTINGS_PATH, Settings.serializer()).doubleClickAlone

    override suspend fun removePlaylistEntry(playlistId: String, entryId: String) =
        api.delete("/api/playlists/" + playlistId.encodeURLPathPart() + "/entries/" + entryId.encodeURLPathPart())

    override suspend fun unlike(itemId: String) = api.delete(LIKES_PATH + "/" + itemId.encodeURLPathPart())

    override suspend fun playlistsHolding(itemId: String): List<String> =
        api.request(HttpMethod.Get, LIBRARY_PATH + itemId.encodeURLPathPart() + "/playlists", Holding.serializer()).playlists.map { it.name }

    override suspend fun removeFromLibrary(itemId: String) = api.delete(LIBRARY_PATH + itemId.encodeURLPathPart())

    override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries = api.request(
        HttpMethod.Post,
        "/api/playlists/" + playlistId.encodeURLPathPart() + "/entries/move",
        PlaylistWithEntries.serializer(),
        JsonObject(
            mapOf(
                "entryIds" to JsonArray(entryIds.map { JsonPrimitive(it) }),
                "beforeEntryId" to (before?.let { JsonPrimitive(it) } ?: JsonNull),
            ),
        ),
    )

    override suspend fun playlistEdit(playlistId: String, likes: Boolean, request: EditRequest<*>): OrderHashAnswer {
        val base = "/api/playlists/" + playlistId.encodeURLPathPart() + "/entries"
        val q = "?expectHash=" + request.expectHash.encodeURLParameter()
        return when (request) {
            is EditRequest.Add -> api.request(
                HttpMethod.Post,
                base,
                OrderHashAnswer.serializer(),
                JsonObject(
                    buildMap<String, JsonElement> {
                        put("itemIds", JsonArray(request.itemIds.map { JsonPrimitive(it) }))
                        request.beforeEntryId?.let { put("beforeEntryId", JsonPrimitive(it)) }
                        put("expectHash", JsonPrimitive(request.expectHash))
                    },
                ),
            )
            is EditRequest.Move -> api.request(
                HttpMethod.Post,
                "$base/move",
                OrderHashAnswer.serializer(),
                JsonObject(
                    mapOf(
                        "entryIds" to JsonArray(request.entryIds.map { JsonPrimitive(it) }),
                        "beforeEntryId" to (request.beforeEntryId?.let { JsonPrimitive(it) } ?: JsonNull),
                        "expectHash" to JsonPrimitive(request.expectHash),
                    ),
                ),
            )
            is EditRequest.Remove -> api.request(
                HttpMethod.Delete,
                if (likes) LIKES_PATH + "/" + request.itemId.encodeURLPathPart() + q else base + "/" + request.entryId.encodeURLPathPart() + q,
                OrderHashAnswer.serializer(),
            )
        }
    }

    @Serializable
    private data class ItemLinks(val links: List<ItemLink> = emptyList())

    @Serializable
    private data class Settings(val doubleClickAlone: String? = null)

    @Serializable
    private data class Holding(val playlists: List<Playlist> = emptyList())

    companion object {
        const val SHOWS_PATH = "/api/library/shows"
        const val LIKES_PATH = "/api/me/likes"
        const val ITEMS_PATH = "/api/items/"
        const val LIBRARY_PATH = "/api/library/"
        const val SETTINGS_PATH = "/api/me/settings"

        /** [path] with [params] added to its query. */
        fun withParams(path: String, params: List<Pair<String, String>>): String {
            if (params.isEmpty()) return path
            val builder = URLBuilder("http://localhost$path")
            for ((k, v) in params) builder.parameters.append(k, v)
            return builder.build().encodedPathAndQuery
        }
    }
}
