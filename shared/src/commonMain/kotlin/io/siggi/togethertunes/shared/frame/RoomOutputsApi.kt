package io.siggi.togethertunes.shared.frame

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.OutputList
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A room's program outputs (`../plan/docs/api.md`, rooms; owner and moderators): the room view's quick output
 * buttons read them and the owner turns them on. Manage Room's Outputs adds the rest.
 */
interface RoomOutputsApi {
    /** `GET /api/rooms/{id}/outputs`. */
    suspend fun outputs(roomId: String): List<OutputRow>

    /** `GET /api/rooms/{id}/server-switches`. */
    suspend fun serverSwitches(roomId: String): ServerSwitches

    /** `POST /api/rooms/{id}/outputs {kind}`: a new output of [kind] (owner). */
    suspend fun createOutput(roomId: String, kind: String)

    /** `PATCH /api/rooms/{id}/outputs/{outputId} {enabled}` (owner). */
    suspend fun setOutputEnabled(roomId: String, outputId: String, enabled: Boolean)
}

/** [RoomOutputsApi] over a signed-in account. */
class SessionRoomOutputsApi(private val api: ApiClient) : RoomOutputsApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun outputs(roomId: String): List<OutputRow> =
        api.request(HttpMethod.Get, path(roomId) + "/outputs", OutputList.serializer()).items

    override suspend fun serverSwitches(roomId: String): ServerSwitches =
        api.request(HttpMethod.Get, path(roomId) + "/server-switches", ServerSwitches.serializer())

    override suspend fun createOutput(roomId: String, kind: String) =
        api.send(HttpMethod.Post, path(roomId) + "/outputs", buildJsonObject { put("kind", kind) })

    override suspend fun setOutputEnabled(roomId: String, outputId: String, enabled: Boolean) =
        api.send(HttpMethod.Patch, path(roomId) + "/outputs/" + outputId.encodeURLPathPart(), buildJsonObject { put("enabled", enabled) })

    private fun path(roomId: String): String = "/api/rooms/" + roomId.encodeURLPathPart()
}
