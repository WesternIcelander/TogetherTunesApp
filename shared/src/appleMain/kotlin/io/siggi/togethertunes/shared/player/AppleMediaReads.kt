package io.siggi.togethertunes.shared.player

import io.siggi.togethertunes.shared.offline.MediaReadCancelledException
import io.siggi.togethertunes.shared.offline.MediaReader
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create

/**
 * The range reader for Swift (AVPlayer's resource loader, PLAN.md A10 "Play while downloading"): reads as `NSData`,
 * so the bytes cross into Swift in one copy instead of a `KotlinByteArray` element by element.
 */
object AppleMediaReads {
    /**
     * Up to [maxCount] bytes of [reader] at [offset] (at least one once it is here), or null at the end of the file.
     * Throws `MediaReadException` like [MediaReader.read] (a cancelled Swift task ends the read).
     */
    @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
    @Throws(Exception::class)
    suspend fun read(reader: MediaReader, offset: Long, maxCount: Int): NSData? {
        val buffer = ByteArray(maxCount.coerceAtLeast(1))
        val n = reader.read(offset, buffer, 0, buffer.size)
        if (n < 0) return null
        return buffer.usePinned { NSData.create(bytes = it.addressOf(0), length = n.toULong()) }
    }

    /** Whether [e] (from [read] or `MediaReader.length`) is a cancellation (a seek away, an unload) rather than a failure. */
    fun isCancellation(e: Throwable): Boolean = e is MediaReadCancelledException
}
