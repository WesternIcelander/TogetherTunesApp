package io.siggi.togethertunes.shared.upload

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH

@OptIn(ExperimentalForeignApi::class)
internal actual fun platformSha256(data: ByteArray): ByteArray {
    val out = ByteArray(CC_SHA256_DIGEST_LENGTH)
    // CC_SHA256 needs a pointer even for no bytes; a one-byte buffer stands in for an empty input.
    val input = if (data.isEmpty()) ByteArray(1) else data
    input.usePinned { inp ->
        out.usePinned { o -> CC_SHA256(inp.addressOf(0), data.size.convert(), o.addressOf(0).reinterpret()) }
    }
    return out
}
