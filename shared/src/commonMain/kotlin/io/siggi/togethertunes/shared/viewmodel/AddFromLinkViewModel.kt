package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.YoutubeImportEvent
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.YoutubeImportRequest
import io.siggi.togethertunes.shared.api.model.YoutubeImportResult
import io.siggi.togethertunes.shared.library.LinkImportApi
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// "Add from link" (the web's `addlink.ts` with `classifyprompt.ts`; ui.md "Library rules"): a link goes into
// the library and, with a playlist, into it at a position (`POST /api/imports/youtube` with `playlistId` and
// `beforeEntryId`). While a new video is looked up the dialog shows the server's lookup stages with the
// seconds so far (the NDJSON stream, `rooms.md#adding-a-youtube-link`); a link the server already has is
// answered at once. An uncategorized video going into the library comes back as `409 needs_classification`:
// the classify dialog asks for its media type (with the server's suggestion preselected, show name, season
// and episode for a show, or "Leave uncategorized") and the import is sent again with the answer. The hint
// under the field never names a service (CLAUDE.md). UI-free: every platform draws [AddLinkState].

/** Where a link goes and what the dialog asks (the web's `AddLinkOptions`). */
data class AddLinkOptions(
    /** The playlist it goes into (Liked Songs too); null: the library only. */
    val playlistId: String? = null,
    /** Where in the playlist (an entry id); null: at the end. Only with [playlistId]. */
    val beforeEntryId: String? = null,
    /** A link to start with (a dropped one, an online result). */
    val url: String = "",
    /** The library view it goes into (a dropped link), named in the dialog. */
    val targetName: String? = null,
    /** The media type it gets where it needs one (no type question then). */
    val mediaType: String? = null,
    /** Ask for the show's name, season and episode here (it gets the type show where it needs one). */
    val showFields: Boolean = false,
)

/** A choice of the media type picker. */
data class MediaTypeOption(val type: String, val label: String)

/** The classify dialog ("Media type"): the question, the types, the form's values and its error. */
data class AddLinkClassify(
    val question: String,
    val types: List<MediaTypeOption>,
    val fields: ClassifyFields,
    val error: String? = null,
    /** "Leave uncategorized" is offered. */
    val allowLeave: Boolean = true,
) {
    /** The show name, season and episode fields show (type `show`). */
    val showFieldsShown: Boolean get() = fields.mediaType == MediaType.SHOW
}

/** What the Add from link dialog shows. */
data class AddLinkState(
    val open: Boolean = false,
    /** "Enter a link:" / "Enter a link to add to Movies:". */
    val prompt: String = AddFromLinkViewModel.ENTER_LINK,
    val url: String = "",
    /** The show name, season and episode fields show ([AddLinkOptions.showFields]). */
    val showFields: Boolean = false,
    val show: ClassifyFields = ClassifyFields(MediaType.SHOW),
    /** An import is running (or waiting for the classify answer): Add is disabled. */
    val busy: Boolean = false,
    /** "Looking up the link…", then the lookup's stage with its seconds; null for none. */
    val status: String? = null,
    val error: String? = null,
    /** The classify dialog, over the Add from link dialog. */
    val classify: AddLinkClassify? = null,
) {
    /** Add can be pressed. */
    val canSubmit: Boolean get() = open && !busy && url.isNotBlank()
}

/**
 * The Add from link dialog: [open] it with [AddLinkOptions], edit its fields, [submit] (Add) or [cancel]; the
 * classify dialog's [setClassifyType] … [submitClassify], [leaveUncategorized] and [cancelClassify]. After an
 * add the dialog closes and [onAdded] gets the options and the line to show ("Added.").
 * Runs on [scope] (the main thread). [tickMs] is how often the lookup's seconds move (0: only on a stage).
 */
class AddFromLinkViewModel(
    private val api: LinkImportApi,
    private val scope: CoroutineScope,
    private val onAdded: (AddLinkOptions, String, YoutubeImportResult) -> Unit = { _, _, _ -> },
    private val nowMs: () -> Double = MonotonicClock::nowMs,
    private val tickMs: Long = TICK_MS,
) {
    private val mutableState = MutableStateFlow(AddLinkState())

    /** What the dialog shows. */
    val state: StateFlow<AddLinkState> = mutableState.asStateFlow()

    private var options = AddLinkOptions()
    private var job: Job? = null

    /** The import the classify dialog answers, and the link it names. */
    private var pending: YoutubeImportRequest? = null

    /** Opens the dialog (a new one replaces an open one). */
    fun open(options: AddLinkOptions = AddLinkOptions()) {
        // Never in a store build ([StoreBuild]; the frame has no Add from link there).
        if (StoreBuild.enabled) return
        job?.cancel()
        job = null
        pending = null
        this.options = options
        mutableState.value = AddLinkState(
            open = true,
            prompt = options.targetName?.let { enterLinkTo(it) } ?: ENTER_LINK,
            url = options.url,
            showFields = options.showFields,
        )
    }

    fun setUrl(text: String) = edit { it.copy(url = text) }

    fun setShowName(text: String) = edit { it.copy(show = it.show.copy(showName = text)) }

    fun setSeason(text: String) = edit { it.copy(show = it.show.copy(season = text)) }

    fun setEpisode(text: String) = edit { it.copy(show = it.show.copy(episode = text)) }

    /** Add: imports the link (into the playlist, if any); an empty link does nothing. */
    fun submit() {
        val s = mutableState.value
        if (!s.open || s.busy) return
        val url = s.url.trim()
        if (url.isEmpty()) return
        var choice: MediaTypeChoice? = options.mediaType?.let { MediaTypeChoice(it) }
        if (options.showFields) {
            when (val r = mediaTypeBody(MediaType.SHOW, s.show.showName, s.show.season, s.show.episode)) {
                is MediaTypeBody.Problem -> {
                    update { it.copy(error = r.error) }
                    return
                }
                is MediaTypeBody.Ok -> choice = r.body
            }
        }
        val playlistId = options.playlistId
        val request = YoutubeImportRequest(
            url = url,
            addToLibrary = true,
            mediaType = choice?.mediaType,
            show = choice?.show,
            playlistId = playlistId,
            beforeEntryId = if (playlistId != null) options.beforeEntryId else null,
        )
        update { it.copy(busy = true, error = null, status = LOOKING_UP) }
        job = scope.launch { attempt(request, classified = false) }
    }

    /** Cancel (also Escape, a tap outside): closes the dialog and stops waiting for a running import. */
    fun cancel() {
        job?.cancel()
        job = null
        pending = null
        mutableState.value = AddLinkState()
    }

    // ---- The classify dialog ----

    /** The type picked in the classify dialog. */
    fun setClassifyType(type: String) = editClassify { it.copy(fields = it.fields.copy(mediaType = type)) }

    fun setClassifyShowName(text: String) = editClassify { it.copy(fields = it.fields.copy(showName = text)) }

    fun setClassifySeason(text: String) = editClassify { it.copy(fields = it.fields.copy(season = text)) }

    fun setClassifyEpisode(text: String) = editClassify { it.copy(fields = it.fields.copy(episode = text)) }

    /** Add to library: sends the import again with the chosen type (and show), or shows what is missing. */
    fun submitClassify() {
        val c = mutableState.value.classify ?: return
        val request = pending ?: return
        when (val r = classifyBody(c.fields.mediaType, c.fields.showName, c.fields.season, c.fields.episode)) {
            is MediaTypeBody.Problem -> update { it.copy(classify = c.copy(error = r.error)) }
            is MediaTypeBody.Ok -> classified(request.copy(mediaType = r.body.mediaType, show = r.body.show))
        }
    }

    /** Leave uncategorized: adds it without a type for now (`mediaType: "uncategorized"`). */
    fun leaveUncategorized() {
        val c = mutableState.value.classify ?: return
        val request = pending ?: return
        if (!c.allowLeave) return
        classified(request.copy(mediaType = MediaType.UNCATEGORIZED, show = null))
    }

    /** Cancel in the classify dialog: nothing is added; the Add from link dialog stays open. */
    fun cancelClassify() {
        if (mutableState.value.classify == null) return
        pending = null
        update { it.copy(classify = null, busy = false, status = null) }
    }

    // ---- Internals ----

    private fun classified(request: YoutubeImportRequest) {
        pending = null
        update { it.copy(classify = null, status = LOOKING_UP, error = null) }
        job = scope.launch { attempt(request, classified = true) }
    }

    /** Runs one import; a classify question (the first time) opens the classify dialog. */
    private suspend fun attempt(request: YoutubeImportRequest, classified: Boolean) {
        val started = nowMs()
        var stage: String? = null
        val ticker = if (tickMs > 0) {
            scope.launch {
                while (true) {
                    delay(tickMs)
                    update { if (it.busy && it.classify == null) it.copy(status = lookupText(stage, nowMs() - started)) else it }
                }
            }
        } else {
            null
        }
        var result: YoutubeImportResult? = null
        try {
            api.importLink(request).collect { event ->
                when (event) {
                    is YoutubeImportEvent.Progress -> {
                        stage = event.text
                        update { it.copy(status = lookupText(stage, nowMs() - started)) }
                    }
                    is YoutubeImportEvent.Result -> result = event.result
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NeedsClassificationException) {
            if (classified) {
                failed(e.message)
            } else {
                pending = request
                update {
                    it.copy(
                        status = null,
                        classify = AddLinkClassify(
                            question = classifyQuestion(request.url),
                            types = CLASSIFY_TYPES.map { t -> MediaTypeOption(t, mediaTypeLabel(t)) },
                            fields = classifyDefaults(e),
                            allowLeave = true,
                        ),
                    )
                }
            }
            return
        } catch (e: ApiException) {
            failed(e.message)
            return
        } catch (e: Exception) {
            failed(e.message ?: FrameViewModel.ERROR)
            return
        } finally {
            ticker?.cancel()
        }
        val r = result ?: run {
            failed(FrameViewModel.ERROR)
            return
        }
        val opts = options
        mutableState.value = AddLinkState()
        job = null
        onAdded(opts, addedText(r), r)
    }

    private fun failed(text: String) {
        update { it.copy(busy = false, status = null, error = text.ifEmpty { FrameViewModel.ERROR }) }
    }

    private fun edit(f: (AddLinkState) -> AddLinkState) {
        if (!mutableState.value.open) return
        update(f)
    }

    private fun editClassify(f: (AddLinkClassify) -> AddLinkClassify) {
        val c = mutableState.value.classify ?: return
        update { it.copy(classify = f(c)) }
    }

    private fun update(f: (AddLinkState) -> AddLinkState) {
        mutableState.value = f(mutableState.value)
    }

    companion object {
        const val TICK_MS = 1000L

        const val TITLE = LinkTexts.ADD_FROM_LINK
        /** The header button (All My Songs, an own playlist). */
        const val BUTTON = LinkTexts.ADD_FROM_LINK_BUTTON
        const val ENTER_LINK = LinkTexts.ENTER_LINK
        /** The hint under the field: never names a service (CLAUDE.md; the web's names them). */
        const val HINT = LinkTexts.LINK_HINT
        const val LINK_LABEL = "Link"
        const val PLACEHOLDER = "https://…"
        const val ADD = "Add"
        const val CANCEL = "Cancel"
        const val SHOW_NAME = "Show name"
        const val SEASON = "Season"
        const val SEASON_PLACEHOLDER = "none"
        const val EPISODE = "Episode"
        const val LOOKING_UP = LinkTexts.LOOKING_UP
        const val ADDED = "Added."
        const val ADDED_FETCHING = LinkTexts.ADDED_FETCHING

        // The classify dialog.
        const val MEDIA_TYPE = "Media type"
        const val CHOOSE = "Choose…"
        const val ADD_TO_LIBRARY = "Add to library"
        const val LEAVE_UNCATEGORIZED = "Leave uncategorized"
        const val LEAVE_HINT = "Add it without a type for now"

        /** "Enter a link to add to Movies:". */
        fun enterLinkTo(name: String): String = LinkTexts.ENTER_LINK_TO + name + ":"

        /** The line after an add: "Added." when the item is ready (already on the server), else it is being fetched. */
        fun addedText(r: YoutubeImportResult): String = if (r.status == ItemStatus.READY) ADDED else ADDED_FETCHING
    }
}
