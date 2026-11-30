package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.Me
import kotlinx.serialization.Serializable

// The room list's rules without UI (port of the web's `roomlist.ts`, with its test cases in
// RoomListRulesTest): labels, the create request's body, client-side slug hints, and which form field a
// create error belongs to. The server enforces every rule.
object RoomListRules {
    val VISIBILITY_LABELS: Map<String, String> = linkedMapOf(
        "public" to "Public",
        "unlisted" to "Unlisted",
        "private" to "Private",
    )

    val CONTROL_MODE_LABELS: Map<String, String> = linkedMapOf(
        "owner" to "Request and approve",
        "request" to "Request without approval",
        "vote" to "Vote",
        "open" to "Open (anyone can edit the queue)",
    )

    val ROLE_LABELS: Map<String, String> = linkedMapOf(
        "owner" to "Owner",
        "moderator" to "Moderator",
        "member" to "Member",
    )

    /** The create form's visibility choices, as the web's select shows them (value to label). */
    val VISIBILITY_CHOICES: List<Pair<String, String>> = listOf(
        "public" to "Public (listed here)",
        "unlisted" to "Unlisted (anyone with the link)",
        "private" to "Private (invited users only, no guests)",
    )

    /** The create form's control choices (value to label). */
    val CONTROL_MODE_CHOICES: List<Pair<String, String>> = CONTROL_MODE_LABELS.toList()

    /** The create form's defaults (the web's selected options). */
    const val DEFAULT_VISIBILITY = "unlisted"
    const val DEFAULT_CONTROL_MODE = "vote"

    const val SLUG_MIN = 3
    const val SLUG_MAX = 40
    const val NAME_MAX_LENGTH = 100

    fun visibilityLabel(v: String): String = VISIBILITY_LABELS[v] ?: v

    fun controlModeLabel(m: String): String = CONTROL_MODE_LABELS[m] ?: m

    /** The caller's role in the room, or "" when they have none (e.g. a public room they just visit). */
    fun roleLabel(role: String?): String = if (role == null) "" else ROLE_LABELS[role] ?: role

    private val SLUG = Regex("^[a-z0-9][a-z0-9-]*[a-z0-9]$")
    private val UUID_SHAPE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** The slug as the server reads it: trimmed and lower-cased. */
    fun normalizeSlug(raw: String): String = raw.trim().lowercase()

    /**
     * Why the server would refuse this slug (`invalid_slug`), or null if it looks fine (it may still be taken).
     * An empty slug is fine: the server derives one from the name.
     */
    fun slugProblem(raw: String): String? {
        val s = normalizeSlug(raw)
        if (s.isEmpty()) return null
        if (s.length < SLUG_MIN || s.length > SLUG_MAX) return "$SLUG_MIN–$SLUG_MAX characters"
        if (!SLUG.matches(s)) return "Only a–z, 0–9 and -, starting and ending with a letter or digit"
        if (UUID_SHAPE.matches(s)) return "Can't look like a room id"
        return null
    }

    /**
     * The `POST /api/rooms` body: the name trimmed, the slug left out when blank (derived by the server). The
     * app never sends `moveAloneSession`: its alone state is local and moves in through the room's messages
     * ([io.siggi.togethertunes.shared.alone.RoomSwitcher.newRoom]).
     */
    fun createBody(name: String, slug: String, visibility: String, controlMode: String): CreateRoomBody =
        CreateRoomBody(name.trim(), normalizeSlug(slug).ifEmpty { null }, visibility, controlMode)

    /** The form field an error code from `POST /api/rooms` is about, or null for a form-wide error. */
    fun fieldForError(code: String): CreateRoomField? = when (code) {
        "invalid_name", "name_too_long" -> CreateRoomField.NAME
        "invalid_slug", "slug_taken" -> CreateRoomField.SLUG
        "invalid_visibility" -> CreateRoomField.VISIBILITY
        "invalid_control_mode" -> CreateRoomField.CONTROL_MODE
        else -> null
    }

    /** Whether the caller may create rooms (`rooms.create` in `GET /api/me`); guests and anonymous never. */
    fun canCreateRooms(me: Me?): Boolean =
        me != null && me.kind == "user" && "rooms.create" in me.permissions

    /** The room list's empty line (the web frame's Rooms tab). */
    fun emptyText(query: String): String = if (query.isBlank()) NO_ROOMS_YET else NO_ROOM_MATCHES

    const val NO_ROOMS_YET = "No rooms yet."
    const val NO_ROOM_MATCHES = "No room matches."
}

/** The fields of the New Room form. */
enum class CreateRoomField { NAME, SLUG, VISIBILITY, CONTROL_MODE }

/** `POST /api/rooms`'s body (no `slug`: derived from the name). */
@Serializable
data class CreateRoomBody(
    val name: String,
    val slug: String? = null,
    val visibility: String,
    val controlMode: String,
)
