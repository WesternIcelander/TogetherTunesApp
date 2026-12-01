package io.siggi.togethertunes.shared.admin

import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.session.AccountSession
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Administration's people half (the web's `admin.ts` users, roles, login providers and audit log, `libimportui.ts`;
// ../plan/docs/api.md#admin): the server calls and their answers. The server checks every permission again; the
// sections only show what it answers.

/** A role as a user's list names it. */
@Serializable
data class RoleRef(val id: String, val name: String = "")

/**
 * A user in Administration (`GET /api/admin/users[/{id}]`). A deleted account in "Show deleted users" has only [id]
 * and [deletedAt] (nothing personal).
 */
@Serializable
data class AdminUser(
    val id: String,
    val username: String = "",
    val displayName: String = "",
    val email: String? = null,
    val createdAt: Long = 0,
    val disabled: Boolean = false,
    val hasPassword: Boolean = true,
    val mustChangePassword: Boolean = false,
    val roles: List<RoleRef> = emptyList(),
    /** The profile picture (relative), when there is one. */
    val avatarUrl: String? = null,
    /** Set for a deleted account not purged yet. */
    val deletedAt: Long? = null,
)

/** A role (`GET /api/admin/roles`). */
@Serializable
data class AdminRole(
    val id: String,
    val name: String = "",
    val builtin: Boolean = false,
    val isDefault: Boolean = false,
    val editable: Boolean = true,
    val permissions: List<String> = emptyList(),
)

/** A permission the roles can hold, with what it allows; [featureEnabled] false: its feature is switched off. */
@Serializable
data class PermissionInfo(
    val name: String,
    val description: String = "",
    val feature: String? = null,
    val featureEnabled: Boolean? = null,
)

/** `GET /api/admin/roles`. */
@Serializable
data class RoleList(val items: List<AdminRole> = emptyList(), val permissions: List<PermissionInfo> = emptyList())

/** A login provider (`GET /api/admin/providers`); the client secret is never sent, only [hasClientSecret]. */
@Serializable
data class LoginProvider(
    val id: String,
    val slug: String = "",
    val displayName: String = "",
    /** `oidc` or `oauth2`. */
    val kind: String = "oidc",
    val issuer: String? = null,
    val clientId: String = "",
    val hasClientSecret: Boolean = false,
    val scopes: String? = null,
    val enabled: Boolean = true,
    val allowSignup: Boolean = false,
    val claimMapping: JsonObject? = null,
    val redirectUri: String = "",
    val identities: Int = 0,
)

@Serializable
internal data class ProviderList(val items: List<LoginProvider> = emptyList())

/** A guest (`GET /api/admin/guests`); [ip] (the last one) only comes to `ip.view` holders. */
@Serializable
data class AdminGuest(
    val id: String,
    val name: String = "",
    val kind: String = "",
    val nameChosen: Boolean = false,
    val banned: Boolean = false,
    val createdAt: Long = 0,
    val lastSeenAt: Long = 0,
    val ip: String? = null,
)

/** One audit log row (`GET /api/admin/audit`); [ip] only for `ip.view` holders. */
@Serializable
data class AuditEntry(
    val id: String,
    val at: Long = 0,
    val actor: Actor? = null,
    val action: String = "",
    val target: String? = null,
    val details: JsonElement? = null,
    val ip: String? = null,
)

/** A live session of a user (`GET /api/admin/ip/sessions/{userId}`, `ip.view` only). */
@Serializable
data class IpSession(
    val id: String,
    val kind: String = "",
    val createdAt: Long = 0,
    val lastSeenAt: Long = 0,
    val expiresAt: Long = 0,
    val userAgent: String? = null,
    val ip: String? = null,
)

/** `GET /api/admin/ip/sessions/{userId}`. */
@Serializable
data class IpSessions(val user: Actor? = null, val items: List<IpSession> = emptyList())

// ---- Library import (libimport.ts) ----

/** The import's counts. */
@Serializable
data class ImportCounts(
    val tracks: Int = 0,
    val matched: Int = 0,
    val missing: Int = 0,
    /** Skipped tracks by reason (`protected`, `unsupported_format`, `unreadable`, …). */
    val skipped: Map<String, Int> = emptyMap(),
    val alreadyInLibrary: Int = 0,
    val videos: Int = 0,
    val playlists: ImportPlaylists = ImportPlaylists(),
    val unreferencedFiles: Int = 0,
    val toImport: Int = 0,
    val done: Int = 0,
    val imported: Int = 0,
    val already: Int = 0,
    val liked: Int = 0,
    val playlistsMade: Int = 0,
    val playlistsUpdated: Int = 0,
    val problems: Int = 0,
)

@Serializable
data class ImportPlaylists(val regular: Int = 0, val smart: Int = 0, val folders: Int = 0)

/** One problem of an import. */
@Serializable
data class ImportProblem(
    val kind: String = "",
    val reason: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val path: String? = null,
    val playlist: String? = null,
)

/** Where an import reads from: a folder or zip on the server, or an uploaded zip. */
@Serializable
data class ImportSource(val path: String? = null, val uploadId: String? = null)

/** A user's library import. */
@Serializable
data class LibraryImport(
    val id: String,
    val userId: String = "",
    /** [ImportState]. */
    val state: String = "",
    val source: ImportSource = ImportSource(),
    val smartPlaylists: Boolean = false,
    val counts: ImportCounts = ImportCounts(),
    /** The first problems (the server sends up to 20). */
    val problems: List<ImportProblem> = emptyList(),
    val error: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
)

/** The states of an import. */
object ImportState {
    const val CHECKING = "checking"
    const val READY = "ready"
    const val IMPORTING = "importing"
    const val PAUSED = "paused"
    const val DONE = "done"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
}

/** Another user's import that is running (only one runs at a time). */
@Serializable
data class OtherImport(val userId: String = "", val username: String = "", val displayName: String = "", val state: String = "")

/** Whether the server allows importing from a folder or zip on it, and where. */
@Serializable
data class PathOption(val enabled: Boolean = false, val allowedPaths: List<String> = emptyList())

/** `GET /api/admin/users/{id}/library-import`. */
@Serializable
data class ImportStatus(
    val import: LibraryImport? = null,
    val otherImport: OtherImport? = null,
    val pathOption: PathOption = PathOption(),
)

/** A zip upload's state (`/api/admin/library-import/uploads…`). */
@Serializable
data class ZipUploadStatus(
    val uploadId: String,
    val chunkSize: Long = 0,
    val size: Long = 0,
    val receivedBytes: Long = 0,
    val complete: Boolean = false,
)

@Serializable
internal data class AvatarUrl(val avatarUrl: String? = null)

/** Administration's people calls (tests pass fakes). */
interface AdminApi {
    /** `GET /api/admin/users?q=…` or `?deleted=true` (the deleted accounts not purged yet). */
    suspend fun users(query: String, deleted: Boolean, cursor: String?, limit: Int): CursorPage<AdminUser>

    suspend fun user(id: String): AdminUser

    /** `POST /api/admin/users` with a temporary password. */
    suspend fun createUser(username: String, displayName: String, password: String): AdminUser

    /** `PATCH /api/admin/users/{id}` (`displayName`, `disabled`). */
    suspend fun patchUser(id: String, patch: JsonObject): AdminUser

    /** `PUT /api/admin/users/{id}/roles`. */
    suspend fun setUserRoles(id: String, roleIds: List<String>)

    /** `POST /api/admin/users/{id}/password`: a temporary password (the user is logged out everywhere). */
    suspend fun setTemporaryPassword(id: String, password: String)

    /** `DELETE /api/admin/users/{id}`. */
    suspend fun deleteUser(id: String)

    /** `POST /api/admin/users/{id}/purge` (a deleted account). */
    suspend fun purgeUser(id: String)

    /** `PUT /api/admin/users/{id}/avatar` with the square as a PNG → its URL. */
    suspend fun putUserAvatar(id: String, png: ByteArray): String?

    /** `DELETE /api/admin/users/{id}/avatar`. */
    suspend fun deleteUserAvatar(id: String)

    /** `GET /api/admin/ip/sessions/{userId}` (`ip.view`). */
    suspend fun ipSessions(userId: String): IpSessions

    /** `GET /api/admin/guests?q=…`. */
    suspend fun guests(query: String, cursor: String?, limit: Int): CursorPage<AdminGuest>

    suspend fun roles(): RoleList

    /** `POST /api/admin/roles` (no permissions yet). */
    suspend fun createRole(name: String): AdminRole

    /** `PATCH /api/admin/roles/{id}` (`name`, `isDefault`). */
    suspend fun patchRole(id: String, patch: JsonObject)

    /** `PUT /api/admin/roles/{id}/permissions`. */
    suspend fun setRolePermissions(id: String, permissions: List<String>)

    suspend fun deleteRole(id: String)

    suspend fun providers(): List<LoginProvider>

    suspend fun createProvider(body: JsonObject)

    suspend fun patchProvider(id: String, body: JsonObject)

    suspend fun deleteProvider(id: String)

    /** `GET /api/admin/audit?action=…&actor=…` (empty filters left out). */
    suspend fun audit(action: String, actor: String, cursor: String?, limit: Int): CursorPage<AuditEntry>

    // ---- Library import ----

    suspend fun libraryImport(userId: String): ImportStatus

    /** `POST /api/admin/users/{id}/library-import`: checks the export ([source]: `{path}` or `{uploadId}`). */
    suspend fun checkImport(userId: String, source: ImportSource, smartPlaylists: Boolean)

    /** `POST …/library-import/start`. */
    suspend fun startImport(userId: String)

    /** `POST …/library-import/cancel`. */
    suspend fun cancelImport(userId: String)

    /** `GET …/library-import/problems?cursor=`. */
    suspend fun importProblems(userId: String, cursor: String?): CursorPage<ImportProblem>

    /** `POST /api/admin/library-import/uploads {size, filename}`. */
    suspend fun createZipUpload(size: Long, filename: String): ZipUploadStatus

    /** `GET /api/admin/library-import/uploads/{id}`. */
    suspend fun zipUpload(uploadId: String): ZipUploadStatus

    /** `PUT …/uploads/{id}/chunks/{n}`; [onSent] hears the bytes sent so far. */
    suspend fun putZipChunk(uploadId: String, n: Long, bytes: ByteArray, onSent: (Long) -> Unit): ZipUploadStatus

    /** `POST …/uploads/{id}/complete`. */
    suspend fun completeZipUpload(uploadId: String): ZipUploadStatus

    /** `DELETE …/uploads/{id}`. */
    suspend fun deleteZipUpload(uploadId: String)

    /** A server path (a profile picture's) as a full URL. */
    fun absoluteUrl(path: String): String
}

/** [AdminApi] through an account's API client. */
class SessionAdminApi(private val api: ApiClient) : AdminApi {
    constructor(session: AccountSession) : this(session.api)

    override suspend fun users(query: String, deleted: Boolean, cursor: String?, limit: Int): CursorPage<AdminUser> {
        val url = URLBuilder("http://localhost$USERS")
        url.parameters["limit"] = limit.toString()
        if (deleted) url.parameters["deleted"] = "true" else if (query.isNotEmpty()) url.parameters["q"] = query
        if (cursor != null) url.parameters["cursor"] = cursor
        return api.request(HttpMethod.Get, url.build().encodedPathAndQuery, CursorPage.serializer(AdminUser.serializer()))
    }

    override suspend fun user(id: String): AdminUser = api.request(HttpMethod.Get, userPath(id), AdminUser.serializer())

    override suspend fun createUser(username: String, displayName: String, password: String): AdminUser =
        api.request(HttpMethod.Post, USERS, AdminUser.serializer(), obj("username" to JsonPrimitive(username), "displayName" to JsonPrimitive(displayName), "password" to JsonPrimitive(password)))

    override suspend fun patchUser(id: String, patch: JsonObject): AdminUser = api.request(HttpMethod.Patch, userPath(id), AdminUser.serializer(), patch)

    override suspend fun setUserRoles(id: String, roleIds: List<String>) =
        api.send(HttpMethod.Put, userPath(id) + "/roles", obj("roleIds" to JsonArray(roleIds.map { JsonPrimitive(it) })))

    override suspend fun setTemporaryPassword(id: String, password: String) =
        api.send(HttpMethod.Post, userPath(id) + "/password", obj("password" to JsonPrimitive(password)))

    override suspend fun deleteUser(id: String) = api.send(HttpMethod.Delete, userPath(id))

    override suspend fun purgeUser(id: String) = api.send(HttpMethod.Post, userPath(id) + "/purge")

    override suspend fun putUserAvatar(id: String, png: ByteArray): String? =
        api.requestBytes(HttpMethod.Put, userPath(id) + "/avatar", AvatarUrl.serializer(), png, "image/png").avatarUrl

    override suspend fun deleteUserAvatar(id: String) = api.send(HttpMethod.Delete, userPath(id) + "/avatar")

    override suspend fun ipSessions(userId: String): IpSessions =
        api.request(HttpMethod.Get, "/api/admin/ip/sessions/" + userId.encodeURLPathPart(), IpSessions.serializer())

    override suspend fun guests(query: String, cursor: String?, limit: Int): CursorPage<AdminGuest> {
        val url = URLBuilder("http://localhost/api/admin/guests")
        if (query.isNotEmpty()) url.parameters["q"] = query
        if (cursor != null) url.parameters["cursor"] = cursor
        url.parameters["limit"] = limit.toString()
        return api.request(HttpMethod.Get, url.build().encodedPathAndQuery, CursorPage.serializer(AdminGuest.serializer()))
    }

    override suspend fun roles(): RoleList = api.request(HttpMethod.Get, ROLES, RoleList.serializer())

    override suspend fun createRole(name: String): AdminRole =
        api.request(HttpMethod.Post, ROLES, AdminRole.serializer(), obj("name" to JsonPrimitive(name), "permissions" to JsonArray(emptyList())))

    override suspend fun patchRole(id: String, patch: JsonObject) = api.send(HttpMethod.Patch, rolePath(id), patch)

    override suspend fun setRolePermissions(id: String, permissions: List<String>) =
        api.send(HttpMethod.Put, rolePath(id) + "/permissions", obj("permissions" to JsonArray(permissions.map { JsonPrimitive(it) })))

    override suspend fun deleteRole(id: String) = api.send(HttpMethod.Delete, rolePath(id))

    override suspend fun providers(): List<LoginProvider> = api.request(HttpMethod.Get, PROVIDERS, ProviderList.serializer()).items

    override suspend fun createProvider(body: JsonObject) = api.send(HttpMethod.Post, PROVIDERS, body)

    override suspend fun patchProvider(id: String, body: JsonObject) = api.send(HttpMethod.Patch, PROVIDERS + "/" + id.encodeURLPathPart(), body)

    override suspend fun deleteProvider(id: String) = api.send(HttpMethod.Delete, PROVIDERS + "/" + id.encodeURLPathPart())

    override suspend fun audit(action: String, actor: String, cursor: String?, limit: Int): CursorPage<AuditEntry> =
        api.request(HttpMethod.Get, io.siggi.togethertunes.shared.viewmodel.AdminRules.auditPath(action, actor, cursor, limit), CursorPage.serializer(AuditEntry.serializer()))

    override suspend fun libraryImport(userId: String): ImportStatus = api.request(HttpMethod.Get, importPath(userId), ImportStatus.serializer())

    override suspend fun checkImport(userId: String, source: ImportSource, smartPlaylists: Boolean) {
        val src = if (source.path != null) obj("path" to JsonPrimitive(source.path)) else obj("uploadId" to JsonPrimitive(source.uploadId ?: ""))
        api.send(HttpMethod.Post, importPath(userId), obj("source" to src, "smartPlaylists" to JsonPrimitive(smartPlaylists)))
    }

    override suspend fun startImport(userId: String) = api.send(HttpMethod.Post, importPath(userId) + "/start")

    override suspend fun cancelImport(userId: String) = api.send(HttpMethod.Post, importPath(userId) + "/cancel")

    override suspend fun importProblems(userId: String, cursor: String?): CursorPage<ImportProblem> =
        api.page(importPath(userId) + "/problems", ImportProblem.serializer(), cursor)

    override suspend fun createZipUpload(size: Long, filename: String): ZipUploadStatus =
        api.request(HttpMethod.Post, UPLOADS, ZipUploadStatus.serializer(), obj("size" to JsonPrimitive(size), "filename" to JsonPrimitive(filename)))

    override suspend fun zipUpload(uploadId: String): ZipUploadStatus = api.request(HttpMethod.Get, uploadPath(uploadId), ZipUploadStatus.serializer())

    override suspend fun putZipChunk(uploadId: String, n: Long, bytes: ByteArray, onSent: (Long) -> Unit): ZipUploadStatus =
        api.requestBytes(HttpMethod.Put, uploadPath(uploadId) + "/chunks/" + n, ZipUploadStatus.serializer(), bytes, OCTET_STREAM, onSent = onSent)

    override suspend fun completeZipUpload(uploadId: String): ZipUploadStatus =
        api.request(HttpMethod.Post, uploadPath(uploadId) + "/complete", ZipUploadStatus.serializer())

    override suspend fun deleteZipUpload(uploadId: String) = api.send(HttpMethod.Delete, uploadPath(uploadId))

    override fun absoluteUrl(path: String): String = api.absoluteUrl(path)

    private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(mapOf(*pairs))

    private fun userPath(id: String) = USERS + "/" + id.encodeURLPathPart()

    private fun rolePath(id: String) = ROLES + "/" + id.encodeURLPathPart()

    private fun importPath(userId: String) = userPath(userId) + "/library-import"

    private fun uploadPath(id: String) = UPLOADS + "/" + id.encodeURLPathPart()

    companion object {
        private const val USERS = "/api/admin/users"
        private const val ROLES = "/api/admin/roles"
        private const val PROVIDERS = "/api/admin/providers"
        private const val UPLOADS = "/api/admin/library-import/uploads"
        private const val OCTET_STREAM = "application/octet-stream"
    }
}
