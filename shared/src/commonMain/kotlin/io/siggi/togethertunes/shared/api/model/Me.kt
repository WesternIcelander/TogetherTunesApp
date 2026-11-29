package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * `GET /api/me` for a signed-in user, also the `user` of the app login's token response
 * (`POST /api/oauth/token`; the server builds both with the same code). The apps are signed in only
 * (CLAUDE.md), so only the user form is modelled; [kind] tells a guest or anonymous answer apart.
 */
@Serializable
data class Me(
    /** `user` here; `guest` or `anonymous` for the web's other forms. */
    val kind: String = "",
    val id: String = "",
    val username: String = "",
    val displayName: String = "",
    val roles: List<String> = emptyList(),
    /** A temporary password: the user has to choose a new one before doing anything else. */
    val mustChangePassword: Boolean = false,
    /** The display name, as in [Actor]. */
    val name: String = "",
    val isGuest: Boolean = false,
    /** Whether the account has a local password. */
    val hasPassword: Boolean = false,
    /** The profile picture (`/avatars/{userId}.jpg?v=…`, relative), when there is one. */
    val avatarUrl: String? = null,
    /** The effective permissions' wire names (`room.create`, `library.manage`, …). */
    val permissions: List<String> = emptyList(),
    /** The library's offline sync version (`apps.md#offline-sync`). */
    val libraryVersion: Long? = null,
)
