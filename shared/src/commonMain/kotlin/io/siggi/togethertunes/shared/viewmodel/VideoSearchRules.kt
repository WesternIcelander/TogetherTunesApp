package io.siggi.togethertunes.shared.viewmodel

import io.ktor.http.encodeURLParameter
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.api.model.VideoPickResult

// Find a music video (the web's `videosearch.ts`; library-and-ingest.md#linked-media): the texts of the candidates
// dialog, the pick's result and the search's errors. App strings stay generic (CLAUDE.md): the watch page opens
// with "Open in browser" (the web's "Preview on YT"), and the thumbnails are stills of the videos.

/** A candidate's buttons. */
const val VIDEO_PREVIEW_LABEL = "Open in browser"
const val VIDEO_USE_LABEL = "Use this video"

/** Shown when the search found nothing. */
const val NO_VIDEO_FOUND = "No music video found."

/** The watch page a candidate's "Open in browser" opens. */
fun videoPreviewUrl(videoId: String): String =
    "https://www.youtube.com/watch?v=" + videoId.encodeURLParameter() // not-ui

/** The thumbnail to show: the server's, else the video ID's own still. */
fun thumbnailSrc(c: VideoCandidate): String =
    c.thumbnailUrl?.ifEmpty { null } ?: ("https://i.ytimg.com/vi/" + c.videoId.encodeURLPathPart() + "/hqdefault.jpg") // not-ui

/** A match type's name, or null for a plain search result. */
fun candidateTypeLabel(type: String?): String? = when (type) {
    "music_video" -> "Music Video"
    "lyric_video" -> "Lyric Video"
    "official_video" -> "Official video"
    "visualizer" -> "Visualizer"
    "official_audio" -> "Official audio"
    else -> null
}

/** A length as "3:51" (or "1:02:03"); empty when unknown. */
fun videoLengthText(ms: Long?): String {
    if (ms == null || ms <= 0) return ""
    val total = (ms + 500) / 1000
    val s = total % 60
    val m = (total / 60) % 60
    val hours = total / 3600
    val ss = s.toString().padStart(2, '0')
    return if (hours > 0) "$hours:" + m.toString().padStart(2, '0') + ":" + ss else "$m:$ss"
}

/** The line under a candidate's title: uploader · length · type, the known parts only. */
fun candidateDetail(c: VideoCandidate): String =
    listOf(c.channel.orEmpty(), videoLengthText(c.durationMs), candidateTypeLabel(c.type).orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")

/** What the pick did to the song, for the notice. */
fun pickedText(r: VideoPickResult, songTitle: String): String {
    val asType = if (r.linkType == "lyric_video") "Lyric Video" else "Music Video"
    return if (r.linked) "Linked to $songTitle as $asType." else "Not linked: $songTitle already has the most linked media it can have."
}

/** The search's error, for the dialog. */
fun searchErrorText(code: String?, fallback: String): String = when (code) {
    "too_many_searches" -> "Too many searches in the past hour. Try again later."
    "feature_disabled" -> "Adding videos from links is turned off on this server."
    "not_authenticated" -> "Log in to find a music video."
    "not_a_candidate" -> "That video isn't available any more. Search again."
    else -> fallback
}
