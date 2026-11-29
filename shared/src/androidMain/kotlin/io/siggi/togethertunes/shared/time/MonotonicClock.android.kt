package io.siggi.togethertunes.shared.time

import android.os.SystemClock

/**
 * `SystemClock.elapsedRealtimeNanos()` keeps counting in deep sleep (`System.nanoTime()` doesn't).
 * The host tests run against the stubbed android.jar, where it throws or returns 0: there the JVM's
 * clock is used instead.
 */
private val useElapsedRealtime: Boolean = try {
    SystemClock.elapsedRealtimeNanos() > 0
} catch (_: RuntimeException) {
    false
}

internal actual fun monotonicNanos(): Long =
    if (useElapsedRealtime) SystemClock.elapsedRealtimeNanos() else System.nanoTime()
