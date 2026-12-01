package io.siggi.togethertunes.shared.offline

import io.ktor.http.HttpMethod
import io.ktor.http.URLBuilder
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.Conditional
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.LibraryChanges
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** What an [OfflineSync.sync] did. */
data class OfflineSyncReport(
    /** The library was refetched whole (`full: true`, the first sync, or a cursor or `since` the server refused). */
    val libraryFull: Boolean = false,
    /** Library entries applied (also unchanged ones sent again). */
    val libraryUpserted: Int = 0,
    /** Items the changes said left the library. */
    val libraryRemoved: Int = 0,
    /** The library's version was the stored one, so nothing was asked. */
    val librarySkipped: Boolean = false,
    /** The playlist list answered `304`. */
    val playlistListNotModified: Boolean = false,
    /** Playlists whose entries were fetched (`200`). */
    val playlistsFetched: List<String> = emptyList(),
    /** Playlists whose entries were asked for and answered `304`. */
    val playlistsNotModified: List<String> = emptyList(),
    /** Playlists removed (missing from the list, or `404` when fetched). */
    val playlistsRemoved: List<String> = emptyList(),
)

/**
 * Keeps an account's [OfflineStore] up to date with the server's offline sync (`../plan/docs/apps.md` "Offline sync";
 * PLAN.md A10), whenever the app is online (opening the frame, back in the foreground, a network change, and
 * pull-to-refresh, which runs this same sync):
 *
 * - **Library:** `GET /api/library/changes?since=<libraryVersion>` (`since=0` the first time), paged by `cursor`
 *   ([pageLimit], up to 1000), applying `upserted` and `removed` as they come. The `libraryVersion` is stored only
 *   after the last page. On `full: true` the library is refetched (`GET /api/library`, paged) and that answer's
 *   version stored. The cursor errors: `invalid_limit` retries with the server's default limit; `invalid_cursor`
 *   starts the pages over once, then refetches whole; `invalid_since` refetches whole with `GET /api/me`'s version
 *   (read before the refetch, so nothing that changes during it is skipped).
 * - **Playlists:** `GET /api/playlists` with the stored `ETag` (`304`: the list is unchanged), then the entries
 *   (`GET /api/playlists/{id}`, Liked Songs `GET /api/me/likes`) only of playlists whose listed `version` differs from
 *   the stored entries' one, each with its stored `ETag` in `If-None-Match`. A playlist missing from the list (or
 *   `404` when fetched) was deleted.
 * - **Settings:** `GET /api/me/settings`, kept as it came.
 *
 * Upserts replace ("the server may resend an unchanged entry"), removing an unknown item does nothing, and versions,
 * `ETag`s and cursors are compared for equality only. Errors other than the cursor ones are thrown ([ApiException]);
 * what was applied before stays (it is idempotent) and the next sync starts from the version last stored. One sync
 * runs at a time.
 */
class OfflineSync(
    private val api: ApiClient,
    private val store: OfflineStore,
    private val pageLimit: Int = MAX_CHANGES_LIMIT,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()

    /**
     * Syncs the library, the playlists and the settings. [knownLibraryVersion]: the `libraryVersion` the caller just
     * got (`GET /api/me`); when it equals the stored one, the library isn't asked.
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun sync(knownLibraryVersion: Long? = null): OfflineSyncReport = mutex.withLock {
        val library = library(knownLibraryVersion)
        val playlists = playlists()
        settings()
        library.copy(
            playlistListNotModified = playlists.playlistListNotModified,
            playlistsFetched = playlists.playlistsFetched,
            playlistsNotModified = playlists.playlistsNotModified,
            playlistsRemoved = playlists.playlistsRemoved,
        )
    }

    // ---- Library ----

    private suspend fun library(knownVersion: Long?): OfflineSyncReport {
        val stored = db { store.libraryVersion }
        if (knownVersion != null && stored != null && knownVersion == stored) return OfflineSyncReport(librarySkipped = true)
        val since = stored ?: 0L
        var cursor: String? = null
        var limit: Int? = pageLimit
        var restarted = false
        var version: Long? = null
        var upserted = 0
        var removed = 0
        val seen = HashSet<String>()
        while (true) {
            val page = try {
                api.request(HttpMethod.Get, changesPath(since, cursor, limit), LibraryChanges.serializer())
            } catch (e: ApiException) {
                when {
                    e.status == 400 && e.code == INVALID_LIMIT && limit != null -> {
                        limit = null
                        continue
                    }
                    e.status == 400 && e.code == INVALID_CURSOR && cursor != null && !restarted -> {
                        restarted = true
                        cursor = null
                        version = null
                        seen.clear()
                        continue
                    }
                    e.status == 400 && (e.code == INVALID_CURSOR || e.code == INVALID_SINCE) -> return refetchLibrary(null)
                    else -> throw e
                }
            }
            if (page.full) return refetchLibrary(page.libraryVersion)
            if (version == null) version = page.libraryVersion
            // `removed` comes on the first page only; applied whenever it comes.
            db { store.applyLibraryChanges(page.upserted, page.removed) }
            upserted += page.upserted.size
            removed += page.removed.size
            val next = page.nextCursor ?: break
            // A repeated cursor would never end: stop without storing the version, so the next sync asks again.
            if (!seen.add(next)) return OfflineSyncReport(libraryUpserted = upserted, libraryRemoved = removed)
            cursor = next
        }
        val done = version
        db { store.libraryVersion = done }
        return OfflineSyncReport(libraryUpserted = upserted, libraryRemoved = removed)
    }

    /**
     * Refetches the whole library (`GET /api/library`, paged) and stores [version] (the `full` answer's), or
     * `GET /api/me`'s `libraryVersion` read before the refetch when null.
     */
    private suspend fun refetchLibrary(version: Long?): OfflineSyncReport {
        val target = version ?: api.request(HttpMethod.Get, ME_PATH, Me.serializer()).libraryVersion
        var restarted = false
        while (true) {
            val ids = HashSet<String>()
            var cursor: String? = null
            val seen = HashSet<String>()
            try {
                while (true) {
                    val page = api.page(LIBRARY_PATH, LibraryEntry.serializer(), cursor, MAX_LIBRARY_LIMIT)
                    db { store.applyLibraryChanges(page.items, emptyList()) }
                    page.items.forEach { ids.add(it.item.id) }
                    val next = page.nextCursor ?: break
                    if (!seen.add(next)) break
                    cursor = next
                }
            } catch (e: ApiException) {
                if (e.status == 400 && e.code == INVALID_CURSOR && !restarted) {
                    restarted = true
                    continue
                }
                throw e
            }
            db {
                store.transaction {
                    store.keepOnlyLibrary(ids)
                    store.libraryVersion = target
                }
            }
            return OfflineSyncReport(libraryFull = true, libraryUpserted = ids.size)
        }
    }

    // ---- Playlists ----

    private suspend fun playlists(): OfflineSyncReport {
        val etag = db { store.playlistsEtag }
        var notModified = false
        when (val first = api.getConditional(playlistsPage(null), CursorPage.serializer(Playlist.serializer()), etag)) {
            Conditional.NotModified -> notModified = true
            is Conditional.Fresh -> {
                val list = ArrayList(first.value.items)
                var cursor = first.value.nextCursor
                val seen = HashSet<String>()
                while (cursor != null && seen.add(cursor)) {
                    val page = api.page(PLAYLISTS_PATH, Playlist.serializer(), cursor, MAX_PLAYLISTS_LIMIT)
                    list.addAll(page.items)
                    cursor = page.nextCursor
                }
                // The ETag is over the page: only a list that fit on one page can be asked for again with it.
                val single = first.value.nextCursor == null
                db {
                    store.transaction {
                        store.replacePlaylistList(list)
                        store.playlistsEtag = if (single) first.etag else null
                    }
                }
            }
        }
        val fetched = ArrayList<String>()
        val unchanged = ArrayList<String>()
        val removed = ArrayList<String>()
        for (stored in db { store.playlists() }) {
            if (!stored.entriesOutdated) continue
            val p = stored.playlist
            val path = if (p.builtin == PlaylistBuiltin.LIKES) LIKES_PATH else PLAYLISTS_PATH + "/" + p.id.encodeURLPathPart()
            val answer = try {
                api.getConditional(path, PlaylistWithEntries.serializer(), stored.entriesEtag)
            } catch (e: NotFoundException) {
                db { store.removePlaylist(p.id) }
                // The list's ETag no longer describes what is stored.
                db { store.playlistsEtag = null }
                removed.add(p.id)
                continue
            }
            when (answer) {
                Conditional.NotModified -> unchanged.add(p.id)
                is Conditional.Fresh -> {
                    db { store.storePlaylistEntries(answer.value, answer.etag) }
                    fetched.add(p.id)
                }
            }
        }
        return OfflineSyncReport(
            playlistListNotModified = notModified,
            playlistsFetched = fetched,
            playlistsNotModified = unchanged,
            playlistsRemoved = removed,
        )
    }

    // ---- Settings ----

    private suspend fun settings() {
        val settings = api.request(HttpMethod.Get, SETTINGS_PATH, JsonObject.serializer())
        db { store.settings = settings }
    }

    private suspend fun <T> db(block: () -> T): T = withContext(io) { block() }

    companion object {
        const val CHANGES_PATH = "/api/library/changes"
        const val LIBRARY_PATH = "/api/library"
        const val PLAYLISTS_PATH = "/api/playlists"
        const val LIKES_PATH = "/api/me/likes"
        const val ME_PATH = "/api/me"
        const val SETTINGS_PATH = "/api/me/settings"
        const val INVALID_SINCE = "invalid_since"
        const val INVALID_CURSOR = "invalid_cursor"
        const val INVALID_LIMIT = "invalid_limit"

        /** The changes' page size limit (1–1000). */
        const val MAX_CHANGES_LIMIT = 1000

        /** `GET /api/library`'s and `GET /api/playlists`' page size limit (1–200). */
        const val MAX_LIBRARY_LIMIT = 200
        const val MAX_PLAYLISTS_LIMIT = 200

        /** `GET /api/library/changes?since=…[&cursor=…][&limit=…]`. */
        fun changesPath(since: Long, cursor: String?, limit: Int?): String {
            val b = URLBuilder("http://localhost$CHANGES_PATH")
            b.parameters.append("since", since.toString())
            if (cursor != null) b.parameters.append("cursor", cursor)
            if (limit != null) b.parameters.append("limit", limit.toString())
            return b.build().encodedPathAndQuery
        }

        private fun playlistsPage(cursor: String?): String {
            val b = URLBuilder("http://localhost$PLAYLISTS_PATH")
            if (cursor != null) b.parameters.append("cursor", cursor)
            b.parameters.append("limit", MAX_PLAYLISTS_LIMIT.toString())
            return b.build().encodedPathAndQuery
        }
    }
}
