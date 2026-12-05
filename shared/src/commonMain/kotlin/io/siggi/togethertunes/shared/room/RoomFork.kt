package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.withExtrasOff
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry

/** Whether a room open here follows the server ([LIVE]) or plays its read-only fork while the connection is lost. */
enum class RoomLink {
    /** Connected (or connecting for the first time): the server's state. */
    LIVE,

    /** The connection is lost: the read-only fork plays, the room's screens show its state marked as reconnecting. */
    RECONNECTING,

    /** The fork's queue ran out: playback stopped, "Waiting for the connection…". */
    WAITING,
}

/** A song the fork played to its end (queued as an offline play): [startedAtServerMs] on the server clock. */
data class ForkPlay(val itemId: String, val startedAtServerMs: Long, val playedMs: Long)

/**
 * The read-only fork of a room while the connection is lost (PLAN.md A10 "Losing the connection in a room"): a local
 * timeline continuing [last], the room's last known state.
 *
 * - The current entry continues on the last known timeline (paused stays paused).
 * - When it ends, the queue follows in the order last received (Requests, then From Playlist, as the state lists
 *   them), each after the room's gap (`settings.gapMs`, a delayed start as the server's timelines have). Entries
 *   without a complete local copy ([local] false) and entries that aren't ready are skipped (dropped from the
 *   fork's queue). [local] null means "still being looked up": the fork waits for [advance] to be called again.
 * - No autoplay: when nothing local is left the fork has run out ([ranOut]): idle, "Waiting for the connection…".
 * - Nothing can be changed: [state]'s `room.you` allows nothing (no requests, votes, skips or moderation), and it
 *   has no skip votes.
 *
 * A pure state machine on the server clock: the caller calls [advance] with the server's time now (when
 * [nextChangeAt] comes, and when a lookup was answered) and [skipCurrent] when the current entry can't play here.
 * Each returns the songs the fork played to their end (not the one already playing when the connection was lost:
 * the server counted that one for this socket).
 */
class RoomFork(last: RoomState, private val local: (entryId: String, item: RoomItem) -> Boolean?) {
    /** The fork's room state now. */
    var state: RoomState = readOnly(last)
        private set

    /** Entries the fork started, with their start on the server clock (only those count as offline plays). */
    private val started = HashMap<String, Long>()

    /** The current entry ended (or was skipped) at this server time; the next one waits for a lookup. */
    private var endedAt: Double? = null

    /** The queue ran out: nothing more plays until the connection comes back. */
    val ranOut: Boolean get() = state.current == null

    /**
     * When (server clock) the current entry ends and the next one is picked; null while nothing is due by itself
     * (paused, idle, an unknown duration, or waiting for a lookup).
     */
    fun nextChangeAt(): Double? {
        if (endedAt != null) return null
        val cur = state.current ?: return null
        val t = state.timeline
        if (t.state != TimelineState.PLAYING) return null
        val d = cur.item.durationMs ?: return null
        return t.anchorServerMs.toDouble() + (d - t.anchorPositionMs)
    }

    /**
     * Moves the fork on to [serverNowMs]: entries that ended are followed by the next local ones. Entries known to have
     * no local copy leave the fork's queue at once, so it shows (and the player prepares) what will play.
     */
    fun advance(serverNowMs: Double): List<ForkPlay> {
        val plays = step(serverNowMs)
        val kept = state.queue.filter { e -> ready(e.status, e.item.status) && local(e.entryId, e.item) != false }
        if (kept.size != state.queue.size) state = state.copy(queue = kept)
        return plays
    }

    private fun step(serverNowMs: Double): List<ForkPlay> {
        val plays = ArrayList<ForkPlay>()
        while (true) {
            val ended = endedAt ?: run {
                val cur = state.current ?: return plays
                val readyNow = ready(cur.status, cur.item.status)
                val at = if (readyNow) nextChangeAt() ?: return plays else serverNowMs
                if (serverNowMs < at) return plays
                if (readyNow) playedToEnd(cur)?.let { plays += it }
                endedAt = at
                at
            }
            if (!startNext(ended + state.room.settings.gapMs.coerceAtLeast(0))) return plays
        }
    }

    /** The current entry can't be played here (its file failed): the next local one starts now. */
    fun skipCurrent(serverNowMs: Double): List<ForkPlay> {
        if (state.current == null) return emptyList()
        if (endedAt == null) endedAt = serverNowMs
        return advance(serverNowMs)
    }

    /** Starts the next local entry at [startAt]; false while a lookup is pending (or when it ran out). */
    private fun startNext(startAt: Double): Boolean {
        val queue = state.queue.toMutableList()
        while (queue.isNotEmpty()) {
            val e = queue.first()
            val playable = ready(e.status, e.item.status)
            val here = if (playable) local(e.entryId, e.item) else false
            when (here) {
                null -> {
                    // Still being looked up: the entries skipped so far stay skipped.
                    state = state.copy(queue = queue)
                    return false
                }
                false -> queue.removeAt(0)
                true -> {
                    queue.removeAt(0)
                    begin(e, queue, startAt)
                    return true
                }
            }
        }
        endedAt = null
        state = state.copy(
            current = null,
            queue = emptyList(),
            timeline = Timeline(TimelineState.IDLE, null, startAt.toLong(), 0),
        )
        return false
    }

    private fun begin(e: WaitingEntry, rest: List<WaitingEntry>, startAt: Double) {
        val start = startAt.toLong()
        started[e.entryId] = start
        endedAt = null
        state = state.copy(
            current = CurrentEntry(
                entryId = e.entryId,
                status = e.status,
                item = e.item,
                addedBy = e.addedBy,
                addedAt = e.addedAt,
                section = e.section,
                audioOnly = e.audioOnly,
            ),
            queue = rest,
            timeline = Timeline(TimelineState.PLAYING, e.entryId, start, 0),
        )
    }

    /** The play of [cur] when the fork started it, and [cur] into the fork's history. */
    private fun playedToEnd(cur: CurrentEntry): ForkPlay? {
        val start = started[cur.entryId]
        state = state.copy(
            history = (listOf(RoomHistoryEntry(cur.entryId, "played", cur.item, cur.addedBy, playedAt = start ?: state.timeline.anchorServerMs)) + state.history)
                .take(HISTORY_SIZE),
        )
        val d = cur.item.durationMs ?: return null
        return if (start != null) ForkPlay(cur.item.id, start, d) else null
    }

    private fun ready(status: String, itemStatus: String?): Boolean =
        status == EntryStatus.READY && (itemStatus == null || itemStatus == EntryStatus.READY)

    companion object {
        /** The room state's history holds the last 20. */
        const val HISTORY_SIZE = 20

        /** [s] with nothing allowed (the fork is read-only) and no skip votes. */
        fun readOnly(s: RoomState): RoomState = s.copy(
            room = s.room.copy(
                you = s.room.you.copy(
                    canVote = false,
                    canRequest = false,
                    canRequestLibrary = false,
                    canUpload = false,
                    canSkip = false,
                    canModerate = false,
                    canResumeAutoplay = false,
                ).withExtrasOff(),
            ),
            skipVotes = null,
        )
    }
}
