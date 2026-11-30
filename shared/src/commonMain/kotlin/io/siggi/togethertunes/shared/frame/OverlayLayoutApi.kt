package io.siggi.togethertunes.shared.frame

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.OverlayLayout
import io.siggi.togethertunes.shared.session.AccountSession

/** The room's QR overlay as the stream draws it, for the Now Playing View's Show QR code. */
fun interface OverlayLayoutApi {
    /** `GET /api/rooms/{id}/overlay/layout` (anyone who may see the room). */
    suspend fun layout(roomId: String): OverlayLayout
}

/** [OverlayLayoutApi] over a signed-in account. */
class SessionOverlayLayoutApi(private val api: ApiClient) : OverlayLayoutApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun layout(roomId: String): OverlayLayout =
        api.request(HttpMethod.Get, "/api/rooms/" + roomId.encodeURLPathPart() + "/overlay/layout", OverlayLayout.serializer())
}
