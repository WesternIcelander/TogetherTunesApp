package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.SuggestedShow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Ports of `mediatypes.test.mjs`, `classify.test.mjs` and the lookup line of `jobs.test.mjs`. */
class MediaTypeRulesTest {
    private fun ok(choice: MediaTypeChoice) = MediaTypeBody.Ok(choice)

    @Test
    fun labelsAndTheTypes() {
        assertEquals("Show episode", mediaTypeLabel("show"))
        assertEquals("Video", mediaTypeLabel("video"))
        assertEquals("Uncategorized Item", mediaTypeLabel("uncategorized"))
        assertEquals("Music video", mediaTypeLabel("music_video"))
        assertEquals("Video", mediaTypeLabel("nonsense"))
        assertEquals("Video", mediaTypeLabel("constructor"))
        assertEquals("Video", mediaTypeLabel(null))
        assertEquals(listOf("uncategorized", "music_video", "movie", "show", "video", "audio"), MEDIA_TYPES)
        assertEquals(listOf("audio", "movie", "music_video", "show", "video"), CLASSIFY_TYPES.sorted())
    }

    @Test
    fun anEditBodyHasShowDetailsOnlyForAShowValidated() {
        assertEquals(ok(MediaTypeChoice("movie")), mediaTypeBody("movie", "ignored", "1", "2"))
        assertEquals(ok(MediaTypeChoice("show", ShowInfo("The Show", null, 0))), mediaTypeBody("show", " The Show ", "", "0"))
        assertEquals(ok(MediaTypeChoice("show", ShowInfo("S", 2, 5))), mediaTypeBody("show", "S", "2", "5"))
        assertIs<MediaTypeBody.Problem>(mediaTypeBody("show", " ", "", "1"))
        assertIs<MediaTypeBody.Problem>(mediaTypeBody("show", "S", "", ""))
        assertIs<MediaTypeBody.Problem>(mediaTypeBody("show", "S", "-1", "1"))
        assertIs<MediaTypeBody.Problem>(mediaTypeBody("show", "S", "1", "1.5"))
        assertIs<MediaTypeBody.Problem>(mediaTypeBody("show", "S", "12345678", "1"))
        assertIs<MediaTypeBody.Problem>(mediaTypeBody("song", "", "", ""))
        assertEquals(ok(MediaTypeChoice("video")), mediaTypeBody("video", "ignored", "", ""))
        assertEquals(MediaTypeBody.Problem("A show episode needs the show's name."), mediaTypeBody("show", "", "", "1"))
        assertEquals(MediaTypeBody.Problem("The season must be a whole number (0 or more), or empty."), mediaTypeBody("show", "S", "x", "1"))
        assertEquals(MediaTypeBody.Problem("The episode must be a whole number (0 or more)."), mediaTypeBody("show", "S", "1", ""))
    }

    @Test
    fun theClassifyQuestionInAnApiErrorAndThePrefill() {
        fun needed(suggested: ClassificationSuggestion?) = ApiException.of(
            409, ApiError("needs_classification", "m", itemId = "i1", suggested = suggested), null,
        )
        val plain = needed(null)
        assertIs<NeedsClassificationException>(plain)
        assertEquals(ClassifyFields(), classifyDefaults(plain))
        val show = needed(ClassificationSuggestion("show", SuggestedShow("The Show", 2, 3))) as NeedsClassificationException
        assertEquals(ClassifyFields("show", "The Show", "2", "3"), classifyDefaults(show))
        assertEquals(ClassifyFields("music_video"), classifyDefaults(needed(ClassificationSuggestion("music_video")) as NeedsClassificationException))
        // a suggestion the client can't offer is dropped, not the question
        assertEquals(ClassifyFields(), classifyDefaults(needed(ClassificationSuggestion("uncategorized")) as NeedsClassificationException))
        assertEquals(ClassifyFields(), classifyDefaults(needed(ClassificationSuggestion("nonsense")) as NeedsClassificationException))
        // show details only prefill a show
        assertEquals(ClassifyFields("movie"), classifyDefaults(ClassificationSuggestion("movie", SuggestedShow("X", 1, 1))))
        assertEquals(ClassifyFields("show", "S", "", "4"), classifyDefaults(ClassificationSuggestion("show", SuggestedShow("S", episode = 4))))
        assertEquals(ClassifyFields("show", "", "0", ""), classifyDefaults(ClassificationSuggestion("show", SuggestedShow(season = 0))))
        // without an item id it isn't a classify question
        assertTrue(ApiException.of(409, ApiError("needs_classification", "m"), null) !is NeedsClassificationException)
    }

    @Test
    fun theClassifyBodyNeedsATypeAndUncategorizedIsntOne() {
        assertIs<MediaTypeBody.Problem>(classifyBody("", "", "", ""))
        assertEquals(MediaTypeBody.Problem("Choose what kind of video this is."), classifyBody("uncategorized", "", "", ""))
        assertEquals(ok(MediaTypeChoice("movie")), classifyBody("movie", "x", "1", "2"))
        assertEquals(ok(MediaTypeChoice("show", ShowInfo("S", 1, 2))), classifyBody("show", "S", "1", "2"))
        assertIs<MediaTypeBody.Problem>(classifyBody("show", "", "1", "2"))
        assertIs<MediaTypeBody.Problem>(classifyBody("show", "S", "1", ""))
    }

    @Test
    fun theQuestionNamesTheLink() {
        assertEquals("What kind of video is this? It needs a type before it goes into a library.", classifyQuestion(null))
        assertEquals("What kind of video is this? It needs a type before it goes into a library.", classifyQuestion(""))
        assertEquals("https://x.example/v: what kind of video is this? It needs a type before it goes into a library.",
            classifyQuestion("https://x.example/v"))
    }

    @Test
    fun theLookupLineCountsSecondsAndShowsTheLatestStage() {
        assertEquals("Looking up the video… 0 s", lookupText(null, 0.0))
        assertEquals("Looking up the video… 0 s", lookupText(null, 999.0))
        assertEquals("Looking up the video… 6 s", lookupText(null, 6400.0))
        assertEquals("Reading the video page… 6 s", lookupText("Reading the video page…", 6000.0))
        assertEquals("Looking up the video… 15 s", lookupText("", 15500.0))
        assertEquals("Checking formats… 0 s", lookupText("Checking formats…", -5.0))
    }
}
