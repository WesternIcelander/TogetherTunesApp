package io.siggi.togethertunes.shared.frame

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLParameter
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.session.AccountSession
import io.siggi.togethertunes.shared.viewmodel.CreateRoomBody

/** The room list's server calls (`../plan/docs/api.md` "Rooms"). */
interface RoomsApi {
    /**
     * `GET /api/rooms?q=&cursor=&limit=`: public rooms and the caller's own, moderated and member rooms, each
     * with its listener count; with [q], the rooms whose name or slug has every word, and a room whose exact
     * slug, id or URL [q] is (an unlisted one too) first on the first page.
     */
    suspend fun rooms(q: String?, cursor: String?, limit: Int): CursorPage<Room>

    /** `POST /api/rooms` (never `moveAloneSession`: the app's alone state is local). */
    suspend fun create(body: CreateRoomBody): Room
}

/** [RoomsApi] over a signed-in account. */
class SessionRoomsApi(private val session: AccountSession) : RoomsApi {
    override suspend fun rooms(q: String?, cursor: String?, limit: Int): CursorPage<Room> =
        session.api.page(roomsPath(q), Room.serializer(), cursor, limit)

    override suspend fun create(body: CreateRoomBody): Room =
        session.api.request(HttpMethod.Post, PATH, Room.serializer(), ApiJson.encodeToJsonElement(CreateRoomBody.serializer(), body))

    companion object {
        const val PATH = "/api/rooms"

        /** `/api/rooms`, with `q` when there is a search. */
        fun roomsPath(q: String?): String = if (q.isNullOrBlank()) PATH else PATH + "?q=" + q.trim().encodeURLParameter()
    }
}
