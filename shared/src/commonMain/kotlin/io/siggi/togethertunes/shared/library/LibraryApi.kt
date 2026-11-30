package io.siggi.togethertunes.shared.library

import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.session.AccountSession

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

    /** The absolute URL of a server path (covers). */
    fun absoluteUrl(path: String): String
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

    companion object {
        const val SHOWS_PATH = "/api/library/shows"
        const val LIKES_PATH = "/api/me/likes"

        /** [path] with [params] added to its query. */
        fun withParams(path: String, params: List<Pair<String, String>>): String {
            if (params.isEmpty()) return path
            val builder = URLBuilder("http://localhost$path")
            for ((k, v) in params) builder.parameters.append(k, v)
            return builder.build().encodedPathAndQuery
        }
    }
}
