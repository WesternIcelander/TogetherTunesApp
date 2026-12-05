package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.frame.QueueOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The search rules, with the cases of the web's `searchdrop.test.mjs` and `ytsearch.test.mjs` (the app's generic
 * wording for the online parts; the dropdown's timer and the click wait are tested on the view models).
 */
class SearchRulesTest {
    @Test
    fun theQueryNeedsTwoCharactersAfterTrimming() {
        assertEquals(1000L, SEARCH_DELAY_MS)
        assertNull(dropdownQuery(" a "))
        assertNull(dropdownQuery(""))
        assertEquals("ab", dropdownQuery(" ab "))
        assertEquals(8, DROPDOWN_LIMIT)
        assertEquals(10, ONLINE_PAGE_LIMIT)
        assertEquals(8, DROPDOWN_ONLINE_LIMIT)
        assertEquals("/search?q=a%20b%2Fc", searchRoute(" a b/c ").path)
    }

    @Test
    fun onlyTheNewestAnswerCounts() {
        val l = Latest()
        val a = l.next()
        val b = l.next()
        assertFalse(l.current(a), "an older answer is dropped")
        assertTrue(l.current(b))
        l.drop()
        assertFalse(l.current(b), "closing or typing drops the one on its way")
        assertTrue(l.current(l.next()))
    }

    @Test
    fun arrowKeysMoveThroughTheRowsAndBackToTheField() {
        assertEquals(0, moveActive(-1, 3, 1))
        assertEquals(1, moveActive(0, 3, 1))
        assertEquals(-1, moveActive(2, 3, 1), "past the last: the field")
        assertEquals(2, moveActive(-1, 3, -1), "up from the field: the last row")
        assertEquals(-1, moveActive(0, 3, -1))
        assertEquals(-1, moveActive(1, 0, 1), "no rows")
        assertEquals(-1, moveActive(-1, 0, -1))
    }

    @Test
    fun enterOpensTheChosenRowElseTheSearchScreen() {
        assertEquals(EnterAction.PAGE, enterAction(-1, 3))
        assertEquals(EnterAction.ROW, enterAction(0, 3))
        assertEquals(EnterAction.ROW, enterAction(2, 3))
        assertEquals(EnterAction.PAGE, enterAction(3, 3), "a row that's gone")
        assertEquals(EnterAction.PAGE, enterAction(0, 0))
    }

    @Test
    fun statusTexts() {
        assertEquals("Searching…", dropStatus(true, 0))
        assertEquals("Searching…", dropStatus(true, 4))
        assertEquals("Nothing found.", dropStatus(false, 0))
        assertEquals("", dropStatus(false, 2))
        assertEquals("See all results", SearchTexts.SEE_ALL)
        assertEquals("Search online", OnlineSearchTexts.SEARCH_ONLINE)
        assertEquals("← Library results", SearchTexts.LIBRARY_RESULTS)
        assertEquals("Online results", OnlineSearchTexts.ONLINE_RESULTS)
        assertEquals("Nothing found online.", OnlineSearchTexts.NO_ONLINE_RESULTS)
    }

    private fun you(
        canRequest: Boolean = true,
        canYoutube: Boolean = true,
        canRequestLibrary: Boolean = true,
        restriction: RoomRestriction? = null,
    ) = RoomStateYou(canRequest = canRequest, canYoutube = canYoutube, canRequestLibrary = canRequestLibrary, restriction = restriction)

    @Test
    fun aRowsDoubleClickAddsItWhereTheListsDoubleClickWould() {
        // library rows: a request in the room open here (alone too), not without a room or the right
        assertTrue(rowDoubleClickAdds(DropMode.LIBRARY, you()))
        assertTrue(rowDoubleClickAdds(DropMode.LIBRARY, you(canYoutube = false), alone = true))
        assertFalse(rowDoubleClickAdds(DropMode.LIBRARY, null))
        assertFalse(rowDoubleClickAdds(DropMode.LIBRARY, you(canRequest = false)))
        assertFalse(rowDoubleClickAdds(DropMode.LIBRARY, you(canRequestLibrary = false)))
        assertFalse(rowDoubleClickAdds(DropMode.LIBRARY, you(restriction = RoomRestriction("timeout", 5))))
        // online rows: only where Add to Queue is shown
        assertTrue(rowDoubleClickAdds(DropMode.EXTRA, you()))
        assertTrue(rowDoubleClickAdds(DropMode.EXTRA, you(canRequestLibrary = false)))
        assertFalse(rowDoubleClickAdds(DropMode.EXTRA, you(canYoutube = false)))
        assertFalse(rowDoubleClickAdds(DropMode.EXTRA, you(restriction = RoomRestriction("ban"))))
        assertFalse(rowDoubleClickAdds(DropMode.EXTRA, null))
        assertFalse(rowDoubleClickAdds(DropMode.EXTRA, you(), alone = true), "local alone mode takes no links")
    }

    @Test
    fun whoMaySearchOnline() {
        assertFalse(canSearchOnline(false, listOf("library.youtube")), "not a user")
        assertFalse(canSearchOnline(true, listOf("library.upload")), "without library.youtube (also while link imports are off)")
        assertTrue(canSearchOnline(true, listOf("library.youtube")))
    }

    @Test
    fun rowTextsThumbnailTitleUploaderLengthOpenInBrowser() {
        val r = onlineRow(
            VideoCandidate("QGJuMBdaqIw", "Firework", "KatyPerryVEVO", 234_000, "music_video", "https://i.ytimg.com/vi/QGJuMBdaqIw/hq720.jpg"),
        )
        assertEquals(
            OnlineRow("QGJuMBdaqIw", "Firework", "KatyPerryVEVO · 3:54", "https://i.ytimg.com/vi/QGJuMBdaqIw/hq720.jpg",
                "https://www.youtube.com/watch?v=QGJuMBdaqIw", "Open in browser"),
            r,
        )
        val bare = onlineRow(VideoCandidate("a-b_c", "T"))
        assertEquals("", bare.detail, "no type, no unknown parts")
        assertEquals("https://i.ytimg.com/vi/a-b_c/hqdefault.jpg", bare.thumbnail)
        assertEquals("1:01", onlineDetail(VideoCandidate("x", "T", durationMs = 61_000)))
        assertEquals("C", onlineDetail(VideoCandidate("x", "T", channel = "C")))
    }

    @Test
    fun whichActionsARowOffers() {
        assertEquals(listOf(OnlineAction.ADD_TO_LIBRARY), onlineActions(null), "no room open here")
        assertEquals(listOf(OnlineAction.ADD_TO_QUEUE, OnlineAction.ADD_TO_LIBRARY), onlineActions(RoomStateYou(canYoutube = true)))
        assertEquals(listOf(OnlineAction.ADD_TO_LIBRARY), onlineActions(RoomStateYou(canYoutube = false)), "the room takes no links from them")
        assertEquals(listOf(OnlineAction.ADD_TO_LIBRARY), onlineActions(RoomStateYou(canYoutube = true, restriction = RoomRestriction("timeout"))),
            "banned or timed out there")
        assertEquals(listOf(OnlineAction.ADD_TO_LIBRARY), onlineActions(RoomStateYou(canYoutube = true), alone = true),
            "local alone mode's queue takes no links")
        assertEquals("Add to Queue", OnlineAction.ADD_TO_QUEUE.label)
        assertEquals("Add to library…", OnlineAction.ADD_TO_LIBRARY.label)
    }

    @Test
    fun textsAfterAddToQueueAndOnErrors() {
        assertEquals("Firework added to Den. New videos play once they have been downloaded.", queuedText(QueueOutcome.ADDED, "Firework", "Den", OnlineSearchTexts.DOWNLOAD_NOTE))
        assertEquals("Firework added to Den.", queuedText(QueueOutcome.ADDED, "Firework", "Den"))
        assertEquals("Firework suggested to Den.", queuedText(QueueOutcome.SUGGESTED, "Firework", "Den"))
        assertEquals("Playing Firework.", queuedText(QueueOutcome.PLAYING, "Firework", "Den"))
        // the server's own words for the hourly limit, the app's where the web words the code itself
        assertEquals("Too many searches in the past hour; try again in 12 minutes.",
            onlineErrorText("too_many_searches", "Too many searches in the past hour; try again in 12 minutes."))
        assertEquals("Adding videos from links is turned off on this server.", onlineErrorText("feature_disabled", "x"))
        assertEquals("Searching failed", onlineErrorText("search_failed", "Searching failed"))
        assertEquals("x", onlineErrorText(null, "x"))
    }
}
