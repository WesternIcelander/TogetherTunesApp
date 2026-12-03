package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.asStoreBuild
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobRow
import io.siggi.togethertunes.shared.nav.Route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The store build's rules (PLAN.md A12, "Store builds without fetching from links"): with [StoreBuild] on, nothing
 * offers a feature that makes the server fetch media from another service; with it off (every other build) they
 * are as before. The view models' parts are tested beside their own tests (item page, room view, frame, admin).
 */
class StoreBuildTest {
    private val linker = RoomStateYou(identified = true, canYoutube = true, canModerate = true, canUpload = true)
    private val failedLinkJob = JobRow(
        "j", "youtube", null, "failed", 0.0, 1, 1000, null, null, null, null, 0.0,
        JobItem("i", "video", "Clip", source = ItemSource.YOUTUBE, status = "failed"),
    )

    @Test
    fun theFlagIsOffOutsideTheStoreBuilds() {
        assertFalse(StoreBuild.enabled, "tests, desktop and the builds outside the stores keep every feature")
        assertEquals("Add from link", LinkTexts.ADD_FROM_LINK)
    }

    @Test
    fun everyBuildButTheStoreBuildsOffersTheLinkFeatures() {
        assertTrue(canSearchOnline(true, listOf(FrameViewModel.IMPORT_LINKS_PERMISSION)))
        assertEquals(listOf(OnlineAction.ADD_TO_QUEUE, OnlineAction.ADD_TO_LIBRARY), onlineActions(linker))
        assertTrue(libraryAccepts(DropContent.LINK))
        assertTrue(canRetryEntry(EntryStatus.FAILED, ItemSource.YOUTUBE, canModerate = true, mine = false, canYoutube = true))
        assertEquals(listOf(SongMenuEntry.FindVideo), linkMenuEntries(emptyList(), alone = false, signedIn = true, importLinks = true))
        assertTrue(JobRules.mayOfferRetry(failedLinkJob))
        assertTrue(RoomSettingsRules.shown(RoomSettingsRules.GUESTS_LINKS))
        assertTrue(ServerAdminRules.shown("youtube.serviceUrl"))
        assertEquals(LibraryListViewModel.EMPTY_SONGS, LibraryListViewModel.emptyText(Route.Songs))
        assertEquals("Find a music video…", ItemAction.FIND_VIDEO.label)
    }

    @Test
    fun aStoreBuildOffersNone() = asStoreBuild {
        assertFalse(canSearchOnline(true, listOf(FrameViewModel.IMPORT_LINKS_PERMISSION)), "no Search online")
        assertEquals(listOf(OnlineAction.ADD_TO_LIBRARY), onlineActions(linker), "no Add to Queue of an online result")
        assertFalse(libraryAccepts(DropContent.LINK), "a link dropped on the library doesn't open Add from link")
        assertTrue(libraryAccepts(DropContent.FILES), "files still upload")
        assertFalse(
            canRetryEntry(EntryStatus.FAILED, ItemSource.YOUTUBE, canModerate = true, mine = true, canYoutube = true),
            "no Retry of a failed link in the queue",
        )
        assertEquals(emptyList(), linkMenuEntries(emptyList(), alone = false, signedIn = true, importLinks = true), "no Find a music video…")
        assertEquals("", SongMenuEntry.FindVideo.label)
        assertFalse(JobRules.mayOfferRetry(failedLinkJob), "no Retry of a failed download in Encode jobs")
        assertFalse(RoomSettingsRules.shown(RoomSettingsRules.GUESTS_LINKS), "no \"Guests can add links\"")
        assertTrue(RoomSettingsRules.shown("guests.canVote"))
        val requests = RoomSettingsRules.def(RoomSettingsRules.LIBRARY_REQUESTS)!!
        assertFalse("Links" in RoomSettingsRules.helpOf(requests).orEmpty(), "the library requests' help says nothing of links")
        for (key in listOf("youtube.serviceUrl", "youtube.serviceToken", "youtube.searchMaxPerHour", "mvfinder.prefer", "guests.canYoutube")) {
            assertFalse(ServerAdminRules.shown(key), "the admin's $key")
        }
        assertTrue(ServerAdminRules.shown("guests.canUpload"))
        assertEquals(LibraryListViewModel.EMPTY_SONGS_STORE, LibraryListViewModel.emptyText(Route.Songs), "the empty text names no links")
        assertEquals("", ItemAction.FIND_VIDEO.label)
        assertEquals("", ItemAction.FETCH_AND_ADD.label)
        assertEquals("Add to my library", ItemAction.ADD_TO_LIBRARY.label)
    }
}
