package io.siggi.togethertunes.shared.offline

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryChanges
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A server's offline sync on a MockEngine (`../plan/docs/apps.md` "Offline sync", `api.md`): the library with a change
 * log (versions only grow), `GET /api/library/changes` (paged with opaque cursors, `full`, the 400s), `GET /api/library`,
 * `GET /api/me`, the playlists with their ETags and `304`s, Liked Songs and `GET /api/me/settings`. [requests] logs
 * each request as `path?query` (with ` If-None-Match: …` when sent).
 */
internal class FakeSyncServer {
    private var version = 1000L
    private val library = LinkedHashMap<String, LibraryEntry>()

    /** The last change of each item: its version, and whether it was a removal. */
    private val lastChange = HashMap<String, Pair<Long, Boolean>>()

    /** `since` below this answers `full` (the removal tombstones kept). */
    var oldestSince = 0L

    /** `limit` above this answers `400 invalid_limit` (1000 on the real server). */
    var maxChangesLimit = 1000

    /** The next this-many `changes` requests with a cursor answer `400 invalid_cursor`. */
    var refuseCursors = 0

    /** The next this-many `changes` requests answer `400 invalid_since`. */
    var refuseSince = 0

    /** The next this-many `changes` requests with a cursor answer `500` (a page that fails midway). */
    var failCursorPages = 0

    /** Runs before a `changes` page with a cursor is answered (a change made while the app pages). */
    var beforeCursorPage: (() -> Unit)? = null

    /** Playlists still listed that answer `404` when fetched (deleted between the list and the fetch). */
    private val goneOnFetch = HashSet<String>()

    /** Each `changes` page also sends every entry already sent on it again, unchanged (as PostgreSQL may). */
    var resend = false

    private val playlists = LinkedHashMap<String, FakePlaylist>()
    var settings = buildJsonObject { put("theme", "dark") }

    val requests = ArrayList<String>()

    class FakePlaylist(val id: String, var name: String, val builtin: String?, var version: Long) {
        val entries = ArrayList<PlaylistEntry>()

        /** The version the list shows, when it differs from the playlist's own (a version that moved with nothing to fetch). */
        var listedVersion: Long? = null
    }

    val libraryVersion: Long get() = version

    fun api(): ApiClient = ApiClient("https://tt.example", { "token" }, MockEngine { request -> handle(request) })

    // ---- Changes on the server ----

    fun add(item: ItemSummary, addedAt: Long = version, via: String = "upload") {
        version++
        library[item.id] = LibraryEntry(item, addedAt, via)
        lastChange[item.id] = version to false
        touchPlaylistsHolding(item.id, item)
    }

    fun change(item: ItemSummary) {
        val entry = library[item.id]
        version++
        if (entry != null) {
            library[item.id] = entry.copy(item = item)
            lastChange[item.id] = version to false
        }
        touchPlaylistsHolding(item.id, item)
    }

    fun remove(itemId: String) {
        version++
        library.remove(itemId)
        lastChange[itemId] = version to true
    }

    fun playlist(id: String, name: String, builtin: String? = null): FakePlaylist {
        version++
        return FakePlaylist(id, name, builtin, version).also { playlists[id] = it }
    }

    fun addToPlaylist(id: String, entryId: String, item: ItemSummary) {
        version++
        playlists.getValue(id).apply {
            entries.add(PlaylistEntry(entryId, item, version))
            this.version = this@FakeSyncServer.version
        }
    }

    fun rename(id: String, name: String) {
        version++
        playlists.getValue(id).apply {
            this.name = name
            this.version = this@FakeSyncServer.version
        }
    }

    fun deletePlaylist(id: String) {
        playlists.remove(id)
    }

    fun deletePlaylistOnFetch(id: String) {
        goneOnFetch.add(id)
    }

    fun listedVersion(id: String, v: Long) {
        playlists.getValue(id).listedVersion = v
    }

    fun playlistVersion(id: String): Long = playlists.getValue(id).version

    private fun touchPlaylistsHolding(itemId: String, item: ItemSummary) {
        for (p in playlists.values) {
            if (p.entries.any { it.item.id == itemId }) {
                for (i in p.entries.indices) {
                    if (p.entries[i].item.id == itemId) p.entries[i] = p.entries[i].copy(item = item)
                }
                p.version = version
            }
        }
    }

    // ---- Answers ----

    private fun MockRequestHandleScope.handle(request: HttpRequestData): HttpResponseData {
        val url = request.url
        val path = url.encodedPath
        val query = url.parameters
        val ifNoneMatch = request.headers[HttpHeaders.IfNoneMatch]
        requests.add(path + (if (url.encodedQuery.isNotEmpty()) "?" + url.encodedQuery else "") + (ifNoneMatch?.let { " If-None-Match: $it" } ?: ""))
        return when {
            path == "/api/library/changes" -> changes(query["since"], query["cursor"], query["limit"])
            path == "/api/library" -> libraryPage(query["cursor"], query["limit"]?.toInt() ?: 50)
            path == "/api/me" -> json(buildJsonObject {
                put("kind", "user")
                put("id", "u1")
                put("libraryVersion", version)
            }.toString())
            path == "/api/me/settings" -> json(settings.toString())
            path == "/api/playlists" -> playlistList(ifNoneMatch)
            path == "/api/me/likes" -> playlistAnswer(playlists.values.firstOrNull { it.builtin == "likes" }, ifNoneMatch)
            path.startsWith("/api/playlists/") -> playlistAnswer(playlists[path.removePrefix("/api/playlists/")], ifNoneMatch)
            else -> error(404, "not_found", "Not found")
        }
    }

    private fun MockRequestHandleScope.changes(sinceText: String?, cursor: String?, limitText: String?): HttpResponseData {
        if (refuseSince > 0) {
            refuseSince--
            return error(400, "invalid_since", "since must be an integer")
        }
        val since = sinceText?.toLongOrNull() ?: return error(400, "invalid_since", "since must be an integer")
        val limit = limitText?.let { it.toIntOrNull() ?: return error(400, "invalid_limit", "Bad limit") } ?: 200
        if (limit < 1 || limit > maxChangesLimit) return error(400, "invalid_limit", "Bad limit")
        if (since < 1 || since > version || since < oldestSince) return json(encode(LibraryChanges.serializer(), LibraryChanges(version, full = true)))
        // The cursor: "<the first page's version>.<offset>"; anything else is refused.
        var at = version
        var offset = 0
        if (cursor != null) {
            beforeCursorPage?.invoke()
            if (failCursorPages > 0) {
                failCursorPages--
                return error(500, "internal", "Boom")
            }
            if (refuseCursors > 0) {
                refuseCursors--
                return error(400, "invalid_cursor", "Bad cursor")
            }
            val parts = cursor.split('.')
            at = parts.getOrNull(0)?.toLongOrNull() ?: return error(400, "invalid_cursor", "Bad cursor")
            offset = parts.getOrNull(1)?.toIntOrNull() ?: return error(400, "invalid_cursor", "Bad cursor")
        }
        val changed = lastChange.filter { (_, c) -> c.first in (since + 1)..at }.entries.sortedBy { it.value.first }
        val upserts = changed.filter { !it.value.second }.mapNotNull { library[it.key] }
        val removed = if (cursor == null) changed.filter { it.value.second }.map { it.key } else emptyList()
        val page = upserts.drop(offset).take(limit)
        val next = if (offset + limit < upserts.size) "$at.${offset + limit}" else null
        val sent = if (resend) page + page else page
        return json(encode(LibraryChanges.serializer(), LibraryChanges(at, false, sent, removed, next)))
    }

    private fun MockRequestHandleScope.libraryPage(cursor: String?, limit: Int): HttpResponseData {
        if (limit !in 1..200) return error(400, "invalid_limit", "Bad limit")
        val all = library.values.sortedByDescending { it.addedAt }
        val offset = cursor?.toIntOrNull() ?: 0
        val page = all.drop(offset).take(limit)
        val next = if (offset + limit < all.size) (offset + limit).toString() else null
        return json(encode(CursorPage.serializer(LibraryEntry.serializer()), CursorPage(page, next)))
    }

    private fun listed(p: FakePlaylist) = Playlist(p.id, p.name, null, p.entries.size, 1, 2, p.builtin, p.listedVersion ?: p.version)

    private fun MockRequestHandleScope.playlistList(ifNoneMatch: String?): HttpResponseData {
        val ordered = playlists.values.sortedBy { if (it.builtin == "likes") 0 else 1 }.map { listed(it) }
        val tag = "\"l" + ordered.joinToString(",") { it.id + ":" + it.name + ":" + it.version }.hashCode().toUInt().toString(16) + "\""
        if (ifNoneMatch == tag) return notModified(tag)
        return json(encode(CursorPage.serializer(Playlist.serializer()), CursorPage(ordered, null)), extra = mapOf(HttpHeaders.ETag to tag))
    }

    private fun MockRequestHandleScope.playlistAnswer(p: FakePlaylist?, ifNoneMatch: String?): HttpResponseData {
        if (p == null || p.id in goneOnFetch) return error(404, "playlist_not_found", "No such playlist")
        val tag = "\"p${p.version}\""
        if (ifNoneMatch == tag) return notModified(tag)
        val body = PlaylistWithEntries(p.id, p.name, null, p.entries.size, 1, 2, p.builtin, p.version, p.entries.toList(), "hash-${p.version}")
        return json(encode(PlaylistWithEntries.serializer(), body), extra = mapOf(HttpHeaders.ETag to tag))
    }

    private fun <T> encode(serializer: KSerializer<T>, value: T): String = ApiJson.encodeToString(serializer, value)

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK, extra: Map<String, String> = emptyMap()) =
        respond(text, status, headersOf(*(mapOf(HttpHeaders.ContentType to "application/json; charset=utf-8") + extra).map { it.key to listOf(it.value) }.toTypedArray()))

    private fun MockRequestHandleScope.notModified(tag: String) =
        respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.ETag, tag))

    private fun MockRequestHandleScope.error(status: Int, code: String, message: String) =
        json("""{"error":{"code":"$code","message":"$message"}}""", HttpStatusCode.fromValue(status))
}
