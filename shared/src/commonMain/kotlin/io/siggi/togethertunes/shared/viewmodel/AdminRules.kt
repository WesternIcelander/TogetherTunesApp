package io.siggi.togethertunes.shared.viewmodel

import io.ktor.http.encodeURLParameter
import io.siggi.togethertunes.shared.admin.AdminGuest
import io.siggi.togethertunes.shared.admin.AdminUser
import io.siggi.togethertunes.shared.admin.IpSession
import io.siggi.togethertunes.shared.admin.LoginProvider
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.Me
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

// Administration's people half, without UI (the web's `admin.ts` users / roles / providers / audit parts, the admin half
// of `accountdelete.ts`, `audit.ts`): which sections a user sees, the texts, the confirm checks and the request bodies.

/** A section of Administration and the permission that shows it (the server checks it again: `403` otherwise). */
enum class AdminSection(val label: String, val permission: String) {
    USERS("Users", AdminRules.ADMIN_USERS),
    GUESTS("Guests", AdminRules.ADMIN_USERS),
    ROLES("Roles", AdminRules.ADMIN_ROLES),
    PROVIDERS("Login providers", AdminRules.ADMIN_PROVIDERS),
    SETTINGS("Settings", ServerAdminRules.ADMIN_SETTINGS),
    FONTS("Fonts", ServerAdminRules.ADMIN_SETTINGS),
    CARDS("Card images", ServerAdminRules.ADMIN_SETTINGS),
    JOBS("Jobs", ServerAdminRules.ADMIN_JOBS),
    AUDIT("Audit log", AdminRules.ADMIN_USERS),
    ;

    /** The server half (Settings, Fonts, Card images, Jobs). */
    val server: Boolean get() = this == SETTINGS || this == FONTS || this == CARDS || this == JOBS
}

object AdminRules {
    const val ADMIN_USERS = "admin.users" // not-ui
    const val ADMIN_ROLES = "admin.roles" // not-ui
    const val ADMIN_PROVIDERS = "admin.providers" // not-ui
    const val IP_VIEW = "ip.view" // not-ui

    /**
     * The sections [me] sees, in the web's tab order (Guests is the app's own, after Users); [server] false leaves out
     * the server half (an app without its calls).
     */
    fun sections(me: Me?, server: Boolean = true): List<AdminSection> {
        if (me == null || me.kind != ActorKind.USER) return emptyList()
        return AdminSection.entries.filter { it.permission in me.permissions && (server || !it.server) }
    }

    /** Whether [me] may see IP addresses (`ip.view`): only then are they shown, and the IP sessions offered. */
    fun canViewIps(me: Me?): Boolean = me != null && me.kind == ActorKind.USER && IP_VIEW in me.permissions

    // ---- Texts ----

    const val TITLE = "Administration"
    const val NO_SECTIONS = "You don't have permission for this page."
    const val LOG_IN_FIRST = "Log in as an administrator first."
    const val FORBIDDEN = "You don't have permission for this page."
    const val LOAD_MORE = "Load more"
    const val SAVE = "Save"
    const val CANCEL = "Cancel"
    const val DELETE = "Delete"
    const val SEARCH = "Search"
    const val CLEAR = "Clear"
    const val BACK_TO_USERS = "All users"

    /** What a failed load shows (`showTab`'s 401 / 403 texts, else the server's message). */
    fun loadError(status: Int, message: String): String = when (status) {
        401 -> LOG_IN_FIRST
        403 -> FORBIDDEN
        else -> message
    }

    // ---- Users ----

    const val USERS_SEARCH = "Search username or display name"
    const val SHOW_DELETED = "Show deleted users"
    const val NO_USERS = "No users."
    const val NO_DELETED_USERS = "No deleted users."
    const val COL_USERNAME = "Username"
    const val COL_DISPLAY_NAME = "Display name"
    const val COL_ROLES = "Roles"
    const val COL_STATUS = "Status"
    const val DELETED_USER = "Deleted user"
    const val PURGE_BUTTON = "Purge…"
    const val PURGE_TITLE = "Purge user"
    const val PURGE = "Purge"
    const val CREATE_USER_HEADING = "Create a user"
    const val USERNAME = "Username"
    const val DISPLAY_NAME_OPTIONAL = "Display name (optional)"
    const val DISPLAY_NAME = "Display name"
    const val TEMPORARY_PASSWORD = "Temporary password"
    const val TEMPORARY_PASSWORD_HINT = "At least 10 characters. Give it to the user; they choose their own after logging in."
    const val CREATE_USER = "Create user"
    const val PROFILE_PICTURE = "Profile picture"
    const val CHANGE_PICTURE = "Change picture…"
    const val REMOVE_PICTURE = "Remove picture"
    const val ROLES = "Roles"
    const val SAVE_ROLES = "Save roles"
    const val SET_PASSWORD = "Set password"
    const val ENABLE_ACCOUNT = "Enable account"
    const val DISABLE_ACCOUNT = "Disable account"
    const val DISABLE = "Disable"
    const val DELETE_USER_HEADING = "Delete user"
    const val DELETE_USER_BUTTON = "Delete user…"
    const val DELETE_USER = "Delete user"
    const val DELETE_AND_PURGE_BUTTON = "Delete and purge…"
    const val DELETE_AND_PURGE_TITLE = "Delete and purge user"
    const val DELETE_AND_PURGE = "Delete and purge"
    const val SESSIONS_HEADING = "Sessions and IP addresses"
    const val SHOW_SESSIONS = "Show sessions"
    const val NO_LIVE_SESSIONS = "No live sessions."
    const val PASSWORD_MIN = 10
    const val USERNAME_MAX = 32
    const val DISPLAY_NAME_MAX = 64

    /** A user's status column (`userStatus`). */
    fun userStatus(u: AdminUser): String {
        val parts = mutableListOf(if (u.disabled) "disabled" else "active")
        if (!u.hasPassword) parts += "no password"
        if (u.mustChangePassword) parts += "temporary password"
        return parts.joinToString(", ")
    }

    /** The user panel's line under the name: "Created … · active · email". */
    fun userDetailLine(u: AdminUser, timeText: (Long) -> String): String =
        "Created ${timeText(u.createdAt)} · ${userStatus(u)}" + (u.email?.let { " · $it" } ?: "")

    /** The roles column. */
    fun rolesText(u: AdminUser): String = u.roles.joinToString(", ") { it.name }

    fun removePictureQuestion(username: String): String = "Remove $username's profile picture?"

    fun disableQuestion(username: String): String = "Disable $username? They are logged out everywhere and can't log in."

    fun createdText(username: String): String = "Created $username."

    fun passwordSetText(username: String): String = "Set a temporary password for $username; they were logged out everywhere."

    fun deletedText(username: String): String = "Deleted $username."

    fun deletedAndPurgedText(username: String): String = "Deleted and purged $username."

    fun purgedText(id: String): String = "Purged the deleted user $id."

    /** The temporary password's check before sending (the server checks it too). */
    fun checkPassword(password: String): String? = if (password.length < PASSWORD_MIN) "At least $PASSWORD_MIN characters." else null

    // ---- Deleting and purging an account (accountdelete.ts, the admin's half) ----

    /** Purging a deleted account (`PURGE_TEXT`). */
    const val PURGE_TEXT = "Remove every trace of this user, including their audit log entries? This can't be undone."

    /** The admin's delete question for [username] (`deleteUserText`). */
    fun deleteUserText(username: String): String =
        "Delete the account \"" + username + "\"? " + SettingsRules.consequences(false) + " Type the username to confirm."

    /** The "Delete and purge" question (`deleteAndPurgeText`). */
    fun deleteAndPurgeText(username: String): String =
        "Delete the account \"" + username + "\" and purge it? " + SettingsRules.consequences(false) +
            " Then every trace of it is removed, including its audit log entries. Type the username to confirm."

    /** A deleted account's row in "Show deleted users" (`deletedRowText`). */
    fun deletedRowText(deletedAt: Long, timeText: (Long) -> String): String = "Deleted " + timeText(deletedAt)

    /** The typed confirmation's check (`checkUser`). */
    fun checkUser(typed: String, username: String): String? =
        if (SettingsRules.usernameMatches(typed, username)) null else "Type the username exactly."

    /** A refused delete or purge (`deleteError`). */
    fun deleteError(code: String?, fallback: String): String = SettingsRules.deleteError(code, fallback)

    // ---- Guests ----

    const val GUESTS_SEARCH = "Search guest names"
    const val NO_GUESTS = "No guests."
    const val GUEST_BANNED = "banned"

    /** A guest's second line: "Last seen … · first seen … · banned · IP". [ip] only for `ip.view` holders. */
    fun guestLine(g: AdminGuest, timeText: (Long) -> String, showIp: Boolean): String {
        val parts = mutableListOf("Last seen " + timeText(g.lastSeenAt), "first seen " + timeText(g.createdAt))
        if (!g.nameChosen) parts += "name not chosen"
        if (g.banned) parts += GUEST_BANNED
        if (showIp) g.ip?.let { parts += it }
        return parts.joinToString(" · ")
    }

    // ---- IP sessions ----

    /** A live session's line: its device, when it was last seen and its address (only shown to `ip.view` holders). */
    fun ipSessionLines(s: IpSession, timeText: (Long) -> String): List<String> = listOfNotNull(
        SettingsRules.deviceName(s.userAgent) + " · " + s.kind,
        "Last seen " + timeText(s.lastSeenAt) + " · created " + timeText(s.createdAt) + " · expires " + timeText(s.expiresAt),
        s.ip?.let { "IP address: $it" },
    )

    // ---- Roles ----

    const val ROLES_INTRO = "A user's permissions are the union of their roles' permissions. admin holds every permission and can't be " +
        "edited. Default roles are given to every new account."
    const val BUILTIN = " (built-in)"
    const val ROLE_NAME = "Name"
    const val DEFAULT_ROLE = "Default role (new accounts get it)"
    const val PERMISSIONS = "Permissions"
    const val DELETE_ROLE = "Delete role"
    const val CREATE_ROLE_HEADING = "Create a role"
    const val CREATE_ROLE = "Create role"
    const val ROLE_NAME_MAX = 32

    fun roleTitle(name: String, builtin: Boolean): String = name + if (builtin) BUILTIN else ""

    /** A permission that is off because its feature is (`(off: … is disabled)`). */
    fun featureOffText(feature: String?): String = " (off: ${feature ?: ""} is disabled)"

    fun deleteRoleQuestion(name: String): String = "Delete the role $name? Its users lose it."

    fun roleSavedText(name: String): String = "Saved $name."

    fun roleDeletedText(name: String): String = "Deleted $name."

    fun roleCreatedText(name: String): String = "Created $name; choose its permissions below."

    // ---- Login providers ----

    const val PROVIDERS_INTRO = "Any number of OpenID Connect and OAuth providers, each with its own login button. A provider with linked " +
        "accounts can't change its issuer (OAuth: userinfo URL and subject) or be deleted; disable it instead."
    const val ADD_PROVIDER_HEADING = "Add a login provider"
    const val KIND = "Kind"
    const val KIND_OIDC = "oidc" // not-ui
    const val KIND_OAUTH2 = "oauth2" // not-ui
    const val KIND_OIDC_LABEL = "OpenID Connect"
    const val KIND_OAUTH2_LABEL = "OAuth 2.0 (userinfo URL and claim paths)"
    const val SLUG = "Slug (in the login URLs)"
    const val BUTTON_LABEL = "Button label"
    const val ISSUER = "Issuer (OpenID Connect; optional for OAuth)"
    const val CLIENT_ID = "Client ID"
    const val CLIENT_SECRET = "Client secret"
    const val SECRET_NONE_PUBLIC = "none (public client)"
    const val SECRET_UNCHANGED = "unchanged"
    const val SECRET_NONE = "none"
    const val REMOVE_SECRET = "Remove the client secret"
    const val SCOPES = "Scopes (empty: the default)"
    const val CLAIM_MAPPING = "Claim mapping (JSON; required for OAuth)"
    const val ENABLED = "Enabled"
    const val ALLOW_SIGNUP = "New accounts can sign up through it"
    const val ADD_PROVIDER = "Add provider"
    const val DELETE_PROVIDER = "Delete provider"
    const val BAD_CLAIM_MAPPING = "The claim mapping isn't valid JSON."
    const val SLUG_MAX = 32
    const val BUTTON_LABEL_MAX = 64

    fun kindLabel(kind: String): String = if (kind == KIND_OAUTH2) KIND_OAUTH2_LABEL else KIND_OIDC_LABEL

    /** "Redirect URI to register at the provider: … · 2 linked accounts". */
    fun providerInfo(p: LoginProvider): String =
        "Redirect URI to register at the provider: ${p.redirectUri} · ${p.identities} linked account${if (p.identities == 1) "" else "s"}"

    fun deleteProviderQuestion(name: String): String = "Delete the login provider $name?"

    fun providerAddedText(name: String): String = "Added $name."

    fun providerSavedText(name: String): String = "Saved $name."

    fun providerDeletedText(name: String): String = "Deleted $name."

    /** A provider form's fields. */
    data class ProviderForm(
        val kind: String = KIND_OIDC,
        val slug: String = "",
        val displayName: String = "",
        val issuer: String = "",
        val clientId: String = "",
        /** A new secret ("" keeps the stored one). */
        val clientSecret: String = "",
        val removeSecret: Boolean = false,
        val scopes: String = "",
        val claimMapping: String = "",
        val enabled: Boolean = true,
        val allowSignup: Boolean = false,
    )

    private val prettyJson = Json { prettyPrint = true }

    /** The form for [p], or (null) the empty form that adds one. */
    fun providerForm(p: LoginProvider?): ProviderForm = if (p == null) {
        ProviderForm()
    } else {
        ProviderForm(
            kind = p.kind,
            slug = p.slug,
            displayName = p.displayName,
            issuer = p.issuer.orEmpty(),
            clientId = p.clientId,
            scopes = p.scopes.orEmpty(),
            claimMapping = p.claimMapping?.let { prettyJson.encodeToString(JsonObject.serializer(), it) }.orEmpty(),
            enabled = p.enabled,
            allowSignup = p.allowSignup,
        )
    }

    /** What the secret field says when empty. */
    fun secretPlaceholder(p: LoginProvider?): String = when {
        p == null -> SECRET_NONE_PUBLIC
        p.hasClientSecret -> SECRET_UNCHANGED
        else -> SECRET_NONE
    }

    /**
     * The `POST` (`adding`: with `kind`) or `PATCH` body of a provider form (the web's submit): trimmed texts, empty
     * issuer and scopes as null, the claim mapping parsed (null when empty), a new secret, or `null` to remove it.
     * Throws [IllegalArgumentException] with [BAD_CLAIM_MAPPING] when the mapping isn't JSON.
     */
    fun providerBody(f: ProviderForm, adding: Boolean): JsonObject {
        val mapping = f.claimMapping.trim()
        val claimMapping: JsonElement = if (mapping.isEmpty()) {
            JsonNull
        } else {
            try {
                Json.parseToJsonElement(mapping)
            } catch (_: Exception) {
                throw IllegalArgumentException(BAD_CLAIM_MAPPING)
            }
        }
        val body = linkedMapOf<String, JsonElement>(
            "slug" to JsonPrimitive(f.slug.trim()),
            "displayName" to JsonPrimitive(f.displayName.trim()),
            "issuer" to (f.issuer.trim().ifEmpty { null }?.let { JsonPrimitive(it) } ?: JsonNull),
            "clientId" to JsonPrimitive(f.clientId.trim()),
            "scopes" to (f.scopes.trim().ifEmpty { null }?.let { JsonPrimitive(it) } ?: JsonNull),
            "claimMapping" to claimMapping,
            "enabled" to JsonPrimitive(f.enabled),
            "allowSignup" to JsonPrimitive(f.allowSignup),
        )
        if (f.clientSecret.isNotEmpty()) {
            body["clientSecret"] = JsonPrimitive(f.clientSecret)
        } else if (f.removeSecret) {
            body["clientSecret"] = JsonNull
        }
        if (adding) body["kind"] = JsonPrimitive(f.kind.trim())
        return JsonObject(body)
    }

    // ---- Audit log (audit.ts) ----

    const val AUDIT_INTRO = "Logins, account and admin changes, room and item actions, newest first. Tap an actor or an action to show " +
        "only theirs. IP addresses show only with the IP address permission."
    const val AUDIT_ACTION = "Action, e.g. auth.login"
    const val AUDIT_ACTOR = "User or guest id"
    const val FILTER = "Filter"
    const val NO_ENTRIES = "No entries."
    const val NO_ACTOR = "(none)"
    const val COL_TIME = "Time"
    const val COL_ACTOR = "Actor"
    const val COL_ACTION = "Action"
    const val COL_TARGET = "Target"
    const val COL_DETAILS = "Details"
    const val COL_IP = "IP"
    const val GUEST_BADGE = "Guest"
    const val ONLY_THIS_ACTOR = "Show only this actor's entries"
    const val ONLY_THIS_ACTION = "Show only this action"

    /**
     * Actions the server writes, offered as suggestions for the action filter (any text is accepted). The web's list
     * minus the online video service's update action, whose name would name the service in the app's own strings.
     */
    val AUDIT_ACTIONS: List<String> = listOf(
        "account.register", "account.setup",
        "admin.card_removed", "admin.card_uploaded",
        "admin.font_download", "admin.font_removed", "admin.font_uploaded",
        "admin.provider_created", "admin.provider_deleted", "admin.provider_updated",
        "admin.role_created", "admin.role_deleted", "admin.role_permissions_set", "admin.role_updated",
        "admin.settings_changed",
        "admin.user_created", "admin.user_password_set", "admin.user_roles_set", "admin.user_updated",
        "admin.ytdlp_update",
        "app.authorized",
        "auth.delete_failed", "auth.identity_linked", "auth.identity_unlinked", "auth.login", "auth.login_failed", "auth.login_throttled",
        "auth.logout", "auth.password_change_failed", "auth.password_changed", "auth.session_revoked",
        "auth.sessions_revoked", "auth.token",
        "guest.created", "guest.merged", "guest.renamed",
        "item.deleted", "item.ingest_retried", "item.media_undone", "item.pinned", "item.purged", "item.trimmed", "item.unpinned",
        "item.updated",
        "job.cancelled", "job.retried",
        "room.card_removed", "room.card_uploaded", "room.created", "room.deleted", "room.guest_banned", "room.guest_unbanned", "room.member_removed",
        "room.member_role", "room.output_created", "room.output_deleted", "room.output_token_rotated",
        "room.output_updated", "room.owner_transferred", "room.updated", "room.user_restricted",
        "room.user_restriction_lifted",
        "user.avatar_changed", "user.avatar_removed", "user.deleted", "user.purged",
    ) // not-ui

    /** The action filter's suggestions for what is typed (prefix first, then the ones containing it). */
    fun actionSuggestions(typed: String, max: Int = 8): List<String> {
        val t = typed.trim().lowercase()
        if (t.isEmpty()) return emptyList()
        val starts = AUDIT_ACTIONS.filter { it.startsWith(t) }
        val contains = AUDIT_ACTIONS.filter { !it.startsWith(t) && t in it }
        return (starts + contains).filter { it != t }.take(max)
    }

    /** The request path for one page (`auditPath`): empty filters are left out, [cursor] continues a listing. */
    fun auditPath(action: String, actor: String, cursor: String? = null, limit: Int = 50): String {
        val params = mutableListOf<String>()
        val a = action.trim()
        val who = actor.trim()
        if (a.isNotEmpty()) params += "action=" + a.encodeURLParameter()
        if (who.isNotEmpty()) params += "actor=" + who.encodeURLParameter()
        if (cursor != null) params += "cursor=" + cursor.encodeURLParameter()
        params += "limit=$limit"
        return "/api/admin/audit?" + params.joinToString("&")
    }

    /** A row's details as one line (`detailsText`): `key: value` pairs for an object, JSON otherwise; "" for none. */
    fun detailsText(details: JsonElement?): String {
        if (details == null || details is JsonNull) return ""
        if (details !is JsonObject) return details.toString()
        return details.entries.filter { it.value !is JsonNull }.joinToString(", ") { (k, v) ->
            k + ": " + ((v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: v.toString())
        }
    }

    /** A timestamp as local date and time, `YYYY-MM-DD HH:MM:SS` (`formatTime`). */
    @OptIn(ExperimentalTime::class)
    fun formatTime(at: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String {
        val d = Instant.fromEpochMilliseconds(at).toLocalDateTime(zone)
        fun two(n: Int) = n.toString().padStart(2, '0')
        return "${d.year}-${two(d.month.ordinal + 1)}-${two(d.day)} ${two(d.hour)}:${two(d.minute)}:${two(d.second)}"
    }
}
