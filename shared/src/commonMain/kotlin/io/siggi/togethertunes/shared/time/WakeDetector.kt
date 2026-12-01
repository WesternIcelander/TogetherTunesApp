package io.siggi.togethertunes.shared.time

/**
 * Notices that the computer slept (desktop: Windows and Linux, where the JVM has no sleep / wake event): a timer
 * every [intervalMs] compares the wall clock with the time that should have passed. A timer doesn't run while the
 * computer sleeps, but the wall clock goes on, so the first tick after waking finds a gap; one more than
 * [toleranceMs] longer than [intervalMs] calls [onWake]. (A long stall of the process or the clock set forward
 * count too; the app then only checks its connection and measures the clock again, which does no harm.)
 *
 * [wallNow] is the wall clock in ms (`System.currentTimeMillis`); [onWake] runs on [scheduler]'s thread.
 */
class WakeDetector(
    private val scheduler: Scheduler,
    private val wallNow: () -> Double,
    private val intervalMs: Double = INTERVAL_MS,
    private val toleranceMs: Double = TOLERANCE_MS,
    private val onWake: () -> Unit,
) {
    private var timer: Cancellable? = null
    private var last = 0.0
    private var running = false

    /** Starts watching (again). */
    fun start() {
        if (running) return
        running = true
        last = wallNow()
        schedule()
    }

    /** Stops watching. */
    fun stop() {
        running = false
        timer?.cancel()
        timer = null
    }

    private fun schedule() {
        timer = scheduler.schedule(intervalMs) {
            timer = null
            if (!running) return@schedule
            val now = wallNow()
            val gap = now - last - intervalMs
            last = now
            schedule()
            if (gap > toleranceMs) onWake()
        }
    }

    companion object {
        /** How often the clock is looked at. */
        const val INTERVAL_MS: Double = 5000.0

        /** A gap longer than this (beyond the interval) counts as having slept. */
        const val TOLERANCE_MS: Double = 10000.0
    }
}
