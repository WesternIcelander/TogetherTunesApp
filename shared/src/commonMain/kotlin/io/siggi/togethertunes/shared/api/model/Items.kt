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

/** Where an item came from. */
object ItemSource {
    const val UPLOAD = "upload"
    const val YOUTUBE = "youtube"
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

/**
 * An item as lists show it: the library, playlists, search, histories
 * (`{id, kind, title, artist?, album?, durationMs?, source, youtubeId?, status, presentAsAudio,
 * mediaType, show?, mediaVersion}`).
 */
@Serializable
data class ItemSummary(
    val id: String,
    /** [ItemKind]: the stored kind. */
    val kind: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    /** [ItemSource]. */
    val source: String,
    val youtubeId: String? = null,
    /** [ItemStatus]. */
    val status: String,
    /** Derived: a video item of media type `audio`. */
    val presentAsAudio: Boolean = false,
    /** [MediaType]. */
    val mediaType: String,
    /** Type `show` only. */
    val show: ShowInfo? = null,
    /** The current media version (`/media/{id}/v/{N}/…`); 0 before the first encode. Absent in a room's search. */
    val mediaVersion: Int = 0,
)

/** `GET /api/items/{id}`: an item's page, with what the caller may do with it ([you]). */
@Serializable
data class ItemDetails(
    val id: String,
    val kind: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    /** Two or more names only; [artist] stays the one string lists show. */
    val artists: List<String> = emptyList(),
    val albumArtist: String? = null,
    val track: Int? = null,
    val trackTotal: Int? = null,
    val disc: Int? = null,
    val discTotal: Int? = null,
    val isrc: String? = null,
    /** `YYYY`, `YYYY-MM` or `YYYY-MM-DD`. */
    val date: String? = null,
    val genre: String? = null,
    val copyright: String? = null,
    val label: String? = null,
    val barcode: String? = null,
    val durationMs: Long? = null,
    val source: String,
    val youtubeId: String? = null,
    val status: String,
    val presentAsAudio: Boolean = false,
    val mediaType: String,
    val show: ShowInfo? = null,
    val addedAt: Long = 0,
    /** A failed item's error. */
    val error: String? = null,
    val mediaVersion: Int = 0,
    /** Whether the current version has a `cover.jpg`. */
    val hasCover: Boolean = false,
    val you: ItemYou = ItemYou(),
    /** While a media change can be undone (editors only). */
    val undo: ItemUndo? = null,
    /** A still image whose video is still kept for undo. */
    val stillImage: StillImage? = null,
    /** While the item is pinned. */
    val pinned: ItemPin? = null,
    /** The current trims (editors of a ready item whose original is kept). */
    val trim: ItemTrim? = null,
    /** Linked media, in order. */
    val links: List<ItemLink> = emptyList(),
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
    /** `upload`, `youtube`, `reencode`, `refetch`, `quality`, `trim`. */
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
    const val YOUTUBE = "youtube"
    const val REENCODE = "reencode"
    const val REFETCH = "refetch"
    const val QUALITY = "quality"
    const val TRIM = "trim"
}
