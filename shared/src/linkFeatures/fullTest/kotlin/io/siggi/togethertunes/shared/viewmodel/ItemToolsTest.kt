package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AlbumCandidate
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemTrim
import io.siggi.togethertunes.shared.api.model.ItemUndo
import io.siggi.togethertunes.shared.api.model.ItemYou
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.LookupCover
import io.siggi.togethertunes.shared.api.model.LookupDetails
import io.siggi.togethertunes.shared.api.model.LookupResult
import io.siggi.togethertunes.shared.api.model.MediaUrls
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.api.model.VideoPickResult
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PreviewPlayer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item tools on a fake server and a fake player: the Trim section (both parts, the typed times, the handles,
 * Set start / Set end, Preview / Preview end through the player with the room ducked, Save, Remove the trim),
 * Undo, Delete record, Find a music video, Look up details, Replace artwork and the linked media with their editor.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ItemToolsTest {
    private class FakeItems(var item: ItemDetails) : ItemApi, io.siggi.togethertunes.shared.library.VideoSearchApi {
        val calls = mutableListOf<String>()
        val bodies = mutableListOf<JsonObject>()
        var failNext: ApiException? = null
        var candidates = listOf<VideoCandidate>()
        var lookups = ArrayDeque<LookupResult>()
        var library = listOf<LinkedItem>()
        var job: JobView? = null

        private fun call(name: String, body: JsonObject? = null) {
            calls += name
            body?.let { bodies += it }
            failNext?.let { failNext = null; throw it }
        }

        override suspend fun item(id: String): ItemDetails = item
        override suspend fun job(id: String): JobView? = job
        override suspend fun update(id: String, body: JsonObject): ItemDetails {
            call("patch", body)
            body["title"]?.let { item = item.copy(title = it.jsonPrimitive.content) }
            return item
        }
        override suspend fun retry(id: String) = call("retry")
        override suspend fun setPinned(id: String, pinned: Boolean): ItemDetails = item
        override suspend fun purge(id: String) = call("purge")
        override suspend fun addToLibrary(id: String, mediaType: String?, show: ShowInfo?) = call("add")
        override suspend fun removeFromLibrary(id: String) = call("remove")
        override suspend fun playlistsHolding(id: String): List<Playlist> = emptyList()
        override suspend fun addToPlaylist(playlistId: String, itemId: String, mediaType: String?, show: ShowInfo?) = call("playlist")
        override fun absoluteUrl(path: String): String = "https://tt.example$path"

        override suspend fun trim(id: String, body: JsonObject): ItemDetails {
            call("trim", body)
            return item
        }
        override suspend fun undo(id: String): ItemDetails {
            call("undo")
            item = item.copy(undo = null, mediaVersion = item.mediaVersion + 1)
            return item
        }
        override suspend fun deleteRecord(id: String) = call("deleteRecord")
        override suspend fun setLinks(id: String, body: JsonObject): ItemDetails {
            call("links", body)
            return item
        }
        override suspend fun searchLibrary(query: String): List<LinkedItem> {
            call("search:$query")
            return library
        }
        override suspend fun videoSearch(id: String): List<VideoCandidate> {
            call("videoSearch")
            return candidates
        }
        override suspend fun videoPick(id: String, videoId: String): VideoPickResult {
            call("pick:$videoId")
            return VideoPickResult("v9", "pending", true, "lyric_video")
        }
        override suspend fun lookup(id: String, body: JsonObject): LookupResult {
            call("lookup", body)
            return lookups.removeFirst()
        }
        override suspend fun applyLookupCover(id: String, lookupToken: String): ItemDetails {
            call("cover:$lookupToken")
            return item
        }
        override suspend fun uploadCover(id: String, bytes: ByteArray, contentType: String): ItemDetails {
            call("upload:${bytes.size}:$contentType")
            return item
        }
        override suspend fun mediaUrls(id: String): MediaUrls {
            call("mediaUrls")
            return MediaUrls(1, item.mediaVersion, mapOf("mezz.mp4" to "/media/i1/v/3/mezz.mp4?sig=s", "audio.m4a" to "/media/i1/v/3/audio.m4a?sig=s"))
        }
    }

    private class FakePlayer : PreviewPlayer {
        val log = mutableListOf<String>()
        var source: MediaSource? = null
        var lastGain = -1.0
        override var positionMs = 0.0
        override var durationMs = 20_000.0
        override var playing = false
        override var error: PlayerError? = null
        override fun load(source: MediaSource) {
            this.source = source
            log += "load"
        }
        override fun play() {
            playing = true
            log += "play"
        }
        override fun pause() {
            playing = false
            log += "pause"
        }
        override fun seek(positionMs: Double) {
            this.positionMs = positionMs
            log += "seek:" + positionMs.toLong()
        }
        override fun setGain(gain: Double) {
            lastGain = gain
        }
        override fun refresh() = Unit
        override fun release() {
            log += "release"
        }
    }

    private class Host(val canImportLinks: Boolean = true, val player: FakePlayer? = FakePlayer()) : ItemHost {
        override fun hasPermission(permission: String): Boolean = canImportLinks && permission == IMPORT_LINKS_PERMISSION
        override val playlists: List<Playlist> = emptyList()
        val ducks = mutableListOf<Boolean>()
        var changes = 0
        override fun libraryChanged() {
            changes++
        }
        override val canPreview: Boolean get() = player != null
        override fun previewPlayer(): PreviewPlayer? = player
        override val previewGain: Double get() = 0.5
        override fun duckRoom(on: Boolean) {
            ducks += on
        }
    }

    private val editor = ItemYou(inLibrary = true, canEdit = true)

    private fun video(trim: ItemTrim? = ItemTrim(videoStartMs = 0, originalMs = 13_000), you: ItemYou = editor, links: List<ItemLink> = emptyList()) =
        ItemDetails(
            id = "i1", kind = "video", title = "Firework", artist = "Katy Perry", status = "ready",
            mediaType = "music_video", mediaVersion = 3, hasCover = true, you = you, trim = trim, durationMs = 13_000, links = links,
        )

    private fun audio(trim: ItemTrim? = ItemTrim(originalMs = 10_000), you: ItemYou = editor) =
        video(trim, you).copy(kind = "audio", mediaType = "audio")

    private fun vm(api: FakeItems, host: Host, scope: TestScope) =
        ItemPageViewModel("i1", api, scope, host, timeText = { "T$it" }, pollMs = 0, undoTimeText = { "14:32" }, toolsSearchDelayMs = 0, canShare = false, extraApis = io.siggi.togethertunes.shared.ExtraApis(videoSearch = api))
            .also { it.start() }

    @Test
    fun aVideoHasTheVideoTrimAndTheAudioOnlyRoomsTrim() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(video())
        val vm = vm(api, Host(), scope)
        val t = vm.tools.state.value
        assertEquals(listOf(TrimPart.VIDEO, TrimPart.AUDIO), t.trim.map { it.part })
        val v = t.trim[0]
        assertEquals("Trim video", v.title)
        assertEquals("Times are on the original file (0:13.000 long).", v.note)
        assertEquals("0:00.000", v.startText)
        assertEquals("0:13.000", v.endText)
        assertEquals("No change.", v.hint)
        assertFalse(v.canSave)
        val a = t.trim[1]
        assertEquals("Trim audio for audio-only rooms", a.title)
        assertTrue(a.note.startsWith("Audio-only rooms play this range of the video's audio (now the same as the video)"))
        assertTrue(a.canSave, "a video without an audio trim: choosing the same range still sets one")
        assertNull(a.extraLabel)
        assertNotNull(t.player)
        assertTrue(t.player!!.video)

        // the handles: dragged, stepped by a frame, typed
        vm.tools.dragStart(TrimPart.VIDEO, 2500.0 / 13_000)
        var s = vm.tools.state.value.trim[0]
        assertEquals("0:02.500", s.startText)
        assertEquals("Smart re-encode: about 2 s of video is encoded again, the rest is kept.", s.hint)
        assertTrue(s.canSave)
        vm.tools.setStartText(TrimPart.VIDEO, "4")
        vm.tools.commitStart(TrimPart.VIDEO)
        s = vm.tools.state.value.trim[0]
        assertEquals("0:04.000", s.startText)
        assertEquals("No video re-encode: frames are only dropped at the start or cut at the end.", s.hint)
        vm.tools.setEndText(TrimPart.VIDEO, "nope")
        vm.tools.commitEnd(TrimPart.VIDEO)
        s = vm.tools.state.value.trim[0]
        assertEquals(ItemTools.TYPE_A_TIME, s.error)
        assertEquals("0:13.000", s.endText, "the field shows the end again")
        vm.tools.step(TrimPart.VIDEO, start = false, dir = -1)
        s = vm.tools.state.value.trim[0]
        assertEquals("0:12.967", s.endText)
        assertEquals(4000.0 / 13_000, s.startFraction)

        vm.tools.saveTrim(TrimPart.VIDEO)
        assertEquals("trim", api.calls.last())
        assertEquals(JsonObject(mapOf("videoStartMs" to JsonPrimitive(4000L), "videoEndMs" to JsonPrimitive(12967L))), api.bodies.last())
        assertEquals(ItemTools.TRIM_SAVED, vm.state.value.notice)
    }

    @Test
    fun previewPlaysTheSelectionThroughThePlayerWithTheRoomDuckedAndStopsAtItsEnd() {
        val scope = TestScope(StandardTestDispatcher())
        val api = FakeItems(video(ItemTrim(videoStartMs = 2000, videoEndMs = 9000, originalMs = 13_000)))
        val host = Host()
        val vm = vm(api, host, scope)
        scope.runCurrent()
        val p = host.player!!
        vm.tools.dragStart(TrimPart.VIDEO, 4000.0 / 13_000)
        vm.tools.preview(TrimPart.VIDEO, TrimPreview.WHOLE)
        scope.runCurrent()
        assertEquals(listOf("mediaUrls"), api.calls)
        val src = assertIs<MediaSource.Url>(p.source)
        assertEquals("https://tt.example/media/i1/v/3/mezz.mp4?sig=s", src.url)
        assertTrue(src.headers.isEmpty(), "signed: no headers")
        assertTrue(src.hasVideo)
        assertEquals(listOf("load", "seek:2000", "play"), p.log)
        assertEquals(0.5, p.lastGain, "the listener's volume")
        assertEquals(listOf(true), host.ducks, "the room is ducked while it plays")
        assertEquals(TrimPreview.WHOLE, vm.tools.state.value.trim[0].previewing)
        assertTrue(vm.tools.state.value.player!!.playing)

        p.positionMs = 5000.0
        scope.advanceTimeBy(150)
        assertEquals((2000.0 + 5000) / 13_000, vm.tools.state.value.trim[0].playheadFraction, "the playhead follows the player")
        assertEquals("0:05", vm.tools.state.value.player!!.positionText)
        p.positionMs = 7000.0
        scope.advanceTimeBy(150)
        assertFalse(p.playing, "stopped at the selection's end")
        assertNull(vm.tools.state.value.trim[0].previewing)
        assertEquals(listOf(true, false), host.ducks)

        // Preview end: the last 8 s from the start when shorter; Stop pauses at once
        vm.tools.preview(TrimPart.VIDEO, TrimPreview.END)
        scope.runCurrent()
        assertEquals("seek:2000", p.log[p.log.size - 2])
        assertEquals(TrimPreview.END, vm.tools.state.value.trim[0].previewing)
        vm.tools.preview(TrimPart.VIDEO, TrimPreview.END)
        assertFalse(p.playing)
        assertNull(vm.tools.state.value.trim[0].previewing)
        assertEquals(1, api.calls.count { it == "mediaUrls" }, "loaded once")

        // Set start / Set end take the player's position on the original's timeline
        p.positionMs = 1500.0
        vm.tools.setAtPlayhead(TrimPart.VIDEO, start = true)
        assertEquals("0:03.500", vm.tools.state.value.trim[0].startText)
        p.positionMs = 5250.0
        vm.tools.setAtPlayhead(TrimPart.VIDEO, start = false)
        assertEquals("0:07.250", vm.tools.state.value.trim[0].endText)

        // a selection the current version has none of
        vm.tools.dragEnd(TrimPart.VIDEO, 1.0)
        vm.tools.dragStart(TrimPart.VIDEO, 10_000.0 / 13_000)
        vm.tools.preview(TrimPart.VIDEO, TrimPreview.WHOLE)
        assertEquals(ItemTools.NO_PREVIEW, vm.tools.state.value.trim[0].error)

        vm.close()
        assertTrue("release" in p.log)
    }

    @Test
    fun anAudioItemHasTheAudioTrimAndCanRemoveIt() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(audio(ItemTrim(originalMs = 10_000, audioStartMs = 2000, audioEndMs = 7000)))
        val host = Host()
        val vm = vm(api, host, scope)
        val parts = vm.tools.state.value.trim
        assertEquals(listOf(TrimPart.AUDIO), parts.map { it.part })
        assertEquals("Trim audio", parts[0].title)
        assertEquals("0:02.000", parts[0].startText)
        assertEquals("Remove the trim", parts[0].extraLabel)
        assertFalse(vm.tools.state.value.player!!.video)
        vm.tools.preview(TrimPart.AUDIO, TrimPreview.WHOLE)
        val src = assertIs<MediaSource.Url>(host.player!!.source)
        assertTrue(src.url.contains("audio.m4a"))
        assertEquals("seek:0", host.player.log[1], "audio.m4a starts at the trim's start")
        vm.tools.removeAudioTrim()
        assertEquals(JsonObject(mapOf("audioStartMs" to JsonNull)), api.bodies.last())
    }

    @Test
    fun noTrimForOthersWhileAJobRunsOrWithoutAPlayerOnThePlatform() {
        val scope = TestScope(UnconfinedTestDispatcher())
        assertTrue(vm(FakeItems(video(you = ItemYou(inLibrary = true))), Host(), scope).tools.state.value.trim.isEmpty(), "not an editor")
        assertTrue(vm(FakeItems(video(trim = null)), Host(), scope).tools.state.value.trim.isEmpty(), "no original kept")
        val busy = FakeItems(video()).also { it.job = JobView("j", "trim", "running") }
        assertTrue(vm(busy, Host(), scope).tools.state.value.trim.isEmpty(), "a job runs")
        val noPlayer = vm(FakeItems(video()), Host(player = null), scope)
        assertNull(noPlayer.tools.state.value.player)
        assertEquals(2, noPlayer.tools.state.value.trim.size, "the trim works without a player")
        noPlayer.tools.setAtPlayhead(TrimPart.VIDEO, true)
        assertEquals(ItemTools.NO_PLAYER, noPlayer.tools.state.value.trim[0].error)
    }

    @Test
    fun undoAndDeleteRecord() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(video(you = editor.copy(canDeleteRecord = true)).copy(undo = ItemUndo(5)))
        val host = Host(canImportLinks = false)
        val vm = vm(api, host, scope)
        var s = vm.state.value
        assertEquals(listOf(ItemAction.REMOVE_FROM_LIBRARY, ItemAction.COPY_LINK, ItemAction.UNDO, ItemAction.DELETE_RECORD), s.actions)
        assertEquals("Undo the change from 14:32", s.labelOf(ItemAction.UNDO))
        vm.act(ItemAction.UNDO)
        s = vm.state.value
        assertEquals("Undone.", s.notice)
        assertFalse(ItemAction.UNDO in s.actions)
        vm.act(ItemAction.DELETE_RECORD)
        val q = assertIs<ItemQuestion.Confirm>(vm.state.value.question)
        assertEquals(ItemPageViewModel.DELETE_RECORD_QUESTION, q.text)
        assertTrue(q.danger)
        vm.cancelQuestion()
        assertFalse("deleteRecord" in api.calls)
        api.failNext = ApiException(409, "item_in_room", "It is in a room's queue.", ApiError("item_in_room", "It is in a room's queue."))
        vm.act(ItemAction.DELETE_RECORD)
        vm.confirm()
        assertEquals("It is in a room's queue.", vm.state.value.error, "the server's error as it comes")
        assertFalse(vm.state.value.deleted)
        vm.act(ItemAction.DELETE_RECORD)
        vm.confirm()
        s = vm.state.value
        assertTrue(s.deleted)
        assertEquals("Deleted.", s.notice)
        assertTrue(s.actions.isEmpty())
        assertNull(s.edit)
        assertTrue(vm.tools.state.value.trim.isEmpty())
        assertEquals(1, host.changes)
    }

    @Test
    fun findAMusicVideoSearchesAndLinksThePick() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(video(you = ItemYou(inLibrary = true)).copy(kind = "audio", mediaType = "audio"))
        api.candidates = listOf(
            VideoCandidate("AAAAAAAAAAA", "Firework (Official)", "KatyPerryVEVO", 234_000, "music_video", "https://i.ytimg.com/vi/AAAAAAAAAAA/mqdefault.jpg"),
            VideoCandidate("BBBBBBBBBBB", "Firework (Lyrics)"),
        )
        val vm = vm(api, Host(), scope)
        assertTrue(ItemAction.FIND_VIDEO in vm.state.value.actions)
        assertEquals("Find a music video…", ItemAction.FIND_VIDEO.label)
        vm.act(ItemAction.FIND_VIDEO)
        var d = assertNotNull(vm.tools.state.value.extras.videoSearch)
        assertEquals("Firework", d.songTitle)
        assertEquals("Pick one:", d.status)
        assertEquals(
            VideoCandidateRow(
                "AAAAAAAAAAA", "Firework (Official)", "KatyPerryVEVO · 3:54 · Music Video",
                "https://i.ytimg.com/vi/AAAAAAAAAAA/mqdefault.jpg", "https://www.youtube.com/watch?v=AAAAAAAAAAA",
            ),
            d.candidates[0],
        )
        assertEquals("https://i.ytimg.com/vi/BBBBBBBBBBB/hqdefault.jpg", d.candidates[1].thumbnailUrl)
        api.failNext = ApiException(400, "not_a_candidate", "x", ApiError("not_a_candidate", "x"))
        vm.tools.pickVideo("BBBBBBBBBBB")
        d = assertNotNull(vm.tools.state.value.extras.videoSearch)
        assertEquals("That video isn't available any more. Search again.", d.error)
        assertFalse(d.picking)
        vm.tools.pickVideo("AAAAAAAAAAA")
        assertNull(vm.tools.state.value.extras.videoSearch, "closed after the pick")
        assertEquals("Linked to Firework as Lyric Video.", vm.state.value.notice)

        // a linked video: no search; the server's limits as they come
        val linked = FakeItems(video(links = listOf(ItemLink("l1", "music_video", LinkedItem("v", "MV", status = "ready", mediaType = "music_video")))))
        assertFalse(ItemAction.FIND_VIDEO in vm(linked, Host(), scope).state.value.actions)
        assertFalse(ItemAction.FIND_VIDEO in vm(FakeItems(video()), Host(canImportLinks = false), scope).state.value.actions)
        val limited = FakeItems(video())
        limited.failNext = ApiException(429, "too_many_searches", "Too many", ApiError("too_many_searches", "Too many"))
        val lv = vm(limited, Host(), scope)
        lv.act(ItemAction.FIND_VIDEO)
        assertEquals("Too many searches in the past hour. Try again later.", lv.tools.state.value.extras.videoSearch!!.error)
        lv.tools.closeVideoSearch()
        assertNull(lv.tools.state.value.extras.videoSearch)
    }

    @Test
    fun theSongMenusFindAMusicVideoOpensThePageWithTheSearch() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(video())
        api.candidates = listOf(VideoCandidate("AAAAAAAAAAA", "MV"))
        val pages = ItemPages(api, scope, Host(), io.siggi.togethertunes.shared.ExtraApis(videoSearch = api))
        pages.findVideoNext("i1")
        val vm = assertNotNull(pages.page(Route.Item("i1")))
        assertEquals("Pick one:", vm.tools.state.value.extras.videoSearch?.status)
        vm.tools.closeVideoSearch()
        pages.page(Route.Item("i1"))
        assertNull(vm.tools.state.value.extras.videoSearch, "once only")
    }

    @Test
    fun lookUpDetailsPicksAnAlbumReviewsAndApplies() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(video(you = editor.copy(canLookUp = true)).copy(kind = "audio", mediaType = "audio", album = null, hasCover = false))
        api.lookups.add(LookupResult("albums", albums = listOf(AlbumCandidate("Teenage Dream", "Katy Perry", date = "2010-08-24", track = 4, trackTotal = 12))))
        api.lookups.add(
            LookupResult(
                "found", LookupDetails(title = "Firework", artist = "Katy Perry", album = "Teenage Dream", track = 4, trackTotal = 12, genre = "Pop"),
                lookupToken = "tok", namesOnly = true, cover = LookupCover("/api/items/i1/lookup/tok/cover", 1200, 1200),
            ),
        )
        val vm = vm(api, Host(), scope)
        assertNotNull(vm.tools.state.value.lookup)
        vm.tools.lookUp()
        var l = vm.tools.state.value.lookup!!
        assertEquals(ItemTools.WHICH_ALBUM, l.status)
        assertEquals(listOf(AlbumText("Teenage Dream", "Katy Perry · 2010 · track 4 of 12")), l.albums)
        vm.tools.pickAlbum(0)
        assertEquals(JsonObject(mapOf("album" to JsonPrimitive("Teenage Dream"), "albumArtist" to JsonPrimitive("Katy Perry"))), api.bodies.last())
        l = vm.tools.state.value.lookup!!
        assertTrue(l.namesOnly)
        assertEquals(listOf(ReviewField.TITLE, ReviewField.ARTISTS, ReviewField.ALBUM, ReviewField.TRACK, ReviewField.GENRE), l.review!!.map { it.field })
        assertEquals(setOf(ReviewField.ALBUM, ReviewField.TRACK, ReviewField.GENRE), l.checked, "checked where the item has nothing")
        val cover = assertNotNull(l.cover)
        assertEquals("https://tt.example/api/items/i1/lookup/tok/cover", cover.foundUrl)
        assertEquals("Found · 1200 × 1200", cover.caption)
        assertNull(cover.currentUrl)
        assertTrue(cover.checked, "no cover now: checked")
        vm.tools.setReviewChecked(ReviewField.GENRE, false)
        vm.tools.setCoverChecked(true)
        vm.tools.applyLookup()
        val patch = api.bodies.last()
        assertEquals(setOf("album", "track", "trackTotal", "lookupToken"), patch.keys)
        assertEquals(listOf("cover:tok"), api.calls.takeLast(1))
        assertEquals(ItemTools.APPLIED_COVER, vm.state.value.notice)
        assertNull(vm.tools.state.value.lookup!!.review, "the review goes after Apply")

        // nothing found, nothing checked, and the server's refusals
        api.lookups.add(LookupResult("none", notice = "Some catalogues couldn't be searched right now; try again later."))
        vm.tools.lookUp()
        l = vm.tools.state.value.lookup!!
        assertEquals("No details found.", l.status)
        assertEquals("Some catalogues couldn't be searched right now; try again later.", l.notice)
        api.lookups.add(LookupResult("found", LookupDetails(), lookupToken = "t2"))
        vm.tools.lookUp()
        assertEquals(ItemTools.NOTHING_MORE, vm.tools.state.value.lookup!!.status)
        vm.tools.applyLookup()
        assertEquals(ItemTools.NOTHING_CHECKED, vm.tools.state.value.lookup!!.error)
        vm.tools.cancelLookup()
        api.failNext = ApiException(429, "too_many_lookups", "Too many lookups; try again later.", ApiError("too_many_lookups", "Too many lookups; try again later."))
        vm.tools.lookUp()
        assertEquals("Too many lookups; try again later.", vm.tools.state.value.lookup!!.error)
        assertNull(vm(FakeItems(video()), Host(), scope).tools.state.value.lookup, "only with you.canLookUp")
    }

    @Test
    fun replaceArtworkChecksThenSends() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(video())
        val vm = vm(api, Host(), scope)
        assertNotNull(vm.tools.state.value.artwork)
        assertFalse(vm.tools.checkArtwork("image/gif", 10))
        assertEquals("Pick a JPEG, PNG or WebP image.", vm.tools.state.value.artwork!!.error)
        assertFalse(vm.tools.checkArtwork("image/png", ARTWORK_MAX_BYTES + 1))
        assertEquals("The image is larger than 20 MB.", vm.tools.state.value.artwork!!.error)
        vm.tools.replaceArtwork(ByteArray(5), "image/png")
        assertEquals("upload:5:image/png", api.calls.last())
        assertEquals(ItemTools.ARTWORK_REPLACED, vm.state.value.notice)
        assertNull(vm.tools.state.value.artwork!!.error)
        api.failNext = ApiException(400, "invalid_image", "The image couldn't be read.", ApiError("invalid_image", "The image couldn't be read."))
        vm.tools.replaceArtwork(ByteArray(5), "")
        assertEquals("The image couldn't be read.", vm.tools.state.value.artwork!!.error)
        assertNull(vm(FakeItems(video(you = ItemYou(inLibrary = true))), Host(), scope).tools.state.value.artwork, "editors only")
    }

    @Test
    fun linkedMediaAreListedAndEditedAndSavedWithTheDetails() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val mvTarget = LinkedItem("v1", "Firework (MV)", "Katy Perry", status = "purged", mediaType = "music_video")
        val api = FakeItems(
            audio().copy(
                links = listOf(
                    ItemLink("l1", "music_video", mvTarget),
                    ItemLink("l2", "external", url = "https://www.shop.example/x"),
                ),
            ),
        )
        api.library = listOf(LinkedItem("i1", "Firework", status = "ready", mediaType = "audio"), LinkedItem("v2", "Firework (Lyrics)", status = "ready", mediaType = "music_video"))
        val vm = vm(api, Host(), scope)
        val rows = vm.tools.state.value.links
        assertEquals(LinkRow("Music Video", "Firework (MV)", "Katy Perry", expired = true, route = Route.Item("v1")), rows[0])
        assertEquals(LinkRow("External link", "shop.example", url = "https://www.shop.example/x"), rows[1])
        val ed = assertNotNull(vm.tools.state.value.linkEditor)
        assertEquals(rows, ed.links)

        vm.tools.setLinkType(LinkType.LYRIC_VIDEO)
        vm.tools.setLinkQuery("fire")
        assertEquals("search:fire", api.calls.last())
        assertEquals(listOf("v2"), vm.tools.state.value.linkEditor!!.results!!.map { it.id }, "the item itself left out")
        vm.tools.addLinkItem(api.library[1])
        var e = vm.tools.state.value.linkEditor!!
        assertEquals(listOf("Music Video", "External link", "Lyric Video"), e.links.map { it.name })
        assertEquals("", e.query)
        vm.tools.addLinkItem(api.library[1].copy())
        assertEquals("This item is already linked.", vm.tools.state.value.linkEditor!!.error)
        vm.tools.setLinkType(LinkType.EXTERNAL)
        vm.tools.setLinkUrl("shop.example")
        vm.tools.addExternalLink()
        assertEquals("Enter a link starting with http:// or https://.", vm.tools.state.value.linkEditor!!.error)
        vm.tools.setLinkUrl("https://story.example/")
        vm.tools.setLinkLabel(" The  story ")
        vm.tools.addExternalLink()
        e = vm.tools.state.value.linkEditor!!
        assertNull(e.error)
        assertEquals("", e.url)
        assertEquals("The  story", e.links.last().text)
        vm.tools.moveLinkAt(3, -1)
        vm.tools.removeLinkAt(0)
        assertEquals(listOf("External link", "External link 2", "Lyric Video"), vm.tools.state.value.linkEditor!!.links.map { it.name })

        vm.save()
        assertEquals(listOf("patch", "links"), api.calls.filter { it == "patch" || it == "links" })
        val links = api.bodies.last()["links"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("external", "external", "lyric_video"), links.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("The story", links[1]["label"]!!.jsonPrimitive.content)
        assertEquals("Saved.", vm.state.value.notice)

        // unchanged: only the details; a refused list: the reason
        api.calls.clear()
        vm.save()
        assertEquals(listOf("patch"), api.calls, "the list is sent only when it changed")
        vm.tools.removeLinkAt(0)
        api.failNext = null
        val refusing = object : ItemApi by api {
            override suspend fun setLinks(id: String, body: JsonObject): ItemDetails =
                throw ApiException(400, "invalid_link", "bad", ApiError("invalid_link", "bad", reason = "duplicate"))
        }
        val vm3 = ItemPageViewModel("i1", refusing, scope, Host(), pollMs = 0, canShare = false).also { it.start() }
        vm3.tools.removeLinkAt(0)
        vm3.save()
        assertEquals("The same item or link is in the list twice.", vm3.state.value.edit!!.error)
        assertEquals("The same item or link is in the list twice.", vm3.tools.state.value.linkEditor!!.error)
        assertEquals(ItemTools.DETAILS_SAVED, vm3.state.value.notice)
        assertNull(vm(FakeItems(audio(you = ItemYou(inLibrary = true))), Host(), scope).tools.state.value.linkEditor, "editors only")
    }

    @Test
    fun undoTimes() {
        val zone = kotlinx.datetime.TimeZone.UTC
        val day = 1_764_000_000_000L // 2025-11-24T16:00Z
        assertEquals("16:00", changeTimeText(day, day + 3_600_000, zone))
        assertEquals("Nov 24 16:00", changeTimeText(day, day + 2 * 86_400_000, zone))
    }
}
