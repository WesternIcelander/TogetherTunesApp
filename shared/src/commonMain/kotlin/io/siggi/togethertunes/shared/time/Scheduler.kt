package io.siggi.togethertunes.shared.time

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

/**
 * One-shot timers, like the web's `setTimeout` / `clearTimeout`. The ported web modules take one, so
 * tests drive them on a virtual clock.
 */
fun interface Scheduler {
    /** Runs [action] once after [delayMs] (≤ 0: as soon as possible, never synchronously). */
    fun schedule(delayMs: Double, action: () -> Unit): Cancellable
}

/** A scheduled action that can still be cancelled. */
fun interface Cancellable {
    /** Cancels the action if it hasn't run yet; does nothing otherwise. */
    fun cancel()
}

/**
 * A [Scheduler] on coroutines: every action runs in [scope] (so on its dispatcher). Code that isn't
 * thread-safe, like [io.siggi.togethertunes.shared.sync.ClockSync], gets a scope whose dispatcher runs
 * one thing at a time and is called only from it.
 */
class CoroutineScheduler(private val scope: CoroutineScope) : Scheduler {
    override fun schedule(delayMs: Double, action: () -> Unit): Cancellable {
        val job: Job = scope.launch {
            if (delayMs > 0) delay(ceil(delayMs).toLong())
            action()
        }
        return Cancellable { job.cancel() }
    }
}
