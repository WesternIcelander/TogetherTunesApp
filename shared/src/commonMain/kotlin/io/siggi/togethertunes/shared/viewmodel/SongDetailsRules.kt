package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemDetails
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

// Song details on the item page (the web's `songdetails.ts`, library-and-ingest.md#song-details): the Artists
// list (one field edited as a list of names, never separate Artist and Artists fields), the form's validation
// (the server's rules, shown beside the fields before saving) and how the details read on the page. The server
// checks everything again.

/** The longest text the server keeps, in code points (`MAX_CHARS`). */
const val MAX_DETAIL_CHARS = 300

/** Largest track or disc number and total (`MAX_NUMBER`). */
const val MAX_TRACK_NUMBER = 9999

/** Most artists in the list (`MAX_ARTISTS`). */
const val MAX_ARTISTS = 50

/** Between the names in the item's one-string artist (`ARTIST_SEPARATOR`). */
const val ARTIST_SEPARATOR = ", "

/** The form's text fields besides the title, album and artists, as typed (`DetailsInput`). */
data class DetailsInput(
    val albumArtist: String = "",
    val track: String = "",
    val trackTotal: String = "",
    val disc: String = "",
    val discTotal: String = "",
    val isrc: String = "",
    val date: String = "",
    val genre: String = "",
    val copyright: String = "",
    val label: String = "",
    val barcode: String = "",
)

/** A field of the song details form that can have a problem of its own (`FieldErrors`' keys). */
enum class DetailField(val key: String) {
    ARTISTS("artists"),
    ALBUM_ARTIST("albumArtist"),
    TRACK("track"),
    TRACK_TOTAL("trackTotal"),
    DISC("disc"),
    DISC_TOTAL("discTotal"),
    ISRC("isrc"),
    DATE("date"),
    GENRE("genre"),
    COPYRIGHT("copyright"),
    LABEL("label"),
    BARCODE("barcode"),
}

/** The song details part of the `PATCH` body, or the problems to show beside the fields. */
sealed class DetailsBody {
    data class Ok(val body: Map<String, JsonElement>) : DetailsBody()
    data class Problems(val errors: Map<DetailField, String>) : DetailsBody()
}

/** Whitespace and control characters become one space, trimmed (`cleanText`, like the server's clean). */
fun cleanText(s: String): String {
    val out = StringBuilder()
    var space = false
    for (c in s) {
        if (c.isWhitespace() || c.code <= 0x1f || c.code in 0x7f..0x9f) {
            space = true
        } else {
            if (space && out.isNotEmpty()) out.append(' ')
            space = false
            out.append(c)
        }
    }
    return out.toString()
}

/** The length in code points (a surrogate pair is one). */
internal fun codePoints(s: String): Int {
    var n = 0
    var i = 0
    while (i < s.length) {
        i += if (s[i].isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) 2 else 1
        n++
    }
    return n
}

/**
 * The names the Artists field starts with: the item's list when it has one, else its artist as a single name
 * (`initialArtists`). Never split on commas by guesswork ("Earth, Wind & Fire" is one name).
 */
fun initialArtists(artist: String?, artists: List<String>): List<String> = when {
    artists.isNotEmpty() -> artists.toList()
    !artist.isNullOrEmpty() -> listOf(artist)
    else -> emptyList()
}

fun initialArtists(item: ItemDetails): List<String> = initialArtists(item.artist, item.artists)

/** The names cleaned, blanks and repeats dropped, in order (`cleanNames`). */
fun cleanNames(names: List<String>): List<String> {
    val out = ArrayList<String>()
    for (n in names) {
        val c = cleanText(n)
        if (c.isNotEmpty() && c !in out) out += c
    }
    return out
}

/** The names as the item's one-string artist ("A, B"); "" for none (`joinArtists`). */
fun joinArtists(names: List<String>): String = cleanNames(names).joinToString(ARTIST_SEPARATOR)

/** Whether the edited names differ from what the field started with (only then are they saved; `artistsChanged`). */
fun artistsChanged(artist: String?, artists: List<String>, names: List<String>): Boolean =
    cleanNames(initialArtists(artist, artists)) != cleanNames(names)

/** The list with a new empty name at the end (`addName`). */
fun addName(names: List<String>): List<String> = names + ""

/** The list without the name at [index] (`removeName`). */
fun removeName(names: List<String>, index: Int): List<String> = names.filterIndexed { i, _ -> i != index }

/** The list with the name at [index] moved by [delta] places, kept within the list (`moveName`). */
fun moveName(names: List<String>, index: Int, delta: Int): List<String> {
    val to = (index + delta).coerceIn(0, maxOf(0, names.size - 1))
    if (index < 0 || index >= names.size || to == index) return names.toList()
    val out = names.toMutableList()
    val moved = out.removeAt(index)
    out.add(to, moved)
    return out
}

private val ISRC = Regex("^[A-Z]{2}[A-Z0-9]{3}[0-9]{7}$")
private val BARCODE = Regex("^[0-9]{8,14}$")
private val SEPARATORS = Regex("[\\s-]")
private val DATE = Regex("^(\\d{4})(?:-(\\d{2})(?:-(\\d{2}))?)?$")
private val DIGITS = Regex("^[0-9]+$")

/** An ISRC upper case without hyphens or spaces, or null if it isn't one (`normalizeIsrc`). */
fun normalizeIsrc(s: String): String? = s.replace(SEPARATORS, "").uppercase().takeIf { ISRC.matches(it) }

/** A barcode (UPC/EAN) of 8 to 14 digits without spaces or hyphens, or null (`normalizeBarcode`). */
fun normalizeBarcode(s: String): String? = s.replace(SEPARATORS, "").takeIf { BARCODE.matches(it) }

/** Whether [s] is a release date YYYY, YYYY-MM or YYYY-MM-DD (a real day; `validDate`). */
fun validDate(s: String): Boolean {
    val m = DATE.matchEntire(s) ?: return false
    val year = m.groupValues[1].toInt()
    if (year < 1) return false
    val mm = m.groupValues[2]
    if (mm.isEmpty()) return true
    val month = mm.toInt()
    if (month < 1 || month > 12) return false
    val dd = m.groupValues[3]
    if (dd.isEmpty()) return true
    val day = dd.toInt()
    val days = intArrayOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[month - 1]
    if (day < 1 || day > days) return false
    if (month == 2 && day == 29) return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    return true
}

private sealed class Num {
    data class Value(val n: Int?) : Num()
    data class Problem(val error: String) : Num()
}

private fun parseNumber(s: String): Num {
    val v = s.trim()
    if (v.isEmpty()) return Num.Value(null)
    val n = if (DIGITS.matches(v)) v.trimStart('0').ifEmpty { "0" }.let { if (it.length > 5) null else it.toInt() } else null
    if (n == null || n < 1 || n > MAX_TRACK_NUMBER) return Num.Problem("A whole number from 1 to $MAX_TRACK_NUMBER")
    return Num.Value(n)
}

private fun nullable(s: String?): JsonElement = if (s == null) JsonNull else JsonPrimitive(s)

/**
 * The `PATCH` body's song details from the form (blank = null, which clears), or the problems to show beside the
 * fields (`detailsBody`). `artists` goes in only when the names were edited (then the server sets the item's artist
 * to them joined); otherwise the item keeps its artist as it is.
 */
fun detailsBody(artist: String?, artists: List<String>, names: List<String>, input: DetailsInput): DetailsBody {
    val errors = LinkedHashMap<DetailField, String>()
    val body = LinkedHashMap<String, JsonElement>()
    val cleaned = cleanNames(names)
    when {
        cleaned.size > MAX_ARTISTS -> errors[DetailField.ARTISTS] = "At most $MAX_ARTISTS artists"
        cleaned.any { codePoints(it) > MAX_DETAIL_CHARS } || codePoints(cleaned.joinToString(ARTIST_SEPARATOR)) > MAX_DETAIL_CHARS ->
            errors[DetailField.ARTISTS] = "The names together can have at most $MAX_DETAIL_CHARS characters"
        artistsChanged(artist, artists, cleaned) -> body["artists"] = JsonArray(cleaned.map { JsonPrimitive(it) })
    }
    for ((f, raw) in listOf(
        DetailField.ALBUM_ARTIST to input.albumArtist, DetailField.GENRE to input.genre,
        DetailField.COPYRIGHT to input.copyright, DetailField.LABEL to input.label,
    )) {
        val v = cleanText(raw)
        if (codePoints(v) > MAX_DETAIL_CHARS) errors[f] = "At most $MAX_DETAIL_CHARS characters" else body[f.key] = nullable(v.ifEmpty { null })
    }
    for ((f, raw) in listOf(
        DetailField.TRACK to input.track, DetailField.TRACK_TOTAL to input.trackTotal,
        DetailField.DISC to input.disc, DetailField.DISC_TOTAL to input.discTotal,
    )) {
        when (val n = parseNumber(raw)) {
            is Num.Problem -> errors[f] = n.error
            is Num.Value -> body[f.key] = n.n?.let { JsonPrimitive(it) } ?: JsonNull
        }
    }
    val isrc = input.isrc.trim()
    when {
        isrc.isEmpty() -> body["isrc"] = JsonNull
        normalizeIsrc(isrc) == null -> errors[DetailField.ISRC] = "12 letters and digits, like JPVI02201530"
        else -> body["isrc"] = JsonPrimitive(normalizeIsrc(isrc))
    }
    val date = input.date.trim()
    when {
        date.isEmpty() -> body["date"] = JsonNull
        !validDate(date) -> errors[DetailField.DATE] = "YYYY, YYYY-MM or YYYY-MM-DD"
        else -> body["date"] = JsonPrimitive(date)
    }
    val barcode = input.barcode.trim()
    when {
        barcode.isEmpty() -> body["barcode"] = JsonNull
        normalizeBarcode(barcode) == null -> errors[DetailField.BARCODE] = "8 to 14 digits"
        else -> body["barcode"] = JsonPrimitive(normalizeBarcode(barcode))
    }
    return if (errors.isNotEmpty()) DetailsBody.Problems(errors) else DetailsBody.Ok(body)
}

/** The form's starting values for an item (`detailsInput`). */
fun detailsInput(item: ItemDetails): DetailsInput = DetailsInput(
    albumArtist = item.albumArtist.orEmpty(),
    track = item.track?.toString().orEmpty(),
    trackTotal = item.trackTotal?.toString().orEmpty(),
    disc = item.disc?.toString().orEmpty(),
    discTotal = item.discTotal?.toString().orEmpty(),
    isrc = item.isrc.orEmpty(),
    date = item.date.orEmpty(),
    genre = item.genre.orEmpty(),
    copyright = item.copyright.orEmpty(),
    label = item.label.orEmpty(),
    barcode = item.barcode.orEmpty(),
)

/**
 * A track or disc number with its total as a label and value (`countRow`): ("Track", "1 of 2"), ("Track", "1"), or
 * with only the total ("Tracks", "2"); null when neither is known.
 */
fun countRow(one: String, many: String, n: Int?, total: Int?): Pair<String, String>? = when {
    n != null -> one to (if (total != null) "$n of $total" else n.toString())
    total != null -> many to total.toString()
    else -> null
}

/**
 * The details as label / value rows for the item page, in order, only the known ones (`detailRows`). Artists shows
 * the names joined, and only when that isn't already the artist line (e.g. "A feat. B").
 */
fun detailRows(item: ItemDetails): List<Pair<String, String>> {
    val rows = ArrayList<Pair<String, String>>()
    fun add(label: String, value: String?) {
        if (!value.isNullOrEmpty()) rows += label to value
    }
    if (item.artists.size > 1) {
        val joined = item.artists.joinToString(ARTIST_SEPARATOR)
        if (joined != item.artist) add("Artists", joined)
    }
    add("Album artist", item.albumArtist)
    countRow("Track", "Tracks", item.track, item.trackTotal)?.let { rows += it }
    countRow("Disc", "Discs", item.disc, item.discTotal)?.let { rows += it }
    add("Released", item.date)
    add("Genre", item.genre)
    add("Label", item.label)
    add("Copyright", item.copyright)
    add("ISRC", item.isrc)
    add("Barcode", item.barcode)
    return rows
}

/**
 * The song details field a server error code is about (`invalid_track_total` → [DetailField.TRACK_TOTAL]), so the
 * page can show it beside that field; null for other codes (`fieldOfError`).
 */
fun fieldOfError(code: String): DetailField? {
    if (!code.startsWith("invalid_")) return null
    val name = Regex("_([a-z])").replace(code.removePrefix("invalid_")) { it.groupValues[1].uppercase() }
    return DetailField.entries.firstOrNull { it.key == name }
}
