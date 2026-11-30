package io.siggi.togethertunes.shared.frame

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.OutputList
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomBan
import io.siggi.togethertunes.shared.api.model.RoomMember
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A room for Manage Room: the parsed [room] and its [settings] as the server sent them (for the merge patch). */
data class ManagedRoom(val room: Room, val settings: JsonObject)

/**
 * Manage Room's server calls (`../plan/docs/api.md`, rooms): the room and its settings, the members, bans and
 * outputs. Stream URLs, tokens and RTMP keys are capabilities: never logged.
 */
interface ManageRoomApi {
    /** `GET /api/rooms/{idOrSlug}`. */
    suspend fun room(ref: String): ManagedRoom

    /** `GET /api/rooms/{id}/server-switches`. */
    suspend fun serverSwitches(roomId: String): ServerSwitches

    /** `PATCH /api/rooms/{id} {name?, slug?, visibility?, controlMode?, settings?}` (the owner) → the room, with `adjusted`. */
    suspend fun update(roomId: String, body: JsonObject): ManagedRoom

    /** `DELETE /api/rooms/{id}`. */
    suspend fun delete(roomId: String)

    /** `GET /api/rooms/{id}/members?cursor=&limit=`. */
    suspend fun members(roomId: String, cursor: String?, limit: Int = PAGE): CursorPage<RoomMember>

    /** `PUT /api/rooms/{id}/members/{userId} {role}` → the member (`owner` hands the room over). */
    suspend fun setRole(roomId: String, userId: String, role: String): RoomMember

    /** `POST /api/rooms/{id}/members {username, role}`. */
    suspend fun addMember(roomId: String, username: String, role: String)

    /** `DELETE /api/rooms/{id}/members/{userId}`: removes the role, lifts a ban, or leaves (oneself). */
    suspend fun removeMember(roomId: String, userId: String)

    /** `PUT /api/rooms/{id}/bans/users/{userId} {durationMs}`: a timeout. */
    suspend fun timeOut(roomId: String, userId: String, durationMs: Long)

    /** `GET /api/rooms/{id}/bans?cursor=&limit=`. */
    suspend fun bans(roomId: String, cursor: String?, limit: Int = PAGE): CursorPage<RoomBan>

    /** `DELETE /api/rooms/{id}/bans/users|guests/{id}`. */
    suspend fun unban(roomId: String, person: Actor)

    /** `GET /api/rooms/{id}/outputs`. */
    suspend fun outputs(roomId: String): List<OutputRow>

    /** `POST /api/rooms/{id}/outputs {kind, rtmpUrl?, rtmpKey?}` (the owner). */
    suspend fun createOutput(roomId: String, body: JsonObject)

    /** `PATCH /api/rooms/{id}/outputs/{outputId} {enabled?, rtmpUrl?, rtmpKey?}` (the owner). */
    suspend fun updateOutput(roomId: String, outputId: String, body: JsonObject)

    /** `DELETE /api/rooms/{id}/outputs/{outputId}` (the owner). */
    suspend fun deleteOutput(roomId: String, outputId: String)

    /** `POST /api/rooms/{id}/outputs/{outputId}/rotate` (the owner): a new token URL. */
    suspend fun rotateOutput(roomId: String, outputId: String)

    companion object {
        const val PAGE = 100
    }
}

/** [ManageRoomApi] over a signed-in account. */
class SessionManageRoomApi(private val api: ApiClient) : ManageRoomApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun room(ref: String): ManagedRoom = managed(api.request(HttpMethod.Get, path(ref), JsonObject.serializer()))

    override suspend fun serverSwitches(roomId: String): ServerSwitches =
        api.request(HttpMethod.Get, path(roomId) + "/server-switches", ServerSwitches.serializer())

    override suspend fun update(roomId: String, body: JsonObject): ManagedRoom =
        managed(api.request(HttpMethod.Patch, path(roomId), JsonObject.serializer(), body))

    override suspend fun delete(roomId: String) = api.delete(path(roomId))

    override suspend fun members(roomId: String, cursor: String?, limit: Int): CursorPage<RoomMember> =
        api.page(path(roomId) + "/members", RoomMember.serializer(), cursor, limit)

    override suspend fun setRole(roomId: String, userId: String, role: String): RoomMember =
        api.request(HttpMethod.Put, member(roomId, userId), RoomMember.serializer(), buildJsonObject { put("role", role) })

    override suspend fun addMember(roomId: String, username: String, role: String) =
        api.send(HttpMethod.Post, path(roomId) + "/members", buildJsonObject {
            put("username", username)
            put("role", role)
        })

    override suspend fun removeMember(roomId: String, userId: String) = api.delete(member(roomId, userId))

    override suspend fun timeOut(roomId: String, userId: String, durationMs: Long) =
        api.send(HttpMethod.Put, path(roomId) + "/bans/users/" + userId.encodeURLPathPart(), buildJsonObject { put("durationMs", durationMs) })

    override suspend fun bans(roomId: String, cursor: String?, limit: Int): CursorPage<RoomBan> =
        api.page(path(roomId) + "/bans", RoomBan.serializer(), cursor, limit)

    override suspend fun unban(roomId: String, person: Actor) {
        val kind = if (person.kind == ActorKind.GUEST) "/guests/" else "/users/"
        api.delete(path(roomId) + "/bans" + kind + person.id.encodeURLPathPart())
    }

    override suspend fun outputs(roomId: String): List<OutputRow> =
        api.request(HttpMethod.Get, path(roomId) + "/outputs", OutputList.serializer()).items

    override suspend fun createOutput(roomId: String, body: JsonObject) = api.send(HttpMethod.Post, path(roomId) + "/outputs", body)

    override suspend fun updateOutput(roomId: String, outputId: String, body: JsonObject) =
        api.send(HttpMethod.Patch, output(roomId, outputId), body)

    override suspend fun deleteOutput(roomId: String, outputId: String) = api.delete(output(roomId, outputId))

    override suspend fun rotateOutput(roomId: String, outputId: String) = api.send(HttpMethod.Post, output(roomId, outputId) + "/rotate")

    private fun managed(obj: JsonObject): ManagedRoom =
        ManagedRoom(ApiJson.decodeFromJsonElement(Room.serializer(), obj), obj["settings"] as? JsonObject ?: JsonObject(emptyMap()))

    private fun path(roomId: String): String = "/api/rooms/" + roomId.encodeURLPathPart()

    private fun member(roomId: String, userId: String): String = path(roomId) + "/members/" + userId.encodeURLPathPart()

    private fun output(roomId: String, outputId: String): String = path(roomId) + "/outputs/" + outputId.encodeURLPathPart()
}
