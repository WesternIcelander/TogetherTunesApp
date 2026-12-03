package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.ItemTrim
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.LookupDetails
import io.siggi.togethertunes.shared.api.model.LookupResult
import io.siggi.togethertunes.shared.api.model.VideoCandidate
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PreviewPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import io.siggi.togethertunes.shared.alone.mediaUrl
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlin.math.max
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

// The item tools of the item page (the web's `item.ts` with `trim.ts`, `lookup.ts`, `videosearch.ts`, `links.ts`;
// ui.md "Item page"): the page's player and the Trim section (the video trim and the audio trim, each with its
// timeline, typed times, Set start / Set end, what Save does, Preview / Preview end through the platform player and
// Save), the Linked media section and its editor in Edit details, Find a music video (the candidates and the pick),
// Look up details (the album picker, the review field by field, the found cover) and Replace artwork. Undo and
// Delete record are page actions ([ItemPageViewModel]). UI-free: every platform draws [ItemToolsState]. The server
// enforces every rule and its errors are shown as they come.

/** The page's player: the item's current version, played outside the room (the trim preview uses it). */
data class ItemPlayerState(
    /** The picture shows (a video playing). */
    val video: Boolean,
    val playing: Boolean = false,
    /** Position and length in the version, as "1:05". */
    val positionText: String = "0:00",
    val durationText: String = "",
    /** Position in the version (0..1), for the seek bar. */
    val fraction: Double = 0.0,
    val error: String? = null,
)

/** The two trim parts. */
enum class TrimPart { VIDEO, AUDIO }

/** Which preview of a part plays (its button reads Stop). */
enum class TrimPreview { WHOLE, END }

/** One trim timeline (the video trim, or the audio trim). */
data class TrimPartState(
    val part: TrimPart,
    val title: String,
    /** The note above the timeline, with "Times are on the original file (… long)." */
    val note: String,
    /** The typed times (m:ss.mmm). */
    val startText: String,
    val endText: String,
    /** The handles and the playhead on the timeline (0..1). */
    val startFraction: Double,
    val endFraction: Double,
    val playheadFraction: Double,
    /** What Save does ("Smart re-encode: about 2 s …"). */
    val hint: String,
    val canSave: Boolean,
    val saving: Boolean = false,
    /** The preview of this part that plays, if any. */
    val previewing: TrimPreview? = null,
    /** "Follow the video trim" / "Remove the trim" while an audio trim is set. */
    val extraLabel: String? = null,
    val error: String? = null,
)

/** A line of the Linked media section (and of its editor's list). */
data class LinkRow(
    /** "Music Video", "Music Video 2", "External link". */
    val name: String,
    /** The linked item's title, or the external link's label or host. */
    val text: String,
    val artist: String? = null,
    /** A purged target: "(media expired)". */
    val expired: Boolean = false,
    /** Where a video link opens; null for an external link. */
    val route: Route? = null,
    /** An external link's URL (opened in the system browser). */
    val url: String? = null,
)

/** Edit details → Linked media. */
data class LinkEditorState(
    val links: List<LinkRow> = emptyList(),
    /** The type to add ([LinkType]). */
    val type: String = LinkType.MUSIC_VIDEO,
    /** The library search (video types). */
    val query: String = "",
    /** Its results (the item itself left out); null before a search. */
    val results: List<LinkedItem>? = null,
    /** External: the link and its label. */
    val url: String = "",
    val label: String = "",
    val error: String? = null,
) {
    val external: Boolean get() = type == LinkType.EXTERNAL
}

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

/** Look up details: what the panel under the button shows. */
data class LookupState(
    val running: Boolean = false,
    /** "Looking up the details…", "No details found.", "Which album is it on? …". */
    val status: String? = null,
    /** The server's notice ("Some catalogues couldn't be searched right now; …"). */
    val notice: String? = null,
    /** The albums to pick from (a lookup without an album). */
    val albums: List<AlbumText>? = null,
    /** "Matched by names only: …" */
    val namesOnly: Boolean = false,
    /** The review: a row per found field (null: no review shown). */
    val review: List<ReviewRow>? = null,
    val checked: Set<ReviewField> = emptySet(),
    val cover: LookupCoverState? = null,
    val applying: Boolean = false,
    val error: String? = null,
)

/** The found cover beside the current one. */
data class LookupCoverState(
    /** The current cover's URL, null: "No cover now". */
    val currentUrl: String?,
    /** The found cover (served by the server; load it with the account's headers). */
    val foundUrl: String,
    /** "Found · 1600 × 1600". */
    val caption: String,
    val checked: Boolean,
)

/** Replace artwork. */
data class ArtworkState(val busy: Boolean = false, val error: String? = null)

/** What the item tools show. */
data class ItemToolsState(
    /** The page's player (a ready item, with a player on this platform); null: none. */
    val player: ItemPlayerState? = null,
    /** The Trim section's parts (empty: no Trim section). */
    val trim: List<TrimPartState> = emptyList(),
    /** The Linked media section (empty: none). */
    val links: List<LinkRow> = emptyList(),
    /** Edit details → Linked media (those who may edit). */
    val linkEditor: LinkEditorState? = null,
    /** Look up details (`you.canLookUp`). */
    val lookup: LookupState? = null,
    /** Replace artwork (editors of a ready item). */
    val artwork: ArtworkState? = null,
    /** Find a music video's dialog, while open. */
    val videoSearch: VideoSearchState? = null,
) {
    val trimShown: Boolean get() = trim.isNotEmpty()
}

/** What the tools need from their page. */
internal interface ToolsPage {
    val item: ItemDetails?
    fun notice(text: String)
    fun error(text: String)

    /** An answer of the server with the item: shown, and the forms take its values. */
    fun saved(updated: ItemDetails)

    /** The page loads again (and polls while a job runs). */
    fun reload()
}

/**
 * The item tools of one page. [host] gives the preview player, the listener's volume and the room's duck, and the
 * right to import links. Runs on [scope] (the main thread); [tickMs] is the player's tick (the web's 100 ms).
 */
class ItemTools internal constructor(
    private val api: ItemApi,
    private val scope: CoroutineScope,
    private val host: ItemHost?,
    private val page: ToolsPage,
    private val tickMs: Long = TICK_MS,
    private val searchDelayMs: Long = SEARCH_DELAY_MS,
) {
    private val mutableState = MutableStateFlow(ItemToolsState())

    /** What the tools show. */
    val state: StateFlow<ItemToolsState> = mutableState.asStateFlow()

    private var closed = false
    private var item: ItemDetails? = null
    private var formsKey: String? = null

    // ---- The player ----

    private var player: PreviewPlayer? = null
    private var playerTried = false
    private var loadedVersion: Int? = null
    private var loadingJob: Job? = null
    private var tickJob: Job? = null
    private var previewEndS: Double? = null
    private var previewing: Pair<TrimPart, TrimPreview>? = null
    private var ducked = false

    // ---- The trim parts ----

    private var parts: List<Part> = emptyList()

    // ---- Links ----

    private var links: List<EditLink> = emptyList()
    private var searchJob: Job? = null

    // ---- Lookup ----

    private var lookupResult: LookupResult? = null

    /** The item (and its job) changed; [reset]: the forms take its values (a new version, a save). */
    internal fun itemChanged(i: ItemDetails, job: JobView?, reset: Boolean) {
        if (closed) return
        val before = item
        item = i
        val key = listOf(i.mediaVersion, i.status, i.trim, jobBusy(job), i.you.canEdit).joinToString("|")
        val partsReset = reset || key != formsKey
        formsKey = key
        if (partsReset) {
            stopPreview()
            parts = trimParts(i, job)
        }
        if (reset || before == null || before.links != i.links) links = i.links.map(EditLink::of)
        val ready = i.status == ItemStatus.READY
        if (!ready || (loadedVersion != null && loadedVersion != i.mediaVersion && player?.playing != true)) unloadPlayer()
        val s = mutableState.value
        mutableState.value = s.copy(
            player = if (ready && host?.canPreview == true) playerState() else null,
            trim = parts.map { it.state() },
            links = linkRows(i.links.map(EditLink::of)),
            linkEditor = if (!i.you.canEdit) {
                null
            } else if (partsReset || reset || s.linkEditor == null) {
                (s.linkEditor ?: LinkEditorState()).copy(links = linkRows(links), error = null)
            } else {
                s.linkEditor.copy(links = linkRows(links))
            },
            lookup = if (!i.you.canLookUp) null else if (reset || s.lookup == null) LookupState() else s.lookup,
            artwork = if (i.you.canEdit && ready) (if (reset) ArtworkState() else s.artwork ?: ArtworkState()) else null,
        )
        if (reset) lookupResult = null
    }

    /** The page went away: the player stops and the room isn't ducked any more. */
    fun close() {
        if (closed) return
        stopPreview()
        unloadPlayer()
        player?.release()
        player = null
        searchJob?.cancel()
        closed = true
    }

    /** The record was deleted: nothing to play or edit any more. */
    internal fun deleted() {
        close()
        mutableState.value = ItemToolsState()
    }

    // ==== The player ====

    private fun previewPlayer(): PreviewPlayer? {
        if (closed) return null
        if (player == null && !playerTried) {
            playerTried = true
            player = host?.previewPlayer()
        }
        return player
    }

    private fun isVideo(i: ItemDetails): Boolean = i.kind == ItemKind.VIDEO && !i.presentAsAudio

    /** Play / Pause of the page's player. */
    fun playPause() {
        val p = previewPlayer() ?: return
        if (p.playing) {
            p.pause()
            previewEndS = null
            previewing = null
            afterPause()
        } else {
            withLoaded { play(it) }
        }
    }

    /** The seek bar moved to [fraction] of the version. */
    fun seekTo(fraction: Double) {
        val p = previewPlayer() ?: return
        withLoaded {
            val d = p.durationMs
            if (d.isFinite() && d > 0) p.seek(fraction.coerceIn(0.0, 1.0) * d)
            redraw()
        }
    }

    /** Runs [then] once the current version is loaded (its signed URL fetched first). */
    private fun withLoaded(then: (PreviewPlayer) -> Unit) {
        val p = previewPlayer() ?: return
        val i = item ?: return
        if (loadedVersion == i.mediaVersion) {
            then(p)
            return
        }
        if (loadingJob?.isActive == true) return
        loadingJob = scope.launch {
            try {
                val urls = api.mediaUrls(i.id)
                if (closed) return@launch
                val file = if (isVideo(i)) "mezz.mp4" else "audio.m4a" // not-ui
                val path = urls.files[file] ?: throw IllegalStateException(PLAYER_FAILED)
                p.load(MediaSource.Url(api.absoluteUrl(path), hasVideo = isVideo(i)))
                loadedVersion = urls.mediaVersion
                then(p)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setPlayerError(message(e))
            }
        }
    }

    private fun play(p: PreviewPlayer) {
        p.setGain(host?.previewGain ?: 1.0)
        p.play()
        duck(true)
        startTick()
        redraw()
    }

    private fun startTick() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (true) {
                if (tickMs > 0) delay(tickMs) else return@launch
                tick()
                if (player?.playing != true) {
                    afterPause()
                    return@launch
                }
            }
        }
    }

    /** One tick: the playhead follows the player, and a preview stops at its end. */
    internal fun tick() {
        val p = player ?: return
        p.refresh()
        p.setGain(host?.previewGain ?: 1.0)
        val end = previewEndS
        if (end != null && p.positionMs / 1000 >= end) {
            p.pause()
            previewEndS = null
            previewing = null
            afterPause()
        }
        redraw()
    }

    private fun afterPause() {
        duck(false)
        redraw()
    }

    private fun duck(on: Boolean) {
        if (ducked == on) return
        ducked = on
        host?.duckRoom(on)
    }

    private fun stopPreview() {
        if (previewing != null) {
            player?.pause()
            previewing = null
            previewEndS = null
        }
        duck(false)
    }

    private fun unloadPlayer() {
        loadingJob?.cancel()
        tickJob?.cancel()
        if (loadedVersion != null) player?.pause()
        loadedVersion = null
        previewing = null
        previewEndS = null
        duck(false)
    }

    private fun setPlayerError(text: String) = update { s -> s.copy(player = s.player?.copy(error = text)) }

    private fun playerState(): ItemPlayerState {
        val i = item
        val p = player
        val loaded = loadedVersion != null && p != null
        val pos = if (loaded) p!!.positionMs else 0.0
        val dur = if (loaded) p!!.durationMs else Double.NaN
        val known = dur.isFinite() && dur > 0
        return ItemPlayerState(
            video = i != null && isVideo(i),
            playing = loaded && p!!.playing,
            positionText = formatDuration(max(0.0, pos)).ifEmpty { "0:00" },
            durationText = if (known) formatDuration(dur) else formatDuration(i?.durationMs?.toDouble()),
            fraction = if (known) (pos / dur).coerceIn(0.0, 1.0) else 0.0,
            error = if (loaded) p!!.error?.let { PLAYER_FAILED } else null,
        )
    }

    private fun redraw() {
        if (closed) return
        update { s ->
            s.copy(
                player = s.player?.let { old -> playerState().let { now -> now.copy(error = now.error ?: old.error) } },
                trim = parts.map { it.state() },
            )
        }
    }

    // ==== Trim ====

    /** The trim parts of [i]: for editors of a ready item with a kept original, while no job runs. */
    private fun trimParts(i: ItemDetails, job: JobView?): List<Part> {
        val view = i.trim ?: return emptyList()
        if (!i.you.canEdit || i.status != ItemStatus.READY || jobBusy(job)) return emptyList()
        val video = i.kind == ItemKind.VIDEO
        val audio = Part(TrimPart.AUDIO, view, video)
        return if (video) listOf(Part(TrimPart.VIDEO, view, true), audio) else listOf(audio)
    }

    private fun part(p: TrimPart): Part? = parts.firstOrNull { it.part == p }

    /** The start field typed (applied with [commitStart]). */
    fun setStartText(p: TrimPart, text: String) = part(p)?.let { it.startText = text; redraw() }

    fun setEndText(p: TrimPart, text: String) = part(p)?.let { it.endText = text; redraw() }

    /** The typed start applied (Enter, or the field left): a time moves the handle, else the problem. */
    fun commitStart(p: TrimPart) = part(p)?.let { it.typed(it.startText, start = true); redraw() }

    fun commitEnd(p: TrimPart) = part(p)?.let { it.typed(it.endText, start = false); redraw() }

    /** A handle dragged to [fraction] of the timeline. */
    fun dragStart(p: TrimPart, fraction: Double) = part(p)?.let { it.moveTo(fractionToMs(fraction, it.timeline).toDouble(), true); redraw() }

    fun dragEnd(p: TrimPart, fraction: Double) = part(p)?.let { it.moveTo(fractionToMs(fraction, it.timeline).toDouble(), false); redraw() }

    /** A handle moved by one frame ([dir] −1 or 1; the arrow keys). */
    fun step(p: TrimPart, start: Boolean, dir: Int) = part(p)?.let {
        val from = if (start) it.range.startMs else it.range.endMs
        it.moveTo(from + dir * (1000.0 / TRIM_FPS), start)
        redraw()
    }

    /** Set start / Set end: the player's position. */
    fun setAtPlayhead(p: TrimPart, start: Boolean) {
        val part = part(p) ?: return
        val pl = previewPlayer()
        if (pl == null) {
            part.error = NO_PLAYER
            redraw()
            return
        }
        part.error = null
        val t = if (loadedVersion != null) pl.positionMs / 1000 else 0.0
        part.range = if (start) startAtPlayhead(part.range, part.playerSpan, t) else endAtPlayhead(part.range, part.playerSpan, t, part.timeline)
        part.syncTexts()
        redraw()
    }

    /** Preview (the whole selection) or Preview end (its last 8 s); while it plays the button is Stop. */
    fun preview(p: TrimPart, which: TrimPreview) {
        val part = part(p) ?: return
        val pl = previewPlayer()
        if (previewing == (p to which)) {
            pl?.pause()
            previewing = null
            previewEndS = null
            afterPause()
            return
        }
        val span = if (which == TrimPreview.WHOLE) previewSpan(part.playerSpan, part.range) else previewEndSpan(part.playerSpan, part.range)
        if (span == null || pl == null) {
            part.error = NO_PREVIEW
            redraw()
            return
        }
        part.error = null
        previewing = p to which
        previewEndS = span.toS
        redraw()
        withLoaded {
            it.seek(span.fromS * 1000)
            play(it)
        }
    }

    /** Save: queues the trim job; the item stays on its current version until then. */
    fun saveTrim(p: TrimPart) {
        val part = part(p) ?: return
        postTrim(part, part.body(part.range))
    }

    /** "Follow the video trim" / "Remove the trim": removes the audio trim. */
    fun removeAudioTrim() {
        val part = part(TrimPart.AUDIO) ?: return
        postTrim(part, audioTrimBody(part.view, null))
    }

    private fun postTrim(part: Part, body: JsonObject) {
        val i = item ?: return
        if (part.saving) return
        part.saving = true
        part.error = null
        redraw()
        scope.launch {
            try {
                api.trim(i.id, body)
                if (closed) return@launch
                part.saving = false
                page.notice(TRIM_SAVED)
                page.reload()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                part.saving = false
                part.error = message(e)
                redraw()
            }
        }
    }

    /** One trim timeline's logic (`item.ts` `timelinePanel` and `trimPanels`). */
    private inner class Part(val part: TrimPart, val view: ItemTrim, private val video: Boolean) {
        /** The timeline's length (the audio part's starts at 0). */
        val timeline: ItemTrim = if (part == TrimPart.VIDEO) view else view.copy(videoStartMs = 0)

        /** The player's span on the original's timeline. */
        val playerSpan: ItemTrim = if (part == TrimPart.VIDEO) view else playerView(view, video)
        var range: TrimRange = if (part == TrimPart.VIDEO) currentRange(view) else audioRange(view, video)
        var startText = formatTrimTime(range.startMs)
        var endText = formatTrimTime(range.endMs)
        var saving = false
        var error: String? = null

        fun estimate(): TrimEstimate = if (part == TrimPart.VIDEO) trimEstimate(view, range) else audioEstimate(view, video, range)

        fun body(r: TrimRange): JsonObject = if (part == TrimPart.VIDEO) trimBody(view, r) else audioTrimBody(view, r)

        fun moveTo(ms: Double, start: Boolean) {
            range = if (start) moveStart(range, ms) else moveEnd(range, ms, timeline)
            syncTexts()
        }

        fun syncTexts() {
            startText = formatTrimTime(range.startMs)
            endText = formatTrimTime(range.endMs)
        }

        fun typed(text: String, start: Boolean) {
            val ms = parseTrimTime(text)
            error = if (ms == null) TYPE_A_TIME else null
            if (ms != null) range = if (start) moveStart(range, ms.toDouble()) else moveEnd(range, ms.toDouble(), timeline)
            syncTexts()
        }

        fun state(): TrimPartState {
            val e = estimate()
            val pl = player
            val playhead = if (pl != null && loadedVersion != null) playheadMs(playerSpan, pl.positionMs / 1000) else playheadMs(playerSpan, 0.0)
            val note = if (part == TrimPart.VIDEO) {
                ""
            } else if (video) {
                "Audio-only rooms play this range of the video's audio (" +
                    (if (view.audioStartMs == null) "now the same as the video" else "now " + formatTrimTime(view.audioOnlyMs ?: 0) + " long") +
                    "); other rooms play the video's own audio."
            } else {
                "The audio is encoded again from the original for this range; the original is kept."
            }
            val times = "Times are on the original file (" + formatTrimTime(view.originalMs) + " long)."
            return TrimPartState(
                part = part,
                title = when {
                    part == TrimPart.VIDEO -> TRIM_VIDEO
                    video -> TRIM_AUDIO_FOR_ROOMS
                    else -> TRIM_AUDIO
                },
                note = if (note.isEmpty()) times else "$note $times",
                startText = startText,
                endText = endText,
                startFraction = msToFraction(range.startMs.toDouble(), timeline),
                endFraction = msToFraction(range.endMs.toDouble(), timeline),
                playheadFraction = msToFraction(playhead, timeline),
                hint = trimEstimateText(e),
                canSave = e.kind != TrimKind.NONE && !saving,
                saving = saving,
                previewing = previewing?.takeIf { it.first == part }?.second,
                extraLabel = if (part == TrimPart.AUDIO && view.audioStartMs != null) (if (video) FOLLOW_VIDEO_TRIM else REMOVE_TRIM) else null,
                error = error,
            )
        }
    }

    // ==== Linked media ====

    private fun linkRows(list: List<EditLink>): List<LinkRow> {
        val names = editLinkNames(list)
        return list.mapIndexed { i, l ->
            if (l.type == LinkType.EXTERNAL) {
                LinkRow(names[i], externalText(l.url, l.label), url = l.url)
            } else {
                val t = l.item
                LinkRow(
                    names[i], t?.title.orEmpty(), t?.artist?.ifEmpty { null }, expired = t?.status == ItemStatus.PURGED,
                    route = t?.let { Route.Item(it.id) },
                )
            }
        }
    }

    /** The editor's list as it stands (null: no editor), for Save. */
    internal fun editedLinks(): List<EditLink>? = if (mutableState.value.linkEditor == null) null else links

    private fun updateEditor(f: (LinkEditorState) -> LinkEditorState) = update { s -> s.linkEditor?.let { s.copy(linkEditor = f(it)) } ?: s }

    /** The type to add. */
    fun setLinkType(type: String) = updateEditor { it.copy(type = type, error = null) }

    /** The library search typed: searched 250 ms after the last keystroke. */
    fun setLinkQuery(q: String) {
        updateEditor { it.copy(query = q) }
        searchJob?.cancel()
        if (q.trim().isEmpty()) {
            updateEditor { it.copy(results = null) }
            return
        }
        searchJob = scope.launch {
            if (searchDelayMs > 0) delay(searchDelayMs)
            search(q.trim())
        }
    }

    /** Enter in the search field: searches now. */
    fun searchLinksNow() {
        val q = mutableState.value.linkEditor?.query?.trim().orEmpty()
        searchJob?.cancel()
        if (q.isEmpty()) return
        searchJob = scope.launch { search(q) }
    }

    private suspend fun search(q: String) {
        try {
            val found = api.searchLibrary(q)
            val self = item?.id
            updateEditor { it.copy(results = found.filter { r -> r.id != self }) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            updateEditor { it.copy(error = message(e)) }
        }
    }

    /** A search result picked: linked as the chosen video type. */
    fun addLinkItem(target: LinkedItem) {
        val e = mutableState.value.linkEditor ?: return
        if (e.external) return
        if (add(EditLink(e.type, item = target))) updateEditor { it.copy(query = "", results = null) }
    }

    fun setLinkUrl(v: String) = updateEditor { it.copy(url = v) }

    fun setLinkLabel(v: String) = updateEditor { it.copy(label = v) }

    /** External: Add. */
    fun addExternalLink() {
        val e = mutableState.value.linkEditor ?: return
        if (add(EditLink(LinkType.EXTERNAL, url = e.url.trim(), label = e.label))) updateEditor { it.copy(url = "", label = "") }
    }

    private fun add(l: EditLink): Boolean {
        val problem = addLinkProblem(item?.id.orEmpty(), links, l)
        updateEditor { it.copy(error = problem) }
        if (problem != null) return false
        links = links + l
        updateEditor { it.copy(links = linkRows(links)) }
        return true
    }

    fun moveLinkAt(i: Int, delta: Int) {
        links = moveLink(links, i, delta)
        updateEditor { it.copy(links = linkRows(links)) }
    }

    fun removeLinkAt(i: Int) {
        links = removeLink(links, i)
        updateEditor { it.copy(links = linkRows(links), error = null) }
    }

    /** Save's refusal of the list (shown under the editor). */
    internal fun linksRefused(text: String) = updateEditor { it.copy(error = text) }

    // ==== Find a music video ====

    /** Opens the dialog and searches (never in a store build: [StoreBuild]). */
    fun findVideo() {
        if (StoreBuild.enabled) return
        val i = item ?: return
        if (mutableState.value.videoSearch != null) return
        update { it.copy(videoSearch = VideoSearchState(i.title, status = SEARCHING)) }
        scope.launch {
            try {
                val found = api.videoSearch(i.id)
                updateSearch { s ->
                    s.copy(
                        status = if (found.isEmpty()) NO_VIDEO_FOUND else PICK_ONE,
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
    fun pickVideo(videoId: String) {
        if (StoreBuild.enabled) return
        val i = item ?: return
        val s = mutableState.value.videoSearch ?: return
        if (s.picking) return
        val c = s.candidates.firstOrNull { it.videoId == videoId } ?: return
        updateSearch { it.copy(picking = true, error = null, status = "Adding " + c.title + "…") }
        scope.launch {
            try {
                val r = api.videoPick(i.id, videoId)
                if (closed) return@launch
                update { it.copy(videoSearch = null) }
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
    fun closeVideoSearch() = update { it.copy(videoSearch = null) }

    private fun updateSearch(f: (VideoSearchState) -> VideoSearchState) = update { s -> s.videoSearch?.let { s.copy(videoSearch = f(it)) } ?: s }

    private fun searchError(e: Exception): String = searchErrorText((e as? ApiException)?.code, message(e))

    // ==== Look up details ====

    private fun updateLookup(f: (LookupState) -> LookupState) = update { s -> s.lookup?.let { s.copy(lookup = f(it)) } ?: s }

    /** Look up details (the item's own album). */
    fun lookUp() = runLookup(JsonObject(emptyMap()))

    /** An album of the picker: looked up again with it. */
    fun pickAlbum(index: Int) {
        val c = lookupResult?.albums?.getOrNull(index) ?: return
        runLookup(albumPickBody(c))
    }

    private fun runLookup(body: JsonObject) {
        val i = item ?: return
        if (mutableState.value.lookup?.running != false) return
        updateLookup { LookupState(running = true, status = LOOKING_UP) }
        scope.launch {
            try {
                val r = api.lookup(i.id, body)
                if (closed) return@launch
                lookupResult = r
                updateLookup { showLookup(i, r) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateLookup { LookupState(error = message(e)) }
            }
        }
    }

    private fun showLookup(i: ItemDetails, r: LookupResult): LookupState = when (r.result) {
        LookupResult.FOUND -> {
            val found = r.details ?: LookupDetails()
            val rows = reviewRows(lookupDetailsOf(i), found)
            val cover = r.cover?.takeIf { i.status == ItemStatus.READY }?.let { c ->
                LookupCoverState(
                    currentUrl = if (i.hasCover) api.absoluteUrl(mediaUrl(i.id, i.mediaVersion, COVER_FILE)) else null,
                    foundUrl = api.absoluteUrl(c.url),
                    caption = listOf(FOUND, sizeText(c.width, c.height)).filter { it.isNotEmpty() }.joinToString(" · "),
                    checked = coverChecked(i.hasCover),
                )
            }
            LookupState(
                status = if (rows.isEmpty()) NOTHING_MORE else null,
                notice = r.notice,
                namesOnly = r.namesOnly,
                review = rows,
                checked = rows.filter { it.checked }.map { it.field }.toSet(),
                cover = cover,
            )
        }
        LookupResult.ALBUMS -> LookupState(
            status = if (r.albums.isEmpty()) "$NOTHING_FOUND." else WHICH_ALBUM,
            notice = r.notice,
            albums = r.albums.map(::candidateText),
        )
        else -> LookupState(status = "$NOTHING_FOUND.", notice = r.notice)
    }

    /** A review row's checkbox. */
    fun setReviewChecked(field: ReviewField, checked: Boolean) =
        updateLookup { it.copy(checked = if (checked) it.checked + field else it.checked - field) }

    /** "Use the found cover". */
    fun setCoverChecked(checked: Boolean) = updateLookup { l -> l.copy(cover = l.cover?.copy(checked = checked)) }

    /** Cancel: the review goes. */
    fun cancelLookup() {
        lookupResult = null
        updateLookup { LookupState() }
    }

    /** Apply: the checked fields (`PATCH` with the token), then the cover if checked. */
    fun applyLookup() {
        val i = item ?: return
        val r = lookupResult ?: return
        val l = mutableState.value.lookup ?: return
        val token = r.lookupToken ?: return
        if (l.applying) return
        val body = lookupApplyBody(r.details ?: LookupDetails(), l.checked, token)
        val useCover = l.cover?.checked == true
        if (body == null && !useCover) {
            updateLookup { it.copy(error = NOTHING_CHECKED) }
            return
        }
        updateLookup { it.copy(applying = true, error = null) }
        scope.launch {
            try {
                var updated: ItemDetails? = null
                if (body != null) updated = api.update(i.id, body)
                if (useCover) updated = api.applyLookupCover(i.id, token)
                if (closed) return@launch
                lookupResult = null
                updateLookup { LookupState() }
                page.notice(if (useCover) APPLIED_COVER else APPLIED)
                updated?.let { page.saved(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateLookup { it.copy(applying = false, error = message(e)) }
            }
        }
    }

    // ==== Replace artwork ====

    /** The picked file's type and size, checked before its bytes are read: false (with the problem) when refused. */
    fun checkArtwork(type: String, size: Long): Boolean {
        val problem = artworkProblem(type, size)
        update { s -> s.copy(artwork = s.artwork?.copy(error = problem)) }
        return problem == null
    }

    /** The picker failed (the file couldn't be read). */
    fun artworkFailed(text: String) = update { s -> s.copy(artwork = s.artwork?.copy(busy = false, error = text)) }

    /** Sends the picked image ([type] its MIME type, "" when unknown). */
    fun replaceArtwork(bytes: ByteArray, type: String) {
        val i = item ?: return
        val a = mutableState.value.artwork ?: return
        if (a.busy || !checkArtwork(type, bytes.size.toLong())) return
        update { s -> s.copy(artwork = ArtworkState(busy = true)) }
        scope.launch {
            try {
                val updated = api.uploadCover(i.id, bytes, type)
                if (closed) return@launch
                update { s -> s.copy(artwork = ArtworkState()) }
                page.notice(ARTWORK_REPLACED)
                page.saved(updated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { s -> s.copy(artwork = ArtworkState(error = message(e))) }
            }
        }
    }

    // ==== Internals ====

    private fun update(f: (ItemToolsState) -> ItemToolsState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message?.ifEmpty { null } ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** The player's tick (the web's 100 ms). */
        const val TICK_MS = 100L

        /** The linked media search waits this long after the last keystroke (the web's 250 ms). */
        const val SEARCH_DELAY_MS = 250L

        private const val COVER_FILE = "cover.jpg" // not-ui
        const val PLAY = "Play"
        const val PAUSE = "Pause"
        const val PLAYER_FAILED = "This item can't be played here."
        const val TRIM = "Trim"
        const val TRIM_VIDEO = "Trim video"
        const val TRIM_AUDIO = "Trim audio"
        const val TRIM_AUDIO_FOR_ROOMS = "Trim audio for audio-only rooms"
        const val START = "Start"
        const val END = "End"
        const val SET_START = "Set start"
        const val SET_END = "Set end"
        const val PREVIEW = "Preview"
        const val PREVIEW_END = "Preview end"
        const val STOP = "Stop"
        const val SAVE = "Save"
        const val FOLLOW_VIDEO_TRIM = "Follow the video trim"
        const val REMOVE_TRIM = "Remove the trim"
        const val TYPE_A_TIME = "Type a time as m:ss.mmm, e.g. 1:05.250."
        const val NO_PREVIEW = "The current version has none of the selection to preview; Save makes it."
        const val NO_PLAYER = "There is no player to take the position from."
        const val TRIM_SAVED = "Trim saved: the item is being encoded. It keeps playing the current version until then."

        const val LINKED_MEDIA = "Linked media"
        const val MEDIA_EXPIRED = "(media expired)"
        const val NONE_YET = "None yet."
        const val ADD = "Add"
        const val TYPE = "Type"
        const val SEARCH_LIBRARY = "Search your library"
        const val NOTHING_FOUND_LIBRARY = "Nothing found."
        const val LINK = "Link"
        const val LINK_HINT = "https://…"
        const val LABEL_OPTIONAL = "Label (optional)"
        const val MOVE_UP = "Move up"
        const val MOVE_DOWN = "Move down"
        const val REMOVE = "Remove"
        const val DETAILS_SAVED = "Details saved."

        const val FIND_VIDEO_TITLE = LinkTexts.FIND_A_MUSIC_VIDEO_TITLE
        const val SEARCHING = "Searching…"
        const val PICK_ONE = "Pick one:"
        const val CANCEL = "Cancel"

        const val LOOK_UP = "Look up details"
        const val LOOKING_UP = "Looking up the details…"
        const val WHICH_ALBUM = "Which album is it on? Pick one to look its details up."
        const val NAMES_ONLY = "Matched by names only: check that it's the right album."
        const val NOTHING_MORE = "Nothing more than the item has."
        const val FIELD = "Field"
        const val NOW = "Now"
        const val FOUND = "Found"
        const val SAME = "same"
        const val NO_COVER_NOW = "No cover now"
        const val USE_FOUND_COVER = "Use the found cover"
        const val APPLY = "Apply"
        const val NOTHING_CHECKED = "Nothing is checked."
        const val APPLIED = "Applied."
        const val APPLIED_COVER = "Applied. The new cover shows once the card is made again."

        const val REPLACE_ARTWORK = "Replace artwork"
        const val ARTWORK_REPLACED = "Artwork replaced. The new cover shows once the card is made again."
        const val ARTWORK_UNREADABLE = "The image couldn't be read."

        /** Replace artwork's sources where there are two (iOS): the photo library, or a file. */
        const val PHOTO_LIBRARY = "Photo Library"
        const val CHOOSE_FILE = "Choose File…"

        /** "Use the found Title" (a review checkbox's accessibility label). */
        fun useFound(label: String): String = "Use the found $label"

        private fun candidateRowOf(c: VideoCandidate) = VideoCandidateRow(c.videoId, c.title, candidateDetail(c), thumbnailSrc(c), videoPreviewUrl(c.videoId))
    }
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** When a change that can be undone was made: "14:32" today, else "Nov 3 14:32" (the web's `changeTime`). */
@OptIn(ExperimentalTime::class)
fun changeTimeText(ms: Long, nowMs: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String {
    val d = Instant.fromEpochMilliseconds(ms).toLocalDateTime(zone)
    val now = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone)
    val time = d.hour.toString().padStart(2, '0') + ":" + d.minute.toString().padStart(2, '0')
    return if (d.date == now.date) time else MONTHS[d.month.ordinal] + " " + d.day + " " + time
}
