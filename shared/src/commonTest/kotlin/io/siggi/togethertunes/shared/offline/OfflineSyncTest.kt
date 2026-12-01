package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.ApiException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The offline sync against [FakeSyncServer] on a MockEngine (`apps.md` "Offline sync"). */
class OfflineSyncTest {
    private val server = FakeSyncServer()
    private val store = OfflineStore(testDriverFactory().open(testDatabasePath()))
    private val api = server.api()

    @AfterTest
    fun close() {
        store.close()
        api.close()
    }

    private fun sync(limit: Int = OfflineSync.MAX_CHANGES_LIMIT) = OfflineSync(api, store, limit)

    private fun changesRequests() = server.requests.filter { it.startsWith("/api/library/changes") }

    /** A first sync, then the request log cleared; returns the stored version. */
    private suspend fun synced(): Long {
        sync().sync()
        server.requests.clear()
        return store.libraryVersion!!
    }

    @Test
    fun theFirstSyncRefetchesTheLibraryAndStoresTheFullAnswersVersion() = runTest {
        repeat(450) { server.add(testItem("i$it")) }
        val version = server.libraryVersion
        val report = sync().sync()
        assertTrue(report.libraryFull)
        assertEquals(450, report.libraryUpserted)
        assertEquals(450, store.libraryCount())
        assertEquals(version, store.libraryVersion)
        assertEquals(
            listOf(
                "/api/library/changes?since=0&limit=1000",
                "/api/library?limit=200",
                "/api/library?cursor=200&limit=200",
                "/api/library?cursor=400&limit=200",
            ),
            server.requests.take(4),
        )
        // Nothing changed: one changes request with the stored version and nothing to apply.
        server.requests.clear()
        val again = sync().sync()
        assertFalse(again.libraryFull)
        assertEquals(0, again.libraryUpserted)
        assertEquals(listOf("/api/library/changes?since=$version&limit=1000"), changesRequests())
        assertEquals(version, store.libraryVersion)
    }

    @Test
    fun aKnownUnchangedVersionSkipsTheLibrary() = runTest {
        server.add(testItem("a"))
        val version = synced()
        val report = sync().sync(knownLibraryVersion = version)
        assertTrue(report.librarySkipped)
        assertTrue(changesRequests().isEmpty())
        // Another version (opaque: just not equal) syncs.
        sync().sync(knownLibraryVersion = version + 7)
        assertEquals(1, changesRequests().size)
    }

    @Test
    fun changesArePagedByCursorAndTheVersionIsStoredAfterTheLastPage() = runTest {
        server.add(testItem("first"))
        val before = synced()
        repeat(25) { server.add(testItem("n$it")) }
        val after = server.libraryVersion
        val report = sync(limit = 10).sync()
        assertEquals(
            listOf(
                "/api/library/changes?since=$before&limit=10",
                "/api/library/changes?since=$before&cursor=$after.10&limit=10",
                "/api/library/changes?since=$before&cursor=$after.20&limit=10",
            ),
            changesRequests(),
        )
        assertEquals(25, report.libraryUpserted)
        assertEquals(26, store.libraryCount())
        assertEquals(after, store.libraryVersion)
    }

    @Test
    fun aPageThatFailsKeepsTheOldVersionAndTheNextSyncAsksAgain() = runTest {
        server.add(testItem("first"))
        val before = synced()
        repeat(15) { server.add(testItem("n$it")) }
        server.failCursorPages = 1
        assertFailsWith<ApiException> { sync(limit = 10).sync() }
        // The first page is applied (upserts are idempotent), the version isn't stored.
        assertEquals(11, store.libraryCount())
        assertEquals(before, store.libraryVersion)
        server.requests.clear()
        val report = sync(limit = 10).sync()
        assertEquals("/api/library/changes?since=$before&limit=10", changesRequests().first())
        assertEquals(15, report.libraryUpserted)
        assertEquals(16, store.libraryCount())
        assertEquals(server.libraryVersion, store.libraryVersion)
    }

    @Test
    fun aChangeMadeWhilePagingComesInTheNextSync() = runTest {
        server.add(testItem("first"))
        synced()
        repeat(15) { server.add(testItem("n$it")) }
        val firstPageVersion = server.libraryVersion
        // Added while the app pages: the later pages keep the first page's version and leave it out.
        var added = false
        server.beforeCursorPage = {
            if (!added) {
                added = true
                server.add(testItem("late"))
            }
        }
        sync(limit = 10).sync()
        assertNull(store.libraryEntry("late"))
        assertEquals(firstPageVersion, store.libraryVersion)
        sync(limit = 10).sync()
        assertTrue(store.libraryEntry("late") != null)
        assertEquals(server.libraryVersion, store.libraryVersion)
    }

    @Test
    fun removalsAndResentEntriesAreApplied() = runTest {
        server.add(testItem("a"))
        server.add(testItem("b"))
        server.add(testItem("c"))
        synced()
        server.remove("b")
        server.remove("never-had") // an item the app doesn't know
        server.change(testItem("a", "Renamed"))
        server.resend = true
        val report = sync().sync()
        assertEquals(2, report.libraryRemoved)
        assertEquals(setOf("a", "c"), store.libraryEntries().map { it.item.id }.toSet())
        assertEquals("Renamed", store.item("a")?.title)
        assertNull(store.item("b"))
        // Removed and added again: comes as an upsert.
        server.add(testItem("b"))
        sync().sync()
        assertEquals(setOf("a", "b", "c"), store.libraryEntries().map { it.item.id }.toSet())
    }

    @Test
    fun fullMeansRefetchingAndDroppingWhatIsGone() = runTest {
        server.add(testItem("a"))
        server.add(testItem("b"))
        synced()
        server.remove("a")
        server.add(testItem("c"))
        // The server no longer keeps tombstones back to the stored version.
        server.oldestSince = server.libraryVersion
        val report = sync().sync()
        assertTrue(report.libraryFull)
        assertEquals(setOf("b", "c"), store.libraryEntries().map { it.item.id }.toSet())
        assertEquals(server.libraryVersion, store.libraryVersion)
        assertTrue(server.requests.contains("/api/library?limit=200"))
    }

    @Test
    fun invalidLimitIsRetriedWithTheServersDefault() = runTest {
        server.add(testItem("a"))
        val before = synced()
        server.add(testItem("b"))
        server.maxChangesLimit = 500
        sync().sync()
        assertEquals(
            listOf("/api/library/changes?since=$before&limit=1000", "/api/library/changes?since=$before"),
            changesRequests(),
        )
        assertEquals(2, store.libraryCount())
        assertEquals(server.libraryVersion, store.libraryVersion)
    }

    @Test
    fun invalidCursorStartsThePagesOverOnceThenRefetches() = runTest {
        server.add(testItem("first"))
        val before = synced()
        repeat(15) { server.add(testItem("n$it")) }
        val after = server.libraryVersion
        server.refuseCursors = 1
        sync(limit = 10).sync()
        assertEquals(
            listOf(
                "/api/library/changes?since=$before&limit=10",
                "/api/library/changes?since=$before&cursor=$after.10&limit=10",
                "/api/library/changes?since=$before&limit=10",
                "/api/library/changes?since=$before&cursor=$after.10&limit=10",
            ),
            changesRequests(),
        )
        assertEquals(16, store.libraryCount())
        assertEquals(after, store.libraryVersion)
        // Refused twice: the whole library is refetched, with GET /api/me's version read first.
        repeat(15) { server.add(testItem("m$it")) }
        server.requests.clear()
        server.refuseCursors = 2
        val report = sync(limit = 10).sync()
        assertTrue(report.libraryFull)
        val meAt = server.requests.indexOf("/api/me")
        assertTrue(meAt >= 0 && meAt < server.requests.indexOf("/api/library?limit=200"))
        assertEquals(31, store.libraryCount())
        assertEquals(server.libraryVersion, store.libraryVersion)
    }

    @Test
    fun invalidSinceRefetchesWithTheVersionOfApiMe() = runTest {
        server.add(testItem("a"))
        val before = synced()
        server.add(testItem("b"))
        server.refuseSince = 1
        val report = sync().sync()
        assertTrue(report.libraryFull)
        assertEquals(listOf("/api/library/changes?since=$before&limit=1000", "/api/me", "/api/library?limit=200"), server.requests.take(3))
        assertEquals(2, store.libraryCount())
        assertEquals(server.libraryVersion, store.libraryVersion)
    }

    @Test
    fun anOtherErrorIsThrownAndNothingIsStored() = runTest {
        server.add(testItem("a"))
        val before = synced()
        server.add(testItem("b"))
        server.refuseCursors = 0
        server.failCursorPages = 0
        server.maxChangesLimit = 0 // every limit refused, also the default: invalid_limit twice
        assertFailsWith<ApiException> { sync().sync() }.also { assertEquals("invalid_limit", it.code) }
        assertEquals(before, store.libraryVersion)
    }

    @Test
    fun playlistsAreFetchedOnlyWhenTheirVersionChanged() = runTest {
        server.add(testItem("a"))
        server.add(testItem("b"))
        server.playlist("likes", "Liked Songs", builtin = "likes")
        server.addToPlaylist("likes", "l1", testItem("a"))
        server.playlist("p1", "One")
        server.addToPlaylist("p1", "e1", testItem("a"))
        server.addToPlaylist("p1", "e2", testItem("b"))
        server.playlist("p2", "Two")
        val first = sync().sync()
        assertEquals(listOf("likes", "p1", "p2"), first.playlistsFetched)
        assertTrue(server.requests.contains("/api/me/likes"))
        assertEquals(listOf("likes", "p1", "p2"), store.playlists().map { it.playlist.id })
        assertEquals(listOf("e1", "e2"), store.playlistEntries("p1").map { it.id })
        assertEquals("hash-${server.playlistVersion("p1")}", store.playlist("p1")?.hash)
        assertTrue(store.playlists().none { it.entriesOutdated })
        // Nothing changed: the list answers 304 and no playlist is asked for.
        server.requests.clear()
        val second = sync().sync()
        assertTrue(second.playlistListNotModified)
        assertTrue(second.playlistsFetched.isEmpty())
        assertEquals(1, server.requests.count { it.startsWith("/api/playlists") })
        assertTrue(server.requests.first { it.startsWith("/api/playlists") }.contains("If-None-Match: \"l"))
        // One playlist changes: only it is fetched, with its stored ETag.
        val old = server.playlistVersion("p2")
        server.rename("p2", "Two renamed")
        server.addToPlaylist("p2", "e3", testItem("b"))
        server.requests.clear()
        val third = sync().sync()
        assertFalse(third.playlistListNotModified)
        assertEquals(listOf("p2"), third.playlistsFetched)
        assertTrue(server.requests.contains("/api/playlists/p2 If-None-Match: \"p$old\""))
        assertEquals("Two renamed", store.playlist("p2")?.playlist?.name)
        assertEquals(listOf("e3"), store.playlistEntries("p2").map { it.id })
        // An item change moves the playlists holding it, and the library: the new mediaVersion shows from the entry.
        store.putMediaFile(MediaFile("a", 1, "audio.m4a", MediaStoreKind.PINNED, 10, true, 0))
        server.change(testItem("a", mediaVersion = 2))
        server.requests.clear()
        val fourth = sync().sync()
        assertEquals(listOf("likes", "p1"), fourth.playlistsFetched)
        assertEquals(2, store.playlistEntries("p1").first().item.mediaVersion)
        assertEquals(listOf(MediaFile("a", 1, "audio.m4a", MediaStoreKind.PINNED, 10, true, 0)), store.outdatedMediaFiles())
        // No extra request for the outdated copy: only the sync's own.
        assertEquals(
            listOf("/api/library/changes", "/api/playlists", "/api/me/likes", "/api/playlists/p1", "/api/me/settings"),
            server.requests.map { it.substringBefore('?').substringBefore(' ') },
        )
    }

    @Test
    fun aVersionThatMovedWithNothingNewAnswers304() = runTest {
        server.playlist("p1", "One")
        server.addToPlaylist("p1", "e1", testItem("a"))
        sync().sync()
        val stored = server.playlistVersion("p1")
        server.listedVersion("p1", stored + 1)
        server.requests.clear()
        val report = sync().sync()
        assertEquals(listOf("p1"), report.playlistsNotModified)
        assertTrue(server.requests.contains("/api/playlists/p1 If-None-Match: \"p$stored\""))
        assertEquals(listOf("e1"), store.playlistEntries("p1").map { it.id })
    }

    @Test
    fun deletedPlaylistsGoWithTheirPins() = runTest {
        server.playlist("p1", "One")
        server.addToPlaylist("p1", "e1", testItem("a"))
        server.playlist("p2", "Two")
        sync().sync()
        store.setAvailableOffline("p1", on = true, now = 1)
        store.pin("a", "p1")
        server.deletePlaylist("p1")
        val report = sync().sync()
        assertEquals(listOf("p2"), store.playlists().map { it.playlist.id })
        assertTrue(store.pinnedItems().isEmpty())
        assertTrue(store.offlinePlaylists().isEmpty())
        assertTrue(report.playlistsRemoved.isEmpty()) // gone from the list, not found when fetched
        // A playlist deleted between the list and its fetch: 404 → removed.
        server.rename("p2", "Two again")
        server.deletePlaylistOnFetch("p2")
        val again = sync().sync()
        assertEquals(listOf("p2"), again.playlistsRemoved)
        assertNull(store.playlist("p2"))
        assertNull(store.playlistsEtag)
    }

    @Test
    fun theSettingsAreKept() = runTest {
        server.settings = buildJsonObject {
            put("theme", "light")
            put("accent", "#ff0000")
        }
        sync().sync()
        assertEquals(JsonPrimitive("#ff0000"), store.settings?.get("accent"))
    }
}
