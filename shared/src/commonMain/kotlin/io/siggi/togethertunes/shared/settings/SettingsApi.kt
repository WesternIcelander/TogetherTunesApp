package io.siggi.togethertunes.shared.settings

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.ServerInfo
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The user settings' server calls (the web's `account.ts`, `avatarui.ts`, `password.ts`; ../plan/docs/api.md):
// the preferences, the profile, the password, the profile picture, linked logins, sessions, invites, deleting
// the account and Send diagnostics. The server checks every rule again.

/** A login session (`GET /api/me/sessions`); never an IP address. */
@Serializable
data class SessionInfo(
    val id: String = "",
    /** `cookie` (a browser) or `bearer` (a token or an app). */
    val kind: String = "",
    val createdAt: Long = 0,
    val lastSeenAt: Long = 0,
    val expiresAt: Long = 0,
    val userAgent: String? = null,
    /** An app login, labelled with its device name. */
    val app: Boolean = false,
    val label: String? = null,
    /** The session this request came in on (this device). */
    val current: Boolean = false,
)

/** A linked login's provider. */
@Serializable
data class IdentityProvider(val slug: String = "", val displayName: String = "", val enabled: Boolean = true)

/** A linked login (`GET /api/me/identities`). */
@Serializable
data class LinkedIdentity(
    val id: String = "",
    val provider: IdentityProvider = IdentityProvider(),
    val email: String? = null,
    val createdAt: Long = 0,
    val lastLoginAt: Long? = null,
)

/** `GET /api/me/identities`. */
@Serializable
data class Identities(val items: List<LinkedIdentity> = emptyList(), val hasPassword: Boolean = true)

/** A login provider (`GET /api/auth/providers`). */
@Serializable
data class ProviderButton(val slug: String = "", val displayName: String = "", val allowSignup: Boolean = false, val startUrl: String = "")

@Serializable
internal data class Providers(val items: List<ProviderButton> = emptyList())

/** An invite as the API lists it (never its code). */
@Serializable
data class Invite(
    val id: String = "",
    /** `pending`, `used`, `revoked`, `expired` (others shown as they are). */
    val status: String = "",
    val createdAt: Long = 0,
    val expiresAt: Long = 0,
    val note: String? = null,
    val createdBy: Actor? = null,
    val usedBy: Actor? = null,
    val usedAt: Long? = null,
    val revokedAt: Long? = null,
)

/** `POST /api/invites` → the invite with its code and registration link (shown only then). */
@Serializable
data class CreatedInvite(val invite: Invite = Invite(), val code: String = "", val url: String = "")

/** `POST /api/invites`'s body. */
@Serializable
data class InviteBody(val expiresInHours: Int, val note: String? = null)

@Serializable
internal data class AvatarAnswer(val avatarUrl: String? = null)

/** The settings' server calls (tests pass fakes). */
interface SettingsApi {
    /** `GET /api/me/settings`. */
    suspend fun settings(): JsonObject

    /** `PATCH /api/me/settings` with [patch] → every key as stored. */
    suspend fun patchSettings(patch: JsonObject): JsonObject

    suspend fun me(): Me

    /** `PATCH /api/me {displayName}` → the user. */
    suspend fun setDisplayName(name: String): Me

    /**
     * `PUT /api/me/devices/{deviceId}` `{name}` (play on several devices; null resets it to the OS's name) → the name
     * the server keeps (null: none, the default again).
     */
    suspend fun setDeviceName(deviceId: String, name: String?): String? = throw UnsupportedOperationException("setDeviceName") // not-ui

    /** `POST /api/me/password`. */
    suspend fun changePassword(current: String, new: String)

    /** `PUT /api/me/avatar` with the square as a PNG → its URL. */
    suspend fun putAvatar(png: ByteArray): String?

    /** `DELETE /api/me/avatar`. */
    suspend fun deleteAvatar()

    suspend fun identities(): Identities

    suspend fun providers(): List<ProviderButton>

    suspend fun removeIdentity(id: String)

    suspend fun sessions(cursor: String?): CursorPage<SessionInfo>

    suspend fun revokeSession(id: String)

    /** `DELETE /api/me/sessions`: every session but this one. */
    suspend fun revokeOtherSessions()

    suspend fun invites(cursor: String?): CursorPage<Invite>

    suspend fun createInvite(body: InviteBody): CreatedInvite

    suspend fun revokeInvite(id: String): Invite

    /** `DELETE /api/me` with `{password}` or `{username}`. */
    suspend fun deleteAccount(body: JsonObject)

    /** `POST /api/diagnostics`. */
    suspend fun sendDiagnostics(report: JsonObject)

    /** `GET /api/server-info` (Settings → About: the server's version). */
    suspend fun serverInfo(): ServerInfo

    /** The absolute URL of a server path (a picture, a provider's link start). */
    fun absoluteUrl(path: String): String
}

/** [SettingsApi] through an account's API client. */
class SessionSettingsApi(private val api: ApiClient) : SettingsApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun settings(): JsonObject = api.request(HttpMethod.Get, SETTINGS, JsonObject.serializer())

    override suspend fun patchSettings(patch: JsonObject): JsonObject = api.request(HttpMethod.Patch, SETTINGS, JsonObject.serializer(), patch)

    override suspend fun me(): Me = api.request(HttpMethod.Get, ME, Me.serializer())

    override suspend fun setDisplayName(name: String): Me =
        api.request(HttpMethod.Patch, ME, Me.serializer(), JsonObject(mapOf("displayName" to JsonPrimitive(name))))

    override suspend fun setDeviceName(deviceId: String, name: String?): String? {
        val body = JsonObject(mapOf("name" to (name?.let { JsonPrimitive(it) } ?: kotlinx.serialization.json.JsonNull)))
        val answer = api.request(HttpMethod.Put, "/api/me/devices/" + deviceId.encodeURLPathPart(), JsonObject.serializer(), body)
        return (answer["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    override suspend fun changePassword(current: String, new: String) = api.send(
        HttpMethod.Post, "/api/me/password",
        JsonObject(mapOf("currentPassword" to JsonPrimitive(current), "newPassword" to JsonPrimitive(new))),
    )

    override suspend fun putAvatar(png: ByteArray): String? =
        api.requestBytes(HttpMethod.Put, AVATAR, AvatarAnswer.serializer(), png, "image/png").avatarUrl

    override suspend fun deleteAvatar() = api.delete(AVATAR)

    override suspend fun identities(): Identities = api.request(HttpMethod.Get, IDENTITIES, Identities.serializer())

    override suspend fun providers(): List<ProviderButton> = api.request(HttpMethod.Get, "/api/auth/providers", Providers.serializer()).items

    override suspend fun removeIdentity(id: String) = api.delete(IDENTITIES + "/" + id.encodeURLPathPart())

    override suspend fun sessions(cursor: String?): CursorPage<SessionInfo> = api.page(SESSIONS, SessionInfo.serializer(), cursor, PAGE)

    override suspend fun revokeSession(id: String) = api.delete(SESSIONS + "/" + id.encodeURLPathPart())

    override suspend fun revokeOtherSessions() = api.delete(SESSIONS)

    override suspend fun invites(cursor: String?): CursorPage<Invite> = api.page(INVITES, Invite.serializer(), cursor, PAGE)

    override suspend fun createInvite(body: InviteBody): CreatedInvite = api.post<InviteBody, CreatedInvite>(INVITES, body)

    override suspend fun revokeInvite(id: String): Invite =
        api.request(HttpMethod.Delete, INVITES + "/" + id.encodeURLPathPart(), Invite.serializer())

    override suspend fun deleteAccount(body: JsonObject) = api.send(HttpMethod.Delete, ME, body)

    override suspend fun sendDiagnostics(report: JsonObject) = api.send(HttpMethod.Post, "/api/diagnostics", report)

    override suspend fun serverInfo(): ServerInfo = api.request(HttpMethod.Get, ServerChecker.SERVER_INFO_PATH, ServerInfo.serializer())

    override fun absoluteUrl(path: String): String = api.absoluteUrl(path)

    private companion object {
        const val SETTINGS = "/api/me/settings"
        const val ME = "/api/me"
        const val AVATAR = "/api/me/avatar"
        const val IDENTITIES = "/api/me/identities"
        const val SESSIONS = "/api/me/sessions"
        const val INVITES = "/api/invites"
        const val PAGE = 50
    }
}
