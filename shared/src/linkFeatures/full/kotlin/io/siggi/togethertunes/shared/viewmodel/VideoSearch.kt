package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// Find a music video on the item page (the web's `videosearch.ts`; part of the item tools), full builds only
// (PLAN.md A12): the dialog's state is [ItemToolsState.extras], the calls go through [ExtraApis.videoSearch].

/** What the item tools show of the link features. */
data class ItemToolsExtras(
    /** Find a music video's dialog, while open. */
    val videoSearch: VideoSearchState? = null,
)

/** Find a music video: the dialog. */
data class VideoSearchState(
    /** The song's title (under the heading). */
    val songTitle: String,
    /** "Searching…", "Pick one:", "No music video found.", "Adding <title>…". */
    val status: String? = null,
    val candidates: List<VideoCandidateRow> = emptyList(),
    /** A pick is being added (the buttons are disabled). */
    val picking: Boolean = false,
    val error: String? = null,
)

/** A candidate's row: the still, the title, uploader · length · type, Open in browser and Use this video. */
data class VideoCandidateRow(
    val videoId: String,
    val title: String,
    val detail: String,
    val thumbnailUrl: String,
    val watchUrl: String,
)

/** The dialog's heading. */
const val FIND_VIDEO_TITLE = LinkTexts.FIND_A_MUSIC_VIDEO_TITLE

private fun candidateRowOf(c: VideoCandidate) = VideoCandidateRow(c.videoId, c.title, candidateDetail(c), thumbnailSrc(c), videoPreviewUrl(c.videoId))

/** Opens the dialog and searches. */
fun ItemTools.findVideo() {
    val i = item ?: return
    val api = extraApis.videoSearch ?: return
    if (state.value.extras.videoSearch != null) return
    update { it.copy(extras = it.extras.copy(videoSearch = VideoSearchState(i.title, status = ItemTools.SEARCHING))) }
    scope.launch {
        try {
            val found = api.videoSearch(i.id)
            updateSearch { s ->
                s.copy(
                    status = if (found.isEmpty()) NO_VIDEO_FOUND else ItemTools.PICK_ONE,
                    candidates = found.map(::candidateRowOf),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateSearch { s -> s.copy(status = null, error = searchError(e)) }
        }
    }
}

/** Use this video: imports and links it, then the dialog closes with the notice. */
fun ItemTools.pickVideo(videoId: String) {
    val i = item ?: return
    val api = extraApis.videoSearch ?: return
    val s = state.value.extras.videoSearch ?: return
    if (s.picking) return
    val c = s.candidates.firstOrNull { it.videoId == videoId } ?: return
    updateSearch { it.copy(picking = true, error = null, status = "Adding " + c.title + "…") }
    scope.launch {
        try {
            val r = api.videoPick(i.id, videoId)
            if (closed) return@launch
            update { it.copy(extras = it.extras.copy(videoSearch = null)) }
            page.notice(pickedText(r, i.title))
            page.reload()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateSearch { it.copy(picking = false, status = null, error = searchError(e)) }
        }
    }
}

/** Cancel. */
fun ItemTools.closeVideoSearch() = update { it.copy(extras = it.extras.copy(videoSearch = null)) }

private fun ItemTools.updateSearch(f: (VideoSearchState) -> VideoSearchState) =
    update { s -> s.extras.videoSearch?.let { s.copy(extras = s.extras.copy(videoSearch = f(it))) } ?: s }

private fun ItemTools.searchError(e: Exception): String = searchErrorText((e as? ApiException)?.code, message(e))
