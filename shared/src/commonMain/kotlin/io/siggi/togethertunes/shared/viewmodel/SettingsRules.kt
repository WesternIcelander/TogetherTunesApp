package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ThemePref
import io.siggi.togethertunes.shared.settings.Invite
import io.siggi.togethertunes.shared.settings.InviteBody
import io.siggi.togethertunes.shared.settings.SessionInfo
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The user settings' rules without any UI: the preferences (`prefs.ts`), invites (`invites.ts`), deleting one's own
// account (`accountdelete.ts`), the sessions' labels (`account.ts deviceName`, `applogin.ts sessionDevice` /
// `sessionKind`) and the linked logins (`providers.ts`). The server checks everything again.

/** The user's preferences (`GET /api/me/settings`); `webAudio` is the web's own and kept only to round-trip. */
data class UserPrefs(
    /** `play` or `queue`: what a double-click (double-tap) on a song does while on your own. */
    val doubleClickAlone: String = PLAY,
    val webAudio: String = "auto", // not-ui
    val debug: Boolean = false,
    /** The Appearance, the accent colour, the heart colours and the logo. */
    val appearance: AppearancePrefs = AppearancePrefs.DEFAULT,
) {
    val theme: ThemePref get() = appearance.theme

    /** The preferences as the server writes them (every key, in the server's order). */
    fun toJson(): JsonObject {
        val a = appearance.toJson()
        return JsonObject(
            linkedMapOf<String, JsonElement>(
                KEY_DOUBLE_CLICK to JsonPrimitive(doubleClickAlone),
                KEY_WEB_AUDIO to JsonPrimitive(webAudio),
                KEY_DEBUG to JsonPrimitive(debug),
            ).apply { putAll(a) },
        )
    }

    companion object {
        const val PLAY = "play" // not-ui
        const val QUEUE = "queue" // not-ui
        const val KEY_DOUBLE_CLICK = "doubleClickAlone" // not-ui
        const val KEY_WEB_AUDIO = "webAudio" // not-ui
        const val KEY_DEBUG = "debug" // not-ui

        /** The keys in the server's order (`prefs.ts PREF_KEYS`). */
        val KEYS: List<String> = listOf(
            KEY_DOUBLE_CLICK, KEY_WEB_AUDIO, KEY_DEBUG, AppearancePrefs.KEY_THEME, AppearancePrefs.KEY_ACCENT,
            AppearancePrefs.KEY_HEART_LIKED, AppearancePrefs.KEY_HEART_UNLIKED, AppearancePrefs.KEY_LOGO,
        )

        val DEFAULT = UserPrefs()

        /** The server's answer: anything missing or not understood is the default (`parsePrefs`). */
        fun parse(raw: JsonObject?): UserPrefs {
            val r = raw ?: JsonObject(emptyMap())
            val dc = (r[KEY_DOUBLE_CLICK] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val wa = (r[KEY_WEB_AUDIO] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val debug = (r[KEY_DEBUG] as? JsonPrimitive)?.takeIf { !it.isString }?.content == "true"
            return UserPrefs(
                doubleClickAlone = if (dc == QUEUE) QUEUE else PLAY,
                webAudio = if (wa == "on" || wa == "off") wa else "auto", // not-ui
                debug = debug,
                appearance = AppearancePrefs.parse(r),
            )
        }
    }
}

/** A choice of a select-type preference: its wire value and label. */
data class PrefOption(val value: String, val label: String)

object SettingsRules {
    // ---- Preferences ----

    /** What a double-click does on your own (`DOUBLE_CLICK_OPTIONS`). */
    val DOUBLE_CLICK_OPTIONS = listOf(PrefOption(UserPrefs.PLAY, "Play it now"), PrefOption(UserPrefs.QUEUE, "Add it to the queue"))

    /** The Appearance (`THEME_OPTIONS`). */
    val THEME_OPTIONS = listOf(
        PrefOption(ThemePref.SYSTEM.wire, "Match System"),
        PrefOption(ThemePref.LIGHT.wire, "Light Mode"),
        PrefOption(ThemePref.DARK.wire, "Dark Mode"),
    )

    /** The logo (`LOGO_OPTIONS`). */
    val LOGO_OPTIONS = listOf(PrefOption("default", "Colour logo"), PrefOption("flat", "Flat logo in the accent colour"))

    /** The double-click preference's label: a double-tap on touch screens. */
    fun doubleClickLabel(touch: Boolean): String =
        if (touch) "Double-tap a song while on your own" else "Double-click a song while on your own"

    fun doubleClickHint(touch: Boolean): String =
        if (touch) "In a room, double-tap requests the song." else "In a room, double-click requests the song."

    const val APPEARANCE = "Appearance"
    const val APPEARANCE_HINT = "Light or dark mode. Match System follows your device's setting."
    const val LOGO = "Logo"
    const val LOGO_HINT = "The flat logo is drawn in your accent colour."
    const val DEBUG = "Debug mode"
    const val DEBUG_HINT = "Shows \"Send diagnostics\" in the account menu and here, which sends what the player did to the " +
        "server log (for playback problems)."
    const val SEND_DIAGNOSTICS = "Send diagnostics"
    const val DIAGNOSTICS_SENT = "Diagnostics sent."
    const val SAVING = "Saving…"

    /** Settings → Preferences → This device (play on several devices; its heading is [THIS_DEVICE]). */
    const val DEVICE_NAME = "Name"
    const val DEVICE_HINT = "How this device is called in the list of devices that can play (the devices button next to the " +
        "media controls). Leave it empty for the device's own name."
    const val SAVED = "Saved."

    /**
     * The keys whose values differ between [before] and [after] (every key when [before] is null), colours by value
     * (`changedKeys`).
     */
    fun changedKeys(before: UserPrefs?, after: UserPrefs): List<String> {
        if (before == null) return UserPrefs.KEYS
        val b = before.toJson()
        val a = after.toJson()
        return UserPrefs.KEYS.filter { b[it] != a[it] }
    }

    /** A patch with only the keys of [patch] that change [current]; null when nothing changes (`prefsPatch`). */
    fun prefsPatch(current: UserPrefs, patch: UserPrefs): JsonObject? {
        val keys = changedKeys(current, patch)
        if (keys.isEmpty()) return null
        val p = patch.toJson()
        return JsonObject(linkedMapOf<String, JsonElement>().apply { for (k in keys) put(k, p.getValue(k)) })
    }

    // ---- Account ----

    const val CHANGE_PASSWORD = "Change password"
    const val CURRENT_PASSWORD = "Current password"
    const val NEW_PASSWORD = "New password"
    const val NEW_PASSWORD_AGAIN = "New password again"
    const val PASSWORDS_DIFFER = "The new passwords don't match."
    const val PASSWORD_CHANGED = "Password changed. Your other sessions were logged out."
    const val DISPLAY_NAME = "Display name"
    const val DISPLAY_NAME_MAX = 64
    const val NAME_SAVED = "Saved."
    const val PROFILE_PICTURE = "Profile picture"
    const val CHANGE_PICTURE = "Change picture…"
    const val REMOVE_PICTURE = "Remove picture"
    const val REMOVE_PICTURE_QUESTION = "Remove your profile picture?"
    const val REMOVE = "Remove"
    const val PICTURE_SAVED = "Picture saved."
    const val PICTURE_REMOVED = "Picture removed."
    const val NOT_A_PICTURE = "That file isn't a picture this app can show."
    const val CROP_HINT = "Drag the square to choose the part to show; drag a corner to resize it."
    const val PREVIEW = "Preview"
    const val LINKED_LOGINS = "Linked logins"
    const val NO_LOGINS = "No logins are linked."
    const val LINK_ANOTHER = "Link another login:"
    const val LINK_HINT = "Linking opens in your browser, where you need to be logged in to this server."
    const val DELETE_ACCOUNT = "Delete account"
    const val DELETE_ACCOUNT_BUTTON = "Delete account…"
    const val DELETE_ACCOUNT_HINT = "Deletes your account, the rooms you own, your library and playlists. Media you added stays."
    /**
     * Settings → Account when this device keeps the sign-in in the desktop app's encrypted file
     * ([io.siggi.togethertunes.shared.auth.TokenStorageKind.ENCRYPTED_FILE]; CLAUDE.md "Secrets": noted to the user).
     */
    const val TOKEN_FILE_NOTICE = "Your sign-in is kept in an encrypted file because the system's credential store isn't available."
    const val USERNAME = "Username"
    const val ROLES = "Roles"
    const val SAVE = "Save"
    const val CANCEL = "Cancel"

    /** A linked login's provider, "(disabled)" when it is turned off. */
    fun providerLabel(displayName: String, enabled: Boolean): String = displayName + if (enabled) "" else " (disabled)"

    /** The provider's start URL for linking it to the signed-in account (`providerLinkUrl`). */
    fun providerLinkUrl(startUrl: String): String = startUrl + (if ('?' in startUrl) "&" else "?") + "intent=link"

    // ---- Deleting one's own account (accountdelete.ts) ----

    /** What deleting an account does: [own] for the user's own ("you"), else an admin's ("it"). */
    fun consequences(own: Boolean): String {
        val owns = if (own) "you own" else "it owns"
        val its = if (own) "your" else "its"
        val added = if (own) "you added" else "it added"
        return "The rooms " + owns + " are deleted, and so are " + its + " library, playlists (with Liked Songs)," +
            " history, settings and profile picture. Media " + added + " stays for everyone who has it. Wherever " +
            (if (own) "you are" else "it is") + " credited, \"Deleted user\" is shown instead. This can't be undone."
    }

    /** The self-delete question. */
    fun deleteOwnText(hasPassword: Boolean): String = "Delete your account? " + consequences(true) +
        if (hasPassword) " Enter your password to confirm." else " Type your username to confirm."

    /** Whether [typed] names [username] (case and surrounding whitespace ignored, as the server does). */
    fun usernameMatches(typed: String, username: String): Boolean = typed.trim().lowercase() == username.lowercase()

    /** The self-delete question's check before sending. */
    fun checkOwn(hasPassword: Boolean, typed: String, username: String): String? {
        if (hasPassword) return if (typed.isEmpty()) "Enter your password." else null
        return if (usernameMatches(typed, username)) null else "Type your username exactly."
    }

    /** `DELETE /api/me`'s body. */
    fun ownBody(hasPassword: Boolean, typed: String): JsonObject =
        if (hasPassword) JsonObject(mapOf("password" to JsonPrimitive(typed))) else JsonObject(mapOf("username" to JsonPrimitive(typed.trim())))

    /** What the question says for a refused delete ([code] of the API error), or the server's message. */
    fun deleteError(code: String?, fallback: String): String = when (code) {
        "wrong_password" -> "The password is wrong."
        "confirmation_mismatch" -> "Type your username exactly."
        "last_admin" -> "The last administrator can't be deleted."
        "not_deleted" -> "Only a deleted account can be purged."
        "user_not_found" -> "This user no longer exists."
        "rate_limited" -> "Too many wrong passwords; try again later."
        else -> fallback
    }

    // ---- Sessions ----

    const val SESSIONS_HINT = "Where you are logged in: browsers, apps, and API tokens for scripts."
    const val THIS_DEVICE = "This device"
    const val REVOKE = "Revoke"
    const val LOG_OUT = "Log out"
    const val LOG_OUT_OTHERS = "Log out everywhere else"
    const val NO_SESSIONS = "No sessions."
    const val LOAD_MORE = "Load more"

    /** A short description of a browser session's device from its user agent (`deviceName`). */
    fun deviceName(userAgent: String?): String {
        if (userAgent.isNullOrEmpty()) return "Unknown device"
        val browser = when {
            "Edg/" in userAgent -> "Edge"
            "Firefox/" in userAgent -> "Firefox"
            "Chrome/" in userAgent -> "Chrome"
            "Safari/" in userAgent -> "Safari"
            else -> null
        }
        val os = when {
            "iPhone" in userAgent || "iPad" in userAgent -> "iOS"
            "Android" in userAgent -> "Android"
            "Mac OS X" in userAgent -> "macOS"
            "Windows" in userAgent -> "Windows"
            "Linux" in userAgent -> "Linux"
            else -> null
        }
        if (browser != null && os != null) return "$browser on $os"
        return browser ?: os ?: userAgent.take(60)
    }

    /** The Device column: an app login's device name, else the browser's (`sessionDevice`). */
    fun sessionDevice(s: SessionInfo): String {
        if (s.app) return "App: " + (s.label?.ifEmpty { null } ?: "TogetherTunes app")
        return deviceName(s.userAgent)
    }

    /** The Kind column (`sessionKind`). */
    fun sessionKind(s: SessionInfo): String = when {
        s.app -> "App"
        s.kind == "bearer" -> "Token"
        else -> "Browser"
    }

    // ---- Invites (invites.ts) ----

    const val INVITES_HINT = "An invite lets one person create an account while registration is by invite only. The link is shown " +
        "only once, when you create it; send it however you like."
    const val VALID_FOR = "Valid for"
    const val NOTE = "Note (only you and the admins see it)"
    const val NOTE_PLACEHOLDER = "e.g. who it's for"
    const val CREATE_INVITE = "Create invite"
    const val NO_INVITES = "No invites yet."
    const val INVITE_LINK_TEXT = "The registration link of the new invite. Copy it now: it isn't shown again."
    const val COPY = "Copy"
    const val SHARE = "Share"
    const val COPIED = "Copied."
    const val TOO_MANY_INVITES = "You have too many invites that aren't used yet. Revoke some first."

    /** How long a new invite stays usable: hours and label (the server takes 1 to 720 hours). */
    val EXPIRY_OPTIONS: List<Pair<Int, String>> = listOf(1 to "1 hour", 24 to "1 day", 168 to "7 days", 720 to "30 days")
    const val DEFAULT_EXPIRY_HOURS = 168
    const val MAX_NOTE = 200

    /** The body of `POST /api/invites`, or the problem with the input (`inviteBody`). */
    fun inviteBody(expiresInHours: String, note: String): Result<InviteBody> {
        val hours = expiresInHours.trim().toIntOrNull()
        return inviteBody(hours, note)
    }

    fun inviteBody(expiresInHours: Int?, note: String): Result<InviteBody> {
        if (expiresInHours == null || expiresInHours < 1 || expiresInHours > 720) return Result.failure(IllegalArgumentException("Choose how long the invite lasts."))
        val n = note.trim()
        if ('\n' in n || '\r' in n) return Result.failure(IllegalArgumentException("The note must be one line."))
        if (n.length > MAX_NOTE) return Result.failure(IllegalArgumentException("The note is too long (at most $MAX_NOTE characters)."))
        return Result.success(InviteBody(expiresInHours, n.ifEmpty { null }))
    }

    /** "Not used yet", "Used by Alice", "Revoked", "Expired" (unknown states as they are). */
    fun inviteStatusText(invite: Invite): String {
        if (invite.status == "used" && invite.usedBy != null) return "Used by " + invite.usedBy.name
        return when (invite.status) {
            "pending" -> "Not used yet"
            "used" -> "Used"
            "revoked" -> "Revoked"
            "expired" -> "Expired"
            else -> invite.status
        }
    }

    /** Only a pending invite can be revoked. */
    fun canRevoke(invite: Invite): Boolean = invite.status == "pending"

    /** "Valid until …, for one account." under a new invite's link. */
    fun inviteValidText(expiresAt: Long): String = "Valid until " + dateTimeText(expiresAt) + ", for one account."
}
