package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.AutoplaySelections
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The server calls of the playlist management in the sidebar (one signed-in account): create, rename, delete,
 * the sidebar order and the autoplay selections of a room. The apps use [SessionPlaylistApi], the tests fakes.
 */
interface PlaylistApi {
    /** `POST /api/playlists {name}` → the new playlist (at the top of the user's order). */
    suspend fun create(name: String): Playlist

    /** `PATCH /api/playlists/{id} {name}`. */
    suspend fun rename(id: String, name: String)

    /** `DELETE /api/playlists/{id}` (the songs stay in the library). */
    suspend fun delete(id: String)

    /** `PUT /api/playlists/order {playlistIds, beforePlaylistId}`: [ids] go before [before] (null: to the end). */
    suspend fun order(ids: List<String>, before: String?)

    /** `GET /api/rooms/{room}/autoplay`. */
    suspend fun autoplay(room: String): AutoplaySelections

    /** `PUT` (select, [on]) or `DELETE` (deselect) `/api/rooms/{room}/autoplay/playlists/{id}` → the listing. */
    suspend fun setAutoplay(room: String, playlistId: String, on: Boolean): AutoplaySelections

    /** `PUT /api/rooms/{room}/autoplay/mine {playlistIds}`: exactly these are the caller's selection → the listing. */
    suspend fun setOnlyAutoplay(room: String, playlistIds: List<String>): AutoplaySelections
}

/** [PlaylistApi] over an account's API client ([AccountSession.api]). */
class SessionPlaylistApi(private val api: ApiClient) : PlaylistApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun create(name: String): Playlist =
        api.request(HttpMethod.Post, PLAYLISTS_PATH, Playlist.serializer(), buildJsonObject { put("name", name) })

    override suspend fun rename(id: String, name: String) =
        api.send(HttpMethod.Patch, playlistPath(id), buildJsonObject { put("name", name) })

    override suspend fun delete(id: String) = api.delete(playlistPath(id))

    override suspend fun order(ids: List<String>, before: String?) = api.send(
        HttpMethod.Put,
        "$PLAYLISTS_PATH/order",
        JsonObject(
            mapOf(
                "playlistIds" to JsonArray(ids.map { JsonPrimitive(it) }),
                "beforePlaylistId" to (before?.let { JsonPrimitive(it) } ?: JsonNull),
            ),
        ),
    )

    override suspend fun autoplay(room: String): AutoplaySelections =
        api.request(HttpMethod.Get, autoplayPath(room), AutoplaySelections.serializer())

    override suspend fun setAutoplay(room: String, playlistId: String, on: Boolean): AutoplaySelections = api.request(
        if (on) HttpMethod.Put else HttpMethod.Delete,
        autoplayPath(room) + "/playlists/" + playlistId.encodeURLPathPart(),
        AutoplaySelections.serializer(),
    )

    override suspend fun setOnlyAutoplay(room: String, playlistIds: List<String>): AutoplaySelections = api.request(
        HttpMethod.Put,
        autoplayPath(room) + "/mine",
        AutoplaySelections.serializer(),
        ApiJson.encodeToJsonElement(Mine.serializer(), Mine(playlistIds)),
    )

    @Serializable
    private data class Mine(val playlistIds: List<String>)

    companion object {
        const val PLAYLISTS_PATH = "/api/playlists"

        fun playlistPath(id: String): String = PLAYLISTS_PATH + "/" + id.encodeURLPathPart()

        fun autoplayPath(room: String): String = "/api/rooms/" + room.encodeURLPathPart() + "/autoplay"
    }
}
