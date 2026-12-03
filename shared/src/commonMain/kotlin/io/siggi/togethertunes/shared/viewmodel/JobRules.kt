package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.JobKind
import io.siggi.togethertunes.shared.api.model.JobState
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.JobRow
import kotlin.math.floor
import kotlin.math.roundToLong

// The encode jobs lists' words (the web's `jobtext.ts`: `kindText`, `tierText`, `stateText`, `elapsedText`,
// `PAUSED_TEXT`, `emptyText`; `jobs.ts`'s headings and times column), with the app's rule that no online service is
// named (CLAUDE.md): a download job is "Download", not the service's. `ordinal` and `ingestText` are in ItemRules.
object JobRules {
    /** The screen's introduction (the web's Encodes page). */
    const val INTRO = "The encode jobs of the items in your library: what is encoding now, what is queued (and how many jobs " +
        "are ahead of it), what failed and what finished in the last 24 hours. The lists update every few seconds."

    const val ACTIVE_HEADING = "Encoding now and queued"
    const val FAILED_HEADING = "Failed"
    const val DONE_HEADING = "Finished in the last 24 hours"
    const val LOAD_MORE = "Load more"
    const val RETRY = "Retry"

    /** The note above the queue while workers hold back queued jobs (`PAUSED_TEXT`). */
    const val PAUSED_TEXT = "The server is low on disk space: queued jobs wait until there is room again (running jobs carry on)."

    /** What a job does, for people (`kindText`; a download isn't named after the service). */
    fun kindText(kind: String): String = when (kind) {
        JobKind.UPLOAD -> "Upload"
        JobKind.YOUTUBE -> "Download"
        JobKind.REFETCH -> "Refetch"
        JobKind.REENCODE -> "Re-encode (new output profile)"
        JobKind.QUALITY -> "Quality re-encode"
        JobKind.TRIM -> "Trim"
        else -> kind
    }

    /** The preset tier, or "" when the job decides when it starts (`tierText`). */
    fun tierText(tier: String?): String = when (tier) {
        "quick" -> "Quick preset" // not-ui (wire value)
        "quality" -> "Quality preset" // not-ui (wire value)
        else -> ""
    }

    /** The state column: "Running 42%", "Queued, 3rd in line", "Failed after 2 attempts", "Done" (`stateText`). */
    fun stateText(row: JobRow): String = when (row.state) {
        JobState.RUNNING -> {
            val attempt = if (row.attempts > 1) " (attempt " + row.attempts + ")" else ""
            if (row.step != null) {
                ingestText(IngestStatus(JobState.RUNNING, row.kind, step = row.step, progress = row.stepProgress)) + attempt
            } else {
                "Running " + floor(row.progress.coerceIn(0.0, 1.0) * 100).toInt() + "%" + attempt
            }
        }
        JobState.QUEUED -> row.position?.let { "Queued, " + ordinal(it) + " in line" } ?: "Queued"
        JobState.FAILED -> "Failed" + if (row.attempts > 1) " after " + row.attempts + " attempts" else ""
        JobState.DONE -> "Done"
        else -> row.state
    }

    /** How long a running or finished job has taken, as "12 s", "3 min 05 s", "1 h 02 min"; "" if unknown (`elapsedText`). */
    fun elapsedText(row: JobRow, now: Long): String {
        val started = row.startedAt ?: return ""
        if (row.state == JobState.QUEUED) return ""
        val end = if (row.state == JobState.RUNNING) now else row.finishedAt ?: return ""
        val s = maxOf(0L, ((end - started) / 1000.0).roundToLong())
        if (s < 60) return "$s s"
        val m = s / 60
        if (m < 60) return m.toString() + " min " + (s % 60).toString().padStart(2, '0') + " s"
        return (m / 60).toString() + " h " + (m % 60).toString().padStart(2, '0') + " min"
    }

    /** What the screen says when a list is empty (`emptyText`); [admin]: every job, else the user's library's. */
    fun emptyText(state: String, admin: Boolean): String {
        val whose = if (admin) "" else " for items in your library"
        return when (state) {
            JobListState.ACTIVE -> "Nothing is encoding or queued$whose."
            JobListState.FAILED -> "No failed jobs$whose."
            else -> "No jobs finished in the last 24 hours$whose."
        }
    }

    /** A list's heading. */
    fun heading(state: String): String = when (state) {
        JobListState.ACTIVE -> ACTIVE_HEADING
        JobListState.FAILED -> FAILED_HEADING
        else -> DONE_HEADING
    }

    /** The times column's lines: queued, started, finished, and how long it ran or took (`jobs.ts` `times`). */
    fun timeLines(row: JobRow, now: Long, timeText: (Long) -> String): List<String> = buildList {
        add("Queued " + timeText(row.createdAt))
        if (row.startedAt != null && row.state != JobState.QUEUED) add("Started " + timeText(row.startedAt))
        row.finishedAt?.let { add("Finished " + timeText(it)) }
        val took = elapsedText(row, now)
        if (took.isNotEmpty()) add((if (row.state == JobState.RUNNING) "Running for " else "Took ") + took)
    }

    /** The progress bar's value (running jobs only), 0..1. */
    fun progressOf(row: JobRow): Float? = if (row.state == JobState.RUNNING) row.progress.coerceIn(0.0, 1.0).toFloat() else null

    /** The item's error under a failed job. */
    fun errorOf(row: JobRow): String? = if (row.state == JobState.FAILED) row.item.error?.ifEmpty { null } else null

    /**
     * Whether a row's item may offer Retry at all: a failed job of an item that failed and was fetched from a link (a
     * failed upload's file isn't kept), never in a store build (it fetches the link again). Whether this user may retry it is the item's `you.canRetry`, from the server.
     */
    fun mayOfferRetry(row: JobRow): Boolean =
        !StoreBuild.enabled && row.state == JobState.FAILED && row.item.status == ItemStatus.FAILED && row.item.source == ItemSource.YOUTUBE

    /** After Retry. */
    fun retriedText(title: String): String = "Queued \"$title\" again."
}
