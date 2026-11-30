package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

// The item tools' server answers (api.md): Find a music video (`POST /api/items/{id}/video-search` and `/pick`)
// and Look up details (`POST /api/items/{id}/lookup`).

/** One candidate of `POST /api/items/{id}/video-search`. */
@Serializable
data class VideoCandidate(
    val videoId: String,
    val title: String,
    val channel: String? = null,
    val durationMs: Long? = null,
    /** The match type when it came from the music-service lookup (`music_video`, `lyric_video`, …). */
    val type: String? = null,
    /** A still of the video (the server checks its host); null: the video ID's own. */
    val thumbnailUrl: String? = null,
)

/** `POST /api/items/{id}/video-search`. */
@Serializable
data class VideoSearchResult(val candidates: List<VideoCandidate> = emptyList())

/** `POST /api/items/{id}/video-search/pick`: the linked video's item, and whether it was linked. */
@Serializable
data class VideoPickResult(
    val itemId: String,
    val status: String = "",
    val linked: Boolean = false,
    /** `music_video` or `lyric_video`. */
    val linkType: String = "music_video",
)

/** The found details of `POST /api/items/{id}/lookup` (each absent when not found), or an item's own. */
@Serializable
data class LookupDetails(
    val title: String? = null,
    val artist: String? = null,
    val artists: List<String>? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val track: Int? = null,
    val trackTotal: Int? = null,
    val disc: Int? = null,
    val discTotal: Int? = null,
    val isrc: String? = null,
    val date: String? = null,
    val genre: String? = null,
    val copyright: String? = null,
    val label: String? = null,
    val barcode: String? = null,
)

/** An album that has the track (a lookup without an album). */
@Serializable
data class AlbumCandidate(
    val album: String,
    val albumArtist: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val date: String? = null,
    val track: Int? = null,
    val trackTotal: Int? = null,
)

/** The found cover: [url] is the server's route (`/api/items/{id}/lookup/{token}/cover`). */
@Serializable
data class LookupCover(val url: String, val width: Int? = null, val height: Int? = null)

/** `POST /api/items/{id}/lookup`: [result] `found` (details, token, cover), `albums` or `none`. */
@Serializable
data class LookupResult(
    val result: String,
    val details: LookupDetails? = null,
    val lookupToken: String? = null,
    val namesOnly: Boolean = false,
    val notice: String? = null,
    val cover: LookupCover? = null,
    val albums: List<AlbumCandidate> = emptyList(),
) {
    companion object {
        const val FOUND = "found"
        const val ALBUMS = "albums"
        const val NONE = "none"
    }
}
