package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.PlannedNext
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import kotlin.math.abs
import kotlin.math.pow

// The sync loop's decisions, ported from the web's `listensync.ts` (rooms.md#listen-mode) with the
// same constants: what to do about a given drift (a rate nudge, or in seek mode only seeks), how far
// ahead a seek aims (SeekLead, learnt from where seeks settled: SeekLanding), the end guard, and when
// to preload the next entry. No player and no clock here; SyncEngine drives them.
//
// `chooseSource`, `SeekGuard` (an original given up after repeated hard seeks) and `SwitchGate` (the
// audio-only crossfade) are in SourceChoice.kt; their constants are here, so the port's constant table
// matches the web's. `syncModeFor` (browser feature detection) has no counterpart: the apps use rate
// mode, with seek mode behind a flag.

/** Drift (ms) above which the player is moved to the target position (hard seek). */
const val HARD_SEEK_MS = 750.0

/** Drift (ms) at or below which the player plays at normal speed (rate mode starts a nudge above it). */
const val STEADY_MS = 40.0

/**
 * Rate mode: a nudge plays at 1 ± [RATE_STEP] (± [RATE_STEP_FAST] when the drift was above
 * [RATE_FAST_ABOVE_MS] when it began) and keeps that rate until the drift is within [RATE_STOP_MS] or
 * changed sign. So a correction changes the rate twice, not on every tick.
 */
const val RATE_STEP = 0.03
const val RATE_STEP_FAST = 0.05
const val RATE_FAST_ABOVE_MS = 300.0
const val RATE_STOP_MS = 10.0

/**
 * Seek mode (behind a flag in the apps): the rate stays 1 and a drift above [SEEK_MODE_MS] is
 * corrected with a (latency-compensated) seek, at most once per cooldown; once a seek has landed inside
 * the band, the band widens to [SEEK_MODE_CONVERGED_MS]. The cooldown starts at [SEEK_MODE_COOLDOWN_MS]
 * and doubles (up to [SEEK_MODE_MAX_COOLDOWN_MS]) only while seeks scatter (see the web's listensync.ts).
 */
const val SEEK_MODE_MS = 60.0
const val SEEK_MODE_CONVERGED_MS = 80.0
const val SEEK_MODE_COOLDOWN_MS = 2500.0
const val SEEK_MODE_MAX_COOLDOWN_MS = 8000.0
const val SEEK_SCATTER_MS = 100.0

/** How many recent seek delays the scatter check looks at. */
const val SEEK_SCATTER_SAMPLES = 3

/**
 * A seek that settled more than [RESEEK_MS] off is followed at once by another one aimed with the
 * corrected lead; at most [MAX_RESEEKS] in a row.
 */
const val RESEEK_MS = 150.0
const val MAX_RESEEKS = 2

/** Seek lead: limits (ms) and the largest landing error that still counts as a measurement. */
const val MIN_LEAD_MS = -200.0
const val MAX_LEAD_MS = 2000.0
const val MAX_LANDING_SAMPLE_MS = 1500.0

/**
 * Where a seek landed is judged on the *settled* drift: samples from [SETTLE_FROM_MS] after the seek
 * landed, at least [SETTLE_SPACING_MS] apart; once the last [SETTLE_SAMPLES] lie within
 * [SETTLE_SPREAD_MS] the landing is their median ("stable"), and by [SETTLE_MAX_MS] it is the median
 * anyway ("not stable").
 */
const val SETTLE_FROM_MS = 800.0
const val SETTLE_SPACING_MS = 200.0
const val SETTLE_SAMPLES = 3
const val SETTLE_SPREAD_MS = 20.0
const val SETTLE_MAX_MS = 3000.0

/** A seek's landing is measured only if it landed within this long (ms); later, the delay wasn't the seek's. */
const val LANDING_MAX_AGE_MS = 4000.0

/**
 * The end of an item (ms): within this long of the end the loop makes no seeks and starts nothing, and
 * lets the player play out, so the next entry starts on time.
 */
const val END_GUARD_MS = 1000.0

/** The next entry is preloaded this long (ms) before the current one ends. */
const val PRELOAD_BEFORE_END_MS = 10_000.0

/** An original that needs a third hard seek within [FALLBACK_WINDOW_MS] of two others is given up ([SeekGuard]). */
const val FALLBACK_SEEKS = 2
const val FALLBACK_WINDOW_MS = 10_000.0

/** Video ↔ audio-only switch ([SwitchGate]): steady ticks, their spacing, the timeout and the crossfade. */
const val SWITCH_STEADY_TICKS = 3
const val SWITCH_TICK_SPACING_MS = 200.0
const val SWITCH_TIMEOUT_MS = 3000.0
const val CROSSFADE_MS = 150.0

/** The highest gain (dB) a player that can't amplify can apply (the web's direct path). */
const val DIRECT_MAX_GAIN_DB = 0.0

/** Every constant of the web's listensync.ts, by its name there (for the trace comparison and debug screens). */
val LISTEN_SYNC_CONSTANTS: Map<String, Number> = mapOf(
    "CROSSFADE_MS" to CROSSFADE_MS, "DIRECT_MAX_GAIN_DB" to DIRECT_MAX_GAIN_DB, "END_GUARD_MS" to END_GUARD_MS,
    "FALLBACK_SEEKS" to FALLBACK_SEEKS, "FALLBACK_WINDOW_MS" to FALLBACK_WINDOW_MS, "HARD_SEEK_MS" to HARD_SEEK_MS,
    "LANDING_MAX_AGE_MS" to LANDING_MAX_AGE_MS, "MAX_LANDING_SAMPLE_MS" to MAX_LANDING_SAMPLE_MS,
    "MAX_LEAD_MS" to MAX_LEAD_MS, "MAX_RESEEKS" to MAX_RESEEKS, "MIN_LEAD_MS" to MIN_LEAD_MS,
    "PRELOAD_BEFORE_END_MS" to PRELOAD_BEFORE_END_MS, "RATE_FAST_ABOVE_MS" to RATE_FAST_ABOVE_MS,
    "RATE_STEP" to RATE_STEP, "RATE_STEP_FAST" to RATE_STEP_FAST, "RATE_STOP_MS" to RATE_STOP_MS,
    "RESEEK_MS" to RESEEK_MS, "SEEK_MODE_CONVERGED_MS" to SEEK_MODE_CONVERGED_MS,
    "SEEK_MODE_COOLDOWN_MS" to SEEK_MODE_COOLDOWN_MS, "SEEK_MODE_MAX_COOLDOWN_MS" to SEEK_MODE_MAX_COOLDOWN_MS,
    "SEEK_MODE_MS" to SEEK_MODE_MS, "SEEK_SCATTER_MS" to SEEK_SCATTER_MS, "SEEK_SCATTER_SAMPLES" to SEEK_SCATTER_SAMPLES,
    "SETTLE_FROM_MS" to SETTLE_FROM_MS, "SETTLE_MAX_MS" to SETTLE_MAX_MS, "SETTLE_SAMPLES" to SETTLE_SAMPLES,
    "SETTLE_SPACING_MS" to SETTLE_SPACING_MS, "SETTLE_SPREAD_MS" to SETTLE_SPREAD_MS, "STEADY_MS" to STEADY_MS,
    "SWITCH_STEADY_TICKS" to SWITCH_STEADY_TICKS, "SWITCH_TICK_SPACING_MS" to SWITCH_TICK_SPACING_MS,
    "SWITCH_TIMEOUT_MS" to SWITCH_TIMEOUT_MS,
)

/** How the sync loop corrects small drift: by nudging the rate (the apps' default), or only by seeking. */
enum class SyncMode { RATE, SEEK }

/** What the sync loop should do on this tick. */
sealed class SyncAction {
    /** Move the player to the target (plus its lead). */
    data object Seek : SyncAction()

    /** Play at [rate] (1: normal). */
    data class Rate(val rate: Double) : SyncAction()
}

/**
 * What the engine knows about a settled landing, besides the drift itself.
 *
 * @property stable whether the drift had come to rest (false: the median after [SETTLE_MAX_MS])
 * @property delayMs the seek's delay (lead used − settled drift) when it is a measurement of this
 *     player's seek latency (a seek within the buffered data); null for other seeks
 * @property reseek whether a landing more than [RESEEK_MS] off asks for another seek at once (false for a
 *     scheduled start, which is exact by itself: a miss is corrected by the rate instead of another gap)
 */
data class LandingInfo(val stable: Boolean = true, val delayMs: Double? = null, val reseek: Boolean = true)

/**
 * Decides, per player, what the sync loop does about the drift (player position − target) on a tick
 * where the player is playing with data: a hard seek above 750 ms in both modes; below that, rate mode
 * nudges with a few fixed rates and hysteresis, seek mode seeks above 60 ms (80 ms once a seek landed in
 * the band) with a cooldown. [reset] on every (re)load and re-anchor.
 */
class DriftController(val mode: SyncMode = SyncMode.RATE) {
    /** The rate the controller wants now. */
    var rate: Double = 1.0
        private set

    /** The current seek-mode cooldown (ms). */
    var cooldownMs: Double = SEEK_MODE_COOLDOWN_MS
        private set

    /** Whether the last seek settled inside the band (seek mode then tolerates [SEEK_MODE_CONVERGED_MS]). */
    var converged: Boolean = false
        private set

    private var lastSeekAt = Double.NEGATIVE_INFINITY
    private var reseek = false
    private var reseeks = 0

    /** Recent seek delays (ms), for the scatter check; kept across reset(): they are the player's. */
    private val delays = ArrayDeque<Double>()

    /** The drift (ms) above which seek mode corrects now. */
    val seekBandMs: Double get() = if (converged) SEEK_MODE_CONVERGED_MS else SEEK_MODE_MS

    fun reset() {
        rate = 1.0
        lastSeekAt = Double.NEGATIVE_INFINITY
        cooldownMs = SEEK_MODE_COOLDOWN_MS
        reseek = false
        reseeks = 0
        converged = false
    }

    /**
     * What to do about [driftMs] at [now]. [rateStepMs]: the jump in the player's position that each rate change
     * causes ([RateStep]; 0, the web's case, for a player without one). A nudge's direction is by where the drift ends
     * up after both of its changes (`drift + 2 × step`), and it ends once the change back to 1 lands the drift within
     * [RATE_STOP_MS] (`drift + step`); with a step of 0 that is the web's rule.
     */
    fun decide(now: Double, driftMs: Double, rateStepMs: Double = 0.0): SyncAction {
        val abs = abs(driftMs)
        if (!driftMs.isFinite()) return SyncAction.Rate(rate)
        val wasReseek = reseek
        reseek = false
        if (abs > HARD_SEEK_MS) return seek(now)
        if (wasReseek && abs > RESEEK_MS) {
            reseeks++
            return seek(now)
        }
        if (mode == SyncMode.SEEK) {
            rate = 1.0
            if (abs > seekBandMs && now - lastSeekAt >= cooldownMs) return seek(now)
            return SyncAction.Rate(1.0)
        }
        val jump = if (rateStepMs.isFinite()) rateStepMs else 0.0
        if (rate == 1.0) {
            if (abs > STEADY_MS) {
                val after = driftMs + 2 * jump
                val step = if (abs(after) > RATE_FAST_ABOVE_MS) RATE_STEP_FAST else RATE_STEP
                rate = if (after > 0) 1 - step else 1 + step // ahead: slow down; behind: speed up
            }
        } else {
            val landing = driftMs + jump
            if (if (rate < 1) landing <= RATE_STOP_MS else landing >= -RATE_STOP_MS) rate = 1.0
        }
        return SyncAction.Rate(rate)
    }

    /**
     * The settled drift after a seek (see [SeekLanding]). A landing more than [RESEEK_MS] off asks for
     * one more seek at once (at most [MAX_RESEEKS] in a row). In seek mode a landing inside the band
     * resets the cooldown and widens the band; a miss resets the cooldown too unless the seeks scatter
     * (not at rest, or recent delays spread more than [SEEK_SCATTER_MS]), which doubles it.
     */
    fun landed(driftMs: Double, info: LandingInfo = LandingInfo()) {
        if (!driftMs.isFinite()) return
        if (abs(driftMs) > RESEEK_MS) {
            reseek = info.reseek && reseeks < MAX_RESEEKS
        } else {
            reseeks = 0
        }
        val delay = info.delayMs
        if (delay != null && delay.isFinite()) {
            delays.addLast(delay)
            if (delays.size > SEEK_SCATTER_SAMPLES) delays.removeFirst()
        }
        val inBand = abs(driftMs) <= SEEK_MODE_MS
        converged = inBand && info.stable
        if (mode != SyncMode.SEEK) return
        val scattered = !info.stable || (delays.size >= 2 && delays.max() - delays.min() > SEEK_SCATTER_MS)
        cooldownMs = if (inBand || !scattered) SEEK_MODE_COOLDOWN_MS else minOf(SEEK_MODE_MAX_COOLDOWN_MS, cooldownMs * 2)
    }

    private fun seek(now: Double): SyncAction {
        rate = 1.0
        lastSeekAt = now
        return SyncAction.Seek
    }
}

/** The outcome of one tick for a seek being measured ([SeekLanding.sample]). */
sealed class LandingResult {
    /** Not known yet (still landing, or the position hasn't come to rest): don't correct on this tick. */
    data object Settling : LandingResult()

    /** The seek took too long to land to say anything about its latency. */
    data object Expired : LandingResult()

    /** The player is further than [HARD_SEEK_MS] off: the seek was dropped or reset; not a latency. */
    data class Lost(val driftMs: Double) : LandingResult()

    /** Where it settled: [driftMs] the median of the settled samples, [seekedDriftMs] the drift when it landed. */
    data class Settled(val driftMs: Double, val stable: Boolean, val seekedDriftMs: Double, val afterMs: Double) : LandingResult()
}

/**
 * Measures where one seek landed: created when the seek is made, then given the drift on every tick
 * where the player plays with data (the first of them is the landing).
 *
 * @property at when the seek was made
 * @property leadMs the lead the seek aimed ahead by
 * @property learn whether it may teach the lead (a seek within the buffered data)
 */
class SeekLanding(val at: Double, val why: String, val leadMs: Double, val learn: Boolean) {
    /** When the seek was first seen landed (null before). */
    var seekedAt: Double? = null
        private set
    private var seekedDrift = 0.0
    private val samples = mutableListOf<Pair<Double, Double>>()

    fun sample(now: Double, driftMs: Double): LandingResult {
        val landedAt = seekedAt ?: run {
            if (now - at > LANDING_MAX_AGE_MS) return LandingResult.Expired
            seekedAt = now
            seekedDrift = driftMs
            now
        }
        if (!driftMs.isFinite() || abs(driftMs) > HARD_SEEK_MS) return LandingResult.Lost(driftMs)
        val since = now - landedAt
        if (since < SETTLE_FROM_MS) return LandingResult.Settling
        val last = samples.lastOrNull()
        if (last == null || now - last.first >= SETTLE_SPACING_MS) samples += now to driftMs
        val recent = samples.takeLast(SETTLE_SAMPLES).map { it.second }
        val rest = recent.size >= SETTLE_SAMPLES && recent.max() - recent.min() <= SETTLE_SPREAD_MS
        if (!rest && since < SETTLE_MAX_MS) return LandingResult.Settling
        return LandingResult.Settled(median(recent), rest, seekedDrift, since)
    }
}

private fun median(xs: List<Double>): Double {
    if (xs.isEmpty()) return Double.NaN
    val s = xs.sorted()
    val m = s.size / 2
    return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
}

/**
 * How far ahead of the target a playing player is moved, so it lands on the timeline although the seek
 * itself takes time. Learnt per player from where its seeks within the buffered data settled: the
 * first measurement as is, then halfway towards each new one.
 */
class SeekLead(initialMs: Double = 0.0) {
    var ms: Double = initialMs
        private set
    var samples: Int = 0
        private set

    /** A seek to `target + ms` settled [driftMs] off. False (ignored) for a landing too far off to be a latency. */
    fun landed(driftMs: Double): Boolean {
        if (!driftMs.isFinite() || abs(driftMs) > MAX_LANDING_SAMPLE_MS) return false
        val weight = if (samples == 0) 1.0 else 0.5
        ms = (ms - weight * driftMs).coerceIn(MIN_LEAD_MS, MAX_LEAD_MS)
        samples++
        return true
    }

    /**
     * Where a seek that isn't a measurement (to unbuffered data) settled: before the first real sample
     * it moves the lead without counting as a sample; after that it is ignored. False if ignored.
     */
    fun guess(driftMs: Double): Boolean {
        if (samples > 0 || !driftMs.isFinite() || abs(driftMs) > MAX_LANDING_SAMPLE_MS) return false
        ms = (ms - driftMs).coerceIn(MIN_LEAD_MS, MAX_LEAD_MS)
        return true
    }
}

/**
 * Whether the player is in the end guard: a seek aimed at [targetMs] + [leadMs] (a negative or
 * non-finite lead counts as 0) would land within [END_GUARD_MS] of [endMs]. False when the end isn't known.
 */
fun inEndGuard(targetMs: Double, leadMs: Double, endMs: Double?): Boolean {
    if (endMs == null || !endMs.isFinite() || endMs <= 0) return false
    return targetMs + maxOf(0.0, if (leadMs.isFinite()) leadMs else 0.0) >= endMs - END_GUARD_MS
}

/**
 * The entry that plays after the current one: the server's planned next entry ([planned],
 * `timeline.next`, rooms.md#planned-next) when it is in the queue and ready (null when it isn't). Without
 * a plan (an older server, a local alone or forked queue) the first ready entry of the queue (play
 * order), as before `timeline.next` existed; the web, which only talks to its own server, preloads
 * nothing then.
 */
fun nextToPreload(queue: List<WaitingEntry>, currentEntryId: String?, planned: PlannedNext? = null): WaitingEntry? {
    fun ready(e: WaitingEntry) = e.status == EntryStatus.READY && e.item.status == EntryStatus.READY
    if (planned != null) {
        if (planned.entryId == currentEntryId) return null
        return queue.firstOrNull { it.entryId == planned.entryId }?.takeIf { ready(it) }
    }
    return queue.firstOrNull { ready(it) && it.entryId != currentEntryId }
}

/**
 * The state the player follows at [serverNowMs] (rooms.md#planned-next, the web's `effectiveState`):
 * the room state as the server sent it, except that once a playing timeline's planned next entry is due
 * (`timeline.next.startsAtServerMs`) and the server hasn't said so yet, that entry is current, starting
 * at 0:00 at its planned time, so the player starts it on time without waiting for the server's message.
 * When the message comes it names the same entry and anchor, so nothing changes; if it names another
 * entry or anchor (someone skipped or reordered at the last moment), the player follows it like a skip.
 * Returns [state] itself when nothing is due.
 */
fun effectiveState(state: RoomState, serverNowMs: Double): RoomState {
    val t = state.timeline
    val next = t.next ?: return state
    if (t.state != TimelineState.PLAYING || serverNowMs < next.startsAtServerMs) return state
    if (next.entryId == state.current?.entryId) return state
    val entry = state.queue.firstOrNull { it.entryId == next.entryId } ?: return state
    return state.copy(
        timeline = Timeline(TimelineState.PLAYING, entry.entryId, next.startsAtServerMs, 0),
        current = CurrentEntry(
            entryId = entry.entryId,
            status = entry.status,
            item = entry.item,
            addedBy = entry.addedBy,
            addedAt = entry.addedAt,
            section = entry.section,
            audioOnly = entry.audioOnly,
        ),
        queue = state.queue.filter { it !== entry },
        skipVotes = null,
    )
}

/**
 * How long (ms) until the planned next entry starts by itself ([effectiveState]), or null when nothing
 * is planned or it is already due.
 */
fun msUntilPlannedNext(timeline: Timeline, currentEntryId: String?, serverNowMs: Double): Double? {
    val next = timeline.next ?: return null
    if (timeline.state != TimelineState.PLAYING || next.entryId == currentEntryId) return null
    val ms = next.startsAtServerMs - serverNowMs
    return if (ms > 0) ms else null
}

/** Whether to preload the next entry, [remainingMs] before the current one ends. */
fun shouldPreload(remainingMs: Double): Boolean = remainingMs <= PRELOAD_BEFORE_END_MS

/** A gain in dB as a linear factor; no (or a non-finite) gain is 1. */
fun dbToGain(db: Double?): Double = if (db == null || !db.isFinite()) 1.0 else 10.0.pow(db / 20)
