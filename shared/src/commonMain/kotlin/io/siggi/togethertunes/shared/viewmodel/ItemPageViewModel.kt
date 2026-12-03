package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.alone.mediaUrl
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.JobState
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.library.sourcePageUrl
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.player.PreviewPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The item page (the web's `item.ts`; ui.md "Item page"): the cover, the title with its status badge, the
// details, the Processing status (the item and its latest job polled every 2 s while ingest is in progress,
// `media.ts` `watchItem`; first while a job is queued or running, else at the bottom), the actions the
// server allows (`you.*`: Add to / Remove from my library, Retry, Pin / Unpin, Purge media; Copy link and Add to
// playlist for everyone signed in), the playlists of the user's that hold it, and Edit details (open by default):
// title, artists, album and the song details (`songdetails.ts`), media type and show. The item tools (the player and
// trim, linked media, find a music video, look up details, replace artwork) are [ItemTools] ([tools]); Undo and
// Delete record are actions here.
// UI-free: every platform draws [ItemPageState]. The server enforces every rule.

/** A label and value of the details list. */
data class ItemField(val label: String, val value: String)

/** The Processing section: the latest job. */
data class ItemProcessing(
    /** "Download: running, 42%". */
    val summary: String,
    /** The bar while the job is queued or running (0..1), else null. */
    val progress: Double?,
    /** "Queued … · started … · finished …". */
    val times: String,
    /** The job's log (for those who may edit), null without one. */
    val log: String?,
    /** Whether the log is unfolded: open for a failed item until the user folds it. */
    val logOpen: Boolean,
    /** It shows at the top (a job is queued or running), else at the bottom of the page. */
    val first: Boolean,
)

/** The page's action buttons. */
enum class ItemAction(private val text: String) {
    ADD_TO_LIBRARY("Add to my library"),
    FETCH_AND_ADD(""),
    REMOVE_FROM_LIBRARY("Remove from my library"),
    COPY_LINK("Copy link"),

    /** The system's share sheet with the page's link (where the platform has one; the app's addition). */
    SHARE("Share…"),
    RETRY("Retry"),
    PIN("Pin"),
    UNPIN("Unpin"),
    PURGE("Purge media"),

    /** Undo the last media change (labelled with its time: [ItemPageState.undoLabel]). */
    UNDO("Undo"),

    /** Find a music video… (no linked video yet; may import links). */
    FIND_VIDEO(""),

    /** Delete record (admins). */
    DELETE_RECORD("Delete record"),
    ;

    /** The button's label (the link features' from [LinkTexts], left out of a store build: [StoreBuild]). */
    val label: String
        get() = when (this) {
            FETCH_AND_ADD -> if (StoreBuild.enabled) "" else LinkTexts.FETCH_AND_ADD
            FIND_VIDEO -> if (StoreBuild.enabled) "" else LinkTexts.FIND_A_MUSIC_VIDEO
            else -> text
        }
}

/** One of the user's playlists holding the item (it opens there). */
data class ItemPlaylist(val id: String, val name: String, val route: Route)

/** A question waiting for an answer. */
sealed class ItemQuestion {
    abstract val text: String

    /** A yes / no question ([okLabel], [danger] for Delete). */
    data class Confirm(val kind: ConfirmKind, override val text: String, val okLabel: String, val danger: Boolean) : ItemQuestion()

    /** The media type an uncategorized video needs before it goes into the library. */
    data class Classify(
        override val text: String,
        val fields: ClassifyFields,
        val error: String? = null,
    ) : ItemQuestion() {
        val types: List<String> get() = CLASSIFY_TYPES
        val showFields: Boolean get() = fields.mediaType == MediaType.SHOW
    }

    enum class ConfirmKind { PURGE, REMOVE_FROM_LIBRARY, DELETE_RECORD }
}

/** Edit details: the form's values as typed, its problems, and whether it is open. */
data class ItemEditState(
    val open: Boolean = true,
    val title: String = "",
    val artists: List<String> = emptyList(),
    val album: String = "",
    val input: DetailsInput = DetailsInput(),
    /** The media types to pick from; empty: no media type and show fields (an audio item). */
    val mediaTypes: List<String> = emptyList(),
    val mediaType: String = "",
    val showName: String = "",
    val season: String = "",
    val episode: String = "",
    /** The problem beside each field. */
    val fieldErrors: Map<DetailField, String> = emptyMap(),
    /** The line under the form ("Check the fields marked above.", the server's refusal). */
    val error: String? = null,
    val saving: Boolean = false,
) {
    val hasMediaType: Boolean get() = mediaTypes.isNotEmpty()
}

/** Whether the page is loading, shown, or couldn't be loaded. */
enum class ItemLoad { LOADING, READY, NOT_FOUND, FAILED }

/** What the item page shows. */
data class ItemPageState(
    val id: String,
    val load: ItemLoad = ItemLoad.LOADING,
    /** Why it couldn't be loaded (with Try again). */
    val failure: String? = null,
    val title: String = "",
    val artist: String = "",
    /** "Downloading 45 %", "Failed", "Media expired"; null for a ready item. */
    val badge: String? = null,
    /** The cover's absolute URL (load with the frame's image headers); null: the placeholder. */
    val coverUrl: String? = null,
    /** The missing-cover picture for the item's media type. */
    val coverKind: CoverKind = CoverKind.MUSIC,
    val fields: List<ItemField> = emptyList(),
    /** The source's page ("Open in browser"), for an item fetched from a link. */
    val sourceUrl: String? = null,
    /** Warnings in the error colour (a failed ingest, the still image). */
    val warnings: List<String> = emptyList(),
    /** Muted notes (a failed upload can't be retried, media expired). */
    val notes: List<String> = emptyList(),
    val processing: ItemProcessing? = null,
    val actions: List<ItemAction> = emptyList(),
    /** "Add to playlist…" shows, with these playlists to pick from. */
    val canAddToPlaylist: Boolean = false,
    val addPlaylists: List<Playlist> = emptyList(),
    /** The user's playlists holding the item; null while unknown or not in the library. */
    val inPlaylists: List<ItemPlaylist>? = null,
    /** Edit details, for those who may edit; null otherwise. */
    val edit: ItemEditState? = null,
    /** An action is running (its buttons are disabled). */
    val working: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
    val question: ItemQuestion? = null,
    /** The record is gone (Delete record, or it was deleted elsewhere). */
    val deleted: Boolean = false,
    /** Undo's label, "Undo the change from 14:32", while a media change can be undone. */
    val undoLabel: String? = null,
) {
    /** The label of action [a] (Undo's names the change's time). */
    fun labelOf(a: ItemAction): String = if (a == ItemAction.UNDO) undoLabel ?: a.label else a.label
}

/** The frame's side of the item page. */
interface ItemHost {
    /** The user's playlists (Liked Songs first), for "Add to playlist…". */
    val playlists: List<Playlist>

    /** The library changed (an add, a removal): the sidebar's counts load again. */
    fun libraryChanged()

    /** May import links (`library.youtube`): Find a music video…. */
    val canImportLinks: Boolean get() = false

    /** This platform has a player for the page (the trim preview). */
    val canPreview: Boolean get() = false

    /** A new player for the page (released when the page goes); null: none. */
    fun previewPlayer(): PreviewPlayer? = null

    /** The listener's volume as a gain (0 when muted): the page's player follows it. */
    val previewGain: Double get() = 1.0

    /** While the page's player plays, the room is silent ([on]); never the listener's own mute. */
    fun duckRoom(on: Boolean) = Unit
}

/**
 * The page of item [id]: [state], [start] (loads, then polls while ingest is in progress), the actions, and Edit
 * details. Runs on [scope] (the main thread); [close] stops it. [pollMs] is the polling interval (the web's 2 s).
 */
class ItemPageViewModel(
    val id: String,
    private val api: ItemApi,
    private val scope: CoroutineScope,
    private val host: ItemHost? = null,
    private val timeText: (Long) -> String = ::dateTimeText,
    private val pollMs: Long = POLL_MS,
    /** Undo's time ("14:32" today, else "Nov 3 14:32"). */
    private val undoTimeText: (Long) -> String = ::undoTimeNow,
    toolsTickMs: Long = ItemTools.TICK_MS,
    toolsSearchDelayMs: Long = ItemTools.SEARCH_DELAY_MS,
    /** Share shows beside Copy link (the platform has a share sheet). */
    private val canShare: Boolean = io.siggi.togethertunes.shared.getPlatform().canShare,
) {
    private val mutableState = MutableStateFlow(ItemPageState(id))

    /** The item tools (the player and trim, linked media, find a music video, look up details, replace artwork). */
    val tools: ItemTools = ItemTools(api, scope, host, toolsPage(), toolsTickMs, toolsSearchDelayMs)

    /** What the page shows. */
    val state: StateFlow<ItemPageState> = mutableState.asStateFlow()

    /** The route of this page. */
    val route: Route.Item get() = Route.Item(id)

    private var item: ItemDetails? = null
    private var job: JobView? = null
    private var formsKey: String? = null
    private var editOpen = true
    private var logOpen: Boolean? = null
    private var pollJob: Job? = null
    private var holdingJob: Job? = null
    private var started = false
    private var closed = false

    /** What the classify question was asked for: null = the library, else the playlist's id and name. */
    private var classifyFor: Pair<String, String>? = null
    private var classifyAsked = false

    /** Loads the page and polls while ingest is in progress (once; later calls do nothing). */
    fun start() {
        if (started || closed) return
        started = true
        refresh()
    }

    private var findVideoOnLoad = false

    /** Find a music video… as soon as the item has loaded (the song menu's entry opened this page). */
    fun findVideoOnLoad() {
        if (item != null) tools.findVideo() else findVideoOnLoad = true
    }

    /** Try again after the page couldn't be loaded. */
    fun retryLoad() {
        if (closed) return
        mutableState.value = mutableState.value.copy(load = ItemLoad.LOADING, failure = null)
        refresh()
    }

    /** Stops the polling and the requests. */
    fun close() {
        closed = true
        pollJob?.cancel()
        holdingJob?.cancel()
        tools.close()
    }

    // ---- Actions ----

    /**
     * An action button. Copy link returns the URL to copy (then call [copied]), Share the URL for the system's share
     * sheet; the others return null.
     */
    fun act(action: ItemAction): String? {
        val it = item ?: return null
        if (closed || mutableState.value.working) return null
        when (action) {
            ItemAction.COPY_LINK, ItemAction.SHARE -> return api.absoluteUrl(route.path)
            ItemAction.ADD_TO_LIBRARY, ItemAction.FETCH_AND_ADD -> {
                classifyFor = null
                classifyAsked = false
                run(ADDED_TO_LIBRARY, libraryChanged = true) { api.addToLibrary(it.id) }
            }
            ItemAction.REMOVE_FROM_LIBRARY -> removeFromLibrary()
            ItemAction.RETRY -> run(FETCHING_AGAIN) { api.retry(it.id) }
            ItemAction.PIN -> run(PINNED) { api.setPinned(it.id, true) }
            ItemAction.UNPIN -> run(UNPINNED) { api.setPinned(it.id, false) }
            ItemAction.PURGE -> ask(ItemQuestion.Confirm(ItemQuestion.ConfirmKind.PURGE, PURGE_QUESTION, DELETE, danger = true))
            ItemAction.UNDO -> run(UNDONE) { api.undo(it.id) }
            ItemAction.FIND_VIDEO -> tools.findVideo()
            ItemAction.DELETE_RECORD ->
                ask(ItemQuestion.Confirm(ItemQuestion.ConfirmKind.DELETE_RECORD, DELETE_RECORD_QUESTION, DELETE, danger = true))
        }
        return null
    }

    /** The link was copied ([ok]) or couldn't be. */
    fun copied(ok: Boolean) = update { it.copy(notice = if (ok) LINK_COPIED else null, error = if (ok) null else COPY_FAILED) }

    /** "Add to playlist…": adds the item at the end of [playlist] (and to the library). */
    fun addToPlaylist(playlist: Playlist) {
        val it = item ?: return
        if (closed || mutableState.value.working) return
        classifyFor = playlist.id to playlist.name
        classifyAsked = false
        run(addedTo(playlist.name), libraryChanged = true) { api.addToPlaylist(playlist.id, it.id) }
    }

    /** Edit details folded or unfolded (a user's close sticks while the page shows). */
    fun setEditOpen(open: Boolean) {
        editOpen = open
        updateEdit { it.copy(open = open) }
    }

    /** The job log folded or unfolded. */
    fun setLogOpen(open: Boolean) {
        logOpen = open
        update { s -> s.copy(processing = s.processing?.copy(logOpen = open)) }
    }

    /** The question's OK. */
    fun confirm() {
        val q = mutableState.value.question as? ItemQuestion.Confirm ?: return
        val it = item ?: return
        update { s -> s.copy(question = null) }
        when (q.kind) {
            ItemQuestion.ConfirmKind.PURGE -> run(PURGED) { api.purge(it.id) }
            ItemQuestion.ConfirmKind.REMOVE_FROM_LIBRARY ->
                run(REMOVED_FROM_LIBRARY, libraryChanged = true) { api.removeFromLibrary(it.id) }
            ItemQuestion.ConfirmKind.DELETE_RECORD -> deleteRecord(it.id)
        }
    }

    /** The question's Cancel (nothing happens). */
    fun cancelQuestion() = update { it.copy(question = null) }

    // ---- The classify question ----

    fun setClassifyType(type: String) = updateClassify { it.copy(fields = it.fields.copy(mediaType = type), error = null) }
    fun setClassifyShowName(v: String) = updateClassify { it.copy(fields = it.fields.copy(showName = v)) }
    fun setClassifySeason(v: String) = updateClassify { it.copy(fields = it.fields.copy(season = v)) }
    fun setClassifyEpisode(v: String) = updateClassify { it.copy(fields = it.fields.copy(episode = v)) }

    /** Add with the chosen type, or the problem with the choice. */
    fun submitClassify() {
        val q = mutableState.value.question as? ItemQuestion.Classify ?: return
        val it = item ?: return
        val f = q.fields
        when (val b = classifyBody(f.mediaType, f.showName, f.season, f.episode)) {
            is MediaTypeBody.Problem -> updateClassify { c -> c.copy(error = b.error) }
            is MediaTypeBody.Ok -> {
                update { s -> s.copy(question = null) }
                val target = classifyFor
                val type = b.body.mediaType
                val show = b.body.show
                if (target == null) {
                    run(ADDED_TO_LIBRARY, libraryChanged = true) { api.addToLibrary(it.id, type, show) }
                } else {
                    run(addedTo(target.second), libraryChanged = true) { api.addToPlaylist(target.first, it.id, type, show) }
                }
            }
        }
    }

    // ---- Edit details ----

    fun setTitle(v: String) = updateEdit { it.copy(title = v) }
    fun setAlbum(v: String) = updateEdit { it.copy(album = v) }
    fun setArtist(index: Int, v: String) = updateEdit { e ->
        if (index !in e.artists.indices) e else e.copy(artists = e.artists.toMutableList().also { it[index] = v })
    }
    fun addArtist() = updateEdit { it.copy(artists = addName(it.artists)) }
    fun removeArtist(index: Int) = updateEdit { it.copy(artists = removeName(it.artists, index)) }
    fun moveArtist(index: Int, delta: Int) = updateEdit { it.copy(artists = moveName(it.artists, index, delta)) }
    fun setInput(transform: (DetailsInput) -> DetailsInput) = updateEdit { it.copy(input = transform(it.input)) }
    fun setMediaType(v: String) = updateEdit { it.copy(mediaType = v) }
    fun setShowName(v: String) = updateEdit { it.copy(showName = v) }
    fun setSeason(v: String) = updateEdit { it.copy(season = v) }
    fun setEpisode(v: String) = updateEdit { it.copy(episode = v) }

    /**
     * Save: the problems beside their fields before anything is sent ("Check the fields marked above."), else
     * `PATCH /api/items/{id}` with the title, album, song details and (for videos) the media type and show; "Saved."
     * A server `400 invalid_<field>` shows beside that field.
     */
    fun save() {
        val it = item ?: return
        val e = mutableState.value.edit ?: return
        if (closed || e.saving) return
        val details = detailsBody(it.artist, it.artists, e.artists, e.input)
        if (details is DetailsBody.Problems) {
            updateEdit { x -> x.copy(fieldErrors = details.errors, error = CHECK_FIELDS) }
            return
        }
        val body = LinkedHashMap<String, JsonElement>()
        body["title"] = JsonPrimitive(e.title)
        body["album"] = JsonPrimitive(e.album)
        body.putAll((details as DetailsBody.Ok).body)
        if (e.hasMediaType) {
            when (val typed = mediaTypeBody(e.mediaType, e.showName, e.season, e.episode)) {
                is MediaTypeBody.Problem -> {
                    updateEdit { x -> x.copy(fieldErrors = emptyMap(), error = typed.error) }
                    return
                }
                is MediaTypeBody.Ok -> {
                    body["mediaType"] = JsonPrimitive(typed.body.mediaType)
                    typed.body.show?.let { s -> body["show"] = showJson(s) }
                }
            }
        }
        updateEdit { x -> x.copy(fieldErrors = emptyMap(), error = null, saving = true) }
        update { s -> s.copy(notice = null, error = null) }
        // the details, then the linked media when they changed (the whole list)
        val links = tools.editedLinks()
        scope.launch {
            try {
                var updated = api.update(it.id, JsonObject(body))
                if (closed) return@launch
                if (links != null && !sameLinks(links, it.links.map(EditLink::of))) {
                    // a refused list keeps the form as it is (the details are saved), with the reason below
                    update { s -> s.copy(notice = ItemTools.DETAILS_SAVED) }
                    updated = api.setLinks(it.id, linksBody(links))
                    if (closed) return@launch
                }
                show(updated, job, resetForms = true)
                update { s -> s.copy(notice = SAVED) }
                restartPolling()
            } catch (ex: CancellationException) {
                throw ex
            } catch (ex: Exception) {
                val api = ex as? ApiException
                val field = api?.code?.let { c -> fieldOfError(c) }
                val text = if (api?.code == INVALID_LINK) invalidLinkText(api.error?.reason) else message(ex)
                if (api?.code == INVALID_LINK) tools.linksRefused(text)
                updateEdit { x ->
                    x.copy(saving = false, fieldErrors = if (field != null) mapOf(field to message(ex)) else emptyMap(), error = text)
                }
            }
        }
    }

    // ---- Internals ----

    private fun deleteRecord(itemId: String) {
        update { it.copy(working = true, notice = null, error = null) }
        scope.launch {
            try {
                api.deleteRecord(itemId)
                if (closed) return@launch
                pollJob?.cancel()
                holdingJob?.cancel()
                tools.deleted()
                update { it.copy(working = false, deleted = true, notice = DELETED, actions = emptyList(), edit = null, processing = null) }
                host?.libraryChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(working = false, error = message(e)) }
            }
        }
    }

    private fun toolsPage(): ToolsPage = object : ToolsPage {
        override val item: ItemDetails? get() = this@ItemPageViewModel.item

        override fun notice(text: String) = update { it.copy(notice = text, error = null) }

        override fun error(text: String) = update { it.copy(error = text, notice = null) }

        override fun saved(updated: ItemDetails) {
            if (closed) return
            show(updated, job, resetForms = true)
            restartPolling()
        }

        override fun reload() = restartPolling()
    }

    private fun removeFromLibrary() {
        val it = item ?: return
        update { s -> s.copy(working = true, notice = null, error = null) }
        scope.launch {
            try {
                val holding = api.playlistsHolding(it.id)
                update { s -> s.copy(working = false) }
                if (holding.isEmpty()) {
                    run(REMOVED_FROM_LIBRARY, libraryChanged = true) { api.removeFromLibrary(it.id) }
                } else {
                    ask(ItemQuestion.Confirm(ItemQuestion.ConfirmKind.REMOVE_FROM_LIBRARY, removeQuestion(holding.map { p -> p.name }), REMOVE, danger = true))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { s -> s.copy(working = false, error = message(e)) }
            }
        }
    }

    private fun ask(q: ItemQuestion) = update { it.copy(question = q) }

    /** Runs an action: [done] as the notice, then the page loads again (and the sidebar after a library change). */
    private fun run(done: String, libraryChanged: Boolean = false, block: suspend () -> Any?) {
        update { it.copy(working = true, notice = null, error = null) }
        scope.launch {
            try {
                block()
                if (closed) return@launch
                update { it.copy(working = false, notice = done) }
                if (libraryChanged) host?.libraryChanged()
                restartPolling()
            } catch (e: CancellationException) {
                throw e
            } catch (e: NeedsClassificationException) {
                update { it.copy(working = false) }
                if (classifyAsked) {
                    update { it.copy(error = message(e)) }
                } else {
                    classifyAsked = true
                    ask(ItemQuestion.Classify(classifyQuestion(item?.title), classifyDefaults(e)))
                }
            } catch (e: Exception) {
                update { it.copy(working = false, error = message(e)) }
            }
        }
    }

    private fun refresh() = restartPolling()

    /** Polls the item and its job now, then every [pollMs] while ingest is in progress (`watchItem`). */
    private fun restartPolling() {
        if (closed) return
        pollJob?.cancel()
        pollJob = scope.launch {
            var first = item == null
            while (true) {
                var again = true
                try {
                    val i = api.item(id)
                    val j = try {
                        api.job(id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (closed) return@launch
                    show(i, j, resetForms = false)
                    again = ingestInProgress(i.status) || jobBusy(j)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (first) {
                        val notFound = (e as? ApiException)?.status == 404
                        update {
                            it.copy(
                                load = if (notFound) ItemLoad.NOT_FOUND else ItemLoad.FAILED,
                                failure = if (notFound) null else LOAD_FAILED + message(e),
                            )
                        }
                        return@launch
                    }
                    if ((e as? ApiException)?.status == 404) {
                        update { it.copy(deleted = true, error = message(e)) }
                        return@launch
                    }
                }
                first = false
                if (!again || pollMs <= 0) return@launch
                delay(pollMs)
            }
        }
    }

    /** Shows [i] with its job [j]; the form takes the item's values when the media changed or after a save. */
    private fun show(i: ItemDetails, j: JobView?, resetForms: Boolean) {
        val wasInLibrary = item?.you?.inLibrary
        item = i
        job = j
        val key = listOf(i.mediaVersion, i.status, jobBusy(j), i.you.canEdit).joinToString("|")
        val reset = resetForms || key != formsKey
        formsKey = key
        val s = mutableState.value
        mutableState.value = s.copy(
            load = ItemLoad.READY,
            failure = null,
            title = i.title,
            artist = i.artist.orEmpty(),
            badge = ingestBadge(i.status, j),
            coverUrl = if (i.hasCover) api.absoluteUrl(mediaUrl(i.id, i.mediaVersion, "cover.jpg")) else null,
            coverKind = coverKind(i.mediaType),
            fields = fields(i),
            sourceUrl = if (StoreBuild.enabled) null else sourcePageUrl(i.source, i.youtubeId),
            warnings = warnings(i),
            notes = notes(i),
            processing = processing(i, j),
            actions = actions(i),
            canAddToPlaylist = host != null,
            addPlaylists = host?.playlists.orEmpty(),
            inPlaylists = if (i.you.inLibrary) s.inPlaylists else null,
            edit = when {
                !i.you.canEdit -> null
                reset || s.edit == null -> editFrom(i)
                else -> s.edit
            },
            undoLabel = i.undo?.let { u -> undoLabel(undoTimeText(u.changedAt)) },
        )
        tools.itemChanged(i, j, reset)
        if (findVideoOnLoad) {
            findVideoOnLoad = false
            tools.findVideo()
        }
        if (i.you.inLibrary && (wasInLibrary != true || reset || s.inPlaylists == null)) loadHolding(i.id)
    }

    /** The user's playlists holding the item ("In your playlists"). */
    private fun loadHolding(itemId: String) {
        holdingJob?.cancel()
        holdingJob = scope.launch {
            try {
                val lists = api.playlistsHolding(itemId)
                update { s -> s.copy(inPlaylists = lists.map { p -> ItemPlaylist(p.id, p.name, playlistRoute(p)) }) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not shown; the next load tries again.
            }
        }
    }

    /** The playlists the page offers again (the frame's list changed). */
    fun playlistsChanged() {
        update { it.copy(addPlaylists = host?.playlists.orEmpty()) }
    }

    private fun editFrom(i: ItemDetails): ItemEditState {
        val typed = i.kind == io.siggi.togethertunes.shared.api.model.ItemKind.VIDEO || i.stillImage != null
        return ItemEditState(
            open = editOpen,
            title = i.title,
            artists = initialArtists(i),
            album = i.album.orEmpty(),
            input = detailsInput(i),
            mediaTypes = if (typed) allowedTypes(i.kind, i.stillImage != null) else emptyList(),
            mediaType = i.mediaType,
            showName = i.show?.name.orEmpty(),
            season = i.show?.season?.toString().orEmpty(),
            episode = i.show?.episode?.toString().orEmpty(),
        )
    }

    private fun fields(i: ItemDetails): List<ItemField> = buildList {
        fun add(label: String, value: String?) {
            if (!value.isNullOrEmpty()) add(ItemField(label, value))
        }
        add("Album", i.album)
        for ((label, value) in detailRows(i)) add(label, value)
        add("Length", formatDuration(i.durationMs?.toDouble()))
        add("Kind", kindLabel(i))
        // A store build shows nothing of an item's origin (StoreBuild).
        if (!StoreBuild.enabled) add("Source", if (i.source == ItemSource.UPLOAD) SOURCE_UPLOAD else SOURCE_LINK)
        if (i.addedAt > 0) add("Added", timeText(i.addedAt))
        add("Pinned", pinText(i.pinned, timeText))
    }

    private fun warnings(i: ItemDetails): List<String> = buildList {
        if (i.status == ItemStatus.FAILED && i.error != null) add(INGEST_FAILED + i.error)
        i.stillImage?.let { add(stillImageWarning(i.source, timeText(it.videoDeletedAt))) }
    }

    private fun notes(i: ItemDetails): List<String> = buildList {
        if (i.status == ItemStatus.FAILED && i.source != ItemSource.YOUTUBE) add(FAILED_UPLOAD)
        if (i.status == ItemStatus.PURGED) {
            add(
                when {
                    i.source != ItemSource.YOUTUBE -> EXPIRED_UPLOAD
                    // A store build doesn't fetch it again (StoreBuild).
                    StoreBuild.enabled -> EXPIRED
                    else -> EXPIRED_FETCHED
                },
            )
        }
    }

    private fun processing(i: ItemDetails, j: JobView?): ItemProcessing? {
        if (j == null) return null
        val running = jobBusy(j)
        // A finished job of a ready item is only of interest to those who may see the log.
        if (!running && i.status == ItemStatus.READY && j.log == null) return null
        val times = buildString {
            append("Queued ").append(timeText(j.createdAt))
            j.startedAt?.let { append(" · started ").append(timeText(it)) }
            j.finishedAt?.let { append(" · finished ").append(timeText(it)) }
        }
        return ItemProcessing(
            summary = jobSummary(j),
            progress = if (running) j.progress.coerceIn(0.0, 1.0) else null,
            times = times,
            log = j.log?.ifEmpty { null },
            logOpen = logOpen ?: (i.status == ItemStatus.FAILED),
            first = running,
        )
    }

    private fun actions(i: ItemDetails): List<ItemAction> = buildList {
        if (i.you.inLibrary) {
            add(ItemAction.REMOVE_FROM_LIBRARY)
        } else if (refetches(i) && StoreBuild.enabled) {
            // Adding it would fetch the link again: not in a store build (StoreBuild).
        } else if (i.status != ItemStatus.FAILED || i.source == ItemSource.YOUTUBE) {
            add(if (i.status == ItemStatus.PURGED && i.source == ItemSource.YOUTUBE) ItemAction.FETCH_AND_ADD else ItemAction.ADD_TO_LIBRARY)
        }
        add(ItemAction.COPY_LINK)
        if (canShare) add(ItemAction.SHARE)
        if (i.you.canRetry && !(StoreBuild.enabled && i.source == ItemSource.YOUTUBE)) add(ItemAction.RETRY)
        if (i.you.canPin) add(if (i.pinned != null) ItemAction.UNPIN else ItemAction.PIN)
        if (i.undo != null) add(ItemAction.UNDO)
        if (!StoreBuild.enabled && host?.canImportLinks == true && i.links.none { l -> l.type != LinkType.EXTERNAL && l.item != null }) add(ItemAction.FIND_VIDEO)
        if (i.you.canPurge && i.status != ItemStatus.PURGED) add(ItemAction.PURGE)
        if (i.you.canDeleteRecord) add(ItemAction.DELETE_RECORD)
    }

    /** Adding [i] to the library fetches its link again (it was fetched from one and expired or failed). */
    private fun refetches(i: ItemDetails): Boolean =
        i.source == ItemSource.YOUTUBE && (i.status == ItemStatus.PURGED || i.status == ItemStatus.FAILED)

    private fun update(f: (ItemPageState) -> ItemPageState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    private fun updateEdit(f: (ItemEditState) -> ItemEditState) = update { s -> s.edit?.let { s.copy(edit = f(it)) } ?: s }

    private fun updateClassify(f: (ItemQuestion.Classify) -> ItemQuestion.Classify) =
        update { s -> (s.question as? ItemQuestion.Classify)?.let { s.copy(question = f(it)) } ?: s }

    private fun message(e: Exception): String = (e as? ApiException)?.message?.ifEmpty { null } ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** How often a page whose item is being ingested is fetched again (the web's 2 s). */
        const val POLL_MS = 2000L

        const val LOADING = "Loading…"
        const val LOAD_FAILED = "Couldn't load this item: "
        const val TRY_AGAIN = "Try again"
        const val NOT_FOUND = "Not found"
        const val NOT_FOUND_TEXT = "There is no item at this link."
        const val PROCESSING = "Processing"
        const val LOG = "Log"
        const val EDIT_DETAILS = "Edit details"
        const val IN_PLAYLISTS = "In your playlists"
        const val IN_NO_PLAYLISTS = "In none of your playlists."
        const val ADD_TO_PLAYLIST = "Add to playlist…"
        const val NO_PLAYLISTS = "(no playlists yet)"
        const val OPEN_IN_BROWSER = LinkTexts.OPEN_IN_BROWSER
        const val SOURCE_UPLOAD = "Upload"
        const val SOURCE_LINK = LinkTexts.FROM_A_LINK
        const val INGEST_FAILED = "Ingest failed: "
        const val FAILED_UPLOAD = "A failed upload's file isn't kept, so it can't be retried: upload the file again."
        const val EXPIRED_FETCHED = LinkTexts.EXPIRED_FETCHED
        const val EXPIRED_UPLOAD = "Media expired. Upload the file again to restore it."
        /** An expired item fetched from a link, in a store build (which doesn't fetch it again). */
        const val EXPIRED = "Media expired."
        const val ADDED_TO_LIBRARY = "Added to your library."
        const val REMOVED_FROM_LIBRARY = "Removed from your library."
        const val FETCHING_AGAIN = "Fetching it again."
        const val PINNED = "Pinned: its media is never deleted automatically."
        const val UNPINNED = "Unpinned."
        const val PURGED = "Purged."
        const val SAVED = "Saved."
        const val UNDONE = "Undone."
        const val DELETED = "Deleted."
        const val RECORD_DELETED = "The item's record was deleted."
        const val DELETE_RECORD_QUESTION = "Delete this item entirely, as if it had never existed? Its media, its entries in every library," +
            " playlist and room history, and its jobs go. This can't be undone."
        private const val INVALID_LINK = "invalid_link" // not-ui
        const val LINK_COPIED = "Link copied."
        const val COPY_FAILED = "Couldn't copy the link."
        const val CHECK_FIELDS = "Check the fields marked above."
        const val PURGE_QUESTION = "Delete this item's media files from the server now? Its entry stays, as \"media expired\"."
        const val DELETE = "Delete"
        const val REMOVE = "Remove"
        const val CANCEL = "Cancel"
        const val MEDIA_TYPE = "Media type"
        const val ADD_TO_LIBRARY = "Add to library"
        const val SAVE = "Save"
        const val TITLE = "Title"
        const val ARTISTS = "Artists"
        const val ADD_ARTIST = "+ Add artist"
        const val MOVE_UP = "Move up"
        const val MOVE_DOWN = "Move down"
        const val REMOVE_ARTIST = "Remove"
        const val ALBUM = "Album"
        const val ALBUM_ARTIST = "Album artist"
        const val TRACK = "Track"
        const val DISC = "Disc"
        const val OF = "of"
        const val RELEASE_DATE = "Release date"
        const val RELEASE_DATE_HINT = "YYYY-MM-DD"
        const val GENRE = "Genre"
        const val LABEL = "Label"
        const val COPYRIGHT = "Copyright"
        const val ISRC = "ISRC"
        const val ISRC_HINT = "CC-XXX-YY-NNNNN"
        const val BARCODE = "Barcode (UPC/EAN)"
        const val SHOW_EPISODE = "Show episode (media type Show episode only)"
        const val SHOW_NAME = "Show name"
        const val SEASON = "Season"
        const val EPISODE = "Episode"
        const val COVER = "Cover"

        /** "This also removes it from "A", "B". Remove it from your library?" */
        fun removeQuestion(names: List<String>): String =
            "This also removes it from " + names.joinToString(", ") { "\"" + it + "\"" } + ". Remove it from your library?"

        /** "Undo the change from 14:32". */
        fun undoLabel(time: String): String = "Undo the change from $time"

        /** "Added to <playlist> (and your library)." */
        fun addedTo(name: String): String = "Added to $name (and your library)."

        /** An artist row's label ("Artist 2"). */
        fun artistLabel(index: Int): String = "Artist " + (index + 1)

        /** Where a playlist holding the item opens (Liked Songs has its own screen). */
        fun playlistRoute(p: Playlist): Route = if (p.builtin == PlaylistBuiltin.LIKES) Route.Liked else Route.Playlist(p.id)

        private fun showJson(s: ShowInfo): JsonObject = JsonObject(
            buildMap {
                put("name", JsonPrimitive(s.name))
                put("season", s.season?.let { JsonPrimitive(it) } ?: JsonNull)
                put("episode", JsonPrimitive(s.episode))
            },
        )
    }
}

/**
 * The item pages of one account (the frame's middle): [page] gives the view model of an item route, kept while it
 * shows and replaced (its polling stopped) when another item shows, so a page loads again each time it is opened.
 */
class ItemPages(
    private val api: ItemApi,
    private val scope: CoroutineScope,
    private val host: ItemHost? = null,
) {
    private var current: ItemPageViewModel? = null

    private var findVideoFor: String? = null

    /** The view model of [route], started; null when [route] isn't an item page. */
    fun page(route: Route): ItemPageViewModel? {
        if (route !is Route.Item) return null
        val vm = current?.takeIf { it.id == route.id } ?: run {
            current?.close()
            ItemPageViewModel(route.id, api, scope, host).also {
                current = it
                it.start()
            }
        }
        if (findVideoFor == route.id) {
            findVideoFor = null
            vm.findVideoOnLoad()
        }
        return vm
    }

    /** The song menu's Find a music video…: the search starts when [itemId]'s page shows next. */
    fun findVideoNext(itemId: String) {
        findVideoFor = itemId
    }

    /** The loaded title of [route] while its page is the one kept, else null. */
    fun loadedTitle(route: Route): String? =
        current?.takeIf { route is Route.Item && it.id == route.id && it.state.value.load == ItemLoad.READY }?.state?.value?.title

    /** The user's playlists changed (for "Add to playlist…"). */
    fun playlistsChanged() {
        current?.playlistsChanged()
    }

    /** Stops the page's polling. */
    fun close() {
        current?.close()
        current = null
    }
}

/** [changeTimeText] against now. */
@OptIn(kotlin.time.ExperimentalTime::class)
private fun undoTimeNow(ms: Long): String = changeTimeText(ms, kotlin.time.Clock.System.now().toEpochMilliseconds())
