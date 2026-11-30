package io.siggi.togethertunes.shared.frame

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomRole
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The right panel's server calls (`../plan/docs/api.md`): the user's own play history for Recents alone, and the
 * moderation menu's (a person's room role, moderators, bans and timeouts, Ban from server).
 */
interface RoomPanelApi {
    /** `GET /api/me/history?limit=`: the user's plays everywhere, newest first. */
    suspend fun playHistory(limit: Int = HISTORY_LIMIT): List<PlayHistoryEntry>

    /** [userId]'s stored role in room [roomId] (`GET /api/rooms/{id}/members?limit=200`); `member` when not listed. */
    suspend fun memberRole(roomId: String, userId: String): String

    /** `PUT /api/rooms/{id}/members/{userId} {role}`. */
    suspend fun setMemberRole(roomId: String, userId: String, role: String)

    /** Bans [person] (no [durationMs]) or times them out: `PUT /api/rooms/{id}/bans/users|guests/{id}`. */
    suspend fun restrict(roomId: String, person: Actor, durationMs: Long?)

    /** Ban from server: `PATCH /api/admin/users/{id} {disabled: true}`. */
    suspend fun disableUser(userId: String)

    companion object {
        const val HISTORY_LIMIT = 50
    }
}

/** [RoomPanelApi] over a signed-in account. */
class SessionRoomPanelApi(private val api: ApiClient) : RoomPanelApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun playHistory(limit: Int): List<PlayHistoryEntry> =
        api.page(HISTORY_PATH, PlayHistoryEntry.serializer(), limit = limit).items

    override suspend fun memberRole(roomId: String, userId: String): String =
        api.page(roomPath(roomId) + "/members", Member.serializer(), limit = MEMBERS_LIMIT).items
            .firstOrNull { it.user.id == userId }?.role ?: RoomRole.MEMBER

    override suspend fun setMemberRole(roomId: String, userId: String, role: String) =
        api.send(HttpMethod.Put, roomPath(roomId) + "/members/" + userId.encodeURLPathPart(), buildJsonObject { put("role", role) })

    override suspend fun restrict(roomId: String, person: Actor, durationMs: Long?) {
        val kind = if (person.kind == ActorKind.USER) "/users/" else "/guests/"
        val path = roomPath(roomId) + "/bans" + kind + person.id.encodeURLPathPart()
        api.send(HttpMethod.Put, path, durationMs?.let { ms -> buildJsonObject { put("durationMs", ms) } })
    }

    override suspend fun disableUser(userId: String) =
        api.send(HttpMethod.Patch, "/api/admin/users/" + userId.encodeURLPathPart(), buildJsonObject { put("disabled", true) })

    @Serializable
    private data class Member(val user: Actor, val role: String = RoomRole.MEMBER)

    companion object {
        const val HISTORY_PATH = "/api/me/history"
        const val MEMBERS_LIMIT = 200

        fun roomPath(roomId: String): String = "/api/rooms/" + roomId.encodeURLPathPart()
    }
}
