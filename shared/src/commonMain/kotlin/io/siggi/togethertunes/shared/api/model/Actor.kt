package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * A user or guest as responses and room messages show them (`api.md`: `{kind, id, name, isGuest}`).
 * Nothing else about a person (no IP, no ban flag) is ever in this form.
 */
@Serializable
data class Actor(
    /** [ActorKind.USER] or [ActorKind.GUEST]. */
    val kind: String,
    val id: String,
    /** A user's display name or a guest's name ("Deleted user" for a deleted account). */
    val name: String,
    /** Drives the guest badge. */
    val isGuest: Boolean = false,
    /** The profile picture (`/avatars/{userId}.jpg?v=…`, relative), users who have one. */
    val avatarUrl: String? = null,
    /** A deleted account: no picture, and the UI doesn't link it. */
    val deleted: Boolean = false,
)

object ActorKind {
    const val USER = "user"
    const val GUEST = "guest"
}
