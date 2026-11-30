package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.AlbumCandidate
import io.siggi.togethertunes.shared.api.model.LookupDetails
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A port of the web's `lookup.test.mjs` (`lookup.ts`). */
class LookupRulesTest {
    private val found = LookupDetails(
        title = "Good is YEAH! (feat. Kagamine Rin & Kagamine Len)",
        artist = "Wonderful★opportunity!, Kagamine Rin & Kagamine Len",
        artists = listOf("Wonderful★opportunity!", "Kagamine Rin & Kagamine Len"),
        album = "Good is YEAH! (feat. Kagamine Rin & Kagamine Len)",
        albumArtist = "Wonderful★opportunity!",
        track = 1, trackTotal = 2, isrc = "JPVI02201530", date = "2022-06-29",
        copyright = "Crypton Future Media, INC. www.piapro.net", label = "FlyingDog", barcode = "4573556731873",
    )

    private fun p(v: String) = JsonPrimitive(v)
    private fun p(v: Int) = JsonPrimitive(v)

    @Test
    fun reviewRowsOnlyFoundFieldsInOrder() {
        val item = LookupDetails(title = "Good is YEAH!", artist = "Wonderful★opportunity!", album = found.album, genre = "Pop", label = "FlyingDog", track = 3)
        val rows = reviewRows(item, found)
        assertEquals(
            listOf("title", "artists", "album", "albumArtist", "track", "date", "label", "copyright", "isrc", "barcode"),
            rows.map { it.field.key },
        )
        val by = rows.associateBy { it.field }
        assertFalse(by.getValue(ReviewField.TITLE).checked, "differs: unchecked")
        assertFalse(by.getValue(ReviewField.TITLE).same)
        assertEquals("Wonderful★opportunity!, Kagamine Rin & Kagamine Len", by.getValue(ReviewField.ARTISTS).found)
        assertEquals("Wonderful★opportunity!", by.getValue(ReviewField.ARTISTS).current)
        assertFalse(by.getValue(ReviewField.ARTISTS).checked)
        assertTrue(by.getValue(ReviewField.ALBUM).same, "the same: no checkbox")
        assertFalse(by.getValue(ReviewField.ALBUM).checked)
        assertTrue(by.getValue(ReviewField.LABEL).same)
        assertTrue(by.getValue(ReviewField.ALBUM_ARTIST).checked, "empty: checked")
        assertEquals("", by.getValue(ReviewField.ALBUM_ARTIST).current)
        assertEquals("1 of 2", by.getValue(ReviewField.TRACK).found)
        assertEquals("3", by.getValue(ReviewField.TRACK).current)
        assertFalse(by.getValue(ReviewField.TRACK).checked)
        assertTrue(by.getValue(ReviewField.ISRC).checked)
        assertFalse(rows.any { it.field == ReviewField.GENRE }, "not found: no row")
        assertFalse(rows.any { it.field == ReviewField.DISC })
    }

    @Test
    fun oneArtistsRow() {
        assertTrue(reviewRows(LookupDetails(artist = found.artist, artists = found.artists), found).first { it.field == ReviewField.ARTISTS }.same)
        val noList = reviewRows(LookupDetails(artist = found.artist), found).first { it.field == ReviewField.ARTISTS }
        assertFalse(noList.same, "the list would be new")
        assertFalse(noList.checked)
        assertTrue(reviewRows(LookupDetails(), found).first { it.field == ReviewField.ARTISTS }.checked)
        assertEquals("A, B", lookupFieldText(LookupDetails(artist = "A feat. B", artists = listOf("A", "B")), ReviewField.ARTISTS))
    }

    @Test
    fun theCoverStartsCheckedOnlyWhenTheItemHasNone() {
        assertTrue(coverChecked(false))
        assertFalse(coverChecked(true))
    }

    @Test
    fun applySendsTheCheckedFieldsAndTheToken() {
        assertNull(lookupApplyBody(found, emptyList(), "t"))
        assertEquals(
            JsonObject(
                mapOf(
                    "artists" to JsonArray(found.artists!!.map { p(it) }), "artist" to p(found.artist!!), "track" to p(1),
                    "trackTotal" to p(2), "isrc" to p("JPVI02201530"), "lookupToken" to p("tok"),
                ),
            ),
            lookupApplyBody(found, listOf(ReviewField.ARTISTS, ReviewField.TRACK, ReviewField.ISRC), "tok"),
        )
        assertEquals(JsonObject(mapOf("artist" to p("Solo"), "lookupToken" to p("t"))), lookupApplyBody(LookupDetails(artist = "Solo"), listOf(ReviewField.ARTISTS), "t"))
        assertEquals(JsonObject(mapOf("disc" to p(2), "lookupToken" to p("t"))), lookupApplyBody(LookupDetails(disc = 2), listOf(ReviewField.DISC), "t"))
        assertEquals(
            JsonObject(mapOf("title" to p(found.title!!), "album" to p(found.album!!), "date" to p("2022-06-29"), "lookupToken" to p("t"))),
            lookupApplyBody(found, listOf(ReviewField.TITLE, ReviewField.ALBUM, ReviewField.DATE), "t"),
        )
        assertNull(lookupApplyBody(LookupDetails(title = "T"), listOf(ReviewField.GENRE), "t"), "a checked field that wasn't found sends nothing")
    }

    @Test
    fun albumPicker() {
        assertEquals(
            AlbumText("Troubadour", "K'naan · 2009 · track 7 of 18"),
            candidateText(AlbumCandidate("Troubadour", albumArtist = "K'naan", date = "2009-02-24", track = 7, trackTotal = 18)),
        )
        assertEquals(AlbumText("EP", ""), candidateText(AlbumCandidate("EP")))
        assertEquals(AlbumText("EP", "2010 · track of 4"), candidateText(AlbumCandidate("EP", date = "2010", trackTotal = 4)))
        assertEquals(JsonObject(mapOf("album" to p("A"), "albumArtist" to p("B"))), albumPickBody(AlbumCandidate("A", albumArtist = "B", track = 1)))
        assertEquals(JsonObject(mapOf("album" to p("A"))), albumPickBody(AlbumCandidate("A")))
        assertEquals("", yearOf("nope"))
        assertEquals("", yearOf(null))
    }

    @Test
    fun sizesAndTexts() {
        assertEquals("1600 × 1600", sizeText(1600, 1600))
        assertEquals("", sizeText(null, 3))
        assertEquals("No details found", NOTHING_FOUND)
    }

    @Test
    fun replaceArtworkJpegPngAndWebpUpTo20Mb() {
        assertEquals(listOf("image/jpeg", "image/png", "image/webp"), ARTWORK_TYPES)
        assertEquals(20L * 1024 * 1024, ARTWORK_MAX_BYTES)
        for (type in listOf("image/jpeg", "image/png", "image/webp", "")) assertNull(artworkProblem(type, 1000), type)
        assertNull(artworkProblem("image/png", ARTWORK_MAX_BYTES), "at the limit")
        assertTrue(artworkProblem("image/png", ARTWORK_MAX_BYTES + 1)!!.contains("20 MB"))
        assertTrue(artworkProblem("image/png", 0)!!.contains("empty"))
        assertTrue(artworkProblem("image/gif", 10)!!.contains("JPEG, PNG or WebP"))
        assertTrue(artworkProblem("application/pdf", 10)!!.contains("JPEG, PNG or WebP"))
        assertEquals("image/jpeg", artworkTypeOf("Cover.JPG"))
        assertEquals("image/webp", artworkTypeOf("a.webp"))
        assertEquals("", artworkTypeOf("noext"))
        assertTrue(artworkProblem(artworkTypeOf("a.gif"), 10) != null)
    }
}
