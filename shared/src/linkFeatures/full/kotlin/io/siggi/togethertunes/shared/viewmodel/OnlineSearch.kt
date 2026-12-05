package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.ExtraApis
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.frame.displayName
import io.siggi.togethertunes.shared.frame.isAlone
import io.siggi.togethertunes.shared.library.OnlineSearchApi
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// Search online (the web's `ytsearch.ts`, `ytrows.ts` and the search page's online section; ui.md "Header search"),
// full builds only (PLAN.md A12): [OnlineResults] (one online search and its rows' actions: Add to Queue in the room
// open here, Add to library… through the frame's Add from link dialog, Open in browser), shared by the dropdown
// ([SearchDropExtrasPart], its [DropMode.EXTRA]) and the search screen's **Online results** section
// ([LibraryListExtras.online]). App strings stay generic (CLAUDE.md): the web's "Search YouTube" is **Search online**,
// its "YouTube" section **Online results**, "Preview on YT" **Open in browser**.

/** Online results the search screen asks for (the server's default). */
const val ONLINE_PAGE_LIMIT = 10

/** Online results the dropdown asks for. */
const val DROPDOWN_ONLINE_LIMIT = 8

/** The online search's texts. */
object OnlineSearchTexts {
    const val SEARCH_ONLINE = LinkTexts.SEARCH_ONLINE
    const val ONLINE_RESULTS = LinkTexts.ONLINE_RESULTS
    const val SEARCHING_ONLINE = LinkTexts.SEARCHING_ONLINE
    const val NO_ONLINE_RESULTS = LinkTexts.NO_ONLINE_RESULTS
    const val DOWNLOAD_NOTE = LinkTexts.DOWNLOAD_NOTE
    const val LINKS_OFF = LinkTexts.LINKS_OFF
}

/**
 * Whether this person may search online: signed in as a user with `library.youtube` (the server leaves it out of
 * `/api/me` while link imports are off).
 */
fun canSearchOnline(signedIn: Boolean, permissions: Collection<String>): Boolean =
    signedIn && IMPORT_LINKS_PERMISSION in permissions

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
    if (you != null && !alone && you.canYoutube && you.restriction == null) add(OnlineAction.ADD_TO_QUEUE)
    add(OnlineAction.ADD_TO_LIBRARY)
}

/**
 * An online search's error: the server's message ([fallback]) as it comes (the hourly limit's "Too many searches
 * in the past hour; try again in …" too), but the app's own words where the web words a code itself without
 * naming a service.
 */
fun onlineErrorText(code: String?, fallback: String): String = when (code) {
    "feature_disabled" -> OnlineSearchTexts.LINKS_OFF
    else -> fallback
}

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
    private val api: OnlineSearchApi,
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
    val allowed: Boolean get() = host != null && host.signedIn && host.hasPermission(IMPORT_LINKS_PERMISSION)

    /** Searches for [q] (trimmed); the rows of an earlier search go. */
    fun search(q: String) {
        if (closed) return
        val query = q.trim()
        val ticket = latest.next()
        job?.cancel()
        mutableState.value = OnlineResultsState(query = query, loading = true, status = OnlineSearchTexts.SEARCHING_ONLINE, actions = actionsNow())
        job = scope.launch {
            try {
                val items = api.onlineSearch(query, limit)
                if (!latest.current(ticket)) return@launch
                mutableState.value = mutableState.value.copy(
                    loading = false,
                    rows = items.map(::onlineRow),
                    status = if (items.isEmpty()) OnlineSearchTexts.NO_ONLINE_RESULTS else "",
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
        if (closed || row.videoId in mutableState.value.busy) return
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
                say(queuedText(outcome, row.title, room.displayName(), OnlineSearchTexts.DOWNLOAD_NOTE))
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
        host?.frameExtras?.addFromLink(AddLinkOptions(url = row.url))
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
            .filter { it != OnlineAction.ADD_TO_LIBRARY || host?.frameExtras?.canAddFromLink == true }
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

/** What the dropdown shows of the online search. */
data class SearchDropExtras(
    /** Search online shows at the top (in the library results, for those who may). */
    val canSearchOnline: Boolean = false,
)

/** The dropdown's online results (shown in [DropMode.EXTRA]). */
class SearchDropExtrasPart internal constructor(scope: CoroutineScope, host: SongHost?, nowMs: () -> Double, apis: ExtraApis) {
    /** The online results; null without the online search's server call. */
    val online: OnlineResults? = apis.onlineSearch?.let { OnlineResults(it, scope, host, DROPDOWN_ONLINE_LIMIT, nowMs) }

    internal fun state(): SearchDropExtras = SearchDropExtras(canSearchOnline = online?.allowed == true)

    internal fun rowCount(): Int = online?.state?.value?.rows?.size ?: 0

    internal fun openRow(index: Int): SongEffect? = online?.state?.value?.rows?.getOrNull(index)?.let { SongEffect.OpenUrl(it.url) }

    internal fun clear() {
        online?.clear()
    }

    internal fun hostChanged() {
        online?.hostChanged()
    }

    internal fun close() {
        online?.close()
    }
}

/** Whether a double-click on an online row adds it: its Add to Queue is shown ([onlineActions]). */
internal fun extraRowDoubleClickAdds(you: RoomStateYou, alone: Boolean): Boolean = OnlineAction.ADD_TO_QUEUE in onlineActions(you, alone)

/** Search online (at the top of the library results): the online results replace them. */
fun SearchDropViewModel.searchOnline() {
    val s = mutableState.value
    val online = extras.online ?: return
    if (!s.open || !online.allowed || s.query.isEmpty()) return
    latest.drop()
    job?.cancel()
    mutableState.value = s.copy(mode = DropMode.EXTRA, active = -1, loading = false)
    online.search(s.query)
}

/** "← Library results": back to the library results (an online answer on its way is dropped). */
fun SearchDropViewModel.backToLibrary() {
    val s = mutableState.value
    if (s.mode != DropMode.EXTRA) return
    extras.online?.clear()
    mutableState.value = s.copy(mode = DropMode.LIBRARY, active = -1)
}

/** An online row's action; Add to library… closes the dropdown (its dialog opens). */
fun SearchDropViewModel.act(row: OnlineRow, action: OnlineAction) {
    if (action == OnlineAction.ADD_TO_LIBRARY) close()
    extras.online?.act(row, action)
}
