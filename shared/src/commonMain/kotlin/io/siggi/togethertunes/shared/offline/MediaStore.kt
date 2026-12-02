package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.time.wallClockMs

/**
 * A media file of an item: [fileName] (`audio.m4a`, `mezz.mp4`, `cover.jpg`, …) of [itemId]'s [mediaVersion]. The
 * media version is part of its key, so a new version never mixes with the old one.
 */
data class MediaRef(val itemId: String, val mediaVersion: Int, val fileName: String) {
    init {
        require(isSafeName(itemId)) { "bad item id" }
        require(mediaVersion >= 0) { "bad media version" }
        require(isSafeName(fileName) && !fileName.endsWith(PARTIAL_SUFFIX) && !fileName.endsWith(MAP_SUFFIX) && !fileName.endsWith(TMP_SUFFIX)) {
            "bad file name"
        }
    }

    /** The file's key in its block map (item, version, file name). */
    val key: String get() = "$itemId/v$mediaVersion/$fileName"

    companion object {
        internal const val PARTIAL_SUFFIX = ".part"
        internal const val MAP_SUFFIX = ".map"
        internal const val TMP_SUFFIX = ".tmp"

        /** Letters, digits, `.`, `_` and `-`, not starting with a dot: safe as a file name on every system. */
        internal fun isSafeName(name: String): Boolean =
            name.isNotEmpty() && name.length <= 128 && name[0] != '.' &&
                name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '_' || it == '-' }
    }
}

/** A complete copy on the device: [path] in [store], [size] bytes. */
data class LocalMediaFile(val ref: MediaRef, val path: String, val store: MediaStoreKind, val size: Long)

/** What [MediaStore.check] found and fixed. */
data class MediaCheck(
    /** Index rows whose files were gone (deleted behind the app's back) or damaged: dropped. */
    val dropped: List<MediaRef>,
    /** Complete files the index didn't know: added to it. */
    val adopted: List<MediaRef>,
    /** Leftovers deleted (partial files nobody knows, temporary files). */
    val leftovers: Int,
)

/**
 * The media stores of every account on this device (PLAN.md A10): the folders ([roots]) and the [files] they live
 * on. Each account has its own folder in both stores, named like its database ([OfflineDatabases.accountKey]).
 */
class MediaStores(val roots: MediaRoots, val files: MediaFileSystem) {
    /** [kind]'s folder of [userId] on [serverId]. */
    fun accountDir(kind: MediaStoreKind, serverId: String, userId: String): String =
        root(kind).trimEnd('/', '\\') + "/" + OfflineDatabases.accountKey(serverId, userId)

    /** The media store of [userId] on [serverId], indexed in its offline database [index]. */
    fun open(serverId: String, userId: String, index: OfflineStore): MediaStore = MediaStore(
        files = files,
        pinnedDir = accountDir(MediaStoreKind.PINNED, serverId, userId),
        cacheDir = accountDir(MediaStoreKind.CACHE, serverId, userId),
        index = index,
        cacheQuotaBytes = roots.cacheQuotaBytes,
    )

    /** Deletes every pinned and cached file of [userId] on [serverId] (signing out, removing the server). */
    fun delete(serverId: String, userId: String) {
        for (kind in MediaStoreKind.entries) files.deleteRecursively(accountDir(kind, serverId, userId))
    }

    private fun root(kind: MediaStoreKind): String = if (kind == MediaStoreKind.PINNED) roots.pinned else roots.cache

    companion object {
        /** The platform's media stores: its folders ([mediaRoots]) on its file system. */
        fun forPlatform(platform: MediaPlatform): MediaStores = MediaStores(mediaRoots(platform), platformMediaFileSystem())
    }
}

/**
 * One account's media (PLAN.md A10): the **pinned** store ([pinnedDir], offline items; never purged) and the
 * **cache** ([cacheDir], purgeable), indexed in the account's offline database ([index]). A file is in exactly one of
 * them. Files are at `<store>/<itemId>/<mediaVersion>/<fileName>`.
 *
 * **The file system is the truth**, the index only says where to look: before a file is used, [local] checks that it
 * is there with the right size (a file the OS deleted just counts as not cached, and its row goes). A file being
 * fetched is a [PartialFile] in the cache (`<fileName>.part` with its `<fileName>.map`), renamed to its final name only
 * when complete, so a file under its final name is always complete.
 *
 * Blocking: call it off the main thread, from one thread at a time.
 */
class MediaStore(
    private val files: MediaFileSystem,
    val pinnedDir: String,
    val cacheDir: String,
    private val index: OfflineStore,
    private val cacheQuotaBytes: () -> Long? = { null },
    private val nowMs: () -> Long = { wallClockMs().toLong() },
) {
    /** Where [ref] is in [store] under its final name. */
    fun path(ref: MediaRef, store: MediaStoreKind): String = dir(store) + "/" + ref.itemId + "/" + ref.mediaVersion + "/" + ref.fileName

    /** Where [ref]'s partial file is (always in the cache). */
    fun partialPath(ref: MediaRef): String = path(ref, MediaStoreKind.CACHE) + MediaRef.PARTIAL_SUFFIX

    /** Where [ref]'s block map is. */
    fun mapPath(ref: MediaRef): String = path(ref, MediaStoreKind.CACHE) + MediaRef.MAP_SUFFIX

    /**
     * [ref]'s complete copy, checked against the file system: there and of the indexed size. A file the index doesn't
     * know (or knows in the other store) is taken as it is (only complete files have a final name); one deleted behind
     * the app's back loses its row and counts as not cached; one of the wrong size is deleted.
     */
    fun local(ref: MediaRef): LocalMediaFile? {
        val row = index.mediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
        val order = if (row?.store == MediaStoreKind.PINNED) listOf(MediaStoreKind.PINNED, MediaStoreKind.CACHE) else listOf(MediaStoreKind.CACHE, MediaStoreKind.PINNED)
        for (store in order) {
            val path = path(ref, store)
            val size = files.size(path)
            if (size < 0 || files.isDirectory(path)) continue
            if (row != null && row.complete && row.store == store) {
                if (size == row.size) return LocalMediaFile(ref, path, store, size)
                // Damaged (cut short or grown): gone, fetched again.
                files.delete(path)
                index.removeMediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
                return null
            }
            index.putMediaFile(
                MediaFile(ref.itemId, ref.mediaVersion, ref.fileName, store, size, true, row?.addedAt ?: nowMs(), row?.lastPlayedAt),
            )
            return LocalMediaFile(ref, path, store, size)
        }
        if (row != null && row.complete) index.removeMediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
        return null
    }

    /** Opens [file] (a complete copy) for reading. */
    fun openFile(file: LocalMediaFile): MediaFileHandle = files.open(file.path)

    /** The complete copies of [itemId] (any version, newest first), checked as [local] does. */
    fun localCopies(itemId: String): List<LocalMediaFile> =
        index.mediaFiles(itemId).filter { it.complete }.mapNotNull { local(MediaRef(it.itemId, it.mediaVersion, it.fileName)) }

    /**
     * Opens [ref]'s partial file of [length] bytes in the cache, resuming from its map when it matches ([etag]: the
     * server's `ETag`, part of the map's key, so a changed file starts over). The index row counts its present
     * blocks. A complete copy already there needn't be fetched: check [local] first.
     */
    fun openPartial(ref: MediaRef, length: Long, etag: String? = null, blockSize: Int = BlockMap.DEFAULT_BLOCK_SIZE): PartialFile {
        val dataPath = partialPath(ref)
        files.createDirectories(parentOf(dataPath))
        val existing = index.mediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
        // The row first: a partial file without one is a leftover (check deletes it).
        index.putMediaFile(MediaFile(ref.itemId, ref.mediaVersion, ref.fileName, MediaStoreKind.CACHE, 0, false, existing?.addedAt ?: nowMs(), existing?.lastPlayedAt))
        val partial = PartialFile.open(files, dataPath, mapPath(ref), partialKey(ref, etag), length, blockSize)
        index.setMediaFileSize(ref.itemId, ref.mediaVersion, ref.fileName, partial.presentBytes, false)
        partial.onSaved = { present -> index.setMediaFileSize(ref.itemId, ref.mediaVersion, ref.fileName, present, false) }
        return partial
    }

    /** [ref]'s saved block map (null: nothing present), without opening the file: how much of it is here. */
    fun partialMap(ref: MediaRef, length: Long, etag: String? = null): BlockMap? =
        PartialFile.savedMap(files, partialPath(ref), mapPath(ref), partialKey(ref, etag), length)

    /**
     * The length and `ETag` (null: none) of [ref]'s partial file as its saved map names them, null when there is no
     * readable map for [ref] next to a file of that length: what a download resumed after a restart opens again
     * with [openPartial] before asking the server anything.
     */
    fun savedPartial(ref: MediaRef): Pair<Long, String?>? {
        val (key, length) = BlockMap.header(files.readBytes(mapPath(ref))) ?: return null
        val etag = when {
            key == ref.key -> null
            key.startsWith(ref.key + "#") -> key.substring(ref.key.length + 1)
            else -> return null
        }
        if (files.size(partialPath(ref)) != length) return null
        if (index.mediaFile(ref.itemId, ref.mediaVersion, ref.fileName)?.complete == true) return null
        return length to etag
    }

    /**
     * [partial] (of [ref]) has every block: it is closed and renamed to its final name in one step, its map deleted,
     * and it goes to the pinned store when an offline playlist pins its item.
     */
    fun completePartial(ref: MediaRef, partial: PartialFile): LocalMediaFile {
        check(partial.isComplete) { "not complete" }
        partial.closeQuietly()
        val final = path(ref, MediaStoreKind.CACHE)
        files.delete(final)
        if (!files.rename(partial.dataPath, final)) throw MediaFileException("The finished download couldn't be renamed")
        files.delete(partial.mapPath)
        val existing = index.mediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
        index.putMediaFile(MediaFile(ref.itemId, ref.mediaVersion, ref.fileName, MediaStoreKind.CACHE, partial.length, true, existing?.addedAt ?: nowMs(), existing?.lastPlayedAt))
        if (index.pinnedBy(ref.itemId).isNotEmpty()) moveTo(ref, MediaStoreKind.PINNED)
        return local(ref) ?: throw MediaFileException("The finished download is gone")
    }

    /** Deletes [ref]'s partial file and map (and its row when there is no complete copy). */
    fun discardPartial(ref: MediaRef) {
        files.delete(partialPath(ref))
        files.delete(mapPath(ref))
        val row = index.mediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
        if (row != null && !row.complete) index.removeMediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
    }

    /** Deletes every copy of [ref] (both stores, partial file, map) and its row. */
    fun delete(ref: MediaRef) {
        for (store in MediaStoreKind.entries) files.delete(path(ref, store))
        files.delete(partialPath(ref))
        files.delete(mapPath(ref))
        index.removeMediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
        removeEmptyParents(path(ref, MediaStoreKind.CACHE))
        removeEmptyParents(path(ref, MediaStoreKind.PINNED))
    }

    /**
     * Moves [ref]'s complete copy to [store]: a rename on the same volume, else a copy (to a temporary name, renamed
     * into place) and the old one deleted. Nothing is fetched again. False when there is no complete copy.
     */
    fun moveTo(ref: MediaRef, store: MediaStoreKind): Boolean {
        val local = local(ref) ?: return false
        if (local.store == store) return true
        val to = path(ref, store)
        files.createDirectories(parentOf(to))
        if (!files.rename(local.path, to)) {
            val tmp = to + MediaRef.TMP_SUFFIX
            try {
                files.copy(local.path, tmp)
                if (!files.rename(tmp, to)) throw MediaFileException("The copy couldn't be renamed")
            } catch (e: Exception) {
                files.delete(tmp)
                throw e
            }
            files.delete(local.path)
        }
        index.moveMediaFile(ref.itemId, ref.mediaVersion, ref.fileName, store)
        removeEmptyParents(local.path)
        return true
    }

    /**
     * Puts [itemId]'s complete files where its pins say: the pinned store while an offline playlist pins it, else the
     * cache (unpinning makes them purgeable instead of deleting them).
     */
    fun placeItem(itemId: String) {
        val store = if (index.pinnedBy(itemId).isNotEmpty()) MediaStoreKind.PINNED else MediaStoreKind.CACHE
        for (row in index.mediaFiles(itemId)) {
            if (row.complete && row.store != store) moveTo(MediaRef(row.itemId, row.mediaVersion, row.fileName), store)
        }
    }

    /** [ref] was played now (the cache's least-recently-played order). */
    fun played(ref: MediaRef, at: Long = nowMs()) {
        index.mediaFilePlayed(ref.itemId, ref.mediaVersion, ref.fileName, at)
    }

    /** The bytes [store] takes, by the index (a partial file counts its present blocks). */
    fun size(store: MediaStoreKind): Long = index.storeSize(store)

    /** The free space on the cache's volume (the OS's real free space). */
    fun freeSpace(): Long = files.freeSpace(cacheDir)

    /** The cache's size limit now: the setting, or the OS's cache quota when smaller. */
    fun cacheLimit(): Long {
        val setting = index.cacheSettings.maxBytes
        val quota = try {
            cacheQuotaBytes()
        } catch (_: Exception) {
            null
        }
        return if (quota != null && quota >= 0) minOf(setting, quota) else setting
    }

    /**
     * Deletes cached files, least recently played first, while the cache is over its limit ([cacheLimit]) or the
     * volume's free space is under the floor. Never [keep] (the playing and pre-cached entries, partial or not), nor
     * files of pinned items, nor anything in the pinned store. Returns what was deleted.
     */
    fun evict(keep: Set<MediaRef> = emptySet()): List<MediaRef> {
        val floor = index.cacheSettings.freeSpaceFloorBytes
        val limit = cacheLimit()
        var size = size(MediaStoreKind.CACHE)
        val pinned = index.pinnedItems().toSet()
        val evicted = ArrayList<MediaRef>()
        for (row in index.mediaFilesLeastRecentlyPlayed(MediaStoreKind.CACHE)) {
            if (size <= limit && files.freeSpace(cacheDir) >= floor) break
            val ref = MediaRef(row.itemId, row.mediaVersion, row.fileName)
            if (ref in keep || row.itemId in pinned) continue
            delete(ref)
            size -= row.size
            evicted += ref
        }
        return evicted
    }

    /**
     * Clear cache: deletes every cached file but [keep] and the files of pinned items (as [evict]; never touches the
     * pinned store).
     */
    fun clearCache(keep: Set<MediaRef> = emptySet()): List<MediaRef> {
        val pinned = index.pinnedItems().toSet()
        val cleared = ArrayList<MediaRef>()
        for (row in index.mediaFilesLeastRecentlyPlayed(MediaStoreKind.CACHE)) {
            val ref = MediaRef(row.itemId, row.mediaVersion, row.fileName)
            if (ref in keep || row.itemId in pinned) continue
            delete(ref)
            cleared += ref
        }
        return cleared
    }

    /**
     * Brings the index and the folders together (at start, and when the stores may have changed behind the app's
     * back): rows whose files are gone are dropped, complete files the index doesn't know are added, and leftovers
     * (partial files without a row or a map, temporary files, empty folders) are deleted.
     */
    fun check(): MediaCheck {
        val dropped = ArrayList<MediaRef>()
        val adopted = ArrayList<MediaRef>()
        var leftovers = 0
        for (row in index.allMediaFiles()) {
            val ref = try {
                MediaRef(row.itemId, row.mediaVersion, row.fileName)
            } catch (_: IllegalArgumentException) {
                index.removeMediaFile(row.itemId, row.mediaVersion, row.fileName)
                continue
            }
            if (row.complete) {
                if (local(ref) == null) dropped += ref
            } else if (local(ref) == null && !(files.exists(partialPath(ref)) && files.exists(mapPath(ref)))) {
                discardPartial(ref)
                dropped += ref
            }
        }
        for (store in MediaStoreKind.entries) {
            val root = dir(store)
            for (item in files.list(root)) {
                val itemDir = "$root/$item"
                for (version in files.list(itemDir)) {
                    val versionDir = "$itemDir/$version"
                    for (name in files.list(versionDir)) {
                        val path = "$versionDir/$name"
                        if (files.isDirectory(path)) continue
                        val ref = refOf(item, version, name.removeSuffix(MediaRef.PARTIAL_SUFFIX).removeSuffix(MediaRef.MAP_SUFFIX))
                        val partialName = name.endsWith(MediaRef.PARTIAL_SUFFIX) || name.endsWith(MediaRef.MAP_SUFFIX)
                        when {
                            name.endsWith(MediaRef.TMP_SUFFIX) || ref == null -> {
                                if (name.endsWith(MediaRef.TMP_SUFFIX) && files.delete(path)) leftovers++
                            }
                            partialName -> {
                                val row = index.mediaFile(ref.itemId, ref.mediaVersion, ref.fileName)
                                val paired = files.exists(partialPath(ref)) && files.exists(mapPath(ref))
                                if (store == MediaStoreKind.PINNED || row == null || row.complete || !paired) {
                                    if (files.delete(path)) leftovers++
                                }
                            }
                            index.mediaFile(ref.itemId, ref.mediaVersion, ref.fileName)?.let { it.complete && it.store == store } != true -> {
                                if (local(ref)?.path == path) {
                                    adopted += ref
                                } else if (files.delete(path)) {
                                    leftovers++ // the same file in the other store too: the indexed one stays
                                }
                            }
                        }
                    }
                    if (files.list(versionDir).isEmpty()) files.delete(versionDir)
                }
                if (files.list(itemDir).isEmpty()) files.delete(itemDir)
            }
        }
        return MediaCheck(dropped, adopted, leftovers)
    }

    private fun refOf(item: String, version: String, name: String): MediaRef? = try {
        val v = version.toIntOrNull() ?: return null
        if (v.toString() != version) return null
        MediaRef(item, v, name)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun dir(store: MediaStoreKind): String = if (store == MediaStoreKind.PINNED) pinnedDir else cacheDir

    private fun partialKey(ref: MediaRef, etag: String?): String = if (etag == null) ref.key else ref.key + "#" + etag

    /** Deletes the version and item folders of [path] when they are empty. */
    private fun removeEmptyParents(path: String) {
        val versionDir = parentOf(path)
        if (files.list(versionDir).isEmpty()) files.delete(versionDir)
        val itemDir = parentOf(versionDir)
        if (files.list(itemDir).isEmpty()) files.delete(itemDir)
    }

    private fun parentOf(path: String): String = path.substring(0, path.lastIndexOf('/'))
}
