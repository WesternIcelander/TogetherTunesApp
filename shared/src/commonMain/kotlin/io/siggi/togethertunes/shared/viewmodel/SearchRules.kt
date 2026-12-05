package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.frame.QueueOutcome

// The search rules of the web's `searchdrop.ts` (the header search's dropdown) and `ytsearch.ts` (the online
// results; ui.md "Header search"): when the dropdown searches (1 s after the last keystroke, 2 or more
// characters after trimming), which answer counts (only the newest), what it says while loading or when empty,
// the keyboard (↑/↓ through the rows, Enter on a row opens it, else the full search screen), what a row's
// double-click does, who may search online, the online rows' texts and actions, and the texts after an action
// or an error. Pure logic, ported with the web's test cases (SearchRulesTest); the server enforces every rule.
//
// App strings stay generic (CLAUDE.md): the web's "Search YouTube" is **Search online**, its "YouTube" section
// **Online results**, "Preview on YT" **Open in browser**. The server's error messages (the hourly limit's too)
// are shown as they come.

/** How long after the last keystroke the dropdown searches (ms). */
const val SEARCH_DELAY_MS: Long = 1000

/** The fewest characters (after trimming) the dropdown searches for. */
const val MIN_QUERY_CHARS = 2

/** Library results the dropdown shows. */
const val DROPDOWN_LIMIT = 8

/** The text the dropdown searches for, or null when it is too short (then no dropdown). */
fun dropdownQuery(text: String): String? = text.trim().takeIf { it.length >= MIN_QUERY_CHARS }

/**
 * Only the newest answer counts: each search takes a ticket ([next]), and its answer is shown only while that
 * ticket is still [current] (a newer search, typing or closing the dropdown drops it).
 */
class Latest {
    private var n = 0

    fun next(): Int = ++n

    fun current(ticket: Int): Boolean = ticket == n

    /** Drops every answer still on its way. */
    fun drop() {
        n++
    }
}

/** What the dropdown shows: the library results, or another kind of results (where a build has one). */
enum class DropMode { LIBRARY, EXTRA }

/**
 * ↑ / ↓ in the field: the row to mark next (-1 = none, the field itself). Moving past the last row or above the
 * first comes back to none; from none, ↓ marks the first row and ↑ the last.
 */
fun moveActive(active: Int, count: Int, dir: Int): Int {
    if (count <= 0) return -1
    if (active < 0) return if (dir > 0) 0 else count - 1
    val next = active + dir
    return if (next < 0 || next >= count) -1 else next
}

/** What Enter in the field does: open the marked row, or (no row marked) the full search screen. */
enum class EnterAction { ROW, PAGE }

fun enterAction(active: Int, count: Int): EnterAction = if (active in 0 until count) EnterAction.ROW else EnterAction.PAGE

/** The dropdown's status line: "Searching…" while loading, "Nothing found." when empty, else nothing. */
fun dropStatus(loading: Boolean, count: Int): String = when {
    loading -> SearchTexts.SEARCHING
    count == 0 -> SearchTexts.NOTHING_FOUND
    else -> ""
}

/**
 * Whether double-clicking a row of the dropdown adds it to the room open here ([you]: its `you`; null: no room),
 * as double-click does in the lists: a library row when the person may request from the library there (the other
 * kind's rows: [extraRowDoubleClickAdds]). Never while banned or timed out there.
 */
fun rowDoubleClickAdds(mode: DropMode, you: RoomStateYou?, alone: Boolean = false): Boolean {
    if (you == null || you.restriction != null) return false
    if (mode == DropMode.EXTRA) return extraRowDoubleClickAdds(you, alone)
    return you.canRequest && you.canRequestLibrary
}

/** What Add to Queue did, for the notice; [note] follows an added one. */
fun queuedText(outcome: QueueOutcome, title: String, roomName: String, note: String? = null): String = when (outcome) {
    QueueOutcome.SUGGESTED -> "$title suggested to $roomName."
    QueueOutcome.PLAYING -> "Playing $title."
    QueueOutcome.ADDED -> "$title added to $roomName." + if (note != null) " $note" else ""
}

/** The search's texts (the web's). */
object SearchTexts {
    const val SEARCHING = "Searching…"
    const val NOTHING_FOUND = "Nothing found."
    const val SEE_ALL = "See all results"
    const val LIBRARY_RESULTS = "← Library results"
    const val ADD_TO_QUEUE = "Add to Queue"
    const val ADD_TO_LIBRARY = "Add to library…"
    const val OPEN_ROOM_FIRST_VIDEO = "Open a room first: Add to Queue adds the video to the room's queue."
    const val OPEN_ROOM_FIRST_SONG = "Open a room first: Add to Queue adds the song to the room's queue."
    const val SEARCH_SUMMARY = "The whole server; your own library first."
    const val TYPE_TO_SEARCH = "Type in the search box at the top."
    const val RESULTS = "Results"

    /** "Adding <title>…" while Add to Queue runs. */
    fun adding(title: String): String = "Adding $title…"
}
