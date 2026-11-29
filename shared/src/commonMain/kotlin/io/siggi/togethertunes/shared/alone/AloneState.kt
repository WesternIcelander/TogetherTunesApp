package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.room.positionAt
import kotlinx.serialization.Serializable

// The data of local alone mode (CLAUDE.md "Alone mode is local"): what the device plays on its own,
// saved locally so it survives restarts.

/** How an entry got into the local queue (`queue_entries.via` on the server). */
object AloneVia {
    /** Added by hand (Add to Queue, double-tap, Play now). */
    const val LIBRARY = "library"

    /** Add All of a playlist. */
    const val PLAYLIST = "playlist"

    /** Local autoplay ("From Playlist"). */
    const val AUTOPLAY = "autoplay"

    /** Copied from a room (fork on leaving). */
    const val ROOM = "room"
}

/** An entry of the local queue, or the current one. */
@Serializable
data class AloneEntry(
    /** A UUIDv7 of the device's. */
    val entryId: String,
    val item: RoomItem,
    /** [QueueSection]: manually added, or autoplay's "From Playlist". */
    val section: String = QueueSection.MANUAL,
    /** Epoch ms. */
    val addedAt: Long = 0,
    /** [AloneVia]. An autoplay-section entry whose via isn't `autoplay` was moved there by hand: autoplay never removes it. */
    val via: String = AloneVia.LIBRARY,
    /** When it last started playing (epoch ms); 0 before. */
    val startedAt: Long = 0,
) {
    val autoplayAdded: Boolean get() = via == AloneVia.AUTOPLAY
}

/** An entry of the local short history (latest first): how it ended. */
@Serializable
data class AloneHistoryEntry(
    val entry: AloneEntry,
    /** `played` (it ended) or `skipped`. */
    val state: String,
)

object AloneEnded {
    const val PLAYED = "played"
    const val SKIPPED = "skipped"
}

/**
 * A play of an entry while it's current (for `POST /api/me/plays` once it ends): its own UUIDv7 [id],
 * when it started ([playedAt], epoch ms) and how long it has played so far ([playedMs], the time the
 * local timeline played). [source] is decided when it starts: `app` online, `offline` without a connection.
 */
@Serializable
data class OpenPlay(
    val id: String,
    val itemId: String,
    val playedAt: Long,
    val source: String,
    val playedMs: Long = 0,
)

/** A play of the device's own (the local play history, latest first; Recents offline). */
@Serializable
data class LocalPlay(
    val id: String,
    val playedAt: Long,
    val playedMs: Long,
    val item: RoomItem,
    val source: String,
)

/**
 * What local alone mode plays, as saved: the current entry and the local timeline (on the session's
 * clock), the queue's two sections in play order, the short history and the open play. [savedAt] is
 * the session clock when it was saved, so a restart resumes at the position it had then.
 */
@Serializable
data class AloneSnapshot(
    val current: AloneEntry? = null,
    val timeline: Timeline = IDLE_TIMELINE,
    val manual: List<AloneEntry> = emptyList(),
    val autoplay: List<AloneEntry> = emptyList(),
    val history: List<AloneHistoryEntry> = emptyList(),
    val play: OpenPlay? = null,
    val savedAt: Double = 0.0,
)

internal val IDLE_TIMELINE = Timeline(TimelineState.IDLE)

/**
 * What moves between local alone mode and a room (the server's `AloneSessions.Snapshot`): the current
 * item (or null), its position, whether it was playing, and the waiting items in play order (the
 * manually added section only: autoplay entries belong to their own selections).
 */
data class AloneCopy(
    val current: RoomItem?,
    val positionMs: Long,
    val playing: Boolean,
    val queue: List<RoomItem>,
) {
    val isEmpty: Boolean get() = current == null && queue.isEmpty()

    companion object {
        val EMPTY = AloneCopy(null, 0, false, emptyList())

        /**
         * What a fork takes from a room's state at [serverNowMs] (server clock): its current item at its
         * position (clamped to the item), whether the room plays, and the manually added section.
         */
        fun ofRoom(
            current: CurrentEntry?,
            timeline: Timeline,
            queue: List<WaitingEntry>,
            serverNowMs: Double,
        ): AloneCopy {
            val position = if (current == null) {
                0L
            } else {
                val p = maxOf(0.0, positionAt(timeline, serverNowMs)).toLong()
                val d = current.item.durationMs
                if (d != null && d >= 0) minOf(p, d) else p
            }
            return AloneCopy(
                current = current?.item,
                positionMs = position,
                playing = current != null && timeline.state == TimelineState.PLAYING,
                queue = queue.filter { it.section != QueueSection.AUTOPLAY }.map { it.item },
            )
        }
    }
}
