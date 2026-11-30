package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemDetails
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of `songdetails.test.mjs` (the web's `songdetails.ts`). */
class SongDetailsRulesTest {
    private fun item(
        artist: String? = null,
        artists: List<String> = emptyList(),
        albumArtist: String? = null,
        track: Int? = null,
        trackTotal: Int? = null,
        disc: Int? = null,
        discTotal: Int? = null,
        isrc: String? = null,
        date: String? = null,
        genre: String? = null,
        copyright: String? = null,
        label: String? = null,
        barcode: String? = null,
    ) = ItemDetails(
        id = "i", kind = "audio", title = "T", artist = artist, artists = artists, albumArtist = albumArtist, track = track,
        trackTotal = trackTotal, disc = disc, discTotal = discTotal, isrc = isrc, date = date, genre = genre,
        copyright = copyright, label = label, barcode = barcode, source = "upload", status = "ready", mediaType = "audio",
    )

    private fun body(artist: String?, artists: List<String>, names: List<String>, input: DetailsInput = DetailsInput()): Map<String, JsonElement> =
        assertIs<DetailsBody.Ok>(detailsBody(artist, artists, names, input)).body

    @Test
    fun theArtistsFieldStartsWithTheListElseTheArtistAsOneName() {
        assertEquals(listOf("A", "B"), initialArtists("A, B", listOf("A", "B")))
        assertEquals(listOf("Earth, Wind & Fire"), initialArtists("Earth, Wind & Fire", emptyList()))
        assertEquals(emptyList(), initialArtists(null, emptyList()))
    }

    @Test
    fun listEditingAddRemoveMoveWithinBounds() {
        assertEquals(listOf("A", ""), addName(listOf("A")))
        assertEquals(listOf("A", "C"), removeName(listOf("A", "B", "C"), 1))
        assertEquals(listOf("A", "C", "B"), moveName(listOf("A", "B", "C"), 2, -1))
        assertEquals(listOf("B", "A", "C"), moveName(listOf("A", "B", "C"), 0, 1))
        assertEquals(listOf("A", "B"), moveName(listOf("A", "B"), 0, -1), "already first")
        assertEquals(listOf("A", "B"), moveName(listOf("A", "B"), 1, 5), "already last")
        assertEquals(listOf("B", "C", "A"), moveName(listOf("A", "B", "C"), 0, 5), "clamped to the end")
    }

    @Test
    fun namesAreCleanedBlanksAndRepeatsDroppedJoinedWithComma() {
        assertEquals(listOf("A", "B C"), cleanNames(listOf(" A ", "", "  ", "B\t\nC", "A")))
        assertEquals("Neko Hacker, Rika", joinArtists(listOf("Neko Hacker", " Rika ")))
        assertEquals("", joinArtists(emptyList()))
    }

    @Test
    fun artistsGoInTheBodyOnlyWhenTheNamesWereEdited() {
        assertFalse("artists" in body("A feat. B", listOf("A", "B"), listOf("A", "B ")), "unchanged: the item keeps 'A feat. B'")
        assertEquals(JsonArray(listOf(JsonPrimitive("B"), JsonPrimitive("A"))), body("A feat. B", listOf("A", "B"), listOf("B", "A"))["artists"], "reordered")
        assertEquals(JsonArray(listOf(JsonPrimitive("Solo"), JsonPrimitive("Guest"))), body("Solo", emptyList(), listOf("Solo", "Guest"))["artists"], "added")
        assertEquals(JsonArray(emptyList()), body("Solo", emptyList(), emptyList())["artists"], "all removed clears the artist")
        val empty = body(null, emptyList(), listOf(""))
        assertFalse("artists" in empty, "an empty new row is nothing")
        assertFalse("artist" in empty, "never a separate artist field")
    }

    @Test
    fun blankFieldsClearValuesAreCleanedAndNormalised() {
        val b = body(
            null, emptyList(), emptyList(),
            DetailsInput(
                albumArtist = "  The  Band ", track = "01", trackTotal = "12", disc = " 1 ", discTotal = "", isrc = "jp-vi0-22-01530",
                date = "2022-06-29", genre = "Pop", copyright = "℗ 2010 X", label = "", barcode = "4573556 731873",
            ),
        )
        assertEquals(
            mapOf(
                "albumArtist" to JsonPrimitive("The Band"), "genre" to JsonPrimitive("Pop"), "copyright" to JsonPrimitive("℗ 2010 X"),
                "label" to JsonNull, "track" to JsonPrimitive(1), "trackTotal" to JsonPrimitive(12), "disc" to JsonPrimitive(1),
                "discTotal" to JsonNull, "isrc" to JsonPrimitive("JPVI02201530"), "date" to JsonPrimitive("2022-06-29"),
                "barcode" to JsonPrimitive("4573556731873"),
            ),
            b,
        )
    }

    @Test
    fun validationOneMessagePerFieldWithAProblem() {
        val r = assertIs<DetailsBody.Problems>(
            detailsBody(
                null, emptyList(), emptyList(),
                DetailsInput(
                    track = "0", trackTotal = "1.5", disc = "x", discTotal = "10000", isrc = "ABC", date = "2023-02-29",
                    barcode = "1234567", genre = "g".repeat(301),
                ),
            ),
        )
        assertEquals(
            setOf("barcode", "date", "disc", "discTotal", "genre", "isrc", "track", "trackTotal"),
            r.errors.keys.map { it.key }.toSet(),
        )
        assertTrue(r.errors.getValue(DetailField.TRACK).contains("1 to 9999"))
        val many = assertIs<DetailsBody.Problems>(detailsBody(null, emptyList(), List(51) { "N$it" }, DetailsInput()))
        assertTrue(DetailField.ARTISTS in many.errors)
        val long = assertIs<DetailsBody.Problems>(detailsBody(null, emptyList(), listOf("x".repeat(200), "y".repeat(200)), DetailsInput()))
        assertTrue(long.errors.getValue(DetailField.ARTISTS).contains("together"))
    }

    @Test
    fun datesYearMonthDayAndRealDaysOnly() {
        for (ok in listOf("2022", "2022-06", "2022-06-29", "2024-02-29", "2000-02-29")) assertTrue(validDate(ok), ok)
        for (bad in listOf(
            "22", "2022-6", "2022-13", "2022-00", "2023-02-29", "1900-02-29", "2022-04-31", "0000", "2022-06-29T00:00", "June 2022",
        )) assertFalse(validDate(bad), bad)
    }

    @Test
    fun isrcAndBarcode() {
        assertEquals("USS1Z9900001", normalizeIsrc("USS1Z9900001"))
        assertEquals("USS1Z9900001", normalizeIsrc("us-s1z-99-00001"))
        assertNull(normalizeIsrc("US-S1Z-99-0000"))
        assertNull(normalizeIsrc("1SS1Z9900001"), "starts with a country code")
        assertEquals("012345678905", normalizeBarcode("012345678905"))
        assertNull(normalizeBarcode("1234567"))
        assertNull(normalizeBarcode("123456789012345"))
    }

    @Test
    fun theFormStartsWithTheItemsValues() {
        assertEquals(
            DetailsInput(track = "1", trackTotal = "2", isrc = "JPVI02201530"),
            detailsInput(item(track = 1, trackTotal = 2, isrc = "JPVI02201530")),
        )
    }

    @Test
    fun displayRowsKnownFieldsOnlyTrackAndDiscAsNOfTotal() {
        assertEquals(emptyList(), detailRows(item()))
        assertEquals(
            listOf(
                "Album artist" to "Wonderful★opportunity!", "Track" to "1 of 2", "Disc" to "1 of 2", "Released" to "2022-06-29",
                "Genre" to "Vocaloid", "Label" to "FlyingDog", "Copyright" to "Crypton Future Media, INC. www.piapro.net",
                "ISRC" to "JPVI02201530", "Barcode" to "4573556731873",
            ),
            detailRows(
                item(
                    artist = "Wonderful★opportunity!, Kagamine Rin & Kagamine Len",
                    artists = listOf("Wonderful★opportunity!", "Kagamine Rin & Kagamine Len"), albumArtist = "Wonderful★opportunity!",
                    track = 1, trackTotal = 2, disc = 1, discTotal = 2, isrc = "JPVI02201530", date = "2022-06-29", genre = "Vocaloid",
                    copyright = "Crypton Future Media, INC. www.piapro.net", label = "FlyingDog", barcode = "4573556731873",
                ),
            ),
            "the artist line already shows the joined names",
        )
        assertEquals(listOf("Artists" to "A, B", "Track" to "3"), detailRows(item(artist = "A feat. B", artists = listOf("A", "B"), track = 3)))
        assertEquals(listOf("Tracks" to "9", "Discs" to "2"), detailRows(item(trackTotal = 9, discTotal = 2)))
    }

    @Test
    fun serverErrorsMapToTheirField() {
        assertEquals(DetailField.TRACK_TOTAL, fieldOfError("invalid_track_total"))
        assertEquals(DetailField.ALBUM_ARTIST, fieldOfError("invalid_album_artist"))
        assertEquals(DetailField.ARTISTS, fieldOfError("invalid_artists"))
        assertNull(fieldOfError("invalid_title"))
        assertNull(fieldOfError("metadata_too_long"))
    }
}
