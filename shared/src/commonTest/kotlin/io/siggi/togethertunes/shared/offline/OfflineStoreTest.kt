package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.alone.PlayReporter
import io.siggi.togethertunes.shared.alone.PlaysSender
import io.siggi.togethertunes.shared.alone.UuidV7Generator
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.PlaysResult
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.alone.KeyValuePlayQueueStorage
import io.siggi.togethertunes.shared.offline.db.OfflineDb
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal fun testItem(id: String, title: String = "Song $id", mediaVersion: Int = 1, show: ShowInfo? = null) = ItemSummary(
    id = id,
    kind = "audio",
    title = title,
    artist = "Artist",
    album = null,
    durationMs = 1000,
    source = "upload",
    status = "ready",
    mediaType = if (show != null) "show" else "audio",
    show = show,
    mediaVersion = mediaVersion,
)

class OfflineStoreTest {
    private val ids = UuidV7Generator({ 1_800_000_000_000L })
    private fun open(path: String = testDatabasePath()): OfflineStore = OfflineStore(testDriverFactory().open(path))

    @Test
    fun aNewDatabaseHasTheSchemaVersion() {
        val path = testDatabasePath()
        val driver = testDriverFactory().open(path)
        assertEquals(OfflineDb.Schema.version, userVersion(driver))
        val store = OfflineStore(driver)
        assertNull(store.libraryVersion)
        assertEquals(CacheSettings(), store.cacheSettings)
        store.close()
    }

    @Test
    fun anOlderDatabaseIsMigrated() {
        // A file made at version 1 (before the offline schema): opening it runs the migrations to the current version.
        val path = testDatabasePath()
        val old = testDriver(path, EmptySchema(1))
        assertEquals(1, userVersion(old))
        old.close()
        val driver = testDriverFactory().open(path)
        assertEquals(OfflineDb.Schema.version, userVersion(driver))
        val store = OfflineStore(driver)
        store.applyLibraryChanges(listOf(LibraryEntry(testItem("a"), 10, "upload")), emptyList())
        store.queuePlay(ReportedPlay(ids.next(), "a", 1, 2, PlaySource.OFFLINE))
        assertEquals(1, store.libraryCount())
        assertEquals(1, store.queuedPlayCount())
        store.close()
    }

    @Test
    fun theDataStaysWhenReopenedAndEachAccountHasItsOwn() {
        val dir = testDatabaseDir()
        val dbs = OfflineDatabases(dir, testDriverFactory())
        val a = dbs.open("server-1", "user-a")
        a.libraryVersion = 42
        a.applyLibraryChanges(listOf(LibraryEntry(testItem("x"), 5, "manual")), emptyList())
        a.close()
        val b = dbs.open("server-1", "user-b")
        assertNull(b.libraryVersion)
        assertEquals(0, b.libraryCount())
        b.close()
        val again = dbs.open("server-1", "user-a")
        assertEquals(42, again.libraryVersion)
        assertEquals(listOf("x"), again.libraryEntries().map { it.item.id })
        again.close()
        assertNotEquals(dbs.path("server-1", "user-a"), dbs.path("server-2", "user-a"))
        assertTrue(OfflineDatabases.fileName("s", "u").matches(Regex("offline-[0-9a-f]{32}\\.db")))
        dbs.delete("server-1", "user-a")
        val empty = dbs.open("server-1", "user-a")
        assertNull(empty.libraryVersion)
        empty.close()
    }

    @Test
    fun libraryUpsertsReplaceAndRemovalsOfUnknownItemsDoNothing() {
        val store = open()
        val show = ShowInfo("Show", 2, 3)
        store.applyLibraryChanges(
            listOf(LibraryEntry(testItem("a"), 100, "upload"), LibraryEntry(testItem("b", show = show), 200, "youtube")),
            emptyList(),
        )
        // The same entries again (a resend) and an unknown removal change nothing.
        store.applyLibraryChanges(listOf(LibraryEntry(testItem("a"), 100, "upload")), listOf("unknown"))
        assertEquals(listOf("b", "a"), store.libraryEntries().map { it.item.id })
        assertEquals(show, store.libraryEntry("b")?.item?.show)
        assertEquals(LibraryEntry(testItem("a"), 100, "upload"), store.libraryEntry("a"))
        // A change replaces the entry and its item.
        store.applyLibraryChanges(listOf(LibraryEntry(testItem("a", "New title", mediaVersion = 2), 100, "upload")), emptyList())
        assertEquals("New title", store.item("a")?.title)
        assertEquals(2, store.item("a")?.mediaVersion)
        assertEquals(2, store.itemCount())
        // A removal: the entry goes, and its item too when nothing else refers to it.
        store.applyLibraryChanges(emptyList(), listOf("b"))
        assertNull(store.libraryEntry("b"))
        assertNull(store.item("b"))
        store.close()
    }

    @Test
    fun itemsStayWhileAPlaylistOrTheMediaIndexRefersToThem() {
        val store = open()
        store.applyLibraryChanges(listOf(LibraryEntry(testItem("a"), 1, "upload"), LibraryEntry(testItem("b"), 2, "upload")), emptyList())
        store.replacePlaylistList(listOf(Playlist("p", "P", version = 1)))
        store.storePlaylistEntries(PlaylistWithEntries("p", "P", version = 1, entries = listOf(PlaylistEntry("e1", testItem("a")))), "\"p1\"")
        store.putMediaFile(MediaFile("b", 1, "audio.m4a", MediaStoreKind.CACHE, 10, true, 0))
        store.keepOnlyLibrary(emptySet())
        assertEquals(0, store.libraryCount())
        assertEquals("Song a", store.item("a")?.title)
        assertEquals("Song b", store.item("b")?.title)
        store.removeMediaFile("b", 1, "audio.m4a")
        store.pruneItems()
        assertNull(store.item("b"))
        store.close()
    }

    @Test
    fun playlistsKeepTheirOrderEntriesAndVersions() {
        val store = open()
        store.replacePlaylistList(
            listOf(
                Playlist("likes", "Liked Songs", builtin = "likes", version = 7, entryCount = 1),
                Playlist("p2", "Two", version = 3),
                Playlist("p1", "One", description = "d", version = 5),
            ),
        )
        assertEquals(listOf("likes", "p2", "p1"), store.playlists().map { it.playlist.id })
        assertTrue(store.playlists().all { it.entriesOutdated })
        // The same item twice in one playlist.
        store.storePlaylistEntries(
            PlaylistWithEntries(
                "p1", "One", description = "d", version = 5, hash = "h1",
                entries = listOf(PlaylistEntry("e1", testItem("a"), 10), PlaylistEntry("e2", testItem("b"), 11), PlaylistEntry("e3", testItem("a"), 12)),
            ),
            "\"p5\"",
        )
        val p1 = store.playlist("p1")!!
        assertEquals(5, p1.entriesVersion)
        assertEquals("\"p5\"", p1.entriesEtag)
        assertEquals("h1", p1.hash)
        assertFalse(p1.entriesOutdated)
        assertEquals(listOf("e1", "e2", "e3"), store.playlistEntries("p1").map { it.id })
        assertEquals(listOf("a", "b", "a"), store.playlistWithEntries("p1")!!.entries.map { it.item.id })
        assertEquals(listOf("p1"), store.playlistsHolding("a"))
        // The list moves the version on: the stored entries are outdated until fetched again, and stay meanwhile.
        store.replacePlaylistList(listOf(Playlist("p1", "One renamed", version = 6), Playlist("likes", "Liked Songs", builtin = "likes", version = 7)))
        val moved = store.playlist("p1")!!
        assertTrue(moved.entriesOutdated)
        assertEquals("One renamed", moved.playlist.name)
        assertEquals(3, store.playlistEntries("p1").size)
        assertEquals(listOf("p1", "likes"), store.playlists().map { it.playlist.id })
        // p2 was missing from the list: deleted.
        assertNull(store.playlist("p2"))
        store.close()
    }

    @Test
    fun aDeletedPlaylistTakesItsEntriesPinsAndOfflineSetting() {
        val store = open()
        store.replacePlaylistList(listOf(Playlist("p", "P", version = 1), Playlist("q", "Q", version = 1)))
        store.storePlaylistEntries(PlaylistWithEntries("p", "P", version = 1, entries = listOf(PlaylistEntry("e", testItem("a")))), null)
        store.setAvailableOffline("p", on = true, video = true, now = 50)
        store.setAvailableOffline("q", on = true, now = 60)
        store.pin("a", "p")
        store.pin("a", "q")
        assertEquals(listOf(OfflinePlaylistSetting("p", true, 50), OfflinePlaylistSetting("q", false, 60)), store.offlinePlaylists())
        store.replacePlaylistList(listOf(Playlist("q", "Q", version = 1)))
        assertEquals(listOf("q"), store.pinnedBy("a"))
        assertEquals(listOf("q"), store.offlinePlaylists().map { it.playlistId })
        assertTrue(store.playlistEntries("p").isEmpty())
        // Turning it off removes its pins.
        store.setAvailableOffline("q", on = false)
        assertTrue(store.pinnedItems().isEmpty())
        assertTrue(store.offlinePlaylists().isEmpty())
        store.close()
    }

    @Test
    fun theMediaIndex() {
        val store = open()
        store.applyLibraryChanges(listOf(LibraryEntry(testItem("a", mediaVersion = 2), 1, "upload"), LibraryEntry(testItem("b"), 1, "upload")), emptyList())
        store.putMediaFile(MediaFile("a", 1, "audio.m4a", MediaStoreKind.PINNED, 100, true, addedAt = 10))
        store.putMediaFile(MediaFile("a", 2, "audio.m4a", MediaStoreKind.CACHE, 50, false, addedAt = 20))
        store.putMediaFile(MediaFile("b", 1, "audio.m4a", MediaStoreKind.CACHE, 70, true, addedAt = 5))
        store.putMediaFile(MediaFile("b", 1, "cover.jpg", MediaStoreKind.CACHE, 3, true, addedAt = 30))
        assertEquals(listOf(2, 1), store.mediaFiles("a").map { it.mediaVersion })
        assertEquals(123, store.storeSize(MediaStoreKind.CACHE))
        assertEquals(100, store.storeSize(MediaStoreKind.PINNED))
        // Least recently played first; never played files by when they came.
        store.mediaFilePlayed("b", 1, "audio.m4a", 40)
        assertEquals(listOf("a" to "audio.m4a", "b" to "cover.jpg", "b" to "audio.m4a"), store.mediaFilesLeastRecentlyPlayed(MediaStoreKind.CACHE).map { it.itemId to it.fileName })
        // The outdated copy: a's version 1, while the synced item is at 2.
        assertEquals(listOf(MediaFile("a", 1, "audio.m4a", MediaStoreKind.PINNED, 100, true, 10)), store.outdatedMediaFiles())
        assertTrue(store.isOutdated("a", 1))
        assertFalse(store.isOutdated("a", 2))
        // A new library sync with the next version makes the cached file outdated too.
        store.applyLibraryChanges(listOf(LibraryEntry(testItem("a", mediaVersion = 3), 1, "upload")), emptyList())
        assertEquals(listOf(1, 2), store.outdatedMediaFiles().map { it.mediaVersion })
        // Moves between stores, sizes, removal.
        store.moveMediaFile("a", 2, "audio.m4a", MediaStoreKind.PINNED)
        store.setMediaFileSize("a", 2, "audio.m4a", 90, true)
        assertEquals(MediaFile("a", 2, "audio.m4a", MediaStoreKind.PINNED, 90, true, 20), store.mediaFile("a", 2, "audio.m4a"))
        store.removeMediaFile("a", 1, "audio.m4a")
        assertNull(store.mediaFile("a", 1, "audio.m4a"))
        assertEquals(3, store.allMediaFiles().size)
        // Pins by playlist.
        store.pin("a", "p1")
        store.pin("a", "p2")
        store.pin("a", "p1")
        store.pin("b", "p2")
        assertEquals(listOf("p1", "p2"), store.pinnedBy("a"))
        assertEquals(listOf("a", "b"), store.pinsOf("p2"))
        store.unpin("a", "p1")
        assertEquals(listOf("p2"), store.pinnedBy("a"))
        assertEquals(listOf("a", "b"), store.pinnedItems())
        store.close()
    }

    @Test
    fun cacheSettingsAndUserSettings() {
        val path = testDatabasePath()
        val store = open(path)
        assertEquals(CacheSettings(2L shl 30, 1L shl 30, 3, 1, false), store.cacheSettings)
        val changed = CacheSettings(maxBytes = 5_000_000_000, freeSpaceFloorBytes = 100, precacheUnmetered = 0, precacheMetered = 2, downloadOnMobileData = true)
        store.cacheSettings = changed
        store.settings = buildJsonObject {
            put("theme", "dark")
            put("debug", true)
        }
        store.playlistsEtag = "\"l1\""
        store.close()
        val again = open(path)
        assertEquals(changed, again.cacheSettings)
        assertEquals(JsonPrimitive("dark"), again.settings?.get("theme"))
        assertEquals("\"l1\"", again.playlistsEtag)
        again.playlistsEtag = null
        assertNull(again.playlistsEtag)
        again.close()
    }

    @Test
    fun thePlayQueueKeepsThePlayReportersPlays() = runTest {
        val path = testDatabasePath()
        val store = open(path)
        val prefs = MemoryKeyValueStore()
        val now = 1_800_000_000_000L
        // Plays queued in the prefs before the database existed move into it.
        val old = ReportedPlay(ids.next(), "old", now - 1000, 5, PlaySource.APP)
        KeyValuePlayQueueStorage(prefs).added(old, listOf(old))
        val sent = ArrayList<List<ReportedPlay>>()
        var fail = true
        val sender = PlaysSender { report ->
            if (fail) throw io.siggi.togethertunes.shared.api.NetworkException()
            sent.add(report.plays)
            PlaysResult(report.plays.size, 0)
        }
        val reporter = PlayReporter(OfflinePlayQueueStorage(store, prefs), sender, { now })
        assertEquals(listOf(old), reporter.pending)
        assertNull(prefs.get(PlayReporter.KEY))
        val a = ReportedPlay(ids.next(), "a", now, 1000, PlaySource.OFFLINE)
        reporter.enqueue(a)
        reporter.enqueue(a)
        assertEquals(2, store.queuedPlayCount())
        assertEquals(2, reporter.flush().left)
        // A restart reads the queue back from the database.
        store.close()
        val again = open(path)
        fail = false
        val restarted = PlayReporter(OfflinePlayQueueStorage(again, prefs), sender, { now })
        assertEquals(listOf(old, a), restarted.pending)
        assertEquals(2, restarted.flush().sent)
        assertEquals(listOf(listOf(old, a)), sent)
        assertEquals(0, again.queuedPlayCount())
        again.close()
    }
}
