package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.LinkJobKind
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobRow

// The link features' parts of the shared rules (PLAN.md A12, "Store builds with no trace of the link features"). The
// store build's copy (src/linkFeatures/store/) declares the same functions with neutral answers.

/** Whether a queued job of [kind] waits to download (an item fetched from a link, or fetched again). */
internal fun extraJobDownloads(kind: String): Boolean = kind == LinkJobKind.YOUTUBE || kind == LinkJobKind.REFETCH

/** The name of a job kind the common rules don't know (a download isn't named after the service). */
internal fun extraJobKindText(kind: String): String = when (kind) {
    LinkJobKind.YOUTUBE -> "Download"
    LinkJobKind.REFETCH -> "Refetch"
    else -> kind
}

/** The item was fetched from a link, so the server can fetch it again. */
internal fun ItemDetails.restorable(): Boolean = source == ItemSource.YOUTUBE

/** The item was fetched from a link, so the server can fetch it again. */
internal fun JobItem.restorable(): Boolean = source == ItemSource.YOUTUBE

/** Administration's Retry on a failed job (any kind). */
@Suppress("UNUSED_PARAMETER")
internal fun adminRetryAllowed(row: JobRow): Boolean = true

/** Whether a failed room entry of [item] gets Retry ([canRetryEntry]). */
internal fun entryRetryAllowed(status: String, item: RoomItem, you: RoomStateYou, mine: Boolean): Boolean =
    canRetryEntry(status, item.source, you.canModerate, mine, you.canYoutube)

/**
 * Whether a room entry gets Retry (`jobtext.ts` `canRetryEntry`): a failed entry fetched from a link, for the owner
 * and moderators, and for whoever requested it while they may still add links in the room. A failed upload never
 * does (its file isn't kept).
 */
fun canRetryEntry(status: String, source: String?, canModerate: Boolean, mine: Boolean, canYoutube: Boolean): Boolean {
    if (status != EntryStatus.FAILED || source != ItemSource.YOUTUBE) return false
    return canModerate || (mine && canYoutube)
}

/** The link features' audit actions (fetching a failed item again; the online video service's update). */
internal val EXTRA_AUDIT_ACTIONS: List<String> = listOf("admin.ytdlp_update", "item.ingest_retried") // not-ui
