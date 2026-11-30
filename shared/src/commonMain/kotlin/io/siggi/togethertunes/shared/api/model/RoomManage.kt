package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/** A room member as `GET /api/rooms/{id}/members` lists them (owner first, then moderators, members, banned). */
@Serializable
data class RoomMember(
    val user: Actor,
    /** `owner`, `moderator`, `member` or `banned` ([RoomRole]). */
    val role: String = RoomRole.MEMBER,
    val joinedAt: Long = 0,
)

/**
 * An active ban or timeout (`GET /api/rooms/{id}/bans`): users and guests, newest first. [ip] (a guest's last IP
 * address) only ever arrives for viewers with `ip.view`.
 */
@Serializable
data class RoomBan(
    val person: Actor,
    /** `ban` or `timeout`. */
    val kind: String = "ban",
    /** When a timeout ends (epoch ms). */
    val until: Long? = null,
    val at: Long = 0,
    /** The person's IP address is covered too. */
    val addressCovered: Boolean = false,
    /** Guests: `cookie` or `ip`. */
    val identifiedBy: String? = null,
    val ip: String? = null,
)
