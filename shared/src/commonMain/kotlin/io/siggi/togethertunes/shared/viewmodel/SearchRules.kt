package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.VideoCandidate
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

/** Online results the search screen asks for (the server's default). */
const val ONLINE_PAGE_LIMIT = 10

/** Online results the dropdown asks for. */
const val DROPDOWN_ONLINE_LIMIT = 8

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

/** What the dropdown shows: the library results or the online results. */
enum class DropMode { LIBRARY, ONLINE }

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
 * as double-click does in the lists: a library row when the person may request from the library there, an
 * online row when its Add to Queue is shown ([onlineActions]). Never while banned or timed out there.
 */
fun rowDoubleClickAdds(mode: DropMode, you: RoomStateYou?, alone: Boolean = false): Boolean {
    if (you == null || you.restriction != null) return false
    if (mode == DropMode.ONLINE) return OnlineAction.ADD_TO_QUEUE in onlineActions(you, alone)
    return you.canRequest && you.canRequestLibrary
}

// ---- Online results ----

/**
 * Whether this person may search online: signed in as a user with `library.youtube` (the server leaves it out of
 * `/api/me` while link imports are off). Never in a store build ([StoreBuild]).
 */
fun canSearchOnline(signedIn: Boolean, permissions: Collection<String>): Boolean =
    !StoreBuild.enabled && signedIn && FrameViewModel.IMPORT_LINKS_PERMISSION in permissions

/** The line under an online result's title: uploader · length, the known parts only. */
fun onlineDetail(r: VideoCandidate): String =
    listOf(r.channel.orEmpty(), videoLengthText(r.durationMs)).filter { it.isNotEmpty() }.joinToString(" · ")

/** An online result's row: its texts, its still and the watch page ("Open in browser", Add to library…, drags). */
data class OnlineRow(
    val videoId: String,
    val title: String,
    /** "uploader · length" (empty when neither is known). */
    val detail: String,
    /** The still to show (absolute; load it without the account's headers, it isn't the server's). */
    val thumbnail: String,
    /** The watch page. */
    val url: String,
    /** "Open in browser". */
    val preview: String = VIDEO_PREVIEW_LABEL,
)

fun onlineRow(r: VideoCandidate): OnlineRow =
    OnlineRow(r.videoId, r.title, onlineDetail(r), thumbnailSrc(r), videoPreviewUrl(r.videoId))

/** An online result's actions. */
enum class OnlineAction(val label: String) {
    ADD_TO_QUEUE(SearchTexts.ADD_TO_QUEUE),
    ADD_TO_LIBRARY(SearchTexts.ADD_TO_LIBRARY),
}

/**
 * An online result's actions: **Add to Queue** when a room is open here ([you]: its `you`) and the person may
 * request links in it (not banned or timed out there), then **Add to library…** (anyone who may search may
 * import links). Local alone mode ([alone]) has no Add to Queue: its queue is on the device and takes only
 * library items (the web's alone room is a server room); Add to library… adds the video first.
 */
fun onlineActions(you: RoomStateYou?, alone: Boolean = false): List<OnlineAction> = buildList {
    if (you != null && !alone && !StoreBuild.enabled && you.canYoutube && you.restriction == null) add(OnlineAction.ADD_TO_QUEUE)
    add(OnlineAction.ADD_TO_LIBRARY)
}

/**
 * What Add to Queue did, for the notice; [link]: a link (a new video plays once it has been downloaded), else a
 * library item.
 */
fun queuedText(outcome: QueueOutcome, title: String, roomName: String, link: Boolean = true): String = when (outcome) {
    QueueOutcome.SUGGESTED -> "$title suggested to $roomName."
    QueueOutcome.PLAYING -> "Playing $title."
    QueueOutcome.ADDED -> "$title added to $roomName." + if (link) " " + SearchTexts.DOWNLOAD_NOTE else ""
}

/**
 * An online search's error: the server's message ([fallback]) as it comes (the hourly limit's "Too many searches
 * in the past hour; try again in …" too), but the app's own words where the web words a code itself without
 * naming a service.
 */
fun onlineErrorText(code: String?, fallback: String): String = when (code) {
    "feature_disabled" -> SearchTexts.LINKS_OFF
    else -> fallback
}

/** The search's texts (the web's, with generic words for the online parts). */
object SearchTexts {
    const val SEARCHING = "Searching…"
    const val NOTHING_FOUND = "Nothing found."
    const val SEE_ALL = "See all results"
    const val SEARCH_ONLINE = LinkTexts.SEARCH_ONLINE
    const val LIBRARY_RESULTS = "← Library results"
    const val ONLINE_RESULTS = LinkTexts.ONLINE_RESULTS
    const val SEARCHING_ONLINE = LinkTexts.SEARCHING_ONLINE
    const val NO_ONLINE_RESULTS = LinkTexts.NO_ONLINE_RESULTS
    const val ADD_TO_QUEUE = "Add to Queue"
    const val ADD_TO_LIBRARY = "Add to library…"
    const val DOWNLOAD_NOTE = LinkTexts.DOWNLOAD_NOTE
    const val LINKS_OFF = LinkTexts.LINKS_OFF
    const val OPEN_ROOM_FIRST_VIDEO = "Open a room first: Add to Queue adds the video to the room's queue."
    const val OPEN_ROOM_FIRST_SONG = "Open a room first: Add to Queue adds the song to the room's queue."
    const val SEARCH_SUMMARY = "The whole server; your own library first."
    const val TYPE_TO_SEARCH = "Type in the search box at the top."
    const val RESULTS = "Results"

    /** "Adding <title>…" while Add to Queue runs. */
    fun adding(title: String): String = "Adding $title…"
}
