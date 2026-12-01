package io.siggi.togethertunes.shared.upload

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.create
import platform.Foundation.writeToFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A picked file on Apple: its name, size and time, and pieces read from anywhere in it. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class AppleFileUploadSourceTest {
    @Test
    fun readsPiecesOfThePickedFile() = runTest {
        val bytes = ByteArray(100_000) { (it % 251).toByte() }
        val path = NSTemporaryDirectory() + "tt-test-" + NSUUID().UUIDString + " clip.mp4"
        val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
        assertTrue(data.writeToFile(path, atomically = true))
        try {
            val s = AppleFileUploadSource(NSURL.fileURLWithPath(path))
            assertTrue(s.name.endsWith(" clip.mp4"))
            assertEquals(100_000L, s.size)
            assertTrue(s.lastModified > 1_700_000_000_000L)
            assertContentEquals(bytes.copyOfRange(0, 10), s.read(0, 10))
            assertContentEquals(bytes.copyOfRange(65_536, 100_000), s.read(65_536, 100_000))
            // the content id is computed from the same reads
            assertEquals(ContentId.of(ByteArrayUploadSource("x", bytes)), ContentId.of(s))
            s.close()
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(path, null)
        }
    }
}
