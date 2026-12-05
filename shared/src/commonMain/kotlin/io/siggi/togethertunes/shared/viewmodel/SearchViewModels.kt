package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.ExtraApis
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
// - [SearchDropViewModel]: the header field's dropdown (the wide header; the narrow Search tab's bar): 1 s after
//   the last keystroke the library results, the keyboard, clicks and double-clicks, the song menu (as in the
//   lists, without Select) and See all results. Another kind of results ([DropMode.EXTRA]) is the build's
//   ([SearchDropExtrasPart]).
// The search screen's library results are a library list (LibraryListViewModel for Route.Search).
// UI-free: every platform draws the states and calls the actions.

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
    /** What only some builds' dropdowns show. */
    val extras: SearchDropExtras = SearchDropExtras(),
)

/**
 * The header search's dropdown ([state]; the library rows' menus and adds are [songs]', the other kind of results
 * [extras]'). [input] is every change of the field's text; [navigate] opens a screen (an item, the search screen).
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
    extraApis: ExtraApis = ExtraApis(),
) {
    private val absoluteUrl: (String) -> String = library::absoluteUrl
    internal val latest = Latest()
    private var timer: Job? = null
    internal var job: Job? = null
    private var text = ""

    internal val mutableState = MutableStateFlow(SearchDropState())

    val state: StateFlow<SearchDropState> = mutableState.asStateFlow()

    /** The other kind of results (shown in [DropMode.EXTRA]). */
    val extras: SearchDropExtrasPart = SearchDropExtrasPart(scope, host, nowMs, extraApis)

    /** The library rows' interactions: the song menu (without Select), double-click adds, their notices. */
    val songs: SongInteractions =
        SongInteractions(Route.Search(), library, scope, host, { mutableState.value.rows }, nowMs, canSelect = false)

    /** The rows ↑/↓ and Enter move through in the shown mode. */
    val rowCount: Int get() = if (mutableState.value.mode == DropMode.LIBRARY) mutableState.value.rows.size else extras.rowCount()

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
        extras.clear()
        songs.closeMenu()
        mutableState.value = SearchDropState(extras = extras.state())
    }

    /** ↑ ([dir] -1) or ↓ (+1) in the field. */
    fun move(dir: Int) {
        val s = mutableState.value
        if (!s.open) return
        mutableState.value = s.copy(active = moveActive(s.active, rowCount, dir))
    }

    /**
     * Enter in the field: opens the marked row (another kind's row may come back as an effect), else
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

    /** Opens the row [index] of the shown mode: a library row's item page, or what the other kind's row opens (returned). */
    fun openRow(index: Int): SongEffect? {
        val s = mutableState.value
        if (s.mode == DropMode.LIBRARY) {
            val row = s.rows.getOrNull(index) ?: return null
            close()
            navigate(row.route)
            return null
        }
        return extras.openRow(index)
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

    /** The menu's entry chosen on a library row: as in the lists; Open closes the dropdown. */
    fun choose(entry: SongMenuEntry, wide: Boolean): SongEffect? = songs.choose(entry, wide) { route ->
        close()
        navigate(route)
    }

    /** The room open here or the account's rights changed: what depends on them follows. */
    fun hostChanged() {
        val e = extras.state()
        if (mutableState.value.extras != e) mutableState.value = mutableState.value.copy(extras = e)
        extras.hostChanged()
    }

    fun stop() {
        timer?.cancel()
        latest.drop()
        job?.cancel()
        extras.close()
        songs.close()
    }

    private fun searchLibrary(q: String) {
        val ticket = latest.next()
        extras.clear()
        mutableState.value = SearchDropState(
            open = true,
            query = q,
            loading = true,
            status = dropStatus(true, 0),
            extras = extras.state(),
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
