package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.api.model.VideoPickResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the web's `videosearch.test.mjs` and the editor parts of `links.test.mjs`. */
class VideoSearchAndLinkRulesTest {
    private fun c(channel: String? = null, durationMs: Long? = null, type: String? = null) =
        VideoCandidate("a", "T", channel = channel, durationMs = durationMs, type = type)

    @Test
    fun candidateLinesChannelLengthAndType() {
        assertEquals("KatyPerryVEVO · 3:52", candidateDetail(c("KatyPerryVEVO", 231500)))
        assertEquals("A, B · 3:34 · Lyric Video", candidateDetail(c("A, B", 214000, "lyric_video")))
        assertEquals("Visualizer", candidateDetail(c(type = "visualizer")))
        assertEquals("Official video", candidateDetail(c(type = "official_video")))
        assertEquals("Official audio", candidateDetail(c(type = "official_audio")))
        assertEquals("C", candidateDetail(c("C", type = "video")))
        assertEquals("Music Video", candidateDetail(c(type = "music_video")))
        assertEquals("", candidateDetail(c(type = "something_new")))
        assertEquals("", candidateDetail(c()))
    }

    @Test
    fun lengths() {
        assertEquals("", videoLengthText(null))
        assertEquals("", videoLengthText(0))
        assertEquals("0:05", videoLengthText(5000))
        assertEquals("1:01", videoLengthText(61000))
        assertEquals("1:02:03", videoLengthText(3723000))
    }

    @Test
    fun whatThePickDid() {
        assertEquals("Linked to Firework as Music Video.", pickedText(VideoPickResult("v", "pending", true, "music_video"), "Firework"))
        assertEquals("Linked to Firework as Lyric Video.", pickedText(VideoPickResult("v", "ready", true, "lyric_video"), "Firework"))
        assertTrue(pickedText(VideoPickResult("v", "ready", false, "music_video"), "Firework").startsWith("Not linked: Firework already has"))
        assertEquals("No music video found.", NO_VIDEO_FOUND)
    }

    @Test
    fun errors() {
        assertEquals("Too many searches in the past hour. Try again later.", searchErrorText("too_many_searches", "x"))
        assertEquals("That video isn't available any more. Search again.", searchErrorText("not_a_candidate", "x"))
        assertEquals("Adding videos from links is turned off on this server.", searchErrorText("feature_disabled", "x"))
        assertEquals("The server's own", searchErrorText("search_failed", "The server's own"))
        assertEquals("fallback", searchErrorText(null, "fallback"))
    }

    @Test
    fun theButtonsAreGenericAndTheWatchPageOpensInTheBrowser() {
        assertEquals("Open in browser", VIDEO_PREVIEW_LABEL)
        assertEquals("Use this video", VIDEO_USE_LABEL)
        assertEquals("https://www.youtube.com/watch?v=AAAAAAAAAAA", videoPreviewUrl("AAAAAAAAAAA"))
        assertEquals("https://www.youtube.com/watch?v=a-b_c", videoPreviewUrl("a-b_c"))
    }

    @Test
    fun thumbnailsTheServersElseTheVideosOwnStill() {
        assertEquals(
            "https://i.ytimg.com/vi/AAAAAAAAAAA/mqdefault.jpg",
            thumbnailSrc(VideoCandidate("AAAAAAAAAAA", "x", thumbnailUrl = "https://i.ytimg.com/vi/AAAAAAAAAAA/mqdefault.jpg")),
        )
        assertEquals("https://i.ytimg.com/vi/AAAAAAAAAAA/hqdefault.jpg", thumbnailSrc(VideoCandidate("AAAAAAAAAAA", "x")))
        assertEquals("https://i.ytimg.com/vi/AAAAAAAAAAA/hqdefault.jpg", thumbnailSrc(VideoCandidate("AAAAAAAAAAA", "x", thumbnailUrl = "")))
    }

    // ---- links.ts (the editor) ----

    private fun target(id: String) = LinkedItem(id, "T $id", status = "ready", mediaType = "music_video")
    private fun mv(id: String) = EditLink(LinkType.MUSIC_VIDEO, item = target(id))
    private fun lv(id: String) = EditLink(LinkType.LYRIC_VIDEO, item = target(id))
    private fun ext(url: String, label: String? = null) = EditLink(LinkType.EXTERNAL, url = url, label = label)

    @Test
    fun typeLabelsAndNumberedNames() {
        assertEquals(listOf("Music Video", "Lyric Video", "External link"), LINK_TYPES.map(::linkTypeLabel))
        assertEquals(
            listOf("Music Video", "Lyric Video", "Music Video 2", "External link", "Music Video 3"),
            editLinkNames(listOf(mv("a"), lv("b"), mv("c"), ext("https://x.example/"), mv("d"))),
        )
    }

    @Test
    fun externalUrlsHttpWithAHostOnly() {
        assertEquals("https://a.example/x?y=1", externalUrl("  https://a.example/x?y=1  "))
        assertEquals("HTTP://a.example", externalUrl("HTTP://a.example"))
        for (bad in listOf(
            "", "ftp://a.example/", "javascript:alert(1)", "https://", "a.example", "https://a.example/ x",
            "https://user:pw@a.example/", "https://:80/", "https://a.example/" + "x".repeat(2000),
        )) {
            assertNull(externalUrl(bad), bad)
        }
        assertEquals("a b", cleanLabel("  a \n\t b  "))
    }

    @Test
    fun listEditing() {
        assertEquals(listOf("a", "c", "b"), moveLink(listOf("a", "b", "c"), 2, -1))
        assertEquals(listOf("a", "b"), moveLink(listOf("a", "b"), 0, -1))
        assertEquals(listOf("a", "b"), moveLink(listOf("a", "b"), 1, 1))
        assertEquals(listOf("a", "c"), removeLink(listOf("a", "b", "c"), 1))
    }

    @Test
    fun whatCanBeAdded() {
        assertNull(addLinkProblem("song", emptyList(), mv("v")))
        assertTrue(addLinkProblem("song", emptyList(), mv("song"))!!.contains("itself"))
        assertTrue(addLinkProblem("song", listOf(mv("v")), lv("v"))!!.contains("already linked"))
        assertTrue(addLinkProblem("song", emptyList(), EditLink(LinkType.MUSIC_VIDEO))!!.contains("Choose"))
        assertNull(addLinkProblem("song", emptyList(), ext("https://a.example/", "Shop")))
        assertTrue(addLinkProblem("song", listOf(ext("https://a.example/")), ext(" https://a.example/ "))!!.contains("already in the list"))
        assertTrue(addLinkProblem("song", emptyList(), ext("a.example"))!!.contains("http"))
        assertTrue(addLinkProblem("song", emptyList(), ext("https://a.example/", "x".repeat(101)))!!.contains("100"))
        assertNull(addLinkProblem("song", emptyList(), ext("https://a.example/", "ü".repeat(100))))
        val full = List(20) { ext("https://a.example/$it") }
        assertTrue(addLinkProblem("song", full, mv("v"))!!.contains("at most 20"))
        assertNull(addLinkProblem("song", full.drop(1), mv("v")))
    }

    @Test
    fun theSaveBodyAndChangeCheck() {
        val list = listOf(mv("v"), ext(" https://a.example/ ", "  A  shop "), ext("https://b.example/", " "))
        assertEquals(
            JsonObject(
                mapOf(
                    "links" to JsonArray(
                        listOf(
                            JsonObject(mapOf("type" to JsonPrimitive("music_video"), "itemId" to JsonPrimitive("v"))),
                            JsonObject(mapOf("type" to JsonPrimitive("external"), "url" to JsonPrimitive("https://a.example/"), "label" to JsonPrimitive("A shop"))),
                            JsonObject(mapOf("type" to JsonPrimitive("external"), "url" to JsonPrimitive("https://b.example/"))),
                        ),
                    ),
                ),
            ),
            linksBody(list),
        )
        assertTrue(sameLinks(listOf(mv("v").copy(item = target("v").copy(title = "Other"))), listOf(mv("v"))), "summaries don't matter")
        assertFalse(sameLinks(listOf(mv("v"), lv("w")), listOf(lv("w"), mv("v"))), "order does")
        assertFalse(sameLinks(listOf(mv("v")), listOf(lv("v"))), "type does")
    }

    @Test
    fun invalidLinkReasonsReadAsSentences() {
        for (r in listOf("bad_type", "self_link", "duplicate", "bad_url", "bad_label", "not_an_item", "too_many", null)) {
            assertTrue(invalidLinkText(r).endsWith("."), r.toString())
        }
        assertTrue(invalidLinkText("self_link").contains("itself"))
    }
}
