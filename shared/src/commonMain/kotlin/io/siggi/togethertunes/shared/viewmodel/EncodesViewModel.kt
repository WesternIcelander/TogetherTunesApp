package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.JobState
import io.siggi.togethertunes.shared.jobs.AdminJobsApi
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.JobRow
import io.siggi.togethertunes.shared.jobs.JobsApi
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

// The Encodes screen (the web's `/encodes/`, `encodes.ts` + `jobs.ts`; library-and-ingest.md#encode-jobs-page): the
// encode jobs of the items in the user's library in three lists (running and queued in the order the workers take
// them, failed, and finished in the last 24 hours, folded away), polled every few seconds while the screen shows.
// Read only like the web's, except Retry on a failed item that offers it (the item's `you.canRetry`, from the server).
// Administration's Jobs (*admin.jobs*, `jobs.ts` with `admin`) is the same screen over `/api/admin/jobs` with every job,
// each job's log, Retry on every failed job and Cancel (asked) on a queued one.

/** A job row as the screen draws it. */
data class JobRowView(
    val id: String,
    val itemId: String,
    val title: String,
    val artist: String?,
    /** What the job does ("Upload", "Download", …). */
    val kind: String,
    /** "Quick preset" / "Quality preset", or "". */
    val tier: String,
    /** "Encoding 30 %", "Queued, 3rd in line", "Failed after 2 attempts", … */
    val state: String,
    /** The progress bar (running jobs only), 0..1. */
    val progress: Float?,
    /** The item's error (failed jobs). */
    val error: String?,
    /** Queued / Started / Finished / Running for / Took. */
    val times: List<String>,
    /** Retry shows (the item offers it to this user). */
    val canRetry: Boolean = false,
    val retrying: Boolean = false,
    /** Administration: Cancel shows (a queued job). */
    val canCancel: Boolean = false,
    /** Administration: the Log / Hide log button shows. */
    val hasLog: Boolean = false,
    /** Administration: the job's log while it is open ("(no log)" when empty), else null. */
    val log: String? = null,
) {
    /** The item's page. */
    val itemRoute: Route get() = Route.Item(itemId)
}

/** One list. */
data class JobSection(
    /** [JobListState]. */
    val state: String,
    val heading: String,
    val rows: List<JobRowView> = emptyList(),
    val loaded: Boolean = false,
    /** What an empty list says (shown once loaded). */
    val emptyText: String = "",
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
) {
    val empty: Boolean get() = loaded && rows.isEmpty()
}

/** What the Encodes screen shows. */
data class EncodesState(
    val intro: String = JobRules.INTRO,
    val active: JobSection,
    val failed: JobSection,
    /** Finished in the last 24 hours: folded away, fetched only while open. */
    val done: JobSection,
    val doneOpen: Boolean = false,
    /** The low disk space note above the queue, or null. */
    val paused: String? = null,
    val error: String? = null,
    /** What the last action did ("Queued "…" again."). */
    val notice: String? = null,
    /** Administration: the question before Cancel, or null. */
    val cancelQuestion: JobCancelQuestion? = null,
)

/** Cancel the queued job [jobId]? */
data class JobCancelQuestion(val jobId: String, val text: String) {
    val okLabel: String get() = ServerAdminRules.CANCEL_JOB_OK
    val cancelLabel: String get() = ServerAdminRules.KEEP_IT
}

/**
 * The Encodes screen's state and actions over [api]. [show] starts polling every [pollMs] while the screen shows, [hide]
 * stops it; [admin] picks the empty lists' wording (Administration's Jobs). Runs on [scope] (the main thread).
 */
class EncodesViewModel(
    private val api: JobsApi,
    private val scope: CoroutineScope,
    private val admin: Boolean = false,
    private val pollMs: Long = POLL_MS,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val timeText: (Long) -> String = ::dateTimeText,
) {
    private class Section(val state: String) {
        var rows: List<JobRow> = emptyList()
        var cursor: String? = null
        var loaded = false
        var loadingMore = false
    }

    private val active = Section(JobListState.ACTIVE)
    private val failed = Section(JobListState.FAILED)
    private val done = Section(JobListState.DONE)
    private var doneOpen = false
    private var paused = false
    private var error: String? = null
    private var notice: String? = null

    /** Whether each failed item offers Retry to this user (its `you.canRetry`), by item id; looked up once per failure. */
    private val retryable = mutableMapOf<String, Boolean>()
    private val lookingUp = mutableSetOf<String>()
    private val retrying = mutableSetOf<String>()

    /** Administration's calls (every job's log, Retry and Cancel), or null on the Encodes screen. */
    private val adminJobs: AdminJobsApi? = if (admin) api as? AdminJobsApi else null

    /** Administration: the open logs by job id. */
    private val logs = mutableMapOf<String, String>()
    private var cancelQuestion: JobCancelQuestion? = null

    private val loads = Mutex()
    private var poll: Job? = null
    private var shows = 0
    private var closed = false

    private val mutableState = MutableStateFlow(build())

    /** What the screen shows. */
    val state: StateFlow<EncodesState> = mutableState.asStateFlow()

    /** The screen shows: fetch the lists now and every [pollMs] until [hide] (each [show] needs its [hide]). */
    fun show() {
        if (closed) return
        shows++
        if (poll?.isActive == true) return
        poll = scope.launch {
            while (true) {
                refreshNow()
                if (pollMs <= 0) break
                delay(pollMs)
            }
        }
    }

    /** The screen went away: polling stops once nothing shows it. */
    fun hide() {
        shows = maxOf(0, shows - 1)
        if (shows == 0) {
            poll?.cancel()
            poll = null
        }
    }

    /** Fetches every shown list again now. */
    fun refresh() {
        if (closed) return
        scope.launch { refreshNow() }
    }

    /** Folds the finished list open (fetching it) or away. */
    fun setDoneOpen(open: Boolean) {
        if (closed || open == doneOpen) return
        doneOpen = open
        redraw()
        if (open) scope.launch { guarded { load(done, reset = true) } }
    }

    /** Load more of the list [state]. */
    fun loadMore(state: String) {
        val s = section(state) ?: return
        if (closed || s.cursor == null || s.loadingMore) return
        s.loadingMore = true
        redraw()
        scope.launch {
            try {
                guarded { load(s, reset = false) }
            } finally {
                s.loadingMore = false
                redraw()
            }
        }
    }

    /**
     * Retry on a failed row: the item is fetched again (`POST /api/items/{id}/retry`), then the lists reload.
     * Administration retries the job itself (`POST /api/admin/jobs/{id}/retry`).
     */
    fun retry(jobId: String) {
        val row = failed.rows.firstOrNull { it.id == jobId } ?: return
        if (adminJobs != null) {
            adminAction(row.id, row.item.id) {
                adminJobs.retryJob(row.id)
                notice = JobRules.retriedText(row.item.title)
            }
            return
        }
        if (closed || row.item.id in retrying || retryable[row.item.id] != true) return
        retrying += row.item.id
        notice = null
        redraw()
        scope.launch {
            try {
                api.retryItem(row.item.id)
                retryable.remove(row.item.id)
                notice = JobRules.retriedText(row.item.title)
                error = null
                refreshNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = message(e)
            } finally {
                retrying -= row.item.id
                redraw()
            }
        }
    }

    /** Administration: Cancel on a queued row asks first. */
    fun askCancel(jobId: String) {
        val row = active.rows.firstOrNull { it.id == jobId && it.state == JobState.QUEUED } ?: return
        if (closed || adminJobs == null) return
        cancelQuestion = JobCancelQuestion(row.id, ServerAdminRules.cancelJobText(row))
        redraw()
    }

    /** The answer to Cancel's question: [ok] cancels the job (`POST /api/admin/jobs/{id}/cancel`). */
    fun answerCancel(ok: Boolean) {
        val q = cancelQuestion ?: return
        cancelQuestion = null
        redraw()
        val api = adminJobs ?: return
        if (!ok) return
        val row = active.rows.firstOrNull { it.id == q.jobId } ?: return
        adminAction(row.id, row.item.id) {
            api.cancelJob(row.id)
            notice = ServerAdminRules.cancelledText(row.item.title)
        }
    }

    /** Administration: Log opens a job's log (fetched now), Hide log closes it. */
    fun toggleLog(jobId: String) {
        val api = adminJobs ?: return
        if (closed) return
        if (logs.remove(jobId) != null) {
            redraw()
            return
        }
        scope.launch {
            guarded {
                val detail = api.job(jobId)
                logs[jobId] = detail.log.orEmpty()
                redraw()
            }
        }
    }

    /** An Administration action on a row ([block]), then the lists reload; its failure is the screen's error. */
    private fun adminAction(jobId: String, itemId: String, block: suspend () -> Unit) {
        if (closed || itemId in retrying) return
        retrying += itemId
        notice = null
        redraw()
        scope.launch {
            try {
                block()
                error = null
                refreshNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = message(e)
            } finally {
                retrying -= itemId
                redraw()
            }
        }
    }

    /** Stops for good (the frame closed). */
    fun close() {
        closed = true
        poll?.cancel()
        poll = null
    }

    // ---- Loading ----

    private suspend fun refreshNow() {
        guarded {
            coroutineScope {
                listOfNotNull(active, failed, done.takeIf { doneOpen }).map { s -> async { load(s, reset = true) } }.awaitAll()
            }
        }
    }

    /** Runs [block], showing its failure as the screen's error (a success clears it). */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
            if (error != null) {
                error = null
                redraw()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (closed) return
            error = message(e)
            redraw()
        }
    }

    /** Loads the first page again ([reset], as many rows as are shown, up to [MAX_REFRESH]) or the next page. */
    private suspend fun load(s: Section, reset: Boolean) {
        val limit = if (reset) minOf(MAX_REFRESH, maxOf(PAGE, s.rows.size)) else PAGE
        val page = loads.withLock { api.jobs(s.state, if (reset) null else s.cursor, limit) }
        if (closed) return
        s.rows = if (reset) page.items else s.rows + page.items
        s.cursor = page.nextCursor
        s.loaded = true
        if (s === active) paused = page.paused
        redraw()
        if (s === failed && adminJobs == null) lookUpRetries()
    }

    /** Asks the server once per failed item that may offer Retry whether it does for this user. */
    private fun lookUpRetries() {
        for (row in failed.rows) {
            val id = row.item.id
            if (!JobRules.mayOfferRetry(row) || id in retryable || id in lookingUp) continue
            lookingUp += id
            scope.launch {
                try {
                    val item = api.item(id)
                    retryable[id] = item.you.canRetry && item.status == ItemStatus.FAILED
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    retryable[id] = false
                } finally {
                    lookingUp -= id
                    redraw()
                }
            }
        }
    }

    // ---- State ----

    private fun section(state: String): Section? = when (state) {
        JobListState.ACTIVE -> active
        JobListState.FAILED -> failed
        JobListState.DONE -> done
        else -> null
    }

    private fun redraw() {
        if (closed) return
        mutableState.value = build()
    }

    private fun build(): EncodesState {
        val now = nowMs()
        return EncodesState(
            intro = if (admin) ServerAdminRules.JOBS_INTRO else JobRules.INTRO,
            active = view(active, now),
            failed = view(failed, now),
            done = view(done, now),
            doneOpen = doneOpen,
            paused = if (paused) JobRules.PAUSED_TEXT else null,
            error = error,
            notice = notice,
            cancelQuestion = cancelQuestion,
        )
    }

    private fun view(s: Section, now: Long) = JobSection(
        state = s.state,
        heading = JobRules.heading(s.state),
        rows = s.rows.map { rowView(it, now) },
        loaded = s.loaded,
        emptyText = JobRules.emptyText(s.state, admin),
        hasMore = s.cursor != null,
        loadingMore = s.loadingMore,
    )

    private fun rowView(r: JobRow, now: Long) = JobRowView(
        id = r.id,
        itemId = r.item.id,
        title = r.item.title,
        artist = r.item.artist?.ifEmpty { null },
        kind = JobRules.kindText(r.kind),
        tier = JobRules.tierText(r.tier),
        state = JobRules.stateText(r),
        progress = JobRules.progressOf(r),
        error = JobRules.errorOf(r),
        times = JobRules.timeLines(r, now, timeText),
        canRetry = if (adminJobs != null) r.state == JobState.FAILED && !(StoreBuild.enabled && r.item.source == ItemSource.YOUTUBE) else JobRules.mayOfferRetry(r) && retryable[r.item.id] == true,
        retrying = r.item.id in retrying,
        canCancel = adminJobs != null && r.state == JobState.QUEUED,
        hasLog = adminJobs != null,
        log = logs[r.id]?.let { it.ifEmpty { ServerAdminRules.NO_LOG } },
    )

    private fun message(e: Exception): String = (e as? ApiException)?.message?.ifEmpty { null } ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** How often the shown lists are fetched again (the web's 3 s). */
        const val POLL_MS = 3000L

        /** Rows per page (Load more fetches the next). */
        const val PAGE = 50

        /** The most rows one poll fetches again. */
        const val MAX_REFRESH = 200
    }
}
