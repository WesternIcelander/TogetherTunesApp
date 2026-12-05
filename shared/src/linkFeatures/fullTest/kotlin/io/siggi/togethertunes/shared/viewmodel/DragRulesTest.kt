package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.Timeline
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The drag-and-drop rules with every case of the web's `dragdrop.test.mjs` that isn't already ported (where a drop
 * lands, what a drag carries, no-op moves and the order body are in PlaylistRulesTest, who may move the queue in
 * QueueRulesTest, the file rules in UploadRulesTest).
 */
class DragRulesTest {
    private fun you(
        identified: Boolean = true, canYoutube: Boolean = true, canUpload: Boolean = false, canModerate: Boolean = false,
        canRequest: Boolean = true, restriction: RoomRestriction? = null,
    ) = RoomStateYou(
        identified = identified, canVote = true, canRequest = canRequest, canYoutube = canYoutube, canUpload = canUpload,
        canModerate = canModerate, restriction = restriction,
    )

    private fun room(controlMode: String, you: RoomStateYou = you(), alone: Boolean = false) = RoomState(
        version = 1, room = RoomInfo(id = "r", name = "R", controlMode = controlMode, alone = alone, you = you), timeline = Timeline("idle"),
    )

    private val queueDrag = DragPayload.Items(DragSource.QUEUE, listOf("i1", "i2"), entryIds = listOf("e1", "e2"))
    private val songs = DragPayload.Items(DragSource.SEARCH, listOf("a", "b"))

    @Test
    fun payloadsRoundTripAndMalformedOnesAreRefused() {
        for (p in listOf(
            queueDrag, songs, DragPayload.Playlist("p1"),
            DragPayload.Items(DragSource.PLAYLIST, listOf("x"), playlistId = "p", entryIds = listOf("pe")),
        )) {
            assertEquals(p, decodePayload(encodePayload(p)))
        }
        // the web's own encoding reads the same
        assertEquals(queueDrag, decodePayload("{\"kind\":\"items\",\"source\":\"queue\",\"itemIds\":[\"i1\",\"i2\"],\"entryIds\":[\"e1\",\"e2\"]}"))
        for (bad in listOf(
            null, "", "{", "[]", "1", "{\"kind\":\"items\"}",
            "{\"kind\":\"items\",\"source\":\"elsewhere\",\"itemIds\":[\"a\"]}",
            "{\"kind\":\"items\",\"source\":\"queue\",\"itemIds\":[]}",
            "{\"kind\":\"items\",\"source\":\"queue\",\"itemIds\":[\"a\",3]}",
            "{\"kind\":\"items\",\"source\":\"queue\",\"itemIds\":[\"a\"],\"entryIds\":[\"x\",\"y\"]}",
            "{\"kind\":\"playlist\"}", "{\"kind\":\"playlist\",\"playlistId\":\"\"}",
        )) {
            assertNull(decodePayload(bad), bad.toString())
        }
    }

    @Test
    fun dropContentOursFirstThenFilesThenLinks() {
        assertEquals(DropContent.INTERNAL, dropContent(listOf(DRAG_TYPE, "text/plain", "text/uri-list")))
        assertEquals(DropContent.FILES, dropContent(listOf("Files")))
        assertEquals(DropContent.TEXT, dropContent(listOf("text/uri-list", "text/plain")))
        assertEquals(DropContent.TEXT, dropContent(listOf("text/plain")))
        assertEquals(DropContent.NONE, dropContent(listOf("text/html")))
        assertEquals(DropContent.NONE, dropContent(emptyList()))
    }

    @Test
    fun theLinkOfADrop() {
        assertEquals("https://youtu.be/abc", linkFromDrop("# comment\nhttps://youtu.be/abc\nhttps://other", ""))
        assertEquals("https://www.youtube.com/watch?v=x", linkFromDrop("", "  https://www.youtube.com/watch?v=x  "))
        assertNull(linkFromDrop("", "some words https://x"))
        assertNull(linkFromDrop("", "javascript:alert(1)"))
        assertNull(linkFromDrop("", ""))
        assertEquals("https://a.example/x", linkFromDrop("https://a.example/x\r\n", ""))
    }

    @Test
    fun droppingOnAPlaylistOwnEntriesMoveInItsViewEverythingElseIsAdded() {
        val own = DragPayload.Items(DragSource.PLAYLIST, listOf("i1"), playlistId = "p", entryIds = listOf("pe1"))
        assertEquals(PlaylistDrop.Move(listOf("pe1")), playlistDrop(PlaylistTarget("p", inView = true), own))
        assertEquals(PlaylistDrop.None, playlistDrop(PlaylistTarget("p", inView = false), own))
        assertEquals(PlaylistDrop.Add(listOf("i1")), playlistDrop(PlaylistTarget("q", inView = true), own))
        assertEquals(PlaylistDrop.Add(listOf("i1")), playlistDrop(PlaylistTarget("q", inView = false), own))
        // from the queue, Recents and search results: added (no queue rights needed to drag out)
        assertEquals(PlaylistDrop.Add(listOf("i1", "i2")), playlistDrop(PlaylistTarget("p", inView = true), queueDrag))
        assertEquals(PlaylistDrop.Add(listOf("r")), playlistDrop(PlaylistTarget("p", inView = false), DragPayload.Items(DragSource.RECENTS, listOf("r"))))
        assertEquals(PlaylistDrop.Add(listOf("a", "b")), playlistDrop(PlaylistTarget("p", inView = true), songs))
        assertEquals(PlaylistDrop.None, playlistDrop(PlaylistTarget("p", inView = true), DragPayload.Playlist("p")))
        assertEquals(PlaylistDrop.None, playlistDrop(PlaylistTarget("p", inView = true), null))
        // sorted by another column (or # descending): its own rows don't move, songs from elsewhere are still added
        assertEquals(PlaylistDrop.None, playlistDrop(PlaylistTarget("p", inView = true, ordered = false), own))
        assertEquals(PlaylistDrop.Move(listOf("pe1")), playlistDrop(PlaylistTarget("p", inView = true, ordered = true), own))
        assertEquals(PlaylistDrop.Add(listOf("a", "b")), playlistDrop(PlaylistTarget("p", inView = true, ordered = false), songs))
        assertEquals(PlaylistDrop.Add(listOf("i1")), playlistDrop(PlaylistTarget("q", inView = true, ordered = false), own))
    }

    @Test
    fun droppingOnTheQueueEntriesMoveWithTheRightsSongsAreRequested() {
        val owner = room("owner", you(canModerate = true))
        fun move(before: String?, section: String) = buildJsonObject {
            put("type", "queue.move")
            put("entryIds", JsonArray(listOf(JsonPrimitive("e1"), JsonPrimitive("e2"))))
            put("beforeEntryId", before?.let { JsonPrimitive(it) } ?: JsonNull)
            put("section", section)
        }
        assertEquals(QueueDrop.Move(move("e9", "autoplay")), queueDrop(owner, queueDrag, "autoplay", "e9"))
        assertEquals(QueueDrop.Move(move(null, "manual")), queueDrop(owner, queueDrag, "manual", null))
        assertTrue(queueDrop(room("owner"), queueDrag, "manual", null) is QueueDrop.Refused)
        assertTrue(queueDrop(room("vote", you(canModerate = true)), queueDrag, "manual", null) is QueueDrop.Refused)
        assertEquals(QueueDrop.Add(listOf("a", "b")), queueDrop(room("vote"), songs, "manual", null))
        assertEquals(QueueDrop.Add(listOf("r")), queueDrop(owner, DragPayload.Items(DragSource.RECENTS, listOf("r")), "manual", null))
        // Now Playing and suggestions (no entry ids) only drag out
        assertEquals(QueueDrop.None, queueDrop(owner, DragPayload.Items(DragSource.QUEUE, listOf("c")), "manual", null))
        assertEquals(QueueDrop.None, queueDrop(owner, DragPayload.Playlist("p"), "manual", null))
        assertTrue(queueShowsPosition(owner, queueDrag))
        assertFalse(queueShowsPosition(room("owner"), queueDrag))
        assertFalse(queueShowsPosition(owner, songs))
    }

    @Test
    fun linksAndFilesFromOutsideOnTheQueueByTheRequestRules() {
        val r = room("open", you(canYoutube = true, canUpload = true))
        assertEquals(DropContent.TEXT, queueExternalDrop(r, DropContent.TEXT))
        assertEquals(DropContent.FILES, queueExternalDrop(r, DropContent.FILES))
        assertEquals(DropContent.NONE, queueExternalDrop(r, DropContent.NONE))
        assertEquals(DropContent.NONE, queueExternalDrop(r, DropContent.INTERNAL))
        assertEquals(DropContent.NONE, queueExternalDrop(room("open", you(canYoutube = false, canUpload = true)), DropContent.TEXT))
        assertEquals(DropContent.NONE, queueExternalDrop(room("open", you(canYoutube = true)), DropContent.FILES))
        // anonymous visitors and banned or timed-out people: no drop target
        assertEquals(DropContent.NONE, queueExternalDrop(room("open", you(canUpload = true, identified = false)), DropContent.TEXT))
        assertEquals(DropContent.NONE, queueExternalDrop(room("open", you(canUpload = true, restriction = RoomRestriction("timeout"))), DropContent.FILES))
        // the alone room and vote/owner modes request the same way (the server decides queued or suggested)
        assertEquals(DropContent.TEXT, queueExternalDrop(room("vote", you(canYoutube = true), alone = true), DropContent.TEXT))
    }

    @Test
    fun theLibraryViewsTakeOnlyFilesAndLinksAndALinkPresetsTheirType() {
        assertTrue(libraryAccepts(DropContent.FILES))
        assertTrue(libraryAccepts(DropContent.TEXT))
        assertFalse(libraryAccepts(DropContent.INTERNAL), "never reordered, nothing from inside the app")
        assertFalse(libraryAccepts(DropContent.NONE))
        assertEquals(AddLinkOptions(url = "u", targetName = "All My Songs"), libraryLinkPreset(LibraryTarget.SONGS, "u"))
        assertEquals("movie", libraryLinkPreset(LibraryTarget.MOVIES).mediaType)
        assertEquals("video", libraryLinkPreset(LibraryTarget.VIDEOS).mediaType)
        assertEquals("uncategorized", libraryLinkPreset(LibraryTarget.UNCATEGORIZED).mediaType)
        assertEquals(AddLinkOptions(targetName = "Shows", showFields = true), libraryLinkPreset(LibraryTarget.SHOWS))
    }

    @Test
    fun theDragsLabel() {
        assertEquals("Alpha", dragLabel(listOf("Alpha")))
        assertEquals("3 songs", dragLabel(listOf("a", "b", "c")))
    }
}
