package io.siggi.togethertunes.shared.viewmodel

// Sorting the song-style lists by column, ported from the web's DOM-free `listsort.ts` (ui.md "Library
// rules", "Sorting"): the sort state, the next state on a click on a heading, whether a playlist may be
// reordered by dragging, the API parameters of the paged lists (the server sorts those: `GET /api/library`,
// its views and `GET /api/search` take `sort=` and `order=`), sorting a whole loaded list (playlists) with
// the server's rules, and the remembered sort per list (the web's localStorage keys, in the app's
// key-value store). UI-free.

/** A sortable column: [NUM] (#) is the list's own order. [key] is the web's (and the API's) name. */
enum class SortColumn(val key: String, val label: String) {
    NUM("num", "#"),
    TITLE("title", "Title"),
    ARTIST("artist", "Artist"),
    ALBUM("album", "Album"),
    ADDED("added", "Date added"),
    DURATION("duration", "Time"),
    ;

    companion object {
        /** The column named [key], or null. */
        fun of(key: String): SortColumn? = entries.firstOrNull { it.key == key }
    }
}

/** The sort of a list: a column, ascending or descending. */
data class SortState(val column: SortColumn, val desc: Boolean = false) {
    /** Whether this is the default sort (# ascending). */
    val isDefault: Boolean get() = column == SortColumn.NUM && !desc

    /** Whether rows may be reordered by dragging (and dropped at a position): only on # ascending. */
    val canReorder: Boolean get() = isDefault

    /** The sort after a click on [column]'s heading: the same column flips its order, another one starts ascending. */
    fun next(column: SortColumn): SortState =
        if (this.column == column) SortState(column, !desc) else SortState(column, false)

    /** The arrow shown on [column]'s heading ("" unless it is the sorted one). */
    fun arrow(column: SortColumn): String = if (this.column != column) "" else if (desc) "▼" else "▲"

    /** The query parameters of a paged list (none for the default; # descending: `order=desc`). */
    val params: List<Pair<String, String>>
        get() = if (column == SortColumn.NUM) {
            if (desc) listOf("order" to "desc") else emptyList()
        } else {
            listOf("sort" to column.key, "order" to if (desc) "desc" else "asc")
        }

    /** As stored (null: the default, nothing to keep). */
    fun serialize(): String? = if (isDefault) null else column.key + if (desc) ":desc" else ":asc"

    companion object {
        /** The default: # ascending, the list's own order (playlists: theirs; libraries: newest added first; search: relevance). */
        val DEFAULT = SortState(SortColumn.NUM, false)

        /** A stored sort for a list with [columns]; anything missing, broken or not sortable there is the default. */
        fun parse(text: String?, columns: List<SortColumn> = ALL_COLUMNS): SortState {
            if (text == null) return DEFAULT
            val m = STORED.matchEntire(text) ?: return DEFAULT
            val column = SortColumn.of(m.groupValues[1]) ?: return DEFAULT
            if (column !in columns) return DEFAULT
            return SortState(column, m.groupValues[2] == "desc")
        }

        private val STORED = Regex("^([a-z]+):(asc|desc)$")
    }
}

/** Every column, in the table's order. */
val ALL_COLUMNS: List<SortColumn> = SortColumn.entries.toList()

/** The lists, by the web's names (`router.ts` `ListName`): the sort keys use them. */
object ListName {
    const val SONGS = "songs"
    const val MOVIES = "movies"
    const val SHOWS = "shows"
    const val VIDEOS = "videos"
    const val UNCATEGORIZED = "uncategorized"
    const val LIKED = "liked"
    const val SEARCH = "search"
    const val PLAYLIST = "playlist"
}

/** The columns a list can be sorted by: search results have no date added (they aren't anyone's list), the others every column. */
fun sortableColumns(list: String): List<SortColumn> =
    if (list == ListName.SEARCH) ALL_COLUMNS.filter { it != SortColumn.ADDED } else ALL_COLUMNS

/** The store key of a list's remembered sort ([list]: the view; [id]: a playlist's id), the web's localStorage key. */
fun sortStorageKey(list: String, id: String? = null): String =
    "tt.listSort." + list + if (!id.isNullOrEmpty()) ":$id" else ""

/** What a row is sorted by. */
data class SortFields(
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val addedAt: Long? = null,
)

/** A sort key: text (lower case) or a number; null when missing. */
private sealed class SortKey : Comparable<SortKey> {
    data class Text(val v: String) : SortKey()
    data class Number(val v: Long) : SortKey()

    override fun compareTo(other: SortKey): Int = when {
        this is Text && other is Text -> compareCodePoints(v, other.v)
        this is Number && other is Number -> v.compareTo(other.v)
        else -> 0
    }
}

private fun key(f: SortFields, column: SortColumn): SortKey? = when (column) {
    SortColumn.TITLE -> f.title.takeIf { it.isNotEmpty() }?.let { SortKey.Text(it.lowercase()) }
    SortColumn.ARTIST -> f.artist?.takeIf { it.isNotEmpty() }?.let { SortKey.Text(it.lowercase()) }
    SortColumn.ALBUM -> f.album?.takeIf { it.isNotEmpty() }?.let { SortKey.Text(it.lowercase()) }
    SortColumn.DURATION -> f.durationMs?.let { SortKey.Number(it) }
    SortColumn.ADDED -> f.addedAt?.let { SortKey.Number(it) }
    SortColumn.NUM -> null
}

/** Compares by code point (JavaScript's `<` on strings compares UTF-16 units; the server by code point). */
private fun compareCodePoints(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = codePointAt(a, i)
        val cb = codePointAt(b, j)
        if (ca != cb) return ca.compareTo(cb)
        i += if (ca > 0xFFFF) 2 else 1
        j += if (cb > 0xFFFF) 2 else 1
    }
    return (a.length - i).compareTo(b.length - j)
}

private fun codePointAt(s: String, i: Int): Int {
    val c = s[i]
    if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
        return 0x10000 + ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00)
    }
    return c.code
}

/**
 * A whole loaded list ([rows] in the list's own order) sorted by [s] with the server's rules: text
 * case-insensitively (by code point), missing values (none or empty) last in both directions, ties in the
 * list's own order; # descending is the own order reversed. Returns a new list.
 */
fun <T> sortRows(rows: List<T>, s: SortState, fields: (T) -> SortFields): List<T> {
    if (s.column == SortColumn.NUM) return if (s.desc) rows.reversed() else rows.toList()
    val indexed = rows.mapIndexed { i, row -> Triple(row, i, key(fields(row), s.column)) }
    return indexed.sortedWith { a, b ->
        val ka = a.third
        val kb = b.third
        when {
            ka == null && kb == null -> a.second - b.second
            ka == null -> 1
            kb == null -> -1
            else -> {
                val c = ka.compareTo(kb)
                if (c != 0) (if (s.desc) -c else c) else a.second - b.second
            }
        }
    }.map { it.first }
}
