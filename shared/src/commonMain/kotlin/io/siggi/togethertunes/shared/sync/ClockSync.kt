package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.time.Cancellable
import io.siggi.togethertunes.shared.time.MonotonicClock
import io.siggi.togethertunes.shared.time.Scheduler
import io.siggi.togethertunes.shared.time.wallClockMs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.max

// Port of web/src/clocksync.ts (docs/rooms.md#clock-sync-web-and-app): estimates
// offset = serverClock − clientClock over the room WebSocket, so the app knows the server's time to
// within a few milliseconds.
//
// A round sends 8 `{type:"time", t0}` messages one after the other (the next one when the reply
// arrives, or after a 2 s timeout) and keeps the sample with the lowest round-trip time. A round runs
// on every (re)connect ([ClockSync.start]), then every 30 s, and when the app comes to the foreground
// ([ClockSync.syncNow], [syncOnForeground]). The rounds' best samples are smoothed with an EMA
// (α 0.3); a round whose best RTT is above 2× the lowest RTT of the last 10 rounds is an outlier and
// ignored, and a sample more than 1 s from the estimate replaces it (the client's clock stepped).

/** One exchange's result. */
data class ClockSample(
    /** Round-trip time in ms. */
    val rtt: Double,
    /** serverClock − clientClock in ms, assuming the reply took half the round trip. */
    val offset: Double,
)

/** One exchange's sample: [t0] sent, [ts] the server's clock, [t1] when the reply arrived. */
fun clockSample(t0: Double, ts: Double, t1: Double): ClockSample = ClockSample(rtt = t1 - t0, offset = ts - (t0 + t1) / 2)

/** The web's `ClockSyncOptions`, with the same defaults. */
data class ClockSyncOptions(
    /** Exchanges per round. */
    val exchanges: Int = 8,
    /** Time between the starts of two rounds, ms. */
    val intervalMs: Double = 30_000.0,
    /** How long to wait for a reply before sending the next exchange, ms. */
    val replyTimeoutMs: Double = 2_000.0,
    /** EMA weight of a new round's sample. */
    val alpha: Double = 0.3,
    /**
     * The lowest RTT is taken over this many recent rounds (about 5 minutes), so a network that got
     * slower for good stops being filtered out after a while.
     */
    val rttWindow: Int = 10,
    /** RTTs within this many ms of the minimum always pass the outlier filter (sub-millisecond LAN jitter). */
    val rttSlackMs: Double = 5.0,
    /**
     * A sample this far (ms) from the smoothed offset replaces it instead of being averaged in: the
     * client's clock stepped (e.g. the device slept), and easing towards it would take minutes.
     */
    val stepMs: Double = 1_000.0,
)

/** The current estimate, for the sync engine and the debug overlay. */
data class ClockEstimate(val offsetMs: Double, val rttMs: Double)

/** [ClockSync]'s state, for diagnostics (the web's `state()`). */
data class ClockSyncState(
    val offsetMs: Double?,
    val rttMs: Double?,
    val running: Boolean,
    val roundInProgress: Boolean,
    val recentRttsMs: List<Double>,
    val clientNowMs: Double,
    val wallClockMs: Double,
    val serverNowMs: Double,
)

/**
 * Clock sync for one room connection.
 *
 * [send] sends `{type:"time", t0}` and says whether the socket took it; the connection passes each
 * `{type:"time", t0, ts}` reply to [reply] with the client clock's time it arrived. [now] is the
 * client clock ([MonotonicClock] by default), [scheduler] the timers.
 *
 * Not thread-safe: [start], [stop], [syncNow], [reply] and the [scheduler]'s actions must run on one
 * thread or a dispatcher that runs one thing at a time (the room connection's). [serverNow],
 * [offsetMs], [rttMs] and [estimate] may be read from anywhere.
 */
class ClockSync(
    private val send: (t0: Double) -> Boolean,
    private val scheduler: Scheduler,
    private val options: ClockSyncOptions = ClockSyncOptions(),
    private val now: () -> Double = MonotonicClock::nowMs,
    private val wallClock: () -> Double = ::wallClockMs,
) {
    private class Round {
        var sent = 0
        var pendingT0: Double? = null
        var timer: Cancellable? = null
        var best: ClockSample? = null
    }

    /** The smoothed offset in ms (serverClock − clientClock), null until the first round. */
    @Volatile
    var offsetMs: Double? = null
        private set

    /** The best RTT of the last accepted round, in ms. */
    @Volatile
    var rttMs: Double? = null
        private set

    private val _estimate = MutableStateFlow<ClockEstimate?>(null)

    /** The estimate after every accepted round (null until the first). */
    val estimate: StateFlow<ClockEstimate?> = _estimate.asStateFlow()

    /** Called after every accepted round with the offset and RTT. */
    var onUpdate: ((offsetMs: Double, rttMs: Double) -> Unit)? = null

    private var round: Round? = null
    private var nextRound: Cancellable? = null
    private var running = false

    /** The interval timer fired while a round was still going (very slow replies): start after it. */
    private var scheduleAfterRound = false

    /** Best RTT of each recent round (accepted or not), newest last. */
    private val recentRtts = ArrayDeque<Double>()

    /** The server's clock as estimated now, in epoch ms (the wall clock until the first round). */
    fun serverNow(): Double {
        val offset = offsetMs
        return if (offset != null) now() + offset else wallClock()
    }

    /** The estimate and its history, for diagnostics. */
    fun state(): ClockSyncState = ClockSyncState(
        offsetMs = offsetMs,
        rttMs = rttMs,
        running = running,
        roundInProgress = round != null,
        recentRttsMs = recentRtts.toList(),
        clientNowMs = now(),
        wallClockMs = wallClock(),
        serverNowMs = serverNow(),
    )

    /** Starts a round now and one every interval after it (call when the socket is connected). */
    fun start() {
        stop()
        running = true
        startRound()
    }

    /** Stops measuring (call when the socket is lost); the offset is kept. */
    fun stop() {
        running = false
        scheduleAfterRound = false
        nextRound?.cancel()
        nextRound = null
        round?.timer?.cancel()
        round = null
    }

    /**
     * Measures again now, unless stopped or a round is already running (call when the app comes to
     * the foreground: the device may have slept and its clock stepped).
     */
    fun syncNow() {
        if (running && round == null) start()
    }

    /** A `{type:"time", t0, ts}` reply that arrived at [t1] (client clock). */
    fun reply(t0: Double, ts: Double, t1: Double) {
        val r = round
        if (r == null || r.pendingT0 != t0) return // a late reply to a timed-out exchange
        r.timer?.cancel()
        r.timer = null
        r.pendingT0 = null
        val s = clockSample(t0, ts, t1)
        val best = r.best
        if (s.rtt >= 0 && s.offset.isFinite() && (best == null || s.rtt < best.rtt)) r.best = s
        exchange(r)
    }

    private fun startRound() {
        if (!running) return
        nextRound = scheduler.schedule(options.intervalMs) {
            nextRound = null
            if (round == null) startRound() else scheduleAfterRound = true
        }
        val r = Round()
        round = r
        exchange(r)
    }

    private fun exchange(r: Round) {
        if (round !== r) return
        if (r.sent >= options.exchanges) {
            finish(r)
            return
        }
        val t0 = now()
        r.sent++
        if (!send(t0)) {
            // Not connected: the round ends here; the next connect starts a new one.
            finish(r)
            return
        }
        r.pendingT0 = t0
        r.timer = scheduler.schedule(options.replyTimeoutMs) {
            r.timer = null
            r.pendingT0 = null
            exchange(r)
        }
    }

    private fun finish(r: Round) {
        if (round !== r) return
        round = null
        r.best?.let { apply(it) }
        if (scheduleAfterRound) {
            scheduleAfterRound = false
            startRound()
        }
    }

    /** Adds a round's best sample: outlier filter, then EMA (or a step). */
    private fun apply(s: ClockSample) {
        recentRtts.addLast(s.rtt)
        while (recentRtts.size > options.rttWindow) recentRtts.removeFirst()
        val minRtt = recentRtts.min()
        val current = offsetMs
        if (current != null && s.rtt > max(2 * minRtt, minRtt + options.rttSlackMs)) {
            SyncLog.log { "clock sample rejected offset=${f1(s.offset)} rtt=${f1(s.rtt)} minRtt=${f1(minRtt)} kept=${f1(current)}" }
            return
        }
        val step = current == null || abs(s.offset - current) > options.stepMs
        val offset = if (step) s.offset else current!! + options.alpha * (s.offset - current)
        SyncLog.log {
            "clock offset ${f1(current)} -> ${f1(offset)} (${if (step) "step" else "ema"}) sample=${f1(s.offset)} rtt=${f1(s.rtt)}"
        }
        offsetMs = offset
        rttMs = s.rtt
        _estimate.value = ClockEstimate(offset, s.rtt)
        onUpdate?.invoke(offset, s.rtt)
    }
}

/**
 * Measures again each time [foreground] turns true after being false (the app came back to the
 * foreground). Suspends until [foreground] completes; collect it in the connection's scope.
 */
suspend fun ClockSync.syncOnForeground(foreground: Flow<Boolean>) {
    var last: Boolean? = null
    foreground.collect { fg ->
        if (fg && last == false) syncNow()
        last = fg
    }
}
