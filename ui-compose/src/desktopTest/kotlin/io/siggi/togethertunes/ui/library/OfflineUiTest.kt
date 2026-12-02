package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.offline.Availability
import io.siggi.togethertunes.shared.offline.DownloadPhase
import io.siggi.togethertunes.shared.offline.LocalItemSet
import io.siggi.togethertunes.shared.offline.NOT_ON_DEVICE
import io.siggi.togethertunes.shared.offline.OfflineItemState
import io.siggi.togethertunes.shared.offline.OfflineItemStatus
import io.siggi.togethertunes.shared.offline.OfflinePlaylistStatus
import io.siggi.togethertunes.shared.room.RoomLink
import io.siggi.togethertunes.shared.viewmodel.ConnectionState
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.OfflineToggle
import io.siggi.togethertunes.ui.LocalDeviceAvailability
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.ConnectionBanner
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The offline parts of the Compose screens (PLAN.md A10 "Offline UI, Compose"): a playlist's "Available offline" switch
 * with the video option and progress, the rows' badges, rows greyed out offline, and the offline banner with the room's
 * line and "Switch to alone mode".
 */
@OptIn(ExperimentalTestApi::class)
class OfflineUiTest {
    private fun item(id: String, title: String) =
        ItemSummary(id = id, kind = "audio", title = title, artist = "Artist", source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)

    private class FakeApi(val playlist: PlaylistWithEntries) : LibraryApi {
        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int) = CursorPage<LibraryEntry>()
        override suspend fun shows(name: String?) = ShowsResponse()
        override suspend fun likes() = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes")
        override suspend fun playlist(id: String) = playlist
        override suspend fun autoplayPlaylist(room: String, id: String) = AutoplayPlaylist(Actor("user", "u2", "Bob"), playlist)
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<io.siggi.togethertunes.shared.api.model.ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?) = playlist
    }

    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())

    /** The list's own actions with the offline switch and badges from [toggle] and [items], recording the switch's calls. */
    private class Actions(
        base: LibraryListActions,
        val toggle: MutableStateFlow<OfflineToggle?>,
        val items: MutableStateFlow<Map<String, OfflineItemStatus>>,
    ) : LibraryListActions by base {
        val calls = mutableListOf<String>()
        override val availableOffline: StateFlow<OfflineToggle?> get() = toggle
        override val offlineItems: StateFlow<Map<String, OfflineItemStatus>> get() = items
        override fun setAvailableOffline(on: Boolean) {
            calls += "offline $on"
        }
        override fun setOfflineVideo(video: Boolean) {
            calls += "video $video"
        }
    }

    private fun setup(): Pair<LibraryListViewModel, Actions> {
        val playlist = PlaylistWithEntries(
            "p1", "Road trip",
            entries = listOf(
                PlaylistEntry("e1", item("i1", "Kept")),
                PlaylistEntry("e2", item("i2", "Coming")),
                PlaylistEntry("e3", item("i3", "Played before")),
                PlaylistEntry("e4", item("i4", "Never here")),
                PlaylistEntry("e5", item("i5", "Waits")),
            ),
        )
        val vm = LibraryListViewModel(Route.Playlist("p1"), FakeApi(playlist), scope, dateText = { "Nov 30, 2026" }).also { it.start() }
        val status = OfflinePlaylistStatus("p1", video = false, items = 4, available = 1, playable = 1, downloading = 3, unavailable = 0,
            presentBytes = 40L shl 20, totalBytes = 120L shl 20)
        val actions = Actions(
            libraryListActions(vm) {},
            MutableStateFlow(OfflineToggle("p1", on = true, video = false, status = status)),
            MutableStateFlow(
                mapOf(
                    "i1" to OfflineItemStatus(OfflineItemState.AVAILABLE, playable = true),
                    "i2" to OfflineItemStatus(OfflineItemState.DOWNLOADING, playable = false, presentBytes = 42, totalBytes = 100),
                    "i5" to OfflineItemStatus(OfflineItemState.DOWNLOADING, playable = false, phase = DownloadPhase.WAITING_FOR_UNMETERED),
                ),
            ),
        )
        return vm to actions
    }

    @Test
    fun theSwitchProgressBadgesAndGreyedRows() = runDesktopComposeUiTest(width = 1000, height = 800) {
        val (vm, actions) = setup()
        // Offline: only i1 (pinned) and i3 (cached) are on the device.
        val availability = MutableStateFlow(Availability(offline = true, local = LocalItemSet(audio = setOf("i1", "i3"))))
        setContent {
            TogetherTunesTheme {
                val a by availability.collectAsState()
                CompositionLocalProvider(LocalDeviceAvailability provides a) {
                    val s by vm.state.collectAsState()
                    val songs by vm.songs.state.collectAsState()
                    LazyColumn {
                        item { ListHeader(s, actions, cover, wide = true, showTitle = true, songs) }
                        libraryListItems(s, actions, cover, wide = true, songs)
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("list.row.e5").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("list.offline.switch").assertIsOn()
        onNodeWithTag("list.offline.video").assertIsOff()
        onNodeWithTag("list.offline.progress").assertTextContains("Downloading 1 of 4 songs · 40 MB of 120 MB")
        onNodeWithTag("list.offline.bar").assertIsDisplayed()
        onNodeWithTag("list.badge.e1", useUnmergedTree = true).onChild().assertTextContains("Offline")
        onNodeWithTag("list.badge.e2", useUnmergedTree = true).onChild().assertTextContains("42 %")
        onNodeWithTag("list.badge.e3", useUnmergedTree = true).onChild().assertTextContains("Cached")
        onNodeWithTag("list.badge.e5", useUnmergedTree = true).onChild().assertTextContains("Waiting for Wi-Fi")
        assertEquals(0, onAllNodesWithTag("list.badge.e4", useUnmergedTree = true).fetchSemanticsNodes().size)
        val greyed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, NOT_ON_DEVICE)
        for (k in listOf("e2", "e4", "e5")) onNodeWithTag("list.row.$k").assert(greyed)
        for (k in listOf("e1", "e3")) onNodeWithTag("list.row.$k").assert(!SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        screenshot("a10-offline-list-wide.png")

        onNodeWithTag("list.offline.video").performClick()
        onNodeWithTag("list.offline.switch").performClick()
        assertEquals(listOf("video true", "offline false"), actions.calls)

        // Done: the line says so and the bar goes; switched off, the video option and progress go too.
        actions.toggle.value = OfflineToggle("p1", on = true, video = true,
            status = OfflinePlaylistStatus("p1", true, items = 4, available = 3, playable = 3, downloading = 0, unavailable = 1))
        waitForIdle()
        onNodeWithTag("list.offline.progress").assertTextContains("3 songs available offline · 1 not available")
        assertEquals(0, onAllNodesWithTag("list.offline.bar").fetchSemanticsNodes().size)
        actions.toggle.value = OfflineToggle("p1", on = false, video = false, status = null)
        waitForIdle()
        onNodeWithTag("list.offline.switch").assertIsOff()
        assertEquals(0, onAllNodesWithTag("list.offline.video").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("list.offline.progress").fetchSemanticsNodes().size)

        // Back online nothing is greyed; a list without the switch (another person's playlist) shows none.
        availability.value = availability.value.copy(offline = false)
        waitForIdle()
        for (k in listOf("e2", "e4")) onNodeWithTag("list.row.$k").assert(!SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))
        actions.toggle.value = null
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("list.offline").fetchSemanticsNodes().size)
        vm.close()
    }

    @Test
    fun theNarrowRowsHaveTheBadgesToo() = runDesktopComposeUiTest(width = 400, height = 800) {
        val (vm, actions) = setup()
        setContent {
            TogetherTunesTheme {
                val s by vm.state.collectAsState()
                val songs by vm.songs.state.collectAsState()
                LazyColumn {
                    item { ListHeader(s, actions, cover, wide = false, showTitle = false, songs) }
                    libraryListItems(s, actions, cover, wide = false, songs)
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("list.row.e5").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("list.offline.switch").assertIsDisplayed()
        onNodeWithTag("list.badge.e1", useUnmergedTree = true).onChild().assertTextContains("Offline")
        onNodeWithTag("list.badge.e2", useUnmergedTree = true).onChild().assertTextContains("42 %")
        assertEquals(0, onAllNodesWithTag("list.badge.e3", useUnmergedTree = true).fetchSemanticsNodes().size, "online: nothing cached here")
        screenshot("a10-offline-list-narrow.png")
        vm.close()
    }

    @Test
    fun theBannerTheRoomsLineAndSwitchToAloneMode() = runDesktopComposeUiTest(width = 700, height = 300) {
        val connection = MutableStateFlow<ConnectionState?>(ConnectionState(banner = true, room = RoomLink.RECONNECTING))
        var switched = 0
        setContent {
            TogetherTunesTheme {
                val c by connection.collectAsState()
                ConnectionBanner(c) { switched++ }
            }
        }
        onNodeWithTag("frame.offline.text").assertTextContains(FrameViewModel.OFFLINE_BANNER)
        onNodeWithTag("frame.offline.room").assertTextContains("Reconnecting…")
        screenshot("a10-offline-banner.png")
        onNodeWithTag("frame.offline.switchToAlone").assertTextContains("Switch to alone mode").performClick()
        assertEquals(1, switched)

        // A blip: the room reconnects before the banner shows (no banner text, the room's line).
        connection.value = ConnectionState(banner = false, room = RoomLink.WAITING)
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("frame.offline.text").fetchSemanticsNodes().size)
        onNodeWithTag("frame.offline.room").assertTextContains("Waiting for the connection…")
        // Alone mode offline: the banner only.
        connection.value = ConnectionState(banner = true)
        waitForIdle()
        onNodeWithTag("frame.offline.text").assertIsDisplayed()
        assertEquals(0, onAllNodesWithTag("frame.offline.switchToAlone").fetchSemanticsNodes().size)
        connection.value = null
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("frame.offline").fetchSemanticsNodes().size)
    }

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
