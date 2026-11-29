package io.siggi.togethertunes.shared.time

import kotlin.time.Clock

/**
 * The platform's monotonic clock in nanoseconds from an arbitrary point. It never goes backwards and
 * isn't moved by changes to the wall clock. Where the platform offers one that keeps counting while the
 * device sleeps it is used (Android `elapsedRealtimeNanos`, Darwin `CLOCK_MONOTONIC`); the JVM's
 * `System.nanoTime` may not, which clock sync handles as a clock step.
 */
internal expect fun monotonicNanos(): Long

/**
 * The client's clock for clock sync, like the web's `clientNow()` (`clocksync.ts`): monotonic, in epoch
 * milliseconds. The epoch origin is the wall clock read once, on first use, so the value starts near
 * the wall clock (and the server's), and then only follows the monotonic clock.
 */
object MonotonicClock {
    private val originEpochMs: Double
    private val originNanos: Long

    init {
        originNanos = monotonicNanos()
        originEpochMs = Clock.System.now().toEpochMilliseconds().toDouble()
    }

    /** Now, in epoch milliseconds with sub-millisecond precision. */
    fun nowMs(): Double = originEpochMs + (monotonicNanos() - originNanos) / 1_000_000.0
}

/** The wall clock in epoch milliseconds (the web's `Date.now()`). */
fun wallClockMs(): Double = Clock.System.now().toEpochMilliseconds().toDouble()
