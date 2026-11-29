package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * `GET /api/rooms/{id}/history`: a page of the room's history, newest first, plus the room's
 * `noRepeatWindow`.
 */
@Serializable
data class RoomHistoryPage(
    val items: List<RoomHistoryRow> = emptyList(),
    val nextCursor: String? = null,
    val noRepeatWindow: Int = 0,
)

/** A row of a room's history. */
@Serializable
data class RoomHistoryRow(
    val entryId: String,
    /** `played` or `skipped`. */
    val state: String,
    val playedAt: Long,
    /** As in the library; a purged one shows `status: "purged"`. */
    val item: ItemSummary,
    /** With the display name it had when the entry was added. */
    val addedBy: Actor? = null,
    /** `library`, `upload`, `youtube`, `playlist`, `history` or `autoplay`; absent for older entries. */
    val via: String? = null,
    /** Signed-in users only. */
    val inYourLibrary: Boolean? = null,
    /** Started playing within the room's last `noRepeatWindow` entries. */
    val recentlyPlayed: Boolean = false,
)

/** `GET /api/me/history`: an entry of the user's own play history (`{id, playedAt, item, room?, source}`). */
@Serializable
data class PlayHistoryEntry(
    val id: String,
    val playedAt: Long,
    val item: ItemSummary,
    /** Absent for the alone room and reported plays. */
    val room: PlayHistoryRoom? = null,
    /** [PlaySource]. */
    val source: String = "",
)

/** The room a play happened in; [id] is absent once the room is deleted. */
@Serializable
data class PlayHistoryRoom(
    val id: String? = null,
    val name: String = "",
)

object PlaySource {
    const val ROOM = "room"
    /** The server's alone room. */
    const val ALONE = "alone"
    /** Reported by an app without a connection. */
    const val OFFLINE = "offline"
    /** Reported by an app's local alone mode, online. */
    const val APP = "app"
}
