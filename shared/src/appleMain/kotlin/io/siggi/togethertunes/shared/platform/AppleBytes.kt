package io.siggi.togethertunes.shared.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.posix.memcpy

/**
 * The bytes of [data] as a Kotlin array, copied in one go (Swift hands a picked image's `Data` to the shared
 * view models this way; an element-by-element copy of a 20 MB image would take seconds).
 */
@OptIn(ExperimentalForeignApi::class)
fun bytesOfData(data: NSData): ByteArray {
    val size = data.length.toInt()
    val out = ByteArray(size)
    val src = data.bytes ?: return out
    if (size > 0) out.usePinned { memcpy(it.addressOf(0), src, data.length) }
    return out
}
