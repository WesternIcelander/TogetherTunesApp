package io.siggi.togethertunes.shared.time

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import platform.posix.CLOCK_MONOTONIC
import platform.posix.clock_gettime_nsec_np

/** Darwin's `CLOCK_MONOTONIC` keeps counting while the device sleeps. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun monotonicNanos(): Long = clock_gettime_nsec_np(CLOCK_MONOTONIC.convert()).toLong()
