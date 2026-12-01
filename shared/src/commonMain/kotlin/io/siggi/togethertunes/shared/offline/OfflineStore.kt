package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.SqlDriver
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.offline.db.Cache_settings
import io.siggi.togethertunes.shared.offline.db.Media_file
import io.siggi.togethertunes.shared.offline.db.OfflineDb
import io.siggi.togethertunes.shared.offline.db.Stored_item
import io.siggi.togethertunes.shared.offline.db.Stored_playlist
import io.siggi.togethertunes.shared.time.wallClockMs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject

/** Which store a media file is in (PLAN.md A10): [PINNED] (offline items, never deleted by the OS) or [CACHE] (purgeable). */
enum class MediaStoreKind(val wire: String) {
    PINNED("pinned"),
    CACHE("cache"),
    ;

    companion object {
        fun of(wire: String): MediaStoreKind = entries.firstOrNull { it.wire == wire } ?: CACHE
    }
}

/**
 * A file in the media index: [fileName] (`audio.m4a`, `mezz.mp4`, `cover.jpg`, …) of [itemId]'s [mediaVersion], in
 * [store], [size] bytes on disk (a partial file: its present blocks), [complete] when every byte is there.
 * [lastPlayedAt] (epoch ms; null: never played) orders the cache's eviction. The file system is the truth: a row
 * only says where to look.
 */
data class MediaFile(
    val itemId: String,
    val mediaVersion: Int,
    val fileName: String,
    val store: MediaStoreKind,
    val size: Long,
    val complete: Boolean,
    val addedAt: Long,
    val lastPlayedAt: Long? = null,
)

/**
 * The cache settings (PLAN.md A10): the cache's size limit, the free-space floor, how many upcoming queue entries
 * are pre-cached on unmetered and on metered networks (0: off), and whether offline playlists download on mobile data.
 */
data class CacheSettings(
    val maxBytes: Long = DEFAULT_MAX_BYTES,
    val freeSpaceFloorBytes: Long = DEFAULT_FREE_SPACE_FLOOR_BYTES,
    val precacheUnmetered: Int = 3,
    val precacheMetered: Int = 1,
    val downloadOnMobileData: Boolean = false,
) {
    companion object {
        const val DEFAULT_MAX_BYTES: Long = 2L * 1024 * 1024 * 1024
        const val DEFAULT_FREE_SPACE_FLOOR_BYTES: Long = 1L * 1024 * 1024 * 1024
    }
}

/**
 * A playlist as stored: the list's fields ([playlist], whose `version` is the list's), and the version, `ETag` and
 * order hash of the entries stored with it ([entriesVersion] null: none stored yet).
 */
data class StoredPlaylist(
    val playlist: Playlist,
    val entriesVersion: Long?,
    val entriesEtag: String?,
    val hash: String?,
) {
    /** The stored entries are from another version than the list says (or there are none): fetch them. */
    val entriesOutdated: Boolean get() = entriesVersion != playlist.version
}

/** A file in the download queue ([MediaDownloads]): its [priority]'s wire name and where it starts ([fromOffset]). */
data class StoredDownload(
    val itemId: String,
    val mediaVersion: Int,
    val fileName: String,
    val priority: String,
    val fromOffset: Long,
)

/** A playlist made available offline, with its video option. */
data class OfflinePlaylistSetting(val playlistId: String, val video: Boolean, val since: Long)

/**
 * One account's offline database (PLAN.md A10): the library and every playlist with its entries and items (with
 * `mediaVersion`), the user settings, the media index (files, stores, sizes, last played, pins by playlist), the cache
 * settings and the queue of plays to report. [OfflineSync] keeps the first part up to date.
 *
 * Every call is blocking (SQLite): call it off the main thread. Calls may come from several threads.
 */
class OfflineStore(private val driver: SqlDriver) : AutoCloseable {
    private val db = OfflineDb(driver)

    /** Runs [block] in one transaction (all or nothing). */
    fun <T> transaction(block: () -> T): T = db.transactionWithResult { block() }

    // ---- Sync state ----

    /** The `libraryVersion` the stored library is complete at (null: never synced). Opaque: compare for equality only. */
    var libraryVersion: Long?
        get() = meta(KEY_LIBRARY_VERSION)?.toLongOrNull()
        set(value) = setMeta(KEY_LIBRARY_VERSION, value?.toString())

    /** The `ETag` of `GET /api/playlists` the stored list is from (null: none). */
    var playlistsEtag: String?
        get() = meta(KEY_PLAYLISTS_ETAG)
        set(value) = setMeta(KEY_PLAYLISTS_ETAG, value)

    /** The user settings (`GET /api/me/settings`) as last fetched, null when never. */
    var settings: JsonObject?
        get() = meta(KEY_SETTINGS)?.let {
            try {
                ApiJson.decodeFromString(JsonObject.serializer(), it)
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        set(value) = setMeta(KEY_SETTINGS, value?.let { ApiJson.encodeToString(JsonObject.serializer(), it) })

    private fun meta(key: String): String? = db.metaQueries.get(key).executeAsOneOrNull()

    private fun setMeta(key: String, value: String?) {
        if (value == null) db.metaQueries.remove(key) else db.metaQueries.put(key, value)
    }

    // ---- Items ----

    /** The stored item [id] (from the library or a playlist), null when none. */
    fun item(id: String): ItemSummary? = db.itemsQueries.byId(id).executeAsOneOrNull()?.toSummary()

    /** Replaces the stored item with [item] (idempotent). */
    fun putItem(item: ItemSummary) {
        db.itemsQueries.upsert(
            item.id, item.kind, item.title, item.artist, item.album, item.durationMs, item.source, item.youtubeId,
            item.status, if (item.presentAsAudio) 1 else 0, item.mediaType, item.show?.name,
            item.show?.season?.toLong(), item.show?.episode?.toLong(), item.mediaVersion.toLong(),
        )
    }

    /** Whether a copy of [itemId] at [mediaVersion] is outdated: the synced item has another `mediaVersion`. */
    fun isOutdated(itemId: String, mediaVersion: Int): Boolean {
        val current = item(itemId) ?: return false
        return current.mediaVersion != mediaVersion
    }

    /** Deletes the items nothing refers to any more (not in the library, a playlist, the media index or a pin). */
    fun pruneItems() {
        db.itemsQueries.pruneOrphans()
    }

    /** How many items are stored. */
    fun itemCount(): Long = db.itemsQueries.count().executeAsOne()

    // ---- Library ----

    /**
     * Applies a page of `GET /api/library/changes` (or of a full refetch, [removed] empty): [removed] items leave
     * the library (an unknown one is a no-op), then each of [upserted] replaces its entry and item (an unchanged
     * entry sent again changes nothing). One transaction.
     */
    fun applyLibraryChanges(upserted: List<LibraryEntry>, removed: List<String>) = transaction {
        for (id in removed) db.libraryQueries.remove(id)
        for (entry in upserted) {
            putItem(entry.item)
            db.libraryQueries.upsert(entry.item.id, entry.addedAt, entry.via)
        }
        if (removed.isNotEmpty()) pruneItems()
    }

    /** Removes every library entry whose item isn't in [keep] (after a full refetch). */
    fun keepOnlyLibrary(keep: Set<String>) = transaction {
        for (id in db.libraryQueries.ids().executeAsList()) {
            if (id !in keep) db.libraryQueries.remove(id)
        }
        pruneItems()
    }

    /** The library, most recently added first (as `GET /api/library` lists it by default). */
    fun libraryEntries(): List<LibraryEntry> = db.libraryQueries.storedLibraryRows().executeAsList().map { r ->
        LibraryEntry(
            item(r.id, r.kind, r.title, r.artist, r.album, r.duration_ms, r.source, r.youtube_id, r.status, r.present_as_audio, r.media_type, r.show_name, r.show_season, r.show_episode, r.media_version),
            r.added_at,
            r.via,
        )
    }

    /** The library's entry of [itemId], null when it isn't in the library. */
    fun libraryEntry(itemId: String): LibraryEntry? = db.libraryQueries.storedLibraryRow(itemId).executeAsOneOrNull()?.let { r ->
        LibraryEntry(
            item(r.id, r.kind, r.title, r.artist, r.album, r.duration_ms, r.source, r.youtube_id, r.status, r.present_as_audio, r.media_type, r.show_name, r.show_season, r.show_episode, r.media_version),
            r.added_at,
            r.via,
        )
    }

    /** How many entries the library has. */
    fun libraryCount(): Long = db.libraryQueries.count().executeAsOne()

    // ---- Playlists ----

    /** Every stored playlist in the user's order (Liked Songs first, as the server lists it). */
    fun playlists(): List<StoredPlaylist> = db.playlistsQueries.all().executeAsList().map { it.toStored() }

    /** The stored playlist [id], null when none. */
    fun playlist(id: String): StoredPlaylist? = db.playlistsQueries.byId(id).executeAsOneOrNull()?.toStored()

    /**
     * Takes the playlist list (`GET /api/playlists`, every page) as it is now: each playlist's fields and place are
     * replaced (its stored entries stay, with their version), and playlists missing from it (deleted) are removed
     * with their entries, pins and offline setting.
     */
    fun replacePlaylistList(list: List<Playlist>) = transaction {
        val ids = HashSet<String>()
        list.forEachIndexed { index, p ->
            ids.add(p.id)
            db.playlistsQueries.upsertListed(index.toLong(), p.name, p.description, p.entryCount.toLong(), p.createdAt, p.updatedAt, p.builtin, p.version, p.id)
        }
        var removed = false
        for (id in db.playlistsQueries.ids().executeAsList()) {
            if (id !in ids) {
                db.playlistsQueries.remove(id)
                removed = true
            }
        }
        if (removed) pruneItems()
    }

    /** Removes playlist [id] with its entries, pins and offline setting (deleted on the server). */
    fun removePlaylist(id: String) = transaction {
        db.playlistsQueries.remove(id)
        pruneItems()
    }

    /**
     * Stores [playlist]'s entries (`GET /api/playlists/{id}` or `GET /api/me/likes`), replacing the stored ones, with
     * the answer's [etag]; its fields are taken too (it is added when the list didn't have it yet).
     */
    fun storePlaylistEntries(playlist: PlaylistWithEntries, etag: String?) = transaction {
        val existing = db.playlistsQueries.byId(playlist.id).executeAsOneOrNull()
        val p = playlist.playlist
        val position = existing?.position ?: (db.playlistsQueries.ids().executeAsList().size.toLong())
        db.playlistsQueries.upsertListed(position, p.name, p.description, p.entryCount.toLong(), p.createdAt, p.updatedAt, p.builtin, p.version, p.id)
        db.playlistsQueries.clearEntries(playlist.id)
        playlist.entries.forEachIndexed { index, e ->
            putItem(e.item)
            db.playlistsQueries.insertEntry(playlist.id, e.id, index.toLong(), e.item.id, e.addedAt)
        }
        db.playlistsQueries.setEntriesVersion(playlist.version, etag, playlist.hash, playlist.id)
        pruneItems()
    }

    /** The stored entries of playlist [id], in order (empty when none are stored). */
    fun playlistEntries(id: String): List<PlaylistEntry> = db.playlistsQueries.storedPlaylistRows(id).executeAsList().map { r ->
        PlaylistEntry(
            r.entry_id,
            item(r.id, r.kind, r.title, r.artist, r.album, r.duration_ms, r.source, r.youtube_id, r.status, r.present_as_audio, r.media_type, r.show_name, r.show_season, r.show_episode, r.media_version),
            r.entry_added_at,
        )
    }

    /** Playlist [id] with its stored entries, as `GET /api/playlists/{id}` gave it; null when it isn't stored. */
    fun playlistWithEntries(id: String): PlaylistWithEntries? {
        val stored = playlist(id) ?: return null
        val p = stored.playlist
        return PlaylistWithEntries(p.id, p.name, p.description, p.entryCount, p.createdAt, p.updatedAt, p.builtin, stored.entriesVersion ?: p.version, playlistEntries(id), stored.hash)
    }

    /** The ids of the stored playlists holding [itemId]. */
    fun playlistsHolding(itemId: String): List<String> = db.playlistsQueries.holding(itemId).executeAsList()

    // ---- Playlists available offline and pins ----

    /** Makes playlist [playlistId] available offline (with [video]: `mezz.mp4` too), or not ([on] false: also its pins go). */
    fun setAvailableOffline(playlistId: String, on: Boolean, video: Boolean = false, now: Long = wallClockMs().toLong()) = transaction {
        if (on) {
            val since = db.playlistsQueries.offline().executeAsList().firstOrNull { it.playlist_id == playlistId }?.since ?: now
            db.playlistsQueries.setOffline(playlistId, if (video) 1 else 0, since)
        } else {
            db.playlistsQueries.removeOffline(playlistId)
            for (item in db.mediaQueries.pinsOf(playlistId).executeAsList()) db.mediaQueries.unpin(item, playlistId)
        }
    }

    /** The playlists available offline, in the order they were made so. */
    fun offlinePlaylists(): List<OfflinePlaylistSetting> =
        db.playlistsQueries.offline().executeAsList().map { OfflinePlaylistSetting(it.playlist_id, it.video != 0L, it.since) }

    /** [playlistId] pins [itemId]. */
    fun pin(itemId: String, playlistId: String) {
        db.mediaQueries.pin(itemId, playlistId)
    }

    /** [playlistId] no longer pins [itemId]. */
    fun unpin(itemId: String, playlistId: String) {
        db.mediaQueries.unpin(itemId, playlistId)
    }

    /** The offline playlists pinning [itemId] (empty: not pinned). */
    fun pinnedBy(itemId: String): List<String> = db.mediaQueries.pinnedBy(itemId).executeAsList()

    /** Every pinned item. */
    fun pinnedItems(): List<String> = db.mediaQueries.pinnedItems().executeAsList()

    /** The items [playlistId] pins. */
    fun pinsOf(playlistId: String): List<String> = db.mediaQueries.pinsOf(playlistId).executeAsList()

    // ---- The media index ----

    /** Adds or replaces [file]'s row. */
    fun putMediaFile(file: MediaFile) {
        db.mediaQueries.put(
            file.itemId, file.mediaVersion.toLong(), file.fileName, file.store.wire, file.size,
            if (file.complete) 1 else 0, file.addedAt, file.lastPlayedAt,
        )
    }

    /** The row of [fileName] of [itemId]'s [mediaVersion], null when none. */
    fun mediaFile(itemId: String, mediaVersion: Int, fileName: String): MediaFile? =
        db.mediaQueries.get(itemId, mediaVersion.toLong(), fileName).executeAsOneOrNull()?.toMediaFile()

    /** Every file of [itemId], newest version first. */
    fun mediaFiles(itemId: String): List<MediaFile> = db.mediaQueries.forItem(itemId).executeAsList().map { it.toMediaFile() }

    /** Every file in the index. */
    fun allMediaFiles(): List<MediaFile> = db.mediaQueries.all().executeAsList().map { it.toMediaFile() }

    /** Removes a file's row. */
    fun removeMediaFile(itemId: String, mediaVersion: Int, fileName: String) {
        db.mediaQueries.remove(itemId, mediaVersion.toLong(), fileName)
    }

    /** The file moved to [store]. */
    fun moveMediaFile(itemId: String, mediaVersion: Int, fileName: String, store: MediaStoreKind) {
        db.mediaQueries.setStore(store.wire, itemId, mediaVersion.toLong(), fileName)
    }

    /** The file's size on disk and whether it is complete. */
    fun setMediaFileSize(itemId: String, mediaVersion: Int, fileName: String, size: Long, complete: Boolean) {
        db.mediaQueries.setSize(size, if (complete) 1 else 0, itemId, mediaVersion.toLong(), fileName)
    }

    /** The file was played at [at] (epoch ms), for the cache's least-recently-played order. */
    fun mediaFilePlayed(itemId: String, mediaVersion: Int, fileName: String, at: Long) {
        db.mediaQueries.played(at, itemId, mediaVersion.toLong(), fileName)
    }

    /** [store]'s files, least recently played first (never played: by when they came), for eviction. */
    fun mediaFilesLeastRecentlyPlayed(store: MediaStoreKind): List<MediaFile> =
        db.mediaQueries.inStoreLru(store.wire).executeAsList().map { it.toMediaFile() }

    /** The bytes [store]'s files take, by the index. */
    fun storeSize(store: MediaStoreKind): Long = db.mediaQueries.storeSize(store.wire).executeAsOne()

    /** Files of another media version than their item's current one (from the synced entries' `mediaVersion`). */
    fun outdatedMediaFiles(): List<MediaFile> = db.mediaQueries.outdated().executeAsList().map { it.toMediaFile() }

    // ---- Cache settings ----

    /** The cache settings ([CacheSettings]' defaults until they are changed). */
    var cacheSettings: CacheSettings
        get() = db.cacheSettingsQueries.get().executeAsOneOrNull()?.toSettings() ?: CacheSettings()
        set(value) {
            db.cacheSettingsQueries.set(
                value.maxBytes, value.freeSpaceFloorBytes, value.precacheUnmetered.toLong(), value.precacheMetered.toLong(),
                if (value.downloadOnMobileData) 1 else 0,
            )
        }

    // ---- Download queue ----

    /** The download manager's queue ([MediaDownloads]), in the order the files were asked for. */
    fun downloadJobs(): List<StoredDownload> = db.downloadsQueries.all().executeAsList().map {
        StoredDownload(it.item_id, it.media_version.toInt(), it.file_name, it.priority, it.from_offset)
    }

    /** Keeps [job] in the queue (a job for the same file is changed in place, keeping its place). */
    fun putDownloadJob(job: StoredDownload) = transaction {
        db.downloadsQueries.update(job.priority, job.fromOffset, job.itemId, job.mediaVersion.toLong(), job.fileName)
        db.downloadsQueries.add(job.itemId, job.mediaVersion.toLong(), job.fileName, job.priority, job.fromOffset)
    }

    /** Takes [fileName] of [itemId]'s [mediaVersion] out of the queue. */
    fun removeDownloadJob(itemId: String, mediaVersion: Int, fileName: String) {
        db.downloadsQueries.remove(itemId, mediaVersion.toLong(), fileName)
    }

    // ---- Plays to report ----

    /** The plays waiting to be reported, oldest first. */
    fun queuedPlays(): List<ReportedPlay> = db.playQueueQueries.storedPlays().executeAsList().map {
        ReportedPlay(it.id, it.item_id, it.played_at, it.played_ms, it.source)
    }

    /** Queues [play] (a play with an id already queued is ignored). */
    fun queuePlay(play: ReportedPlay) {
        db.playQueueQueries.add(play.id, play.itemId, play.playedAt, play.playedMs, play.source)
    }

    /** Removes the plays [ids] from the queue. */
    fun removeQueuedPlays(ids: Collection<String>) = transaction {
        for (id in ids) db.playQueueQueries.remove(id)
    }

    /** How many plays are queued. */
    fun queuedPlayCount(): Long = db.playQueueQueries.count().executeAsOne()

    override fun close() = driver.close()

    // ---- Mapping ----

    private fun Stored_item.toSummary(): ItemSummary =
        item(id, kind, title, artist, album, duration_ms, source, youtube_id, status, present_as_audio, media_type, show_name, show_season, show_episode, media_version)

    private fun item(
        id: String,
        kind: String,
        title: String,
        artist: String?,
        album: String?,
        durationMs: Long?,
        source: String,
        youtubeId: String?,
        status: String,
        presentAsAudio: Long,
        mediaType: String,
        showName: String?,
        showSeason: Long?,
        showEpisode: Long?,
        mediaVersion: Long,
    ): ItemSummary = ItemSummary(
        id = id,
        kind = kind,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        source = source,
        youtubeId = youtubeId,
        status = status,
        presentAsAudio = presentAsAudio != 0L,
        mediaType = mediaType,
        show = if (showName != null && showEpisode != null) ShowInfo(showName, showSeason?.toInt(), showEpisode.toInt()) else null,
        mediaVersion = mediaVersion.toInt(),
    )

    private fun Stored_playlist.toStored(): StoredPlaylist = StoredPlaylist(
        Playlist(id, name, description, entry_count.toInt(), created_at, updated_at, builtin, version),
        entries_version,
        entries_etag,
        hash,
    )

    private fun Media_file.toMediaFile(): MediaFile = MediaFile(
        item_id, media_version.toInt(), file_name, MediaStoreKind.of(store), size, complete != 0L, added_at, last_played_at,
    )

    private fun Cache_settings.toSettings(): CacheSettings = CacheSettings(
        max_bytes, free_space_floor_bytes, precache_unmetered.toInt(), precache_metered.toInt(), download_on_mobile_data != 0L,
    )

    companion object {
        const val KEY_LIBRARY_VERSION = "libraryVersion"
        const val KEY_PLAYLISTS_ETAG = "playlistsEtag"
        const val KEY_SETTINGS = "settings"
    }
}
