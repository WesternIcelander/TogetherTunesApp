package io.siggi.togethertunes.shared.offline

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Locale

/**
 * The desktop app's folders: [dataDir] (the app's data folder, `%APPDATA%\TogetherTunes` / `$XDG_DATA_HOME/togethertunes`)
 * holds the pinned store; the cache goes in [cacheDir], or the OS cache folder when null.
 */
actual class MediaPlatform(val dataDir: String, val cacheDir: String? = null)

/**
 * Pinned in `<data folder>/media`; cached in the OS cache folder: `%LOCALAPPDATA%\TogetherTunes\Cache\media` on Windows,
 * `$XDG_CACHE_HOME/togethertunes/media` (`~/.cache`) on Linux, `~/Library/Caches/TogetherTunes/media` on a Mac. Nothing
 * clears these by itself: the app keeps the cache under its limit and the free-space floor.
 */
actual fun mediaRoots(platform: MediaPlatform): MediaRoots {
    val cache = platform.cacheDir ?: run {
        val home = System.getProperty("user.home")
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        when {
            os.startsWith("windows") -> File(System.getenv("LOCALAPPDATA")?.takeIf { it.isNotEmpty() } ?: "$home/AppData/Local", "TogetherTunes/Cache").path
            os.startsWith("mac") -> File(home, "Library/Caches/TogetherTunes").path
            else -> File(System.getenv("XDG_CACHE_HOME")?.takeIf { it.isNotEmpty() } ?: "$home/.cache", "togethertunes").path
        }
    }
    return MediaRoots(
        pinned = slashes(File(platform.dataDir, "media").path),
        cache = slashes(File(cache, "media").path),
    )
}

actual fun platformMediaFileSystem(): MediaFileSystem = JvmMediaFileSystem

private fun slashes(path: String): String = path.replace('\\', '/')

/** The media store's files through `java.nio` (the same as Android's). */
internal object JvmMediaFileSystem : MediaFileSystem {
    override fun exists(path: String): Boolean = File(path).exists()

    override fun isDirectory(path: String): Boolean = File(path).isDirectory

    override fun size(path: String): Long = File(path).let { if (it.isFile) it.length() else -1 }

    override fun list(path: String): List<String> = File(path).list()?.sorted() ?: emptyList()

    override fun createDirectories(path: String) {
        try {
            Files.createDirectories(Paths.get(path))
        } catch (e: IOException) {
            throw MediaFileException("The folder couldn't be made", e)
        }
    }

    override fun delete(path: String): Boolean = File(path).delete()

    override fun rename(from: String, to: String): Boolean = try {
        Files.move(Paths.get(from), Paths.get(to), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    } catch (_: AtomicMoveNotSupportedException) {
        false
    } catch (e: IOException) {
        throw MediaFileException("The file couldn't be renamed", e)
    }

    override fun copy(from: String, to: String) {
        try {
            Files.copy(Paths.get(from), Paths.get(to), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            throw MediaFileException("The file couldn't be copied", e)
        }
    }

    override fun createSparse(path: String, length: Long) {
        try {
            // SPARSE marks the file sparse on NTFS, where writing past the end would otherwise fill the gap with
            // zeros; other systems ignore it (their files have holes anyway).
            FileChannel.open(Paths.get(path), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE).use { ch ->
                if (length > 0) ch.write(ByteBuffer.wrap(ByteArray(1)), length - 1)
            }
        } catch (e: IOException) {
            throw MediaFileException("The file couldn't be made", e)
        }
    }

    override fun open(path: String): MediaFileHandle = try {
        ChannelHandle(FileChannel.open(Paths.get(path), StandardOpenOption.READ, StandardOpenOption.WRITE))
    } catch (e: IOException) {
        throw MediaFileException("The file couldn't be opened", e)
    }

    override fun readBytes(path: String): ByteArray? = try {
        File(path).takeIf { it.isFile }?.readBytes()
    } catch (_: IOException) {
        null
    }

    override fun writeBytesAtomically(path: String, bytes: ByteArray) {
        val tmp = path + MediaRef.TMP_SUFFIX
        try {
            File(tmp).writeBytes(bytes)
            if (!rename(tmp, path)) Files.move(Paths.get(tmp), Paths.get(path), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            File(tmp).delete()
            throw MediaFileException("The file couldn't be written", e)
        }
    }

    override fun freeSpace(path: String): Long {
        var f: File? = File(path).absoluteFile
        while (f != null && !f.exists()) f = f.parentFile
        return f?.usableSpace ?: 0L
    }

    private class ChannelHandle(private val channel: FileChannel) : MediaFileHandle {
        override fun write(position: Long, data: ByteArray, offset: Int, length: Int) {
            try {
                val buffer = ByteBuffer.wrap(data, offset, length)
                var at = position
                while (buffer.hasRemaining()) at += channel.write(buffer, at)
            } catch (e: IOException) {
                throw MediaFileException("The file couldn't be written", e)
            }
        }

        override fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            try {
                val target = ByteBuffer.wrap(buffer, offset, length)
                var at = position
                while (target.hasRemaining()) {
                    val n = channel.read(target, at)
                    if (n < 0) break
                    at += n
                }
                return (at - position).toInt()
            } catch (e: IOException) {
                throw MediaFileException("The file couldn't be read", e)
            }
        }

        override fun close() {
            try {
                channel.close()
            } catch (_: IOException) {
                // Closed anyway.
            }
        }
    }
}
