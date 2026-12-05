package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.alone.doubleClickAction
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.QueueOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the song cases of the web's `interactions.test.mjs` (and `linkMenuEntries` of `links.test.mjs`). */
class SongRulesTest {
    private val none = Mods.NONE
    private val ctrl = Mods(ctrl = true)
    private val cmd = Mods(meta = true)
    private val shift = Mods(shift = true)

    private fun waiting(id: String, section: String = "manual") =
        WaitingEntry(entryId = id, item = RoomItem(id = "i$id", title = id), section = section)

    @Test
    fun doubleClickRequestsInARoomAndFollowsTheSettingAlone() {
        assertEquals(DoubleClickAction.REQUEST, doubleClickAction(false, "play"))
        assertEquals(DoubleClickAction.REQUEST, doubleClickAction(false, "queue"))
        assertEquals(DoubleClickAction.PLAY_NOW, doubleClickAction(true, "play"))
        assertEquals(DoubleClickAction.QUEUE, doubleClickAction(true, "queue"))
        // the default (no setting, or one this client doesn't know) is Play immediately
        assertEquals(DoubleClickAction.PLAY_NOW, doubleClickAction(true, null))
        assertEquals(DoubleClickAction.PLAY_NOW, doubleClickAction(true, "later"))
    }

    @Test
    fun playNowGoesBeforeTheFirstManuallyAddedEntry() {
        assertNull(playNowBefore(emptyList()))
        assertNull(playNowBefore(listOf(waiting("a", "autoplay"))))
        assertEquals("m1", playNowBefore(listOf(waiting("m1"), waiting("m2"))))
        assertEquals("m", playNowBefore(listOf(waiting("a", "autoplay"), waiting("m"))))
    }

    @Test
    fun desktopMultiSelectClickCtrlCmdAndShift() {
        val rows = listOf("1", "2", "3", "4", "5")
        val sel = RowSelection()
        var anchor = clickSelect(sel, rows, "2", none, null)
        assertEquals(listOf("2"), sel.inOrder(rows))
        assertEquals("2", anchor)
        anchor = clickSelect(sel, rows, "4", ctrl, anchor)
        assertEquals(listOf("2", "4"), sel.inOrder(rows))
        assertEquals("4", anchor)
        anchor = clickSelect(sel, rows, "4", cmd, anchor) // toggles off again
        assertEquals(listOf("2"), sel.inOrder(rows))
        // Shift: the range from the anchor, replacing the selection
        anchor = clickSelect(sel, rows, "1", none, anchor)
        anchor = clickSelect(sel, rows, "3", shift, anchor)
        assertEquals(listOf("1", "2", "3"), sel.inOrder(rows))
        assertEquals("1", anchor)
        // backwards, and Shift+Ctrl adds the range to what is selected
        anchor = clickSelect(sel, rows, "5", ctrl, anchor)
        anchor = clickSelect(sel, rows, "4", Mods(shift = true, ctrl = true), anchor)
        assertEquals(listOf("1", "2", "3", "4", "5"), sel.inOrder(rows))
        // a plain click selects only that row
        clickSelect(sel, rows, "3", none, anchor)
        assertEquals(listOf("3"), sel.inOrder(rows))
        // Shift without an anchor (or one no longer shown) acts as a plain click
        val sel2 = RowSelection()
        assertEquals("2", clickSelect(sel2, rows, "2", shift, null))
        assertEquals("4", clickSelect(sel2, rows, "4", shift, "gone"))
        assertEquals(listOf("4"), sel2.inOrder(rows))
        assertEquals("1 song selected", selectionText(1))
        assertEquals("3 songs selected", selectionText(3))
        assertEquals("Tap songs to select them", selectedText(0))
        assertEquals("2 selected", selectedText(2))
    }

    @Test
    fun theSelectionKeepsTheOrderItWasMadeIn() {
        val sel = RowSelection()
        assertTrue(sel.toggle("b"))
        assertTrue(sel.toggle("a"))
        assertEquals(2, sel.size)
        assertEquals(listOf("a", "b"), sel.inOrder(listOf("a", "b", "c")))
        assertFalse(sel.toggle("b"))
        assertTrue(sel.has("a"))
        assertFalse(sel.has("b"))
        sel.clear()
        assertEquals(0, sel.size)
    }

    @Test
    fun songMenuByListAndRoom() {
        assertEquals(listOf(SongAction.REQUEST, SongAction.OPEN, SongAction.COPY_LINK, SongAction.REMOVE_FROM_PLAYLIST, SongAction.SELECT),
            songMenu(room = true, alone = false, place = SongPlace.PLAYLIST))
        assertEquals(listOf(SongAction.PLAY_NOW, SongAction.QUEUE, SongAction.OPEN, SongAction.COPY_LINK, SongAction.REMOVE_FROM_LIBRARY, SongAction.SELECT),
            songMenu(room = true, alone = true, place = SongPlace.LIBRARY))
        assertEquals(listOf(SongAction.OPEN, SongAction.COPY_LINK, SongAction.UNLIKE, SongAction.SELECT),
            songMenu(room = false, alone = false, place = SongPlace.LIKED))
        assertEquals(listOf(SongAction.OPEN, SongAction.COPY_LINK, SongAction.SELECT), songMenu(room = false, alone = false, place = SongPlace.SEARCH))
        assertEquals(listOf(SongAction.OPEN, SongAction.COPY_LINK, SongAction.SELECT),
            songMenu(room = false, alone = false, place = SongPlace.OTHERS_PLAYLIST))
        assertEquals("Add to Queue", SongAction.REQUEST.label)
        // The app's Share, beside Copy link where the system has a share sheet.
        assertEquals(listOf(SongAction.REQUEST, SongAction.OPEN, SongAction.COPY_LINK, SongAction.SHARE, SongAction.REMOVE_FROM_PLAYLIST, SongAction.SELECT),
            songMenu(room = true, alone = false, place = SongPlace.PLAYLIST, share = true))
        assertEquals(listOf(SongAction.REQUEST), songMenu(room = true, alone = false, place = SongPlace.ITEM, share = true), "the item page has its own")
        assertEquals(listOf("Open", "Copy link", "Share…", "Select"),
            songMenuEntries(room = false, alone = false, place = SongPlace.SEARCH, signedIn = true, extras = emptyList(), links = emptyList(), share = true).map { it.label })
    }

    private fun mv(id: String) = ItemLink("l$id", "music_video", LinkedItem(id, "Video $id", status = "ready", mediaType = "music_video"))
    private fun lv(id: String) = ItemLink("l$id", "lyric_video", LinkedItem(id, "Lyrics $id", status = "ready", mediaType = "music_video"))
    private fun ext(url: String, label: String? = null) = ItemLink("x$url", "external", url = url, label = label)
    private fun labels(entries: List<SongMenuEntry>) = entries.map { it.label }

    @Test
    fun songMenuWithLinkedMediaInARoomHasTheVideoEntriesAfterTheSongsOwnAdd() {
        val entries = songMenuEntries(room = true, alone = false, place = SongPlace.LIBRARY, signedIn = true, extras = listOf(FindVideo),
            links = listOf(mv("a"), ext("https://www.shop.example/x"), mv("b"), lv("c")))
        assertEquals(listOf("Add to Queue", "Add Music Video to Queue", "Open shop.example", "Add Music Video 2 to Queue",
            "Add Lyric Video to Queue", "Open", "Copy link", "Remove from library…", "Select"), labels(entries))
        assertEquals(SongMenuEntry.Song(SongAction.REQUEST), entries[0])
        assertEquals(SongMenuEntry.Request("a", "Add Music Video to Queue"), entries[1])
        assertEquals(SongMenuEntry.Request("b", "Add Music Video 2 to Queue"), entries[3])
        assertEquals(SongMenuEntry.Song(SongAction.OPEN), entries[5])
    }

    @Test
    fun songMenuWithLinkedMediaAloneHasPlayNowAndAddToQueueNumbered() {
        val entries = songMenuEntries(room = true, alone = true, place = SongPlace.SEARCH, signedIn = true, extras = listOf(FindVideo),
            links = listOf(lv("c"), lv("d")))
        assertEquals(listOf("Play now", "Add to Queue", "Play Lyric Video now", "Add Lyric Video to Queue", "Play Lyric Video 2 now",
            "Add Lyric Video 2 to Queue", "Open", "Copy link", "Select"), labels(entries))
        assertEquals(listOf(SongMenuEntry.PlayNow("c", "Play Lyric Video now"), SongMenuEntry.Queue("c", "Add Lyric Video to Queue")),
            entries.subList(2, 4))
    }

    @Test
    fun findAMusicVideoWithoutALinkedVideoForUsersWhoMayImportLinks() {
        val find = "Find a music video…"
        fun menu(links: List<ItemLink>, signedIn: Boolean, importLinks: Boolean) =
            labels(songMenuEntries(room = true, alone = false, place = SongPlace.PLAYLIST, signedIn = signedIn, extras = if (importLinks) listOf(FindVideo) else emptyList(), links = links))
        assertEquals(listOf("Add to Queue", find, "Open", "Copy link", "Remove from playlist", "Select"), menu(emptyList(), true, true))
        // an external link isn't a video: the search is still offered
        assertEquals(listOf("Add to Queue", "Open Story", find, "Open", "Copy link", "Remove from playlist", "Select"),
            menu(listOf(ext("https://a.example/", "Story")), true, true))
        assertFalse(find in menu(emptyList(), false, false))
        assertFalse(find in menu(emptyList(), true, false))
        // a linked video: no search
        assertEquals(listOf("Add to Queue", "Add Music Video to Queue", "Open", "Copy link", "Remove from playlist", "Select"),
            menu(listOf(mv("a")), false, false))
    }

    @Test
    fun songMenuWithoutARoomHasNoVideoEntriesButTheExternalLinksAndTheSearch() {
        assertEquals(listOf("Open a.example", "Open", "Copy link", "Remove from Liked Songs", "Select"),
            labels(songMenuEntries(room = false, alone = false, place = SongPlace.LIKED, signedIn = true, extras = listOf(FindVideo),
                links = listOf(mv("a"), ext("https://a.example/")))))
        assertEquals(listOf("Find a music video…", "Open", "Copy link", "Remove from Liked Songs", "Select"),
            labels(songMenuEntries(room = false, alone = false, place = SongPlace.LIKED, signedIn = true, extras = listOf(FindVideo), links = emptyList())))
    }

    @Test
    fun theItemPagesMenuHasOnlyTheAddsAndTheLinkedMedia() {
        assertEquals(listOf(SongAction.REQUEST), songMenu(room = true, alone = false, place = SongPlace.ITEM))
        assertEquals(emptyList(), songMenu(room = false, alone = false, place = SongPlace.ITEM))
        assertEquals(listOf("Play now", "Add to Queue", "Play Music Video now", "Add Music Video to Queue"),
            labels(songMenuEntries(room = true, alone = true, place = SongPlace.ITEM, signedIn = false, extras = emptyList(), links = listOf(mv("a")))))
        assertEquals(emptyList(), songMenuEntries(room = false, alone = false, place = SongPlace.ITEM, signedIn = false, extras = emptyList(),
            links = emptyList()))
    }

    @Test
    fun linkNamesHostsAndExternalTexts() {
        assertEquals(listOf("Music Video", "Lyric Video", "Music Video 2", "External link"),
            linkNames(listOf(mv("a"), lv("b"), mv("c"), ext("https://x.example"))))
        assertEquals("shop.example", hostOf("https://www.shop.example/x?y"))
        assertEquals("a.example", hostOf("http://user@A.example:8080/"))
        assertEquals("not a url", hostOf("not a url"))
        assertEquals("Story", externalText("https://a.example/", " Story "))
        assertEquals("a.example", externalText("https://a.example/", "  "))
    }

    @Test
    fun theClickWaitAndTheDoubleClickNoticeAreTheLists() {
        assertEquals(300L, OPEN_CLICK_DELAY_MS)
        assertEquals("1 song added to Party.", doubleClickText(QueueOutcome.ADDED, "Firework", "Party"))
        assertEquals("1 song suggested to Party.", doubleClickText(QueueOutcome.SUGGESTED, "Firework", "Party"))
        assertEquals("Playing Firework.", doubleClickText(QueueOutcome.PLAYING, "Firework", "Party"))
    }
}
