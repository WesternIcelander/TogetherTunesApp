package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.frame.displayName
import io.siggi.togethertunes.shared.frame.isAlone
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.SearchApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// The search's view models (the web's `searchbox.ts`, `ytrows.ts` and the search page's online section in
// `libview.ts`; ui.md "Header search"), on the rules of SearchRules.kt:
// - [OnlineResults]: one online search and its rows' actions (Add to Queue in the room open here, Add to
//   library… through the frame's Add from link dialog, Open in browser), shared by the dropdown and the search
//   screen's **Online results** section.
// - [SearchDropViewModel]: the header field's dropdown (the wide header; the narrow Search tab's bar): 1 s after
//   the last keystroke the library results, **Search online** / "← Library results", the keyboard, clicks and
//   double-clicks, the song menu (as in the lists, without Select) and See all results.
// The search screen's library results are a library list (LibraryListViewModel for Route.Search).
// UI-free: every platform draws the states and calls the actions.

/** What an online search shows. */
data class OnlineResultsState(
    /** The text searched for ("" before the first search). */
    val query: String = "",
    val loading: Boolean = false,
    val rows: List<OnlineRow> = emptyList(),
    /** "Searching online…" while loading, "Nothing found online." when empty, else "". */
    val status: String = "",
    /** Why the search failed (the server's message, e.g. the hourly limit). */
    val error: String? = null,
    /** The rows' actions in the room open here (the same for every row). */
    val actions: List<OnlineAction> = emptyList(),
    /** The rows whose Add to Queue is running (its button is disabled), by video ID. */
    val busy: Set<String> = emptySet(),
    /** What the last action did ("Firework added to Den. …"), or why it failed ([noticeError]). */
    val notice: String? = null,
    val noticeError: Boolean = false,
)

/**
 * One online search at a time ([search]; an older answer is dropped) with [limit] results, and the rows' actions.
 * [host] is the frame: the room open here, the account's rights and the Add from link dialog. Runs on [scope]
 * (the main thread).
 */
class OnlineResults(
    private val api: SearchApi,
    private val scope: CoroutineScope,
    private val host: SongHost?,
    private val limit: Int = ONLINE_PAGE_LIMIT,
    private val nowMs: () -> Double = MonotonicClock::nowMs,
) {
    private val latest = Latest()
    private var job: Job? = null
    private var closed = false
    private var lastClickId: String? = null
    private var lastClickAt = Double.NEGATIVE_INFINITY

    private val mutableState = MutableStateFlow(OnlineResultsState(actions = actionsNow()))

    val state: StateFlow<OnlineResultsState> = mutableState.asStateFlow()

    /** Whether this person may search online (a user with `library.youtube`). */
    val allowed: Boolean get() = !StoreBuild.enabled && host != null && host.signedIn && host.canImportLinks

    /** Searches for [q] (trimmed); the rows of an earlier search go. Never in a store build ([StoreBuild]). */
    fun search(q: String) {
        if (closed || StoreBuild.enabled) return
        val query = q.trim()
        val ticket = latest.next()
        job?.cancel()
        mutableState.value = OnlineResultsState(query = query, loading = true, status = SearchTexts.SEARCHING_ONLINE, actions = actionsNow())
        job = scope.launch {
            try {
                val items = api.onlineSearch(query, limit)
                if (!latest.current(ticket)) return@launch
                mutableState.value = mutableState.value.copy(
                    loading = false,
                    rows = items.map(::onlineRow),
                    status = if (items.isEmpty()) SearchTexts.NO_ONLINE_RESULTS else "",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!latest.current(ticket)) return@launch
                val text = if (e is ApiException) onlineErrorText(e.code, e.message) else message(e)
                mutableState.value = mutableState.value.copy(loading = false, status = "", error = text)
            }
        }
    }

    /** Drops the shown search and any answer on its way. */
    fun clear() {
        latest.drop()
        job?.cancel()
        job = null
        mutableState.value = OnlineResultsState(actions = actionsNow())
    }

    /** The room open here or the account's rights changed: the rows' actions follow. */
    fun hostChanged() {
        if (closed) return
        val a = actionsNow()
        if (a != mutableState.value.actions) mutableState.value = mutableState.value.copy(actions = a)
    }

    /** Whether a double-click on a row adds it (its Add to Queue is shown). */
    fun doubleClickAdds(): Boolean = OnlineAction.ADD_TO_QUEUE in mutableState.value.actions

    /**
     * A click (tap) on [row] itself (not its buttons): a second one on the same row within [OPEN_CLICK_DELAY_MS] is a
     * double-click, which does its Add to Queue where that is shown. Returns whether it added.
     */
    fun click(row: OnlineRow): Boolean {
        if (closed) return false
        val now = nowMs()
        if (lastClickId == row.videoId && now - lastClickAt <= OPEN_CLICK_DELAY_MS) {
            lastClickId = null
            if (!doubleClickAdds()) return false
            addToQueue(row)
            return true
        }
        lastClickId = row.videoId
        lastClickAt = now
        return false
    }

    /** [action] on [row]. */
    fun act(row: OnlineRow, action: OnlineAction) = when (action) {
        OnlineAction.ADD_TO_QUEUE -> addToQueue(row)
        OnlineAction.ADD_TO_LIBRARY -> addToLibrary(row)
    }

    /** Add to Queue: the room's request path (`queue.add {youtubeUrl}`), with the notice. */
    fun addToQueue(row: OnlineRow) {
        if (closed || StoreBuild.enabled || row.videoId in mutableState.value.busy) return
        val room = host?.room
        if (room == null) {
            say(SearchTexts.OPEN_ROOM_FIRST_VIDEO, error = true)
            return
        }
        say(SearchTexts.adding(row.title))
        update { it.copy(busy = it.busy + row.videoId) }
        scope.launch {
            try {
                val outcome = queueLink(room, row.url)
                say(queuedText(outcome, row.title, room.displayName()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say(row.title + ": " + message(e), error = true)
            } finally {
                update { it.copy(busy = it.busy - row.videoId) }
            }
        }
    }

    /** Add to library…: the Add from link dialog with the row's link (its type question included). */
    fun addToLibrary(row: OnlineRow) {
        if (closed) return
        host?.addFromLink(AddLinkOptions(url = row.url))
    }

    /** Shows [text] as the notice (an [error] in the error colour). */
    fun say(text: String, error: Boolean = false) = update { it.copy(notice = text, noticeError = error) }

    fun close() {
        closed = true
        latest.drop()
        job?.cancel()
    }

    private fun actionsNow(): List<OnlineAction> {
        val room = host?.room
        val you = room?.state?.value?.room?.you
        return onlineActions(if (room == null) null else you, room?.isAlone() == true)
            .filter { it != OnlineAction.ADD_TO_LIBRARY || host?.canAddFromLink == true }
    }

    private fun update(f: (OnlineResultsState) -> OnlineResultsState) {
        mutableState.value = f(mutableState.value)
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR
}

/** Asks [room] to add the link [url] (`queue.add {youtubeUrl}`, the room's normal request / suggest path). */
suspend fun queueLink(room: FrameRoom, url: String): QueueOutcome {
    val ack = room.request(buildJsonObject {
        put("type", "queue.add")
        put("youtubeUrl", url) // not-ui
    })
    return if ((ack["state"] as? JsonPrimitive)?.contentOrNull == "suggested") QueueOutcome.SUGGESTED else QueueOutcome.ADDED
}

/** What the header search's dropdown shows. */
data class SearchDropState(
    val open: Boolean = false,
    val mode: DropMode = DropMode.LIBRARY,
    /** The text the shown results are for. */
    val query: String = "",
    val loading: Boolean = false,
    /** The library results (cover, title, artist), keys "0", "1", …. */
    val rows: List<LibraryRow> = emptyList(),
    /** The marked row (↑/↓), -1: none. */
    val active: Int = -1,
    /** "Searching…" / "Nothing found." in the library results, else "". */
    val status: String = "",
    /** Why the library search failed. */
    val error: String? = null,
    /** Search online shows at the top (in the library results, for those who may). */
    val canSearchOnline: Boolean = false,
)

/**
 * The header search's dropdown ([state]; the online results are [online]'s, the library rows' menus and adds
 * [songs]'). [input] is every change of the field's text; [navigate] opens a screen (an item, the search screen).
 * Runs on [scope] (the main thread).
 */
class SearchDropViewModel(
    private val api: SearchApi,
    library: LibraryApi,
    private val scope: CoroutineScope,
    private val host: SongHost?,
    private val navigate: (Route) -> Unit,
    nowMs: () -> Double = MonotonicClock::nowMs,
    private val delayMs: Long = SEARCH_DELAY_MS,
) {
    private val absoluteUrl: (String) -> String = library::absoluteUrl
    private val latest = Latest()
    private var timer: Job? = null
    private var job: Job? = null
    private var text = ""

    private val mutableState = MutableStateFlow(SearchDropState())

    val state: StateFlow<SearchDropState> = mutableState.asStateFlow()

    /** The online results (shown in [DropMode.ONLINE]). */
    val online: OnlineResults = OnlineResults(api, scope, host, DROPDOWN_ONLINE_LIMIT, nowMs)

    /** The library rows' interactions: the song menu (without Select), double-click adds, their notices. */
    val songs: SongInteractions =
        SongInteractions(Route.Search(), library, scope, host, { mutableState.value.rows }, nowMs, canSelect = false)

    /** The rows ↑/↓ and Enter move through in the shown mode. */
    val rowCount: Int get() = if (mutableState.value.mode == DropMode.LIBRARY) mutableState.value.rows.size else online.state.value.rows.size

    /** The field's text changed: the dropdown closes and searches again 1 s later (2 or more characters). */
    fun input(newText: String) {
        text = newText
        close()
        timer?.cancel()
        val q = dropdownQuery(newText) ?: return
        timer = scope.launch {
            delay(delayMs)
            timer = null
            searchLibrary(q)
        }
    }

    /** Whether a search is waiting for the typing to stop. */
    val pending: Boolean get() = timer != null

    /** Escape: stops the wait and closes the dropdown. */
    fun escape() {
        timer?.cancel()
        timer = null
        close()
    }

    /** Closes the dropdown (an answer still on its way is dropped). Typing again, a click outside, a view change. */
    fun close() {
        latest.drop()
        job?.cancel()
        online.clear()
        songs.closeMenu()
        mutableState.value = SearchDropState(canSearchOnline = online.allowed)
    }

    /** ↑ ([dir] -1) or ↓ (+1) in the field. */
    fun move(dir: Int) {
        val s = mutableState.value
        if (!s.open) return
        mutableState.value = s.copy(active = moveActive(s.active, rowCount, dir))
    }

    /**
     * Enter in the field: opens the marked row (an online row's watch page comes back to open in the browser), else
     * the full search screen for the field's text.
     */
    fun enter(): SongEffect? {
        timer?.cancel()
        timer = null
        val s = mutableState.value
        if (s.open && enterAction(s.active, rowCount) == EnterAction.ROW) return openRow(s.active)
        close()
        navigate(searchRoute(text))
        return null
    }

    /** See all results: the full search screen. */
    fun seeAll() {
        val q = mutableState.value.query.ifEmpty { text.trim() }
        timer?.cancel()
        timer = null
        close()
        if (q.isNotEmpty()) navigate(searchRoute(q))
    }

    /** Opens the row [index] of the shown mode: a library row's item page, or an online row's watch page (returned). */
    fun openRow(index: Int): SongEffect? {
        val s = mutableState.value
        if (s.mode == DropMode.LIBRARY) {
            val row = s.rows.getOrNull(index) ?: return null
            close()
            navigate(row.route)
            return null
        }
        val row = online.state.value.rows.getOrNull(index) ?: return null
        return SongEffect.OpenUrl(row.url)
    }

    /** Whether a double-click on a row of the shown mode adds it to the room open here. */
    fun doubleClickAdds(): Boolean {
        val room = host?.room ?: return false
        return rowDoubleClickAdds(mutableState.value.mode, room.state.value?.room?.you, room.isAlone())
    }

    /**
     * A click (tap) on the library row [index]: where a double-click would add it, it opens after the lists' wait (a
     * second click in that time is the double-click, which adds it); otherwise it opens at once.
     */
    fun clickRow(index: Int) {
        val s = mutableState.value
        val row = s.rows.getOrNull(index) ?: return
        if (s.mode != DropMode.LIBRARY) return
        if (!doubleClickAdds()) {
            openRow(index)
            return
        }
        songs.click(row, Mods.NONE, onTitle = true, wide = false) { route ->
            if (mutableState.value.open) close()
            navigate(route)
        }
    }

    /** Search online (at the top of the library results): the online results replace them. */
    fun searchOnline() {
        val s = mutableState.value
        if (!s.open || !online.allowed || s.query.isEmpty()) return
        latest.drop()
        job?.cancel()
        mutableState.value = s.copy(mode = DropMode.ONLINE, active = -1, loading = false)
        online.search(s.query)
    }

    /** "← Library results": back to the library results (an online answer on its way is dropped). */
    fun backToLibrary() {
        val s = mutableState.value
        if (s.mode != DropMode.ONLINE) return
        online.clear()
        mutableState.value = s.copy(mode = DropMode.LIBRARY, active = -1)
    }

    /** An online row's action; Add to library… closes the dropdown (its dialog opens). */
    fun act(row: OnlineRow, action: OnlineAction) {
        if (action == OnlineAction.ADD_TO_LIBRARY) close()
        online.act(row, action)
    }

    /** The menu's entry chosen on a library row: as in the lists; Open closes the dropdown. */
    fun choose(entry: SongMenuEntry, wide: Boolean): SongEffect? = songs.choose(entry, wide) { route ->
        close()
        navigate(route)
    }

    /** The room open here or the account's rights changed: Search online and the online rows' actions follow. */
    fun hostChanged() {
        val allowed = online.allowed
        if (mutableState.value.canSearchOnline != allowed) mutableState.value = mutableState.value.copy(canSearchOnline = allowed)
        online.hostChanged()
    }

    fun stop() {
        timer?.cancel()
        latest.drop()
        job?.cancel()
        online.close()
        songs.close()
    }

    private fun searchLibrary(q: String) {
        val ticket = latest.next()
        online.clear()
        mutableState.value = SearchDropState(
            open = true,
            query = q,
            loading = true,
            status = dropStatus(true, 0),
            canSearchOnline = online.allowed,
        )
        job = scope.launch {
            try {
                val page = api.search(q, emptyList(), null, DROPDOWN_LIMIT)
                if (!latest.current(ticket)) return@launch
                val rows = page.items.mapIndexed { i, r -> itemRow(r.item, i + 1, "", i.toString(), absoluteUrl) }
                mutableState.value = mutableState.value.copy(loading = false, rows = rows, status = dropStatus(false, rows.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!latest.current(ticket)) return@launch
                mutableState.value = mutableState.value.copy(loading = false, status = "",
                    error = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR)
            }
        }
    }
}
