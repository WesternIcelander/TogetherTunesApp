package io.siggi.togethertunes.shared.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class AppleBytesTest {
    private fun nsData(bytes: ByteArray): NSData =
        bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }

    @Test
    fun copiesTheBytes() {
        val bytes = ByteArray(70_000) { (it * 31).toByte() }
        assertContentEquals(bytes, bytesOfData(nsData(bytes)))
    }

    @Test
    fun emptyData() {
        assertEquals(0, bytesOfData(NSData()).size)
    }
}
