package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.offline.FakeMediaFileSystem
import io.siggi.togethertunes.shared.offline.FakeMediaServer
import io.siggi.togethertunes.shared.offline.FixedNetworkMonitor
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.offline.MediaStore
import io.siggi.togethertunes.shared.offline.MediaStoreKind
import io.siggi.togethertunes.shared.offline.OfflineItemState
import io.siggi.togethertunes.shared.offline.OfflinePlaylistStatus
import io.siggi.togethertunes.shared.offline.OfflinePlaylists
import io.siggi.togethertunes.shared.offline.OfflineState
import io.siggi.togethertunes.shared.offline.OfflineStore
import io.siggi.togethertunes.shared.offline.testDatabasePath
import io.siggi.togethertunes.shared.offline.testDriverFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The library lists' "Available offline" switch (PLAN.md A10): which lists have it, and switching it with the video option. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineToggleTest {
    private class Api(val playlist: PlaylistWithEntries, val likes: PlaylistWithEntries) : LibraryApi {
        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int) = CursorPage<LibraryEntry>()
        override suspend fun shows(name: String?) = ShowsResponse()
        override suspend fun likes() = likes
        override suspend fun playlist(id: String) = playlist
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun autoplayPlaylist(room: String, id: String) = error("unused")
        override suspend fun itemLinks(itemId: String): List<io.siggi.togethertunes.shared.api.model.ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?) = playlist
    }

    private fun song(id: String) = ItemSummary(id = id, kind = "audio", title = id, source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)

    @Test
    fun theSwitchIsOnOwnPlaylistsAndLikedSongsOnly() {
        val off = OfflineState(loaded = true, likedSongsId = "likes", storedPlaylists = setOf("likes", "p1"))
        assertEquals(OfflineToggle("p1", false, false, null), offlineToggleOf(Route.Playlist("p1"), off))
        assertEquals(OfflineToggle("likes", false, false, null), offlineToggleOf(Route.Liked, off))
        assertNull(offlineToggleOf(Route.Playlist("someone-elses"), off), "another person's playlist")
        assertNull(offlineToggleOf(Route.Songs, off))
        assertNull(offlineToggleOf(Route.Playlist("p1"), OfflineState()), "before the first pass")
        val status = OfflinePlaylistStatus("p1", true, items = 3, available = 1, playable = 1, downloading = 2, unavailable = 0)
        assertEquals(OfflineToggle("p1", true, true, status), offlineToggleOf(Route.Playlist("p1"), off.copy(playlists = mapOf("p1" to status))))
    }

    @Test
    fun switchingItOnAndOffFromTheList() = runTest {
        val d = StandardTestDispatcher(testScheduler)
        val files = FakeMediaFileSystem()
        val index = OfflineStore(testDriverFactory().open(testDatabasePath()))
        val store = MediaStore(files, "/data/media/a", "/cache/media/a", index)
        val server = FakeMediaServer()
        val a = song("a")
        server.put(MediaRef("a", 1, "audio.m4a"), ByteArray(70_000) { it.toByte() })
        server.put(MediaRef("a", 1, "cover.jpg"), ByteArray(1_000) { it.toByte() })
        val playlist = PlaylistWithEntries("p1", "Road trip", version = 1, entries = listOf(PlaylistEntry("e1", a)))
        val likes = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes", version = 1)
        index.replacePlaylistList(listOf(likes.playlist, playlist.playlist, Playlist("x", "x")))
        index.storePlaylistEntries(playlist, null)
        index.storePlaylistEntries(likes, null)
        val net = FixedNetworkMonitor()
        val parent = CoroutineScope(SupervisorJob() + d)
        val downloads = MediaDownloads(store, index, server, net, parent, control = d, io = d, nowMs = { testScheduler.currentTime })
        val source = MutableStateFlow<OfflinePlaylists?>(null)
        val vm = LibraryListViewModel(Route.Playlist("p1"), Api(playlist, likes), CoroutineScope(SupervisorJob() + d), offline = source)
        vm.start()
        advanceUntilIdle()
        assertNull(vm.availableOffline.value, "no switch until the offline playlists start")

        val offline = OfflinePlaylists(store, index, downloads, net, parent, control = d, io = d)
        downloads.start()
        offline.start()
        source.value = offline
        advanceUntilIdle()
        assertEquals(OfflineToggle("p1", false, false, null), vm.availableOffline.value)

        vm.setAvailableOffline(true)
        advanceUntilIdle()
        val on = vm.availableOffline.value!!
        assertTrue(on.on)
        assertEquals(1, on.status!!.available)
        assertEquals(OfflineItemState.AVAILABLE, vm.offlineItems.value.getValue("a").state)
        assertEquals(MediaStoreKind.PINNED, store.local(MediaRef("a", 1, "audio.m4a"))!!.store)

        vm.setOfflineVideo(true)
        advanceUntilIdle()
        assertTrue(vm.availableOffline.value!!.video)

        vm.setAvailableOffline(false)
        advanceUntilIdle()
        assertFalse(vm.availableOffline.value!!.on)
        assertTrue(vm.offlineItems.value.isEmpty())
        assertEquals(MediaStoreKind.CACHE, store.local(MediaRef("a", 1, "audio.m4a"))!!.store)
        vm.setOfflineVideo(true)
        advanceUntilIdle()
        assertFalse(vm.availableOffline.value!!.on, "the video option alone doesn't switch it on")

        vm.close()
        offline.close()
        downloads.close()
        index.close()
    }
}
