package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * `POST /api/imports/youtube`: `{url, presentAsAudio?, addToLibrary?, mediaType?, show?, playlistId?,
 * beforeEntryId?}`. [url] is a link to a video (or, while the server's resolver is on, a music
 * service's track link). With [playlistId] ("Add from link" into a playlist) the item goes into the
 * caller's library and then into that playlist, before [beforeEntryId] or at the end.
 */
@Serializable
data class YoutubeImportRequest(
    val url: String,
    val presentAsAudio: Boolean? = null,
    val addToLibrary: Boolean? = null,
    /** [MediaType], for an `uncategorized` video going into the library. */
    val mediaType: String? = null,
    /** For and only for [MediaType.SHOW]. */
    val show: ShowInfo? = null,
    val playlistId: String? = null,
    val beforeEntryId: String? = null,
)

/**
 * The import's answer: `{itemId, cached, status, entry?}` (also the stream's `result` line).
 * [cached]: the item was already ready. [status]: [ItemStatus] (`ready`, `pending` or `processing`).
 * [entry]: the playlist entry, with a `playlistId`.
 */
@Serializable
data class YoutubeImportResult(
    val itemId: String,
    val cached: Boolean = false,
    val status: String = "",
    val entry: PlaylistEntry? = null,
)

/** The lookup's stages, as the server names them (`rooms.md#adding-a-youtube-link`). Open set. */
object YoutubeLookupStage {
    const val CONTACTING = "contacting"
    const val PAGE = "page"
    const val DETAILS = "details"
    const val FORMATS = "formats"
}
