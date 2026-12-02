package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.ShowGroup
import io.siggi.togethertunes.shared.api.model.ShowSeason
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.OFFLINE_ACTION
import io.siggi.togethertunes.shared.library.EditRequest
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.OrderHashAnswer
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.SortColumn
import io.siggi.togethertunes.shared.viewmodel.SortFields
import io.siggi.togethertunes.shared.viewmodel.SortState
import io.siggi.togethertunes.shared.viewmodel.sortRows
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The code of an edit refused while the server can't be reached ("You're offline."). */
const val OFFLINE_CODE = "offline"

/** What a list says that isn't stored on the device (a playlist whose songs never synced). */
const val NOT_STORED = "This isn't stored on this device."

/**
 * Reads from the server, or from the account's offline database while it can't be reached (PLAN.md A10 "Alone mode
 * offline": the library and playlists are browsed from the offline database). While [offline] says so the database
 * answers at once (no wait for a connection that fails); otherwise the server does, and a request that can't reach it
 * ([NetworkException]) is answered from the database instead. Edits ([refuseOffline]) are refused while offline with
 * "You're offline." (Siggi, 2026-11-29: no queued edits for now).
 */
class OfflineReads(
    val offline: StateFlow<Boolean>,
    private val store: suspend () -> OfflineStore?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    /** [online], or [local] from the database (off the main thread) while offline; null from [local]: not stored. */
    suspend fun <T> read(online: suspend () -> T, local: (OfflineStore) -> T?): T {
        if (!offline.value) {
            try {
                return online()
            } catch (e: NetworkException) {
                return fromStore(local) ?: throw e
            }
        }
        return fromStore(local) ?: throw ApiException(0, OFFLINE_CODE, NOT_STORED)
    }

    private suspend fun <T> fromStore(local: (OfflineStore) -> T?): T? {
        val s = store() ?: return null
        return withContext(io) { local(s) }
    }

    /** An edit: refused while offline. */
    fun refuseOffline() {
        if (offline.value) throw ApiException(0, OFFLINE_CODE, OFFLINE_ACTION)
    }
}

/**
 * [LibraryApi] that browses the offline database while the server can't be reached ([OfflineReads]): the library's
 * views (one page with every entry, filtered by type and sorted by the server's rules), the shows, Liked Songs and the
 * playlists with their stored entries, which playlists hold a song, and the `doubleClickAlone` setting. Edits are
 * refused while offline; the rest goes to [online].
 */
class OfflineLibraryApi(private val online: LibraryApi, private val reads: OfflineReads) : LibraryApi {
    override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> =
        reads.read({ online.libraryPage(path, params, cursor, limit) }) { s ->
            // The whole view comes as one page: a later page (a cursor from the server) has nothing more.
            if (cursor != null) CursorPage(emptyList()) else CursorPage(libraryView(s.libraryEntries(), path, params))
        }

    override suspend fun shows(name: String?): ShowsResponse = reads.read({ online.shows(name) }) { s ->
        ShowsResponse(groupShows(s.libraryEntries(), name))
    }

    override suspend fun likes(): PlaylistWithEntries = reads.read({ online.likes() }) { s ->
        s.playlists().firstOrNull { it.playlist.builtin == PlaylistBuiltin.LIKES }?.let { storedWithEntries(s, it.playlist.id) }
    }

    override suspend fun playlist(id: String): PlaylistWithEntries = reads.read({ online.playlist(id) }) { s -> storedWithEntries(s, id) }

    override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = online.autoplayPlaylist(room, id)

    override fun absoluteUrl(path: String): String = online.absoluteUrl(path)

    override suspend fun itemLinks(itemId: String): List<ItemLink> = reads.read({ online.itemLinks(itemId) }) { emptyList() }

    override suspend fun doubleClickAlone(): String? = reads.read({ Box(online.doubleClickAlone()) }) { s ->
        // Found or not, the stored settings answer (null: the default, Play immediately).
        Box((s.settings?.get(DOUBLE_CLICK_ALONE) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull)
    }.value

    override suspend fun removePlaylistEntry(playlistId: String, entryId: String) {
        reads.refuseOffline()
        online.removePlaylistEntry(playlistId, entryId)
    }

    override suspend fun unlike(itemId: String) {
        reads.refuseOffline()
        online.unlike(itemId)
    }

    override suspend fun playlistsHolding(itemId: String): List<String> = reads.read({ online.playlistsHolding(itemId) }) { s ->
        s.playlistsHolding(itemId).mapNotNull { s.playlist(it)?.playlist?.name }
    }

    override suspend fun removeFromLibrary(itemId: String) {
        reads.refuseOffline()
        online.removeFromLibrary(itemId)
    }

    override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries {
        reads.refuseOffline()
        return online.moveEntries(playlistId, entryIds, before)
    }

    override suspend fun playlistEdit(playlistId: String, likes: Boolean, request: EditRequest<*>): OrderHashAnswer {
        reads.refuseOffline()
        return online.playlistEdit(playlistId, likes, request)
    }

    private class Box<T>(val value: T)

    companion object {
        const val DOUBLE_CLICK_ALONE = "doubleClickAlone"

        /** Playlist [id] with its stored entries; null when they were never stored. */
        fun storedWithEntries(s: OfflineStore, id: String): PlaylistWithEntries? {
            val stored = s.playlist(id) ?: return null
            if (stored.entriesVersion == null) return null
            return s.playlistWithEntries(id)
        }

        /**
         * A library view from the stored library ([entries], most recently added first) as the server lists it:
         * [path] `/api/library` with `type=` (comma-separated media types; none: every entry) or
         * `/api/library/uncategorized`, sorted by `sort=` / `order=` (the server's rules, as [sortRows]).
         */
        fun libraryView(entries: List<LibraryEntry>, path: String, params: List<Pair<String, String>>): List<LibraryEntry> {
            val q = params.toMap()
            val types: Set<String>? = if (path == LibraryListViewModel.UNCATEGORIZED_PATH) {
                setOf(MediaType.UNCATEGORIZED)
            } else {
                q["type"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()?.ifEmpty { null }
            }
            val filtered = if (types == null) entries else entries.filter { it.item.mediaType in types }
            val column = q["sort"]?.let { SortColumn.of(it) } ?: SortColumn.NUM
            val sort = SortState(column, q["order"] == "desc")
            return sortRows(filtered, sort) { e ->
                SortFields(e.item.title, e.item.artist, e.item.album, e.item.durationMs, e.addedAt)
            }
        }

        /**
         * The stored library's `show` items grouped as `GET /api/library/shows` does (the server's `Episodes.group`):
         * by show name (trimmed, case-insensitively; named as the first episode in order spells it), shows by name,
         * seasons without a number first, then 0, 1, …, episodes by number, ties by item id; [name]: only that show.
         */
        fun groupShows(entries: List<LibraryEntry>, name: String?): List<ShowGroup> {
            fun key(n: String) = n.trim().lowercase()
            val episodes = entries.filter { it.item.mediaType == MediaType.SHOW && it.item.show != null }
                .filter { name == null || key(it.item.show!!.name) == key(name) }
                .sortedWith(
                    compareBy<LibraryEntry, Int?>(nullsFirst()) { it.item.show!!.season }
                        .thenBy { it.item.show!!.episode }
                        .thenBy { it.item.id },
                )
            val byShow = LinkedHashMap<String, MutableList<LibraryEntry>>()
            for (e in episodes) byShow.getOrPut(key(e.item.show!!.name)) { ArrayList() } += e
            return byShow.entries.sortedBy { it.key }.map { (_, list) ->
                val seasons = LinkedHashMap<Int?, MutableList<LibraryEntry>>()
                for (e in list) seasons.getOrPut(e.item.show!!.season) { ArrayList() } += e
                ShowGroup(list.first().item.show!!.name.trim(), seasons.map { (season, eps) -> ShowSeason(season, eps) })
            }
        }
    }
}

/**
 * [FrameApi] that reads the sidebar from the offline database while the server can't be reached ([OfflineReads]):
 * the playlists, the Uncategorized count and whether a song is liked (Liked Songs' stored entries). Liking is
 * refused while offline; the account and the rooms come from [online] only.
 */
class OfflineFrameApi(private val online: FrameApi, private val reads: OfflineReads) : FrameApi {
    override suspend fun me(): Me = online.me()

    override suspend fun playlists(): List<Playlist> = reads.read({ online.playlists() }) { s ->
        s.playlists().map { it.playlist }.ifEmpty { null }
    }

    override suspend fun uncategorizedCount(): Int = reads.read({ online.uncategorizedCount() }) { s ->
        s.libraryEntries().count { it.item.mediaType == MediaType.UNCATEGORIZED }
    }

    override suspend fun rooms(): List<Room> = online.rooms()

    override suspend fun liked(itemId: String): Boolean = reads.read({ online.liked(itemId) }) { s ->
        val likes = s.playlists().firstOrNull { it.playlist.builtin == PlaylistBuiltin.LIKES } ?: return@read null
        s.playlistEntries(likes.playlist.id).any { it.item.id == itemId }
    }

    override suspend fun setLiked(itemId: String, liked: Boolean) {
        reads.refuseOffline()
        online.setLiked(itemId, liked)
    }

    override fun absoluteUrl(path: String): String = online.absoluteUrl(path)

    override suspend fun imageHeaders(): Map<String, String> = online.imageHeaders()
}
