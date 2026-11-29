package io.siggi.togethertunes.shared.time

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext

/**
 * A coroutine dispatcher on a [VirtualClock]: every dispatched block runs as a 0 ms timer, so flow
 * collectors and launched coroutines run in order with the clock's other timers when the test advances
 * it (the stand-in for the players' main thread). `delay` isn't virtual here: code under test uses the
 * clock as its [Scheduler] instead.
 */
class VirtualClockDispatcher(private val clock: VirtualClock) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        clock.schedule(0.0) { block.run() }
    }
}
