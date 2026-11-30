package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.AlbumCandidate
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.LookupDetails
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Looking song details up online and replacing the artwork (the web's `lookup.ts`;
// library-and-ingest.md#looking-details-up-online, #cards): what the review shows (each field with its current and
// found value, a checkbox per field: checked where the item has no value, unchecked where it differs, none where
// they're the same), the PATCH body Apply sends, how the album picker lists the albums found, and the checks of a
// picked artwork image. The server checks everything again.

/** A field of the review, with its label. [TRACK] sets the track and its total, [DISC] likewise. */
enum class ReviewField(val key: String, val label: String) {
    TITLE("title", "Title"),
    ARTISTS("artists", "Artists"),
    ALBUM("album", "Album"),
    ALBUM_ARTIST("albumArtist", "Album artist"),
    TRACK("track", "Track"),
    DISC("disc", "Disc"),
    DATE("date", "Release date"),
    GENRE("genre", "Genre"),
    LABEL("label", "Label"),
    COPYRIGHT("copyright", "Copyright"),
    ISRC("isrc", "ISRC"),
    BARCODE("barcode", "Barcode"),
}

/** One row of the review. */
data class ReviewRow(
    val field: ReviewField,
    val label: String,
    val current: String,
    val found: String,
    /** The item already has exactly this: no checkbox. */
    val same: Boolean,
    /** Whether the checkbox starts checked: the item has no value. */
    val checked: Boolean,
)

/** An item's own details, for the review. */
fun lookupDetailsOf(item: ItemDetails): LookupDetails = LookupDetails(
    title = item.title, artist = item.artist, artists = item.artists.ifEmpty { null }, album = item.album,
    albumArtist = item.albumArtist, track = item.track, trackTotal = item.trackTotal, disc = item.disc,
    discTotal = item.discTotal, isrc = item.isrc, date = item.date, genre = item.genre, copyright = item.copyright,
    label = item.label, barcode = item.barcode,
)

private fun artistsText(d: LookupDetails): String {
    val list = d.artists
    if (list != null && list.size > 1) return list.joinToString(ARTIST_SEPARATOR)
    return d.artist.orEmpty()
}

/** A number with its total ("1 of 2", "1", "of 2"), "" for neither. */
private fun numberText(n: Int?, total: Int?): String {
    val row = countRow("", "", n, total) ?: return ""
    return if (n == null) "of " + row.second else row.second
}

/** A field's value as shown. */
fun lookupFieldText(d: LookupDetails, field: ReviewField): String = when (field) {
    ReviewField.TITLE -> d.title.orEmpty()
    ReviewField.ARTISTS -> artistsText(d)
    ReviewField.ALBUM -> d.album.orEmpty()
    ReviewField.ALBUM_ARTIST -> d.albumArtist.orEmpty()
    ReviewField.TRACK -> numberText(d.track, d.trackTotal)
    ReviewField.DISC -> numberText(d.disc, d.discTotal)
    ReviewField.DATE -> d.date.orEmpty()
    ReviewField.GENRE -> d.genre.orEmpty()
    ReviewField.LABEL -> d.label.orEmpty()
    ReviewField.COPYRIGHT -> d.copyright.orEmpty()
    ReviewField.ISRC -> d.isrc.orEmpty()
    ReviewField.BARCODE -> d.barcode.orEmpty()
}

private fun sameValue(item: LookupDetails, found: LookupDetails, field: ReviewField): Boolean {
    if (field == ReviewField.ARTISTS) {
        return item.artist.orEmpty() == found.artist.orEmpty() && item.artists.orEmpty() == found.artists.orEmpty()
    }
    return lookupFieldText(item, field) == lookupFieldText(found, field)
}

/** The review: a row for every field the lookup found, in order. */
fun reviewRows(item: LookupDetails, found: LookupDetails): List<ReviewRow> = ReviewField.entries.mapNotNull { field ->
    val f = lookupFieldText(found, field)
    if (f.isEmpty()) return@mapNotNull null
    val current = lookupFieldText(item, field)
    val same = sameValue(item, found, field)
    ReviewRow(field, field.label, current, f, same, checked = !same && current.isEmpty())
}

/** Whether the found cover starts checked: only when the item has none. */
fun coverChecked(itemHasCover: Boolean): Boolean = !itemHasCover

/**
 * The `PATCH /api/items/{id}` body that applies the [checked] fields (with the lookup's token); null when nothing
 * is checked. The artists set both the list and the one-string artist, as found.
 */
fun lookupApplyBody(found: LookupDetails, checked: Collection<ReviewField>, lookupToken: String): JsonObject? {
    val body = LinkedHashMap<String, JsonElement>()
    fun put(key: String, v: String?) { if (v != null) body[key] = JsonPrimitive(v) }
    fun put(key: String, v: Int?) { if (v != null) body[key] = JsonPrimitive(v) }
    for (field in ReviewField.entries.filter { it in checked }) {
        when (field) {
            ReviewField.ARTISTS -> {
                val list = found.artists
                if (list != null && list.size > 1) body["artists"] = JsonArray(list.map { JsonPrimitive(it) })
                if (found.artist != null) put("artist", found.artist) else if (list != null) put("artist", list.joinToString(ARTIST_SEPARATOR))
            }
            ReviewField.TRACK -> {
                put("track", found.track)
                put("trackTotal", found.trackTotal)
            }
            ReviewField.DISC -> {
                put("disc", found.disc)
                put("discTotal", found.discTotal)
            }
            ReviewField.TITLE -> put("title", found.title)
            ReviewField.ALBUM -> put("album", found.album)
            ReviewField.ALBUM_ARTIST -> put("albumArtist", found.albumArtist)
            ReviewField.DATE -> put("date", found.date)
            ReviewField.GENRE -> put("genre", found.genre)
            ReviewField.LABEL -> put("label", found.label)
            ReviewField.COPYRIGHT -> put("copyright", found.copyright)
            ReviewField.ISRC -> put("isrc", found.isrc)
            ReviewField.BARCODE -> put("barcode", found.barcode)
        }
    }
    if (body.isEmpty()) return null
    body["lookupToken"] = JsonPrimitive(lookupToken)
    return JsonObject(body)
}

private val YEAR = Regex("^(\\d{4})")

/** The year of a release date ("2009-02-24" → "2009"), or "". */
fun yearOf(date: String?): String = date?.let { YEAR.find(it)?.groupValues?.get(1) }.orEmpty()

/** How the album picker lists an album: its name, then "album artist · year · track 7 of 18" (the known parts). */
data class AlbumText(val name: String, val detail: String)

fun candidateText(c: AlbumCandidate): AlbumText {
    val parts = mutableListOf<String>()
    if (!c.albumArtist.isNullOrEmpty()) parts += c.albumArtist
    val year = yearOf(c.date)
    if (year.isNotEmpty()) parts += year
    val track = numberText(c.track, c.trackTotal)
    if (track.isNotEmpty()) parts += "track $track"
    return AlbumText(c.album, parts.joinToString(" · "))
}

/** The body of the lookup again with a picked album. */
fun albumPickBody(c: AlbumCandidate): JsonObject = JsonObject(
    buildMap {
        put("album", JsonPrimitive(c.album))
        if (c.albumArtist != null) put("albumArtist", JsonPrimitive(c.albumArtist))
    },
)

/** "1600 × 1600" for a cover's size, "" when unknown. */
fun sizeText(width: Int?, height: Int?): String = if (width != null && height != null) "$width × $height" else ""

/** What the page says when nothing was found. */
const val NOTHING_FOUND = "No details found"

// ---- Replace artwork ----

/** The largest image Replace artwork sends (the server's limit, `CoverUpload.MAX_BYTES`). */
const val ARTWORK_MAX_BYTES = 20L * 1024 * 1024

/** The image types Replace artwork takes. */
val ARTWORK_TYPES: List<String> = listOf("image/jpeg", "image/png", "image/webp")

/**
 * Why a picked file can't be the new artwork, or null when it can be sent. An empty type (some pickers give none)
 * is left to the server, which checks the bytes anyway.
 */
fun artworkProblem(type: String, size: Long): String? = when {
    size == 0L -> "The file is empty."
    size > ARTWORK_MAX_BYTES -> "The image is larger than 20 MB."
    type.isNotEmpty() && type !in ARTWORK_TYPES -> "Pick a JPEG, PNG or WebP image."
    else -> null
}

/** The image type of a file name by its extension (for pickers that give none), or "". */
fun artworkTypeOf(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "webp" -> "image/webp"
    "" -> ""
    else -> "application/octet-stream" // not-ui
}
