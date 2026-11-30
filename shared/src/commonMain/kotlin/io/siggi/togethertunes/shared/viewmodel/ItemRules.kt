package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.IngestStep
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.ItemPin
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.JobKind
import io.siggi.togethertunes.shared.api.model.JobState
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.MediaType
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.floor
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

// The item page's words (the web's `jobtext.ts` ingest texts, `media.ts` `kindLabel` / `jobSummary` / the status
// badge, `views.ts` `pinText` and `mediatypes.ts` `allowedTypes` / `stillImageWarning`), with the app's rule that
// no online service is named (CLAUDE.md): a download job is "Download", not the service's.

/** What the ingest of an item that isn't ready is doing (`IngestStatus`). */
data class IngestStatus(
    /** `queued`, `running` or `failed`. */
    val state: String,
    val kind: String? = null,
    /** 1-based place in the whole ingest queue (queued only). */
    val position: Int? = null,
    /** [IngestStep]. */
    val step: String? = null,
    /** The step's own progress, 0..1. */
    val progress: Double? = null,
    /** A short reason (failed only). */
    val error: String? = null,
)

/** "1st", "2nd", "3rd", "11th" (`ordinal`). */
fun ordinal(n: Int): String {
    val tens = n % 100
    if (tens in 11..13) return n.toString() + "th"
    return n.toString() + when (n % 10) {
        1 -> "st"
        2 -> "nd"
        3 -> "rd"
        else -> "th"
    }
}

private fun percent(p: Double?): String {
    val v = if (p == null || !p.isFinite()) 0.0 else p.coerceIn(0.0, 1.0)
    return floor(v * 100).toInt().toString() + " %"
}

/**
 * The words for an item's ingest, the same on the room, the lists and the item page (`ingestText`): "Waiting to
 * download (3rd in line)", "Downloading 45 %", "Encoding 30 %", "Finishing…", "Failed: <short reason>". Nothing known
 * yet reads as waiting.
 */
fun ingestText(s: IngestStatus?): String {
    if (s == null) return "Waiting to download"
    return when (s.state) {
        JobState.RUNNING -> when (s.step) {
            IngestStep.DOWNLOAD -> "Downloading " + percent(s.progress)
            IngestStep.ENCODE -> "Encoding " + percent(s.progress)
            IngestStep.FINISH -> "Finishing…"
            else -> "Starting…"
        }
        JobState.FAILED -> if (!s.error.isNullOrEmpty()) "Failed: " + s.error else "Failed"
        else -> {
            val download = s.kind == null || s.kind == JobKind.YOUTUBE || s.kind == JobKind.REFETCH
            (if (download) "Waiting to download" else "Waiting to encode") + (s.position?.let { " (" + ordinal(it) + " in line)" } ?: "")
        }
    }
}

/** An item's latest job as an [IngestStatus]; null once it is done (`jobIngestStatus`). */
fun jobIngestStatus(job: JobView, itemError: String? = null): IngestStatus? = when (job.state) {
    JobState.QUEUED -> IngestStatus(JobState.QUEUED, job.kind)
    JobState.RUNNING -> IngestStatus(JobState.RUNNING, job.kind, step = job.step, progress = job.stepProgress)
    JobState.FAILED -> IngestStatus(JobState.FAILED, job.kind, error = itemError)
    else -> null
}

/** A queued or running job (downloading, encoding). */
fun jobBusy(job: JobView?): Boolean = job != null && (job.state == JobState.QUEUED || job.state == JobState.RUNNING)

/** Whether ingest may still change the item's status (`inProgress`). */
fun ingestInProgress(status: String): Boolean = status == ItemStatus.PENDING || status == ItemStatus.PROCESSING

/** A job kind's name; a download is "Download" (the web names the service). */
fun jobKindText(kind: String): String = when (kind) {
    JobKind.UPLOAD -> "Upload"
    JobKind.YOUTUBE -> "Download"
    JobKind.REENCODE -> "Re-encode"
    JobKind.REFETCH -> "Refetch"
    JobKind.QUALITY -> "Quality re-encode"
    JobKind.TRIM -> "Trim"
    else -> kind
}

/** A short line about a job (`jobSummary`): "Download: running, 42%", "Upload: queued", "Trim: failed after 2 attempts". */
fun jobSummary(job: JobView): String {
    val kind = jobKindText(job.kind)
    return when (job.state) {
        JobState.QUEUED -> "$kind: queued"
        JobState.RUNNING -> "$kind: running, " + floor(job.progress * 100).toInt() + "%"
        JobState.DONE -> "$kind: done"
        JobState.FAILED -> "$kind: failed" + if (job.attempts > 1) " after " + job.attempts + " attempts" else ""
        else -> kind + ": " + job.state
    }
}

/** An item status's words for its badge (`STATUS_TEXT`); null for a ready item. */
fun statusText(status: String): String? = when (status) {
    ItemStatus.READY -> null
    ItemStatus.PENDING -> "Waiting"
    ItemStatus.PROCESSING -> "Processing"
    ItemStatus.FAILED -> "Failed"
    ItemStatus.PURGED -> "Media expired"
    else -> status
}

/**
 * The badge after the item's title (`ingestBadge`): what ingest is doing once the item's job is known ("Downloading
 * 45 %"), else the status's words; null for a ready item.
 */
fun ingestBadge(status: String, job: JobView?): String? {
    if (ingestInProgress(status) && job != null) jobIngestStatus(job)?.let { return ingestText(it) }
    return statusText(status)
}

/** "Audio", "Audio (from video)", "Movie", "Show episode: Name S1 E2" (`kindLabel`). */
fun kindLabel(kind: String, mediaType: String, show: io.siggi.togethertunes.shared.api.model.ShowInfo?): String {
    if (kind == ItemKind.VIDEO && mediaType == MediaType.AUDIO) return "Audio (from video)"
    if (kind == ItemKind.AUDIO) return "Audio"
    var label = mediaTypeLabel(mediaType)
    if (show != null) label += ": " + show.name + (show.season?.let { " S$it" } ?: "") + " E" + show.episode
    return label
}

fun kindLabel(item: ItemDetails): String = kindLabel(item.kind, item.mediaType, item.show)

/** The Pinned field: when it was pinned and what that means; null while not pinned (`pinText`). */
fun pinText(pinned: ItemPin?, formatTime: (Long) -> String): String? =
    pinned?.let { formatTime(it.pinnedAt) + " (its media is never deleted automatically)" }

/** The media types an item may get (`allowedTypes`): an audio item only `audio`, unless it is a still image whose video is kept. */
fun allowedTypes(kind: String, videoKept: Boolean = false): List<String> =
    if (kind == ItemKind.AUDIO && !videoKept) listOf(MediaType.AUDIO) else MEDIA_TYPES

/**
 * The warning for an item detected as a still image while its video is kept (`stillImageWarning`), with the
 * deletion time already formatted. An upload's video is gone for good after that; a fetched item's can be fetched again.
 */
fun stillImageWarning(source: String, deletedAt: String): String =
    "This video was detected as a still image, so it plays as audio. Its video part will be deleted at " + deletedAt +
        if (source == ItemSource.UPLOAD) {
            " unless you undo this (Undo, or choose a video media type); after that it can't be brought back."
        } else {
            " unless you undo this (Undo, or choose a video media type)."
        }

/** "Nov 30, 2026, 14:32": a time on the item page (the device's time zone; the web's `toLocaleString`). */
@OptIn(ExperimentalTime::class)
fun dateTimeText(ms: Long): String {
    val t = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault())
    return addedDateText(ms) + ", " + t.hour.toString().padStart(2, '0') + ":" + t.minute.toString().padStart(2, '0')
}
