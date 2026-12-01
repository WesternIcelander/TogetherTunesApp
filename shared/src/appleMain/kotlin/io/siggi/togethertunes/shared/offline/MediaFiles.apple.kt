package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.platform.bytesOfData
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSystemFreeSize
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSURLVolumeAvailableCapacityForImportantUsageKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.writeToFile
import platform.posix.EINTR
import platform.posix.EXDEV
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_RDWR
import platform.posix.O_WRONLY
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.errno
import platform.posix.ftruncate
import platform.posix.pread
import platform.posix.pwrite
import platform.posix.stat

/** Apple needs nothing to find its folders. */
actual class MediaPlatform

/**
 * Pinned in `Application Support/TogetherTunes/Media` (excluded from backup), cached in `Caches/TogetherTunes/Media`,
 * which iOS clears when space runs low (macOS doesn't reliably: the app keeps the cache under its limit and the floor).
 */
@OptIn(ExperimentalForeignApi::class)
actual fun mediaRoots(platform: MediaPlatform): MediaRoots {
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as String
    val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as String
    val pinned = "$support/TogetherTunes/Media"
    // Downloaded media can be fetched again: never in the device's backup.
    NSFileManager.defaultManager.createDirectoryAtPath(pinned, true, null, null)
    NSURL.fileURLWithPath(pinned, true).setResourceValue(true, NSURLIsExcludedFromBackupKey, null)
    return MediaRoots(pinned = pinned, cache = "$caches/TogetherTunes/Media")
}

actual fun platformMediaFileSystem(): MediaFileSystem = AppleMediaFileSystem

/** The media store's files through POSIX (`pread` / `pwrite`, `rename`) and Foundation. */
@OptIn(ExperimentalForeignApi::class)
internal object AppleMediaFileSystem : MediaFileSystem {
    private val manager get() = NSFileManager.defaultManager

    private fun mode(path: String): Int? = memScoped {
        val st = alloc<stat>()
        if (stat(path, st.ptr) != 0) null else st.st_mode.toInt() and S_IFMT
    }

    override fun exists(path: String): Boolean = mode(path) != null

    override fun isDirectory(path: String): Boolean = mode(path) == S_IFDIR

    override fun size(path: String): Long = memScoped {
        val st = alloc<stat>()
        if (stat(path, st.ptr) != 0 || (st.st_mode.toInt() and S_IFMT) != S_IFREG) -1L else st.st_size
    }

    override fun list(path: String): List<String> =
        (manager.contentsOfDirectoryAtPath(path, null) ?: emptyList<Any?>()).filterIsInstance<String>().sorted()

    override fun createDirectories(path: String) {
        if (!manager.createDirectoryAtPath(path, true, null, null)) throw MediaFileException("The folder couldn't be made")
    }

    override fun delete(path: String): Boolean = when (mode(path)) {
        null -> false
        S_IFDIR -> platform.posix.rmdir(path) == 0
        else -> platform.posix.unlink(path) == 0
    }

    override fun deleteRecursively(path: String) {
        if (mode(path) != null) manager.removeItemAtPath(path, null)
    }

    override fun rename(from: String, to: String): Boolean {
        if (platform.posix.rename(from, to) == 0) return true
        if (errno == EXDEV) return false
        throw MediaFileException("The file couldn't be renamed")
    }

    override fun copy(from: String, to: String) {
        if (mode(to) != null) manager.removeItemAtPath(to, null)
        if (!manager.copyItemAtPath(from, to, null)) throw MediaFileException("The file couldn't be copied")
    }

    override fun createSparse(path: String, length: Long) {
        // APFS files have holes: a file made long with ftruncate takes no space until written.
        val fd = platform.posix.open(path, O_CREAT or O_EXCL or O_WRONLY, 0x1A4)
        if (fd < 0) throw MediaFileException("The file couldn't be made")
        try {
            if (ftruncate(fd, length) != 0) throw MediaFileException("The file couldn't be made")
        } finally {
            platform.posix.close(fd)
        }
    }

    override fun open(path: String): MediaFileHandle {
        val fd = platform.posix.open(path, O_RDWR)
        if (fd < 0) throw MediaFileException("The file couldn't be opened")
        return FdHandle(fd)
    }

    override fun readBytes(path: String): ByteArray? = NSData.dataWithContentsOfFile(path)?.let { bytesOfData(it) }

    override fun writeBytesAtomically(path: String, bytes: ByteArray) {
        val data = if (bytes.isEmpty()) {
            NSData()
        } else {
            bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
        }
        if (!data.writeToFile(path, true)) throw MediaFileException("The file couldn't be written")
    }

    override fun freeSpace(path: String): Long {
        var p = path
        while (p.isNotEmpty() && mode(p) == null) p = p.substring(0, maxOf(0, p.lastIndexOf('/')))
        if (p.isEmpty()) p = "/"
        // iOS's figure for what the app may still store (it counts what the system would purge for it).
        val important = try {
            (NSURL.fileURLWithPath(p).resourceValuesForKeys(listOf(NSURLVolumeAvailableCapacityForImportantUsageKey), null)
                ?.get(NSURLVolumeAvailableCapacityForImportantUsageKey) as? NSNumber)?.longLongValue
        } catch (_: Exception) {
            null
        }
        if (important != null && important > 0) return important
        return (manager.attributesOfFileSystemForPath(p, null)?.get(NSFileSystemFreeSize) as? NSNumber)?.longLongValue ?: 0L
    }

    private class FdHandle(private var fd: Int) : MediaFileHandle {
        override fun write(position: Long, data: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            data.usePinned { pinned ->
                var done = 0
                while (done < length) {
                    val n = pwrite(fd, pinned.addressOf(offset + done), (length - done).convert(), position + done)
                    if (n < 0) {
                        if (errno == EINTR) continue
                        throw MediaFileException("The file couldn't be written")
                    }
                    done += n.toInt()
                }
            }
        }

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            return buffer.usePinned { pinned ->
                var done = 0
                while (done < length) {
                    val n = pread(fd, pinned.addressOf(offset + done), (length - done).convert(), position + done)
                    if (n < 0) {
                        if (errno == EINTR) continue
                        throw MediaFileException("The file couldn't be read")
                    }
                    if (n == 0L) break
                    done += n.toInt()
                }
                done
            }
        }

        override fun close() {
            if (fd >= 0) platform.posix.close(fd)
            fd = -1
        }
    }
}
