package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.YoutubeImportEvent
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.SuggestedShow
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import io.siggi.togethertunes.shared.api.model.YoutubeImportResult
import io.siggi.togethertunes.shared.library.LinkImportApi
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Add from link on a fake import: the request, the lookup stages, the classify question, errors and Cancel. */
@OptIn(ExperimentalCoroutinesApi::class)
class AddFromLinkViewModelTest {
    /** Each import reads its events from a channel the test feeds; closing it with an exception fails the import. */
    private class FakeImport : LinkImportApi {
        val requests = mutableListOf<YoutubeImportRequest>()
        var events = Channel<YoutubeImportEvent>(Channel.UNLIMITED)

        override fun importLink(request: YoutubeImportRequest): Flow<YoutubeImportEvent> {
            requests += request
            val ch = events
            return flow {
                for (e in ch) {
                    emit(e)
                    if (e is YoutubeImportEvent.Result) return@flow
                }
            }
        }

        fun result(status: String = "ready", cached: Boolean = true) {
            events.trySend(YoutubeImportEvent.Result(YoutubeImportResult("i1", cached, status)))
        }

        fun fail(e: ApiException) {
            events.close(e)
            events = Channel(Channel.UNLIMITED)
        }
    }

    private val api = FakeImport()
    private val added = mutableListOf<Pair<AddLinkOptions, String>>()
    private var now = 0.0

    private fun vm(scope: TestScope, tickMs: Long = 0) =
        AddFromLinkViewModel(api, scope, onAdded = { o, text, _ -> added += o to text }, nowMs = { now }, tickMs = tickMs)

    private fun needsClassification(suggested: ClassificationSuggestion? = null) =
        ApiException.of(409, ApiError("needs_classification", "Choose a type", itemId = "i1", suggested = suggested), null)

    @Test
    fun theDialogNeverNamesAServiceAndAddsToTheLibrary() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        assertFalse(vm.state.value.open)
        vm.open()
        val s = vm.state.value
        assertTrue(s.open)
        assertEquals("Enter a link:", s.prompt)
        assertEquals("A link to a song or video.", AddFromLinkViewModel.HINT)
        assertFalse(s.canSubmit)
        vm.submit()
        assertTrue(api.requests.isEmpty(), "an empty link does nothing")
        vm.setUrl("  https://example.com/watch?v=abc  ")
        assertTrue(vm.state.value.canSubmit)
        vm.submit()
        assertEquals(listOf(YoutubeImportRequest("https://example.com/watch?v=abc", addToLibrary = true)), api.requests)
        assertTrue(vm.state.value.busy)
        assertEquals("Looking up the link…", vm.state.value.status)
        assertFalse(vm.state.value.canSubmit)
        api.result(status = "ready")
        assertFalse(vm.state.value.open, "the dialog closes after the add")
        assertEquals(listOf(AddLinkOptions() to "Added."), added)
    }

    @Test
    fun aPlaylistGetsItAtThePositionAndANewVideoIsBeingFetched() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        val options = AddLinkOptions(playlistId = "p1", beforeEntryId = "e2", url = "https://example.com/v")
        vm.open(options)
        assertEquals("https://example.com/v", vm.state.value.url, "a link to start with")
        vm.submit()
        assertEquals(YoutubeImportRequest("https://example.com/v", addToLibrary = true, playlistId = "p1", beforeEntryId = "e2"), api.requests.single())
        api.result(status = "pending", cached = false)
        assertEquals(listOf(options to "Added; it is being fetched and will be ready shortly."), added)
        // beforeEntryId only goes with a playlist
        vm.open(AddLinkOptions(beforeEntryId = "e2", url = "https://example.com/w"))
        vm.submit()
        assertEquals(YoutubeImportRequest("https://example.com/w", addToLibrary = true), api.requests.last())
    }

    @Test
    fun theLookupShowsTheServersStagesWithTheSecondsSoFar() {
        val scope = TestScope(StandardTestDispatcher())
        val vm = vm(scope, tickMs = 1000)
        vm.open(AddLinkOptions(url = "https://example.com/new"))
        vm.submit()
        scope.runCurrent()
        assertEquals("Looking up the link…", vm.state.value.status)
        now = 1000.0
        scope.advanceTimeBy(1001)
        assertEquals("Looking up the video… 1 s", vm.state.value.status)
        now = 1500.0
        api.events.trySend(YoutubeImportEvent.Progress("page", "Reading the video page…"))
        scope.runCurrent()
        assertEquals("Reading the video page… 1 s", vm.state.value.status)
        now = 2000.0
        scope.advanceTimeBy(1000)
        assertEquals("Reading the video page… 2 s", vm.state.value.status)
        now = 6400.0
        scope.advanceTimeBy(1000)
        assertEquals("Reading the video page… 6 s", vm.state.value.status)
        api.result(status = "processing", cached = false)
        scope.runCurrent()
        assertFalse(vm.state.value.open)
        assertEquals("Added; it is being fetched and will be ready shortly.", added.single().second)
        scope.advanceTimeBy(5000)
        assertFalse(vm.state.value.open, "the seconds stop with the import")
    }

    @Test
    fun anUncategorizedVideoAsksForItsTypeAndIsSentAgainWithTheAnswer() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        vm.open(AddLinkOptions(playlistId = "p1"))
        vm.setUrl("https://example.com/v")
        vm.submit()
        api.fail(needsClassification(ClassificationSuggestion("show", SuggestedShow("The Show", 2, 3))))
        val c = assertNotNull(vm.state.value.classify)
        assertEquals("https://example.com/v: what kind of video is this? It needs a type before it goes into a library.", c.question)
        assertEquals(listOf("music_video", "movie", "show", "video", "audio"), c.types.map { it.type })
        assertEquals("Show episode", c.types.first { it.type == "show" }.label)
        assertEquals(ClassifyFields("show", "The Show", "2", "3"), c.fields, "the suggestion is preselected")
        assertTrue(c.showFieldsShown)
        assertTrue(c.allowLeave)
        assertTrue(vm.state.value.busy, "Add stays disabled while the question is open")
        assertNull(vm.state.value.status)

        vm.setClassifyShowName("")
        vm.submitClassify()
        assertEquals("A show episode needs the show's name.", vm.state.value.classify?.error)
        assertEquals(1, api.requests.size, "nothing is sent with a problem")
        vm.setClassifyType("movie")
        assertFalse(vm.state.value.classify!!.showFieldsShown)
        vm.submitClassify()
        assertNull(vm.state.value.classify)
        assertEquals(
            YoutubeImportRequest("https://example.com/v", addToLibrary = true, mediaType = "movie", playlistId = "p1"),
            api.requests.last(),
        )
        api.result()
        assertEquals("Added.", added.single().second)
    }

    @Test
    fun aShowAnswerCarriesItsDetailsAndLeaveUncategorizedSendsThatChoice() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        vm.open(AddLinkOptions(url = "https://example.com/v"))
        vm.submit()
        api.fail(needsClassification())
        assertEquals(ClassifyFields(), vm.state.value.classify?.fields, "no suggestion: Choose…")
        vm.submitClassify()
        assertEquals("Choose what kind of video this is.", vm.state.value.classify?.error)
        vm.setClassifyType("show")
        vm.setClassifyShowName("Show")
        vm.setClassifySeason("")
        vm.setClassifyEpisode("7")
        vm.submitClassify()
        assertEquals(ShowInfo("Show", null, 7), api.requests.last().show)
        assertEquals("show", api.requests.last().mediaType)
        api.result()

        vm.open(AddLinkOptions(url = "https://example.com/u"))
        vm.submit()
        api.fail(needsClassification())
        vm.leaveUncategorized()
        assertEquals(YoutubeImportRequest("https://example.com/u", addToLibrary = true, mediaType = "uncategorized"), api.requests.last())
        api.result(status = "pending")
        assertEquals(2, added.size)
    }

    @Test
    fun cancellingTheQuestionAddsNothingAndKeepsTheDialog() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        vm.open(AddLinkOptions(url = "https://example.com/v"))
        vm.submit()
        api.fail(needsClassification())
        vm.cancelClassify()
        val s = vm.state.value
        assertTrue(s.open)
        assertNull(s.classify)
        assertFalse(s.busy)
        assertNull(s.status)
        assertNull(s.error)
        assertTrue(s.canSubmit, "Add can be pressed again")
        assertEquals(1, api.requests.size)
        assertTrue(added.isEmpty())
    }

    @Test
    fun aSecondClassifyQuestionAndOtherErrorsShowTheServersMessage() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        vm.open(AddLinkOptions(url = "https://example.com/v"))
        vm.submit()
        api.fail(needsClassification())
        vm.setClassifyType("video")
        vm.submitClassify()
        api.fail(needsClassification())
        assertNull(vm.state.value.classify, "asked once only")
        assertEquals("Choose a type", vm.state.value.error)
        assertFalse(vm.state.value.busy)

        vm.submit()
        assertNull(vm.state.value.error, "a new try clears the error")
        api.fail(ApiException.of(400, ApiError("invalid_youtube_url", "Not a link this server can add"), null))
        assertEquals("Not a link this server can add", vm.state.value.error)
        assertNull(vm.state.value.status)
        assertTrue(vm.state.value.open)
        assertTrue(added.isEmpty())
    }

    @Test
    fun presetsForADroppedLinkTypeAndShowFields() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        vm.open(AddLinkOptions(url = "https://example.com/m", targetName = "Movies", mediaType = "movie"))
        assertEquals("Enter a link to add to Movies:", vm.state.value.prompt)
        assertFalse(vm.state.value.showFields)
        vm.submit()
        assertEquals("movie", api.requests.last().mediaType)
        api.result()

        vm.open(AddLinkOptions(url = "https://example.com/s", targetName = "Shows", showFields = true))
        assertTrue(vm.state.value.showFields)
        vm.setShowName("The Show")
        vm.submit()
        assertEquals("The episode must be a whole number (0 or more).", vm.state.value.error)
        assertEquals(1, api.requests.size)
        vm.setSeason("1")
        vm.setEpisode("2")
        vm.submit()
        assertEquals(YoutubeImportRequest("https://example.com/s", addToLibrary = true, mediaType = "show", show = ShowInfo("The Show", 1, 2)), api.requests.last())
    }

    @Test
    fun cancelClosesTheDialogAndStopsWaiting() {
        val scope = TestScope(UnconfinedTestDispatcher())
        val vm = vm(scope)
        vm.open(AddLinkOptions(url = "https://example.com/v"))
        vm.submit()
        vm.cancel()
        assertFalse(vm.state.value.open)
        api.result()
        assertTrue(added.isEmpty(), "a cancelled import's answer isn't shown")
        vm.setUrl("x")
        assertFalse(vm.state.value.open, "a closed dialog ignores edits")
    }
}
