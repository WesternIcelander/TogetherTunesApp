package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemPin
import io.siggi.togethertunes.shared.api.model.ItemYou
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.StillImage
import io.siggi.togethertunes.shared.asStoreBuild
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.nav.Route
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
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The item page on a fake server: details, polling, the actions by `you.*`, the playlists and Edit details. */
@OptIn(ExperimentalCoroutinesApi::class)
class ItemPageViewModelTest {
    private class FakeItems(var item: ItemDetails, var job: JobView? = null) : ItemApi {
        val calls = mutableListOf<String>()
        var holding = listOf<Playlist>()
        var itemError: ApiException? = null
        var failNext: ApiException? = null
        var patched: JsonObject? = null
        var itemGets = 0

        private fun fail(name: String) {
            calls += name
            failNext?.let { failNext = null; throw it }
        }

        override suspend fun item(id: String): ItemDetails {
            itemGets++
            itemError?.let { throw it }
            return item
        }

        override suspend fun job(id: String): JobView? = job

        override suspend fun update(id: String, body: JsonObject): ItemDetails {
            fail("patch")
            patched = body
            item = item.copy(title = (body["title"] as JsonPrimitive).content)
            return item
        }

        override suspend fun retry(id: String) = fail("retry")

        override suspend fun setPinned(id: String, pinned: Boolean): ItemDetails {
            fail(if (pinned) "pin" else "unpin")
            item = item.copy(pinned = if (pinned) ItemPin(9) else null)
            return item
        }

        override suspend fun purge(id: String) = fail("purge")

        override suspend fun addToLibrary(id: String, mediaType: String?, show: ShowInfo?) {
            fail("add:" + (mediaType ?: "-") + (show?.let { ":" + it.name } ?: ""))
            item = item.copy(you = item.you.copy(inLibrary = true))
        }

        override suspend fun removeFromLibrary(id: String) {
            fail("remove")
            item = item.copy(you = item.you.copy(inLibrary = false))
        }

        override suspend fun playlistsHolding(id: String): List<Playlist> {
            calls += "holding"
            return holding
        }

        override suspend fun addToPlaylist(playlistId: String, itemId: String, mediaType: String?, show: ShowInfo?) {
            fail("playlist:$playlistId:" + (mediaType ?: "-"))
        }

        override fun absoluteUrl(path: String): String = "https://tt.example$path"
    }

    private class Host(override var playlists: List<Playlist> = emptyList()) : ItemHost {
        var changes = 0
        override fun libraryChanged() {
            changes++
        }
    }

    private fun item(
        status: String = "ready",
        kind: String = "audio",
        source: String = "upload",
        you: ItemYou = ItemYou(),
        mediaType: String = if (kind == "audio") "audio" else "music_video",
    ) = ItemDetails(
        id = "i1", kind = kind, title = "Firework", artist = "Katy Perry", album = "Teenage Dream", durationMs = 227_000,
        source = source, youtubeId = if (source == "youtube") "abc" else null, status = status, mediaType = mediaType,
        addedAt = 1000, mediaVersion = 3, hasCover = status == "ready", you = you, track = 4, trackTotal = 12,
    )

    private fun job(state: String, kind: String = "youtube", log: String? = null) =
        JobView("j", kind, state, progress = 0.5, attempts = 1, createdAt = 100, startedAt = 200, log = log, step = "download", stepProgress = 0.45)

    private val host = Host(listOf(Playlist("likes", "Liked Songs", builtin = "likes"), Playlist("p1", "Road trip")))

    private fun vm(api: FakeItems, scope: TestScope) =
        ItemPageViewModel("i1", api, scope, host, timeText = { "T$it" }, pollMs = 2000, canShare = false).also { it.start() }

    @Test
    fun theDetailsCoverAndFieldsShowAndTheSourceIsNeverNamed() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item(source = "youtube", you = ItemYou(inLibrary = true)))
        api.holding = listOf(Playlist("p1", "Road trip"), Playlist("likes", "Liked Songs", builtin = "likes"))
        val s = vm(api, scope).state.value
        assertEquals(ItemLoad.READY, s.load)
        assertEquals("Firework", s.title)
        assertEquals("Katy Perry", s.artist)
        assertNull(s.badge)
        assertEquals("https://tt.example/media/i1/v/3/cover.jpg", s.coverUrl)
        assertEquals(
            listOf("Album" to "Teenage Dream", "Track" to "4 of 12", "Length" to "3:47", "Kind" to "Audio", "Source" to "From a link", "Added" to "T1000"),
            s.fields.map { it.label to it.value },
        )
        assertEquals("https://www.youtube.com/watch?v=abc", s.sourceUrl)
        assertEquals(listOf(ItemAction.REMOVE_FROM_LIBRARY, ItemAction.COPY_LINK), s.actions)
        assertEquals(listOf(ItemPlaylist("p1", "Road trip", Route.Playlist("p1")), ItemPlaylist("likes", "Liked Songs", Route.Liked)), s.inPlaylists)
        assertTrue(s.canAddToPlaylist)
        assertEquals(listOf("Liked Songs", "Road trip"), s.addPlaylists.map { it.name })
        assertNull(s.edit, "no Edit details without canEdit")
        assertNull(s.processing, "a finished job without a log isn't shown")
    }

    @Test
    fun theProcessingStatusIsPolledWhileIngestRunsAndMovesToTheBottomAfter() {
        val scope = TestScope(StandardTestDispatcher())
        val api = FakeItems(item(status = "pending", source = "youtube"), job("running"))
        val vm = vm(api, scope)
        scope.runCurrent()
        var s = vm.state.value
        assertEquals("Downloading 45 %", s.badge)
        val p = assertNotNull(s.processing)
        assertEquals("Download: running, 50%", p.summary)
        assertEquals(0.5, p.progress)
        assertTrue(p.first, "first while the job runs")
        assertEquals("Queued T100 · started T200", p.times)
        assertNull(s.coverUrl)
        assertEquals(1, api.itemGets)
        scope.advanceTimeBy(2001)
        assertEquals(2, api.itemGets, "polled again after 2 s")
        api.item = item(status = "failed", source = "youtube", you = ItemYou(canRetry = true)).copy(error = "Video unavailable")
        api.job = job("failed", log = "the log")
        scope.advanceTimeBy(2001)
        s = vm.state.value
        assertEquals("Failed", s.badge)
        assertEquals(listOf("Ingest failed: Video unavailable"), s.warnings)
        val done = assertNotNull(s.processing)
        assertFalse(done.first, "at the bottom once nothing runs")
        assertNull(done.progress)
        assertEquals("the log", done.log)
        assertTrue(done.logOpen, "open for a failed item")
        vm.setLogOpen(false)
        assertFalse(vm.state.value.processing!!.logOpen)
        assertTrue(ItemAction.RETRY in s.actions)
        assertTrue(ItemAction.ADD_TO_LIBRARY in s.actions, "a failed fetched item can be added")
        val gets = api.itemGets
        scope.advanceTimeBy(10_000)
        assertEquals(gets, api.itemGets, "the polling stopped")
        vm.act(ItemAction.RETRY)
        scope.runCurrent()
        assertEquals("Fetching it again.", vm.state.value.notice)
        assertEquals(gets + 1, api.itemGets, "loaded again after Retry")
        vm.close()
    }

    @Test
    fun aStoreBuildShowsNothingOfTheSourceAndNeverFetchesTheLinkAgain() = asStoreBuild {
        val scope = TestScope(UnconfinedTestDispatcher())
        val linksHost = object : ItemHost {
            override val playlists: List<Playlist> = emptyList()
            override fun libraryChanged() = Unit
            override val canImportLinks: Boolean get() = true
        }
        fun page(i: ItemDetails) = ItemPageViewModel("i1", FakeItems(i), scope, linksHost, timeText = { "T$it" }, pollMs = 2000, canShare = false)
            .also { it.start() }.state.value

        // A ready item fetched from a link: no Source line, no Open in browser, no Find a music video.
        var s = page(item(source = "youtube", you = ItemYou(inLibrary = true)))
        assertEquals(listOf("Album", "Track", "Length", "Kind", "Added"), s.fields.map { it.label })
        assertNull(s.sourceUrl)
        assertEquals(listOf(ItemAction.REMOVE_FROM_LIBRARY, ItemAction.COPY_LINK), s.actions)
        assertEquals("", ItemAction.FIND_VIDEO.label)
        assertEquals("", ItemAction.FETCH_AND_ADD.label)
        // An upload's has no Source line either.
        assertEquals(listOf("Album", "Track", "Length", "Kind", "Added"), page(item()).fields.map { it.label })
        // Expired: "Media expired." and no Fetch again (adding it would fetch the link).
        s = page(item(source = "youtube", status = "purged", you = ItemYou(canPurge = true)))
        assertEquals(listOf(ItemPageViewModel.EXPIRED), s.notes)
        assertEquals(listOf(ItemAction.COPY_LINK), s.actions)
        // Failed: no Retry and no Add to my library (both fetch the link again).
        s = page(item(source = "youtube", status = "failed", you = ItemYou(canRetry = true)))
        assertEquals(listOf(ItemAction.COPY_LINK), s.actions)
        // An expired upload is as before.
        s = page(item(status = "purged"))
        assertEquals(listOf(ItemPageViewModel.EXPIRED_UPLOAD), s.notes)
        assertEquals(listOf(ItemAction.ADD_TO_LIBRARY, ItemAction.COPY_LINK), s.actions)
    }

    @Test
    fun pinPurgeAndTheNotesFollowYou() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item(you = ItemYou(canPin = true, canPurge = true)))
        val vm = vm(api, scope)
        assertEquals(listOf(ItemAction.ADD_TO_LIBRARY, ItemAction.COPY_LINK, ItemAction.PIN, ItemAction.PURGE), vm.state.value.actions)
        vm.act(ItemAction.PIN)
        assertEquals(listOf("pin"), api.calls)
        assertEquals("Pinned: its media is never deleted automatically.", vm.state.value.notice)
        assertEquals("T9 (its media is never deleted automatically)", vm.state.value.fields.first { it.label == "Pinned" }.value)
        assertTrue(ItemAction.UNPIN in vm.state.value.actions)
        vm.act(ItemAction.PURGE)
        val q = assertIs<ItemQuestion.Confirm>(vm.state.value.question)
        assertEquals(ItemPageViewModel.PURGE_QUESTION, q.text)
        assertEquals("Delete", q.okLabel)
        assertTrue(q.danger)
        vm.cancelQuestion()
        assertNull(vm.state.value.question)
        assertEquals(listOf("pin"), api.calls, "Cancel purges nothing")
        vm.act(ItemAction.PURGE)
        api.item = item(status = "purged", you = ItemYou(canPurge = true))
        vm.confirm()
        assertEquals(listOf("pin", "purge"), api.calls)
        val s = vm.state.value
        assertEquals("Purged.", s.notice)
        assertEquals("Media expired", s.badge)
        assertFalse(ItemAction.PURGE in s.actions)
        assertEquals(listOf(ItemPageViewModel.EXPIRED_UPLOAD), s.notes)
        assertFalse(s.notes.any { "YouTube" in it })
        assertEquals("https://tt.example/items/i1", vm.act(ItemAction.COPY_LINK))
        vm.copied(true)
        assertEquals("Link copied.", vm.state.value.notice)
    }

    @Test
    fun shareShowsBesideCopyLinkWhereTheSystemHasAShareSheet() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item())
        val vm = ItemPageViewModel("i1", api, scope, host, timeText = { "T$it" }, pollMs = 2000, canShare = true).also { it.start() }
        assertEquals(listOf(ItemAction.ADD_TO_LIBRARY, ItemAction.COPY_LINK, ItemAction.SHARE), vm.state.value.actions)
        assertEquals("Share…", vm.state.value.labelOf(ItemAction.SHARE))
        assertEquals("https://tt.example/items/i1", vm.act(ItemAction.SHARE))
        assertEquals(emptyList(), api.calls)
        vm.close()
    }

    @Test
    fun removingAsksWhenThePlaylistsHoldItAndAddingAsksForATypeWhenNeeded() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item(you = ItemYou(inLibrary = true)))
        api.holding = listOf(Playlist("p1", "Road trip"))
        val vm = vm(api, scope)
        vm.act(ItemAction.REMOVE_FROM_LIBRARY)
        val q = assertIs<ItemQuestion.Confirm>(vm.state.value.question)
        assertEquals("This also removes it from \"Road trip\". Remove it from your library?", q.text)
        assertEquals("Remove", q.okLabel)
        vm.confirm()
        assertTrue("remove" in api.calls)
        assertEquals("Removed from your library.", vm.state.value.notice)
        assertNull(vm.state.value.inPlaylists)
        assertEquals(listOf(ItemAction.ADD_TO_LIBRARY, ItemAction.COPY_LINK), vm.state.value.actions)
        assertEquals(1, host.changes)

        // An uncategorized video asks for its type, then goes in with it.
        api.item = item(kind = "video", mediaType = "uncategorized")
        api.failNext = ApiException.of(
            409,
            ApiError("needs_classification", "Choose", itemId = "i1", suggested = ClassificationSuggestion("movie")),
            null,
        )
        vm.act(ItemAction.ADD_TO_LIBRARY)
        val c = assertIs<ItemQuestion.Classify>(vm.state.value.question)
        assertEquals("Firework: what kind of video is this? It needs a type before it goes into a library.", c.text)
        assertEquals("movie", c.fields.mediaType, "the suggestion is preselected")
        vm.setClassifyType("show")
        vm.submitClassify()
        assertEquals(SHOW_NEEDS_NAME, (vm.state.value.question as ItemQuestion.Classify).error)
        vm.setClassifyShowName("The Show")
        vm.setClassifyEpisode("2")
        vm.submitClassify()
        assertNull(vm.state.value.question)
        assertTrue("add:show:The Show" in api.calls)
        assertEquals("Added to your library.", vm.state.value.notice)

        // Add to playlist.
        vm.addToPlaylist(Playlist("p1", "Road trip"))
        assertTrue("playlist:p1:-" in api.calls)
        assertEquals("Added to Road trip (and your library).", vm.state.value.notice)
        api.failNext = ApiException.of(409, ApiError("playlist_full", "The playlist is full."), null)
        vm.addToPlaylist(Playlist("p1", "Road trip"))
        assertEquals("The playlist is full.", vm.state.value.error)
    }

    @Test
    fun editDetailsIsOpenByDefaultChecksTheFieldsAndSaves() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item(kind = "video", you = ItemYou(canEdit = true, inLibrary = true)))
        val vm = vm(api, scope)
        val e = assertNotNull(vm.state.value.edit)
        assertTrue(e.open)
        assertEquals("Firework", e.title)
        assertEquals(listOf("Katy Perry"), e.artists)
        assertEquals("4", e.input.track)
        assertEquals(MEDIA_TYPES, e.mediaTypes)
        assertEquals("music_video", e.mediaType)
        vm.setEditOpen(false)
        assertFalse(vm.state.value.edit!!.open)
        vm.setEditOpen(true)

        vm.setInput { it.copy(track = "0", isrc = "x") }
        vm.save()
        var s = vm.state.value.edit!!
        assertEquals("Check the fields marked above.", s.error)
        assertEquals(setOf(DetailField.TRACK, DetailField.ISRC), s.fieldErrors.keys)
        assertFalse("patch" in api.calls, "nothing sent")

        vm.setInput { it.copy(track = "4", isrc = "") }
        vm.setMediaType("show")
        vm.save()
        assertEquals(SHOW_NEEDS_NAME, vm.state.value.edit!!.error)

        vm.setShowName("The Show")
        vm.setSeason("1")
        vm.setEpisode("3")
        vm.setTitle("Firework (Live)")
        vm.addArtist()
        vm.setArtist(1, "Guest")
        vm.save()
        val body = assertNotNull(api.patched)
        assertEquals(JsonPrimitive("Firework (Live)"), body["title"])
        assertEquals(JsonPrimitive("Teenage Dream"), body["album"])
        assertEquals(JsonArray(listOf(JsonPrimitive("Katy Perry"), JsonPrimitive("Guest"))), body["artists"])
        assertEquals(JsonPrimitive(4), body["track"])
        assertEquals(JsonNull, body["isrc"])
        assertEquals(JsonPrimitive("show"), body["mediaType"])
        assertEquals(JsonPrimitive("The Show"), body["show"]!!.jsonObject["name"])
        assertEquals(JsonPrimitive(1), body["show"]!!.jsonObject["season"])
        assertEquals("Saved.", vm.state.value.notice)
        s = vm.state.value.edit!!
        assertEquals("Firework (Live)", s.title)
        assertFalse(s.saving)

        // A server refusal about a field shows beside it.
        api.failNext = ApiException.of(400, ApiError("invalid_track_total", "The track total is invalid."), null)
        vm.save()
        s = vm.state.value.edit!!
        assertEquals("The track total is invalid.", s.fieldErrors[DetailField.TRACK_TOTAL])
        assertEquals("The track total is invalid.", s.error)
    }

    @Test
    fun anAudioItemHasNoMediaTypeFieldsUnlessItsVideoIsKept() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item(you = ItemYou(canEdit = true)))
        assertFalse(vm(api, scope).state.value.edit!!.hasMediaType)
        val still = FakeItems(item(you = ItemYou(canEdit = true)).copy(stillImage = StillImage(5000)))
        val s = vm(still, scope).state.value
        assertEquals(6, s.edit!!.mediaTypes.size)
        assertTrue(s.warnings.single().contains("T5000"))
    }

    @Test
    fun typingIsKeptWhilePollingButANewVersionResetsTheForm() {
        val scope = TestScope(StandardTestDispatcher())
        val api = FakeItems(item(you = ItemYou(canEdit = true)), job("running", kind = "trim"))
        val vm = vm(api, scope)
        scope.runCurrent()
        vm.setTitle("Typed")
        scope.advanceTimeBy(2001)
        assertEquals("Typed", vm.state.value.edit!!.title, "kept while polling")
        api.item = api.item.copy(mediaVersion = 4)
        api.job = job("done", kind = "trim")
        scope.advanceTimeBy(2001)
        assertEquals("Firework", vm.state.value.edit!!.title, "the new version's values")
        vm.close()
    }

    @Test
    fun aMissingItemIsNotFoundAndAFailureOffersTryAgain() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item())
        api.itemError = ApiException.of(404, ApiError("item_not_found", "Not found."), null)
        assertEquals(ItemLoad.NOT_FOUND, vm(api, scope).state.value.load)
        api.itemError = ApiException.of(500, ApiError("internal", "Boom."), null)
        val vm = vm(api, scope)
        assertEquals(ItemLoad.FAILED, vm.state.value.load)
        assertEquals("Couldn't load this item: Boom.", vm.state.value.failure)
        api.itemError = null
        vm.retryLoad()
        assertEquals(ItemLoad.READY, vm.state.value.load)
    }

    @Test
    fun itemPagesKeepThePageShownAndCloseTheOldOne() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val api = FakeItems(item())
        val pages = ItemPages(api, scope, host)
        assertNull(pages.page(Route.Songs))
        val a = pages.page(Route.Item("i1"))!!
        assertTrue(a === pages.page(Route.Item("i1")))
        assertEquals("Firework", pages.loadedTitle(Route.Item("i1")))
        val b = pages.page(Route.Item("i2"))!!
        assertFalse(a === b)
        pages.close()
    }
}
