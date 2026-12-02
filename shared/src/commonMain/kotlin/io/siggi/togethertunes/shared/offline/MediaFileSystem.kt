package io.siggi.togethertunes.shared.offline

/** A file operation of the media store failed (a full disk, a file that can't be opened). */
class MediaFileException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** An open file for reading and writing at any offset (a partial download, PLAN.md A10). */
interface MediaFileHandle : AutoCloseable {
    /** Writes [length] bytes of [data] from [offset] at [position] in the file. */
    fun write(position: Long, data: ByteArray, offset: Int = 0, length: Int = data.size)

    /** Reads up to [length] bytes at [position] into [buffer] at [offset]; the count read, 0 at the end. */
    fun read(position: Long, buffer: ByteArray, offset: Int = 0, length: Int = buffer.size): Int

    override fun close()
}

/**
 * The file system as the media store uses it (PLAN.md A10): the platform's ([platformMediaFileSystem]) or the tests'
 * fake. Paths are absolute with `/` between parts. Every call is blocking.
 */
interface MediaFileSystem {
    /** A file or folder is at [path]. */
    fun exists(path: String): Boolean

    /** [path] is a folder. */
    fun isDirectory(path: String): Boolean

    /** The length of the file at [path] (a sparse file's full length), -1 when there is none. */
    fun size(path: String): Long

    /** The names in the folder [path] (empty when it isn't one). */
    fun list(path: String): List<String>

    /** Makes the folder [path] and its parents when missing. */
    fun createDirectories(path: String)

    /** Deletes the file or empty folder at [path]; false when nothing was there or it couldn't be deleted. */
    fun delete(path: String): Boolean

    /** Deletes [path] with everything in it. */
    fun deleteRecursively(path: String) {
        if (isDirectory(path)) for (name in list(path)) deleteRecursively("$path/$name")
        delete(path)
    }

    /**
     * Renames [from] to [to] in one step, replacing a file there. False when that isn't possible in one step (another
     * volume): the caller copies instead.
     */
    fun rename(from: String, to: String): Boolean

    /** Copies the file [from] to [to] (replacing a file there). */
    fun copy(from: String, to: String)

    /**
     * Makes a new file at [path] of [length] bytes that takes no space until written (sparse where the file system
     * has holes; NTFS needs the flag, other systems make them anyway). Fails when a file is there.
     */
    fun createSparse(path: String, length: Long)

    /** Opens the file at [path] for reading and writing. */
    fun open(path: String): MediaFileHandle

    /** The whole (small) file at [path], null when there is none or it can't be read. */
    fun readBytes(path: String): ByteArray?

    /** Writes [bytes] as the file [path] in one step (a temporary file renamed over it), so it is never half written. */
    fun writeBytesAtomically(path: String, bytes: ByteArray)

    /** The space free for the app on the volume of [path] (or of its nearest existing parent), in bytes. */
    fun freeSpace(path: String): Long
}

/**
 * Where an account's media go (PLAN.md A10): [pinned] (offline items; the OS never deletes them, excluded from
 * backups) and [cache] (purgeable: where the OS clears it on low storage). [cacheQuotaBytes] is the OS's limit for the
 * app's cache (Android's `StorageManager.getCacheQuotaBytes`), null where there is none.
 */
class MediaRoots(
    val pinned: String,
    val cache: String,
    val cacheQuotaBytes: () -> Long? = { null },
)

/**
 * What a platform needs to find its folders ([mediaRoots]): the Android `Context`; the desktop app's data folder;
 * nothing on Apple.
 */
expect class MediaPlatform

/**
 * The media stores' folders on this platform (PLAN.md A10):
 * - iOS / iPadOS / macOS: pinned in `Application Support/io.siggi.togethertunes/Media` (excluded from backup), cache in
 *   `Caches/io.siggi.togethertunes/Media` (`AppleFolders`);
 * - Android: pinned in `noBackupFilesDir/media`, cache in `cacheDir/media`, with the cache quota;
 * - Windows / Linux (and the desktop app on a Mac): pinned in the app's data folder, cache in the OS cache folder
 *   (`DesktopFolders`: `%LOCALAPPDATA%\io.siggi\TogetherTunes` with its `Cache` subfolder /
 *   `$XDG_DATA_HOME/togethertunes` and `$XDG_CACHE_HOME/togethertunes`).
 * None of them is ever the 2016 TogetherTunes's folder.
 */
expect fun mediaRoots(platform: MediaPlatform): MediaRoots

/** The platform's file system for the media stores. */
expect fun platformMediaFileSystem(): MediaFileSystem
