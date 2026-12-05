package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/** Media types (`media-types.md`). */
object MediaType {
    const val AUDIO = "audio"
    const val UNCATEGORIZED = "uncategorized"
    const val MUSIC_VIDEO = "music_video"
    const val MOVIE = "movie"
    const val SHOW = "show"
    const val VIDEO = "video"
}

/** An item's stored kind. */
object ItemKind {
    const val AUDIO = "audio"
    const val VIDEO = "video"
}

/** An item's status. */
object ItemStatus {
    const val PENDING = "pending"
    const val PROCESSING = "processing"
    const val READY = "ready"
    const val FAILED = "failed"
    const val PURGED = "purged"
}

/** A `show` item's details: `{name, season?, episode}`. */
@Serializable
data class ShowInfo(
    val name: String,
    val season: Int? = null,
    val episode: Int,
)

/** What the caller may do with an item. */
@Serializable
data class ItemYou(
    val inLibrary: Boolean = false,
    val canEdit: Boolean = false,
    val canPurge: Boolean = false,
    val canRetry: Boolean = false,
    val canPin: Boolean = false,
    val canDeleteRecord: Boolean = false,
    val canLookUp: Boolean = false,
)

@Serializable
data class ItemUndo(val changedAt: Long)

@Serializable
data class StillImage(val videoDeletedAt: Long)

@Serializable
data class ItemPin(val pinnedAt: Long)

/** Trims on the original's timeline, in ms. */
@Serializable
data class ItemTrim(
    val videoStartMs: Long = 0,
    /** Absent: to the end. */
    val videoEndMs: Long? = null,
    val originalMs: Long = 0,
    /** Absent: no audio trim. */
    val audioStartMs: Long? = null,
    val audioEndMs: Long? = null,
    val audioOnlyMs: Long? = null,
    val firstGopFrames: Int? = null,
)

/** A linked media entry: `music_video` / `lyric_video` with [item], `external` with [url]. */
@Serializable
data class ItemLink(
    val id: String,
    val type: String,
    val item: LinkedItem? = null,
    val url: String? = null,
    val label: String? = null,
)

/** The summary of a linked item. */
@Serializable
data class LinkedItem(
    val id: String,
    val title: String,
    val artist: String? = null,
    val coverUrl: String? = null,
    /** The cover's thumbnail (`cover-thumb.jpg`); null from older servers. */
    val coverThumbUrl: String? = null,
    val status: String,
    val mediaType: String,
)

/** An ingest job's step while it runs. */
object IngestStep {
    const val DOWNLOAD = "download"
    const val ENCODE = "encode"
    const val FINISH = "finish"
}

/** A job's state. */
object JobState {
    const val QUEUED = "queued"
    const val RUNNING = "running"
    const val DONE = "done"
    const val FAILED = "failed"
}

/**
 * `GET /api/items/{id}/job`: the item's latest job `{id, kind, state, progress, attempts, createdAt, startedAt?,
 * finishedAt?, log?, step?, stepProgress?}`; [log] only for those who may edit the item, [step] / [stepProgress]
 * while it runs.
 */
@Serializable
data class JobView(
    val id: String,
    /** [JobKind]; other kinds are possible. */
    val kind: String,
    /** [JobState]. */
    val state: String,
    val progress: Double = 0.0,
    val attempts: Int = 0,
    val createdAt: Long = 0,
    val startedAt: Long? = null,
    val finishedAt: Long? = null,
    val log: String? = null,
    /** [IngestStep]. */
    val step: String? = null,
    val stepProgress: Double? = null,
)

/** A job's kind. */
object JobKind {
    const val UPLOAD = "upload"
    const val REENCODE = "reencode"
    const val QUALITY = "quality"
    const val TRIM = "trim"
}
