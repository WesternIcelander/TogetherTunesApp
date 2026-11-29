package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState

// Where a room timeline is (rooms.md#room-state), ported from the web: `positionAt` (roomclient.ts)
// and `msUntilStart` (listensync.ts).
//
// A playing timeline's anchor may lie in the future: after a skip or a start from idle the server puts
// the new entry's start a moment ahead (up to about 4 s) so the stream plays it from 0:00 too, and after
// an entry ends by itself the room's gap (`gapMs`, at least 2 s with the transition card on) is a start
// in the future as well. Until then the timeline is `playing` with a negative position; clients show
// the new entry as current at once and keep it silent at 0 until the start.

/**
 * Where [t] is at [serverNowMs] (server clock, epoch ms). A playing timeline moves with the clock and
 * is clamped to 0 before its start; paused, idle and unknown states freeze the anchor's position.
 */
fun positionAt(t: Timeline, serverNowMs: Double): Double =
    positionAt(t.state, t.anchorServerMs.toDouble(), t.anchorPositionMs.toDouble(), serverNowMs)

/** [positionAt] on the timeline's parts. */
fun positionAt(state: String, anchorServerMs: Double, anchorPositionMs: Double, serverNowMs: Double): Double {
    if (state == TimelineState.PLAYING) return maxOf(0.0, anchorPositionMs + (serverNowMs - anchorServerMs))
    return anchorPositionMs // paused, idle and unknown states freeze the position
}

/**
 * How long until a playing timeline's entry starts, in ms: 0 once it has started, and for a paused,
 * idle or unknown timeline. Positive during a delayed start (a skip, a start from idle) or a gap
 * between entries: until then the entry is shown as current but kept silent at 0.
 */
fun msUntilStart(t: Timeline, serverNowMs: Double): Double =
    msUntilStart(t.state, t.anchorServerMs.toDouble(), t.anchorPositionMs.toDouble(), serverNowMs)

/** [msUntilStart] on the timeline's parts. */
fun msUntilStart(state: String, anchorServerMs: Double, anchorPositionMs: Double, serverNowMs: Double): Double {
    if (state != TimelineState.PLAYING) return 0.0
    return maxOf(0.0, -(anchorPositionMs + (serverNowMs - anchorServerMs)))
}
