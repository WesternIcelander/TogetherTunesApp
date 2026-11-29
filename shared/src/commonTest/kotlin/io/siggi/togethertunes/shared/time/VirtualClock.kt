package io.siggi.togethertunes.shared.time

/**
 * A virtual clock with one-shot timers for tests, like the trace recorder's `VirtualClock`
 * (tools/webtraces/lib/trace.mjs): timers due at the same time run in the order they were scheduled,
 * and a timer scheduled while advancing runs in the same advance when it's due by then.
 */
class VirtualClock(start: Double = 0.0) : Scheduler {
    private class Timer(val id: Long, val at: Double, val action: () -> Unit)

    var now: Double = start
        private set
    private val timers = mutableListOf<Timer>()
    private var seq = 0L

    /** How many timers are waiting. */
    val pendingTimers: Int get() = timers.size

    override fun schedule(delayMs: Double, action: () -> Unit): Cancellable {
        val delay = if (delayMs.isFinite() && delayMs > 0) delayMs else 0.0
        val timer = Timer(++seq, now + delay, action)
        timers += timer
        return Cancellable { timers.remove(timer) }
    }

    /** The due time of the next timer, or null. */
    fun nextDue(): Double? = next(Double.POSITIVE_INFINITY)?.at

    /** Runs every timer due by [t] in order, then sets the clock to [t] (it never goes back). */
    fun advanceTo(t: Double) {
        while (true) {
            val best = next(t) ?: break
            timers.remove(best)
            if (best.at > now) now = best.at
            best.action()
        }
        if (t > now) now = t
    }

    fun advanceBy(ms: Double) = advanceTo(now + ms)

    private fun next(until: Double): Timer? =
        timers.filter { it.at <= until }.minWithOrNull(compareBy<Timer> { it.at }.thenBy { it.id })
}
