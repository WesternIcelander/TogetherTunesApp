package io.siggi.togethertunes.shared.sync

import kotlin.math.abs

// Not a port: the web's players change their rate without a jump, so the web has no counterpart (its step is 0).

/** A rate change is measured on the first tick at least this long (ms) after it (the jump is complete by then). */
const val RATE_STEP_SETTLE_MS = 200.0

/** A measurement older than this (ms) says nothing about the change (a tick was missed, or something else moved). */
const val RATE_STEP_MAX_AGE_MS = 1500.0

/** A jump larger than this (ms) isn't a rate change's (a stall, a seek of the player's own). */
const val RATE_STEP_MAX_MS = 150.0

/** Steps smaller than this (ms) are noise: the player changes its rate without a jump. */
const val RATE_STEP_MIN_MS = 5.0

/** How many recent measurements the step is the median of. */
const val RATE_STEP_SAMPLES = 5

/** How much one steady tick's measurement moves the player's own speed ([RateStep.speed]). */
const val RATE_SPEED_WEIGHT = 0.2

/** A steady tick's speed further than this from 1 isn't the player's clock (a stall, a jump). */
const val RATE_SPEED_MAX_OFF = 0.1

/**
 * The jump in a player's position that each change of its rate causes, learnt from the player's rate changes
 * (PLAN.md A12). AVPlayer's position falls back about 40 ms on every rate change (to 1.03, back to 1.0, to 0.97
 * alike), after which the new rate applies exactly; a nudge that ended at the usual 10 ms then landed 40 ms off and
 * started again, every 3 s for as long as the entry played. [DriftController.decide] counts the step in: the nudge's
 * direction is by where the drift ends up after both of its changes, and it ends when the change back to 1 lands the
 * drift inside the band. Players without a jump measure about 0 ([ms] is 0 below [RATE_STEP_MIN_MS]), so for them
 * the decisions stay the web's. The jump is measured against the player's own [speed] (its clock may run a little
 * fast or slow), learnt from the steady ticks between changes.
 *
 * [changed] when the rate changes while the player plays; [observe] on every tick where it plays steadily; [cancel]
 * when the player is moved (a seek, a start, a pause). Kept across loads: it is the player's.
 */
class RateStep {
    /** The learnt step (ms; negative: the position falls back), 0 while none is known or it is below [RATE_STEP_MIN_MS]. */
    var ms: Double = 0.0
        private set

    /** How many changes were measured. */
    var count: Int = 0
        private set

    /** How fast the player's position runs at rate 1 against the clock (1: exactly; its clock's skew). */
    var speed: Double = 1.0
        private set
    private var speedSamples = 0

    private val samples = ArrayDeque<Double>()
    private var pendingAt = Double.NaN
    private var pendingPos = Double.NaN
    private var pendingRate = 1.0

    // The last steady tick, for the speed.
    private var lastAt = Double.NaN
    private var lastPos = Double.NaN
    private var lastRate = 1.0

    /** The rate changed to [rate] at [now] with the player at [posMs] (playing). */
    fun changed(now: Double, posMs: Double, rate: Double) {
        pendingAt = now
        pendingPos = posMs
        pendingRate = rate
        lastAt = Double.NaN // an interval with a change says nothing about the speed
    }

    /** The player was moved or stopped: the pending change can't be measured, and the speed starts over from here. */
    fun cancel() {
        pendingAt = Double.NaN
        lastAt = Double.NaN
    }

    /**
     * The player is at [posMs] at [now], playing steadily at [rate]: measures a pending change once
     * [RATE_STEP_SETTLE_MS] have passed, else learns the player's [speed] from the time since the last such tick.
     * True when a change was measured.
     */
    fun observe(now: Double, posMs: Double, rate: Double): Boolean {
        if (!pendingAt.isNaN()) {
            val dt = now - pendingAt
            if (dt < RATE_STEP_SETTLE_MS) return false
            pendingAt = Double.NaN
            remember(now, posMs, rate)
            if (dt > RATE_STEP_MAX_AGE_MS) return false
            val jump = posMs - (pendingPos + speed * pendingRate * dt)
            if (!jump.isFinite() || abs(jump) > RATE_STEP_MAX_MS) return false
            samples.addLast(jump)
            if (samples.size > RATE_STEP_SAMPLES) samples.removeFirst()
            count++
            val sorted = samples.sorted()
            val m = sorted.size / 2
            val median = if (sorted.size % 2 == 1) sorted[m] else (sorted[m - 1] + sorted[m]) / 2
            ms = if (abs(median) < RATE_STEP_MIN_MS) 0.0 else median
            return true
        }
        val dt = now - lastAt
        if (!lastAt.isNaN() && rate == lastRate && dt >= 100 && dt <= RATE_STEP_MAX_AGE_MS) {
            val k = (posMs - lastPos) / (dt * rate)
            if (k.isFinite() && abs(k - 1) <= RATE_SPEED_MAX_OFF) {
                speed = if (speedSamples == 0) k else speed + RATE_SPEED_WEIGHT * (k - speed)
                speedSamples++
            }
        }
        remember(now, posMs, rate)
        return false
    }

    private fun remember(now: Double, posMs: Double, rate: Double) {
        lastAt = now
        lastPos = posMs
        lastRate = rate
    }
}
