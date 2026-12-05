package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.JobKind
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobRow

// The store build's copy of src/linkFeatures/full/'s RuleExtras.kt (PLAN.md A12): the same functions, with the
// answers of a build that knows only the common job kinds and items.

@Suppress("UNUSED_PARAMETER")
internal fun extraJobDownloads(kind: String): Boolean = false

@Suppress("UNUSED_PARAMETER")
internal fun extraJobKindText(kind: String): String = "Download"

internal fun ItemDetails.restorable(): Boolean = false

internal fun JobItem.restorable(): Boolean = false

/** Retry only for the job kinds this build knows. */
internal fun adminRetryAllowed(row: JobRow): Boolean =
    row.kind == JobKind.UPLOAD || row.kind == JobKind.REENCODE || row.kind == JobKind.QUALITY || row.kind == JobKind.TRIM

@Suppress("UNUSED_PARAMETER")
internal fun entryRetryAllowed(status: String, item: RoomItem, you: RoomStateYou, mine: Boolean): Boolean = false

internal val EXTRA_AUDIT_ACTIONS: List<String> = emptyList()
