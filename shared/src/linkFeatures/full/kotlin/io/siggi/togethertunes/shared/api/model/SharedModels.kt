package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

// The full builds' copy of the models whose JSON has fields only the link features use (PLAN.md A12, "Store builds
// with no trace of the link features"). src/linkFeatures/store/ has the same classes without those fields;
// StoreBuildSourcesTest checks that the two copies differ only in them.

/** Where an item came from. */
object ItemSource {
    const val UPLOAD = "upload"
    const val YOUTUBE = "youtube"
}

/** The job kinds of the link features ([JobKind] has the others). */
object LinkJobKind {
    const val YOUTUBE = "youtube"
    const val REFETCH = "refetch"
}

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
    val source: String = ItemSource.UPLOAD,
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
    /** [ItemSource]. */
    val source: String = ItemSource.UPLOAD,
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

/** `state.room.you`: what this socket may do in the room. */
@Serializable
data class RoomStateYou(
    val role: String? = null,
    val identified: Boolean = false,
    val canVote: Boolean = false,
    val canRequest: Boolean = false,
    /** May request items by id (library search, the history's Add to Queue). */
    val canRequestLibrary: Boolean = false,
    val canUpload: Boolean = false,
    val canYoutube: Boolean = false,
    val canSkip: Boolean = false,
    val canModerate: Boolean = false,
    /** Only while autoplay is stopped. */
    val canResumeAutoplay: Boolean = false,
    val restriction: RoomRestriction? = null,
)

/**
 * An item as room messages carry it: the media URLs (relative, versioned) only once it is ready;
 * `originalUrl`/`originalGainDb`/`originalType` for audio uploads with a playable original.
 */
@Serializable
data class RoomItem(
    val id: String,
    val kind: String? = null,
    val presentAsAudio: Boolean = false,
    val mediaType: String? = null,
    val show: ShowInfo? = null,
    val title: String = "",
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val status: String? = null,
    val source: String? = null,
    val coverUrl: String? = null,
    /** The cover's thumbnail (`cover-thumb.jpg`, at most 200 px) for small covers; null from older servers. */
    val coverThumbUrl: String? = null,
    val audioUrl: String? = null,
    val videoUrl: String? = null,
    val originalUrl: String? = null,
    val originalGainDb: Double? = null,
    /** The original's MIME type. */
    val originalType: String? = null,
)

@Serializable
data class GuestSettings(
    val canVote: Boolean = true,
    val canRequestLibrary: Boolean = true,
    val canUpload: Boolean = false,
    val canYoutube: Boolean = false,
)

/** The guests' capabilities on this server (`guests.enabled` off turns them all off). */
@Serializable
data class GuestSwitches(
    val enabled: Boolean = true,
    val canVote: Boolean = true,
    val canRequestLibrary: Boolean = true,
    val canUpload: Boolean = true,
    val canYoutube: Boolean = true,
)
