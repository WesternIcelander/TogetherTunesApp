package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

// Find a music video's server answers (api.md: `POST /api/items/{id}/video-search` and `/pick`) and the online
// search's rows. Full builds only (PLAN.md A12).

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
