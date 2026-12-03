package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.alone.mediaUrl
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ShowGroup
import io.siggi.togethertunes.shared.library.EditEntry
import io.siggi.togethertunes.shared.library.EditOp
import io.siggi.togethertunes.shared.library.EditRequest
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.PlaylistEdits
import io.siggi.togethertunes.shared.library.SearchApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.offline.OfflineItemStatus
import io.siggi.togethertunes.shared.offline.OfflinePlaylistStatus
import io.siggi.togethertunes.shared.offline.OfflinePlaylists
import io.siggi.togethertunes.shared.offline.OfflineState
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

// The library's middle lists (the web's `libview.ts`, ui.md "Layout (desktop)"): All My Songs, Movies,
// Shows (the overview and one show's seasons and episodes), Videos, Uncategorized Items, Liked Songs, a
// playlist and another person's autoplay playlist in a room (`?room=`). The rows, the header (title,
// summary, the playlist's cover), column sorting (`listsort.ts`, remembered per list; not for a show's
// episodes), paging, and the "Loading…" / empty / failed + Try again states, with the web's texts. The song
// interactions (clicks, double-click, multi-select, the song menu, Add All) are [LibraryListViewModel.songs]
// (SongInteractions); an own playlist's rows move in its own order ([LibraryListViewModel.moveEntries]); the
// sidebar's playlist management is PlaylistManager. "+ Add from link" ([LibraryListState.addLink]) opens the frame's
// AddFromLinkViewModel.
// Edits of an own playlist (and Liked Songs) show at once (the web's `playlistedit.ts`, library/PlaylistEdits.kt): an
// add ([LibraryListViewModel.addEntries], one change for several songs), a move or a remove changes the rows straight
// away and is sent with the hash the list should have afterwards; on a match nothing more happens, otherwise the
// server's list replaces the rows; a refused change puts the list back, shows the server's message and loads the
// list again quietly.
// UI-free: every platform draws [LibraryListState].

/** A row of a list: an item (a library entry, a playlist entry, an episode). */
data class LibraryRow(
    /** Unique in the list (the playlist entry's id, else the row's number). */
    val key: String,
    val itemId: String,
    /** The number shown in # (a playlist entry's place in the playlist, else the row's place). */
    val num: Int,
    val title: String,
    val artist: String,
    val album: String,
    /** "Date added" (empty when unknown). */
    val added: String,
    /** The duration ("3:07"; empty when unknown). */
    val time: String,
    /** The cover's absolute URL (`cover.jpg` of a ready item; load with the frame's image headers), null: the placeholder. */
    val coverUrl: String?,
    /** Not ready: "Failed", or the status as the web shows it ("processing"); null when ready. */
    val status: String?,
    /** The playlist entry's id (playlists and Liked Songs). */
    val entryId: String? = null,
    /** The item as the server listed it (what the interactions add). */
    val summary: ItemSummary,
    /** The missing-cover picture for its media type (shown while [coverUrl] is null or loads). */
    val coverKind: CoverKind = CoverKind.MUSIC,
) {
    /** The item's page. */
    val route: Route.Item get() = Route.Item(itemId)

    /** The line under the title: the artist and the status ("Test Artist · processing"); empty without either. */
    val subtitle: String = listOfNotNull(artist.takeIf { it.isNotEmpty() }, status).joinToString(" · ")
}

/** What a library list is as a drop target ([LibraryListViewModel.dropTarget]). */
sealed class ListDropTarget {
    /** An own playlist (or Liked Songs): songs move or are added at a position, files and links go into it. */
    data class Playlist(val id: String, val name: String, val ordered: Boolean) : ListDropTarget()

    /** A library view: files and links go in with its type, without a position. */
    data class Library(val target: LibraryTarget, val showName: String? = null) : ListDropTarget()
}

/** Rows under an optional heading (a show's season). */
data class LibrarySection(val heading: String?, val rows: List<LibraryRow>)

/** A show of the Shows overview: its name, "2 seasons · 14 episodes", and its screen. */
data class ShowLink(val name: String, val detail: String, val route: Route.Show)

/**
 * A list's "Available offline" switch ([LibraryListViewModel.availableOffline]): [playlistId] (Liked Songs' too), [on],
 * the [video] option, and [status] (progress; null while off).
 */
data class OfflineToggle(val playlistId: String, val on: Boolean, val video: Boolean, val status: OfflinePlaylistStatus?)

/**
 * The "Available offline" switch of [route] in [state]: an own playlist (one the offline database keeps) or Liked
 * Songs; null elsewhere (another person's playlist, the library views) or before the first pass.
 */
fun offlineToggleOf(route: Route, state: OfflineState): OfflineToggle? {
    if (!state.loaded) return null
    val id = when (route) {
        is Route.Liked -> state.likedSongsId
        is Route.Playlist -> route.id.takeIf { it in state.storedPlaylists }
        else -> null
    } ?: return null
    val status = state.playlists[id]
    return OfflineToggle(id, status != null, status?.video ?: false, status)
}

/** Whether the list is loading, shown, or couldn't be loaded. */
enum class ListLoad { LOADING, READY, FAILED }

/** What a library list shows. */
data class LibraryListState(
    val route: Route,
    val title: String,
    /** The line under the title ("12 songs · 48m", the Uncategorized hint, "3 shows"); "" for none. */
    val summary: String = "",
    /** A playlist's (or Liked Songs') header: its cover shows, [coverUrl] the first entry's (null: the placeholder). */
    val playlistHeader: Boolean = false,
    val coverUrl: String? = null,
    val load: ListLoad = ListLoad.LOADING,
    /** "Couldn't load this list: …" while [load] is [ListLoad.FAILED] (with Try again). */
    val failure: String? = null,
    val sections: List<LibrarySection> = emptyList(),
    /** The Shows overview's shows. */
    val shows: List<ShowLink> = emptyList(),
    /** The empty text, shown once loaded with nothing in the list. */
    val emptyText: String = "",
    val sort: SortState = SortState.DEFAULT,
    /** The columns the headings can sort by; empty: the headings don't sort (a show's episodes, the Shows overview). */
    val sortColumns: List<SortColumn> = emptyList(),
    /** More pages: Load more. */
    val canLoadMore: Boolean = false,
    val loadingMore: Boolean = false,
    /** Why the next page couldn't be loaded (Load more tries again). */
    val moreError: String? = null,
    /** One show: the "← Shows" link. */
    val backToShows: Boolean = false,
    /** Another person's playlist (read only). */
    val othersPlaylist: Boolean = false,
    /** An own playlist (or Liked Songs) shown in its own order (# ascending): its rows drag into a new order. */
    val ownPlaylist: Boolean = false,
    /**
     * "+ Add from link" shows (All My Songs, an own playlist or Liked Songs, for people who may import links), and
     * where it adds; null: no button.
     */
    val addLink: AddLinkOptions? = null,
    /**
     * "+ Upload files" shows (the library views, an own playlist or Liked Songs, for people who may upload files), and
     * where the files go; null: no button.
     */
    val upload: UploadTarget? = null,
) {
    /** The rows drag into a new order (`…/entries/move`): an own playlist sorted by # ascending. */
    val canReorder: Boolean get() = ownPlaylist && load == ListLoad.READY && sort.canReorder

    /** Every row, in order. */
    val rows: List<LibraryRow> get() = sections.flatMap { it.rows }

    /** Loaded with nothing to show: [emptyText] shows. */
    val isEmpty: Boolean get() = load == ListLoad.READY && shows.isEmpty() && sections.all { it.rows.isEmpty() }

    /** "Loading…" shows. */
    val loadingText: String? get() = if (load == ListLoad.LOADING) LibraryListViewModel.LOADING else null

    /** Whether [column]'s heading sorts. */
    fun sortable(column: SortColumn): Boolean = column in sortColumns
}

/** [item]'s row in a list: number [num], "Date added" [added], its cover through [absoluteUrl]. */
fun itemRow(item: ItemSummary, num: Int, added: String, key: String, absoluteUrl: (String) -> String, entryId: String? = null) = LibraryRow(
    key = key,
    itemId = item.id,
    num = num,
    title = item.title,
    artist = item.artist.orEmpty(),
    album = item.album.orEmpty(),
    added = added,
    time = formatDuration(item.durationMs?.toDouble()),
    coverUrl = itemCoverUrl(item, absoluteUrl),
    coverKind = coverKind(item.mediaType),
    status = when (item.status) {
        ItemStatus.READY -> null
        ItemStatus.FAILED -> LibraryListViewModel.FAILED
        else -> item.status
    },
    entryId = entryId,
    summary = item,
)

/** The absolute URL of a ready item's cover, else null (the placeholder). */
fun itemCoverUrl(item: ItemSummary, absoluteUrl: (String) -> String): String? =
    if (item.status == ItemStatus.READY) absoluteUrl(mediaUrl(item.id, item.mediaVersion, "cover.jpg")) else null

/** Whether [route] is one of the library lists ([LibraryListViewModel]). */
fun isLibraryList(route: Route): Boolean = when (route) {
    is Route.Songs, is Route.Movies, is Route.Shows, is Route.Show, is Route.Videos, is Route.Uncategorized,
    is Route.Liked, is Route.Playlist, is Route.Search -> true
    else -> false
}

/**
 * One library list ([route], see [isLibraryList]): [state], [start] (loads), [sortBy] (a heading's click),
 * [loadMore], [retry] (Try again) and [reload] (after a change elsewhere). Runs on [scope] (the main
 * thread); [close] stops its requests. The sort is remembered in [prefs] under the web's key, and in
 * [chosen] for the app's run (a store that fails). [dateText] formats "Date added".
 */
class LibraryListViewModel(
    val route: Route,
    private val api: LibraryApi,
    private val scope: CoroutineScope,
    private val prefs: KeyValueStore? = null,
    private val chosen: MutableMap<String, SortState> = mutableMapOf(),
    private val dateText: (Long) -> String = ::addedDateText,
    initialTitle: String = screenTitle(route),
    /** The frame (the room open here, the account); null: adds say "Open a room first". */
    private val host: SongHost? = null,
    nowMs: () -> Double = MonotonicClock::nowMs,
    /** The search's server calls (Route.Search's results and its Online results section). */
    private val search: SearchApi? = null,
    /** The wall clock (epoch ms): "Date added" of a row added here until the server's list shows. */
    private val wallNowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** The account's "Available offline" (null until its downloads start, or without offline storage). */
    private val offline: StateFlow<OfflinePlaylists?>? = null,
) {
    private val list: String = listName(route)
    private val columns: List<SortColumn> = if (route is Route.Shows || route is Route.Show) emptyList() else sortableColumns(list)
    private val sortKey: String? = if (columns.isEmpty()) null else sortStorageKey(list, (route as? Route.Playlist)?.id)

    private val mutableState = MutableStateFlow(
        LibraryListState(route = route, title = initialTitle, sort = loadSort(), sortColumns = columns, backToShows = route is Route.Show),
    )

    /** What the list shows. */
    val state: StateFlow<LibraryListState> = mutableState.asStateFlow()

    /** The song interactions on the rows (clicks, multi-select, the song menu, Add All). */
    val songs: SongInteractions = SongInteractions(
        route, api, scope, host, { mutableState.value.rows }, nowMs, reload = { reload() }, removeEntry = { removeEntry(it) },
    )

    /**
     * The search screen's **Online results** section (Route.Search with a query, for people who may search online):
     * searched once per screen, not again when the list is sorted or loads again; null on the other lists.
     */
    val online: OnlineResults? = (route as? Route.Search)?.query?.takeIf { it.isNotEmpty() }?.let { _ ->
        search?.let { OnlineResults(it, scope, host, ONLINE_PAGE_LIMIT, nowMs) }
    }
    private var onlineStarted = false

    private var job: Job? = null

    private val mutableAvailableOffline = MutableStateFlow<OfflineToggle?>(null)

    /**
     * The "Available offline" switch of this list (an own playlist or Liked Songs, PLAN.md A10): on or off, the video
     * option and the progress; null: no switch here (another person's playlist, the library views, no offline storage).
     */
    val availableOffline: StateFlow<OfflineToggle?> = mutableAvailableOffline.asStateFlow()

    private val mutableOfflineItems = MutableStateFlow<Map<String, OfflineItemStatus>>(emptyMap())

    /** The items of the account's offline playlists by item id (for the rows' offline badges and progress). */
    val offlineItems: StateFlow<Map<String, OfflineItemStatus>> = mutableOfflineItems.asStateFlow()

    private var offlineJob: Job? = null

    /** Where "+ Add from link" adds on this list once loaded, before the account's rights are applied. */
    private var addLinkTarget: AddLinkOptions? = null

    /** Where "+ Upload files" uploads on this list once loaded, before the account's rights are applied. */
    private var uploadTarget: UploadTarget? = null
    private var started = false
    private var closed = false
    private var cursor: String? = null

    /** The loaded playlist (sorted here, not by the server). */
    private var playlist: PlaylistWithEntries? = null

    /** The own playlist's (or Liked Songs') edits shown at once (null: not an own playlist). */
    private var edits: PlaylistEdits<PlaylistEntry>? = null

    /** The queue of edits is being sent. */
    private var pumping = false

    /** A reload asked for while edits were being sent: done (quietly) once they are. */
    private var restartWaiting = false

    /** Rows were added for items the list knew nothing about: the list loads again once the edits are sent. */
    private var unknownAdded = false

    /** What an add does when the server needs a media type for one of its items (the songs one at a time, asking). */
    private val classifyFallbacks = HashMap<EditOp<PlaylistEntry>, suspend (List<String>, String?) -> Unit>()

    /** Loads the list (once; later calls do nothing). */
    fun start() {
        if (started || closed) return
        started = true
        load()
        startOnline()
        startOffline()
    }

    /** Follows the account's offline playlists (they may start after the list). */
    private fun startOffline() {
        val source = offline ?: return
        offlineJob = scope.launch {
            source.collectLatest { o ->
                if (o == null) {
                    mutableAvailableOffline.value = null
                    mutableOfflineItems.value = emptyMap()
                } else {
                    o.state.collect { st ->
                        mutableAvailableOffline.value = offlineToggleOf(route, st)
                        mutableOfflineItems.value = st.items
                    }
                }
            }
        }
    }

    /**
     * The "Available offline" switch: [on] makes the playlist available offline (pinned and downloaded), off unpins
     * it (its files go back to the cache unless another offline playlist holds them). [video]: the video option
     * (kept as it is when not given).
     */
    fun setAvailableOffline(on: Boolean, video: Boolean = availableOffline.value?.video ?: false) {
        val toggle = availableOffline.value ?: return
        offline?.value?.setAvailableOffline(toggle.playlistId, on, video)
    }

    /** The video option of a playlist available offline (its video items' video files kept too). */
    fun setOfflineVideo(video: Boolean) {
        val toggle = availableOffline.value ?: return
        if (toggle.on) setAvailableOffline(true, video)
    }

    /** Try again after the list couldn't be loaded. */
    fun retry() = load()

    /**
     * Loads the list again from the top (after an add, a removal elsewhere). While an own playlist's edits are being
     * sent, it loads again (quietly) once they are.
     */
    fun reload() {
        if (edits != null && (pumping || (edits?.pending ?: 0) > 0)) {
            restartWaiting = true
            return
        }
        load()
    }

    /**
     * A click on [column]'s heading: sort by it (or flip it), remember that, and show the list again (a paged
     * list from the server, a playlist sorted here).
     */
    fun sortBy(column: SortColumn) {
        if (closed || column !in columns) return
        val s = mutableState.value.sort.next(column)
        sortKey?.let { key ->
            chosen[key] = s
            prefs?.setQuietly(key, s.serialize())
        }
        if (playlist != null && mutableState.value.load == ListLoad.READY) {
            mutableState.value = mutableState.value.copy(sort = s, sections = listOf(LibrarySection(null, playlistRows(s))))
            return
        }
        mutableState.value = mutableState.value.copy(sort = s)
        load()
    }

    /** The next page (Load more). */
    fun loadMore() {
        val s = mutableState.value
        if (pagedPath() == null && searchQuery() == null) return
        if (closed || !s.canLoadMore || s.loadingMore || s.load != ListLoad.READY) return
        val next = cursor ?: return
        mutableState.value = s.copy(loadingMore = true, moreError = null)
        job = scope.launch {
            try {
                val first = mutableState.value.rows.size
                val page = fetchPage(next, first)
                val cur = mutableState.value
                cursor = page.second
                mutableState.value = cur.copy(
                    sections = listOf(LibrarySection(null, cur.rows + page.first)),
                    canLoadMore = page.second != null,
                    loadingMore = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value = mutableState.value.copy(loadingMore = false, moreError = message(e))
            }
        }
    }

    /**
     * The rows [keys] (playlist entries, in that order) dropped before the row [before] (null: at the end): shown
     * there at once and sent with the order hash (`POST /api/playlists/{id}/entries/move`). A mismatch shows the
     * server's list; a refusal shows (the songs' error line), the rows go back and the list loads again. Only while
     * [LibraryListState.canReorder].
     */
    fun moveEntries(keys: List<String>, before: String?) {
        val ed = edits ?: return
        val s = mutableState.value
        if (closed || !s.canReorder || keys.isEmpty()) return
        if (refusedOffline()) return
        val order = entryOrder()
        if (keys.any { it !in order } || (before != null && before !in order)) return
        if (moveIsNoop(order, keys, before)) return
        if (ed.apply(EditOp.Move(keys, before))) {
            redraw()
            pump()
        }
    }

    /**
     * Songs [itemIds] (named [titles]) dropped on this own playlist (or Liked Songs) before the row [before] (null: at
     * the end): shown there at once and sent as one add (`POST …/entries {itemIds, expectHash}`). Liked Songs holds
     * each song once (the ones already there stay where they are). When the server needs a media type for one of
     * them, the rows go back and [classify] adds them one at a time, asking. False when this list takes no adds.
     */
    fun addEntries(
        itemIds: List<String>,
        titles: List<String> = emptyList(),
        before: String? = null,
        classify: (suspend (List<String>, String?) -> Unit)? = null,
    ): Boolean {
        val ed = edits ?: return false
        if (closed || mutableState.value.load != ListLoad.READY) return false
        if (refusedOffline()) return true
        var ids = itemIds
        val titleOf = itemIds.zip(titles).toMap()
        if (playlist?.builtin == PlaylistBuiltin.LIKES) {
            ids = ids.filterIndexed { i, id -> ids.indexOf(id) == i && ed.shown.none { it.itemId == id } }
            if (ids.isEmpty()) {
                songs.showNotice(ALREADY_LIKED)
                return true
            }
        }
        if (ids.isEmpty()) return true
        val now = wallNowMs()
        val entries = ids.map { id ->
            val key = ed.localKey()
            EditEntry(key, null, id, PlaylistEntry(key, itemFor(ed, id, titleOf[id]), now))
        }
        val op = EditOp.Add(entries, before)
        if (ed.apply(op)) {
            classify?.let { classifyFallbacks[op] = it }
            songs.showNotice(songCount(entries.size) + " added.")
            redraw()
            pump()
        }
        return true
    }

    /** Remove from playlist / Remove from Liked Songs of the row [key]: shown at once, then sent. False: no edits here. */
    fun removeEntry(key: String): Boolean {
        val ed = edits ?: return false
        if (closed || refusedOffline()) return true
        if (ed.apply(EditOp.Remove(key))) {
            redraw()
            pump()
        }
        return true
    }

    /** While offline (no edits; Siggi, 2026-11-29): says "You're offline." on the songs' error line and is true. */
    private fun refusedOffline(): Boolean {
        if (host?.availability?.offline != true) return false
        songs.showError(io.siggi.togethertunes.shared.frame.OFFLINE_ACTION)
        return true
    }

    /** An item to show for an added id: a row's here, or a stand-in named [title] (the list loads again afterwards). */
    private fun itemFor(ed: PlaylistEdits<PlaylistEntry>, id: String, title: String?): ItemSummary {
        ed.shown.firstOrNull { it.itemId == id }?.let { return it.value.item }
        unknownAdded = true
        return ItemSummary(
            id = id, kind = "audio", title = title ?: "…", source = "upload", status = ItemStatus.READY,
            mediaType = MediaType.AUDIO,
        )
    }

    /** Sends the queued edits one after another (`libview.ts` `pump`). */
    private fun pump() {
        val ed = edits ?: return
        val p = playlist ?: return
        if (pumping || closed) return
        pumping = true
        val likes = p.builtin == PlaylistBuiltin.LIKES
        scope.launch {
            var changedLibrary = false
            try {
                while (true) {
                    if (edits !== ed || closed) return@launch
                    val req = ed.next() ?: break
                    val answer = try {
                        api.playlistEdit(p.id, likes, req)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (edits !== ed) return@launch
                        val classify = (req.op as? EditOp.Add)?.let { classifyFallbacks[it] }
                        ed.failed()
                        classifyFallbacks.clear()
                        redraw()
                        restartWaiting = true
                        if (req is EditRequest.Add && e is NeedsClassificationException && classify != null) {
                            classify(req.itemIds, req.beforeEntryId)
                            changedLibrary = true
                        } else {
                            songs.showError(message(e))
                        }
                        break
                    }
                    if (edits !== ed) return@launch
                    classifyFallbacks.remove(req.op)
                    if (req !is EditRequest.Move) changedLibrary = true
                    if (likes && req is EditRequest.Remove) host?.unliked(req.itemId)
                    val server = answer.playlist
                    when {
                        answer.match -> ed.matched(answer.entryIds)
                        server != null -> {
                            playlist = server
                            ed.replaced(entriesOf(server))
                            redraw()
                        }
                        else -> {
                            ed.failed()
                            redraw()
                            restartWaiting = true
                            break
                        }
                    }
                }
            } finally {
                pumping = false
                if (changedLibrary) host?.libraryChanged()
            }
            if (edits !== ed || closed) return@launch
            // Changes made meanwhile (say, while an add asked for a media type) are sent before any reload.
            if (ed.pending > 0) {
                pump()
                return@launch
            }
            if (unknownAdded) {
                unknownAdded = false
                restartWaiting = true
            }
            if (restartWaiting) {
                restartWaiting = false
                refreshPlaylist()
            }
        }
    }

    /** Loads the own playlist (or Liked Songs) again in place: the rows stay until the new ones are there. */
    private fun refreshPlaylist() {
        if (closed) return
        job?.cancel()
        job = scope.launch {
            try {
                showPlaylist(if (route is Route.Liked) api.likes() else api.playlist((route as Route.Playlist).id), own = true, owner = null)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The rows shown are what the server was known to have; Try again isn't needed.
            }
        }
    }

    /** The own playlist's rows shown again from its edits (in place; the selection keeps the rows still there). */
    private fun redraw() {
        val p = playlist ?: return
        if (closed) return
        val shown = shownEntries()
        val s = mutableState.value
        mutableState.value = s.copy(
            summary = playlistSummary(shown.map { it.value }, null),
            coverUrl = shown.firstOrNull()?.value?.item?.let { coverUrl(it) },
            sections = listOf(LibrarySection(null, playlistRows(s.sort))),
        )
        songs.playlistLoaded(p.id, own = true, likes = p.builtin == PlaylistBuiltin.LIKES, entries = shown.size)
        songs.rowsChanged()
    }

    /** "+ Add from link": opens the frame's Add from link dialog for this list. */
    fun addFromLink() {
        val target = mutableState.value.addLink ?: return
        if (!closed) host?.addFromLink(target)
    }

    /** "+ Upload files": uploads the picked [files] to this list's target (the frame's uploads box shows them). */
    fun uploadFiles(files: List<io.siggi.togethertunes.shared.upload.UploadSource>) {
        val target = mutableState.value.upload ?: return
        if (!closed && files.isNotEmpty()) host?.upload(target, files)
    }

    /** The account's rights may have changed (they loaded): "+ Add from link" and "+ Upload files" show or go. */
    fun hostChanged() {
        if (closed) return
        online?.hostChanged()
        startOnline()
        val shown = addLinkShown()
        if (mutableState.value.addLink != shown) mutableState.value = mutableState.value.copy(addLink = shown)
        val up = uploadShown()
        if (mutableState.value.upload != up) mutableState.value = mutableState.value.copy(upload = up)
    }

    private fun addLinkShown(): AddLinkOptions? = addLinkTarget?.takeIf { host?.canAddFromLink == true }

    private fun uploadShown(): UploadTarget? = uploadTarget?.takeIf { host?.canUpload == true }

    /** The rows a drag starting on [key] carries: the selected rows (in list order) when it is one of them. */
    fun dragKeys(key: String): List<String> {
        val selected = songs.state.value.selected
        return draggedKeys({ it in selected }, mutableState.value.rows.map { it.key }, key)
    }

    // ---- Drag and drop (`libview.ts` `rowDrag` / `rowDragLinks`, `playlistDropZone`, `libraryDropZone`) ----

    /** The rows a drag starting on [key] carries, in list order. */
    private fun dragRows(key: String): List<LibraryRow> {
        val byKey = mutableState.value.rows.associateBy { it.key }
        return dragKeys(key).mapNotNull { byKey[it] }
    }

    /**
     * What a drag starting on the row [key] carries (null: no drag, in the narrow Select mode): its song, or every
     * selected row's when it is one of them; an own playlist's rows (and Liked Songs') with their entry ids, so they move
     * within it.
     */
    fun dragPayload(key: String): DragPayload.Items? {
        if (closed || songs.state.value.selecting) return null
        val rows = dragRows(key)
        if (rows.isEmpty()) return null
        val p = playlist
        val own = p != null && mutableState.value.ownPlaylist && rows.all { it.entryId != null }
        val source = when {
            route is Route.Search -> DragSource.SEARCH
            route is Route.Liked -> DragSource.LIKED
            route is Route.Playlist -> if (mutableState.value.ownPlaylist) DragSource.PLAYLIST else DragSource.OTHERS_PLAYLIST
            else -> DragSource.LIBRARY
        }
        return DragPayload.Items(
            source,
            rows.map { it.itemId },
            playlistId = if (own) p!!.id else null,
            entryIds = if (own) rows.map { it.entryId!! } else null,
        )
    }

    /** The links a drag starting on [key] carries to other apps (each song's page). */
    fun dragLinks(key: String): List<String> = dragRows(key).map { api.absoluteUrl(it.route.path) }

    /** The titles of what a drag starting on [key] carries. */
    fun dragTitles(key: String): List<String> = dragRows(key).map { it.title }

    /**
     * What this list is as a drop target once loaded: an own playlist (Liked Songs too) takes songs, files and links
     * at a position (ordered: shown in its own order, # ascending); a library view takes files and links without a
     * position (Shows: the show open here prefills the episodes); null for the others.
     */
    fun dropTarget(): ListDropTarget? {
        val s = mutableState.value
        if (closed || s.load != ListLoad.READY) return null
        val p = playlist
        if (s.ownPlaylist && p != null) return ListDropTarget.Playlist(p.id, p.name, s.sort.canReorder)
        val t = libraryTargetOf(route) ?: return null
        return ListDropTarget.Library(t, (route as? Route.Show)?.name)
    }

    /** The open playlist's entry keys in its own order, as shown (a move that changes nothing isn't sent). */
    fun entryOrder(): List<String> = shownEntries().map { it.key }

    /** Edits of the own playlist shown are still being sent. */
    val editsPending: Boolean get() = pumping || (edits?.pending ?: 0) > 0

    /** Stops the list's requests. */
    fun close() {
        closed = true
        job?.cancel()
        job = null
        offlineJob?.cancel()
        offlineJob = null
        songs.close()
        online?.close()
    }

    /** The online section searches once, as soon as the person is known to be allowed to. */
    private fun startOnline() {
        val o = online ?: return
        if (onlineStarted || closed || !started || !o.allowed) return
        onlineStarted = true
        o.search((route as Route.Search).query)
    }

    /** Route.Search's query, or null on the other lists. */
    private fun searchQuery(): String? = (route as? Route.Search)?.query

    /** A page of a paged list or of the search from [cursor]: its rows (numbered after [before]) and the next cursor. */
    private suspend fun fetchPage(cursor: String?, before: Int): Pair<List<LibraryRow>, String?> {
        val sortParams = mutableState.value.sort.params
        val q = searchQuery()
        if (q != null) {
            val api = search ?: throw IllegalStateException("no search")
            val page = api.search(q, sortParams, cursor, PAGE_SIZE)
            return page.items.mapIndexed { i, r -> row(r.item, before + i + 1, null, key = (before + i + 1).toString()) } to page.nextCursor
        }
        val path = pagedPath() ?: return emptyList<LibraryRow>() to null
        val page = api.libraryPage(path.first, path.second + sortParams, cursor, PAGE_SIZE)
        return entryRows(page.items, before) to page.nextCursor
    }

    // ---- Loading ----

    private fun load() {
        if (closed) return
        started = true
        job?.cancel()
        cursor = null
        playlist = null
        edits = null
        restartWaiting = false
        unknownAdded = false
        classifyFallbacks.clear()
        songs.reset()
        val s = mutableState.value
        mutableState.value = s.copy(
            load = ListLoad.LOADING,
            failure = null,
            sections = emptyList(),
            shows = emptyList(),
            canLoadMore = false,
            loadingMore = false,
            moreError = null,
        )
        job = scope.launch {
            try {
                loadFirst()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value = mutableState.value.copy(load = ListLoad.FAILED, failure = LOAD_FAILED + message(e))
            }
        }
    }

    private suspend fun loadFirst() {
        val paged = pagedPath()
        val q = searchQuery()
        when {
            q != null && q.isEmpty() -> mutableState.value = mutableState.value.copy(
                load = ListLoad.READY,
                summary = SearchTexts.SEARCH_SUMMARY,
                emptyText = SearchTexts.TYPE_TO_SEARCH,
            )
            q != null -> {
                val page = fetchPage(null, 0)
                cursor = page.second
                mutableState.value = mutableState.value.copy(
                    load = ListLoad.READY,
                    summary = SearchTexts.SEARCH_SUMMARY,
                    sections = listOf(LibrarySection(null, page.first)),
                    emptyText = SearchTexts.NOTHING_FOUND,
                    canLoadMore = page.second != null,
                )
            }
            paged != null -> {
                val page = api.libraryPage(paged.first, paged.second + mutableState.value.sort.params, null, PAGE_SIZE)
                cursor = page.nextCursor
                addLinkTarget = if (route is Route.Songs) AddLinkOptions() else null
                uploadTarget = libraryTargetOf(route)?.let { UploadTarget.Library(it) }
                mutableState.value = mutableState.value.copy(
                    load = ListLoad.READY,
                    addLink = addLinkShown(),
                    upload = uploadShown(),
                    summary = if (route is Route.Uncategorized) UNCATEGORIZED_SUMMARY else "",
                    sections = listOf(LibrarySection(null, entryRows(page.items, 0))),
                    emptyText = emptyText(route),
                    canLoadMore = page.nextCursor != null,
                )
            }
            route is Route.Shows -> showOverview(api.shows().shows)
            route is Route.Show -> showOne(api.shows(route.name).shows.firstOrNull())
            route is Route.Liked -> showPlaylist(api.likes(), own = true, owner = null)
            route is Route.Playlist -> {
                val room = route.room
                if (room != null) {
                    val r = api.autoplayPlaylist(room, route.id)
                    showPlaylist(r.playlist, own = false, owner = r.owner.name)
                } else {
                    showPlaylist(api.playlist(route.id), own = true, owner = null)
                }
            }
        }
    }

    /** A paged list's path and its own parameters (the sort's are added), or null when [route] isn't paged. */
    private fun pagedPath(): Pair<String, List<Pair<String, String>>>? = when (route) {
        is Route.Songs -> LIBRARY_PATH to listOf("type" to MediaType.AUDIO + "," + MediaType.MUSIC_VIDEO)
        is Route.Movies -> LIBRARY_PATH to listOf("type" to MediaType.MOVIE)
        is Route.Videos -> LIBRARY_PATH to listOf("type" to MediaType.VIDEO)
        is Route.Uncategorized -> UNCATEGORIZED_PATH to emptyList()
        else -> null
    }

    private fun showOverview(shows: List<ShowGroup>) {
        uploadTarget = UploadTarget.Library(LibraryTarget.SHOWS)
        mutableState.value = mutableState.value.copy(
            load = ListLoad.READY,
            upload = uploadShown(),
            summary = shows.size.toString() + if (shows.size == 1) " show" else " shows",
            shows = shows.map { show ->
                val episodes = show.seasons.sumOf { it.episodes.size }
                val seasons = show.seasons.count { it.season != null }
                val detail = (if (seasons > 0) seasons.toString() + (if (seasons == 1) " season · " else " seasons · ") else "") +
                    episodes + if (episodes == 1) " episode" else " episodes"
                ShowLink(show.name, detail, Route.Show(show.name))
            },
            emptyText = if (shows.isEmpty()) NO_SHOWS else "",
        )
    }

    private fun showOne(show: ShowGroup?) {
        uploadTarget = UploadTarget.Library(LibraryTarget.SHOWS, show?.name ?: (route as? Route.Show)?.name)
        if (show == null) {
            mutableState.value = mutableState.value.copy(load = ListLoad.READY, summary = "", emptyText = NO_EPISODES, upload = uploadShown())
            return
        }
        val episodes = show.seasons.flatMap { it.episodes }
        var n = 0
        val sections = show.seasons.map { season ->
            val heading = if (show.seasons.size > 1 || season.season != null) seasonLabel(season.season) else null
            val rows = season.episodes.map { e -> row(e.item, ++n, e.addedAt, key = n.toString()) }
            LibrarySection(heading, rows)
        }
        mutableState.value = mutableState.value.copy(
            load = ListLoad.READY,
            upload = uploadShown(),
            title = show.name,
            summary = episodes.size.toString() + (if (episodes.size == 1) " episode" else " episodes") + " · " +
                formatTotal(totalDuration(episodes.map { it.item })),
            sections = sections,
            emptyText = NO_EPISODES,
        )
    }

    private fun showPlaylist(p: PlaylistWithEntries, own: Boolean, owner: String?) {
        playlist = p
        edits = if (own) PlaylistEdits(entriesOf(p), unique = p.builtin == PlaylistBuiltin.LIKES) else null
        addLinkTarget = if (own) AddLinkOptions(playlistId = p.id) else null
        uploadTarget = if (own) UploadTarget.Playlist(p.id, p.name) else null
        songs.playlistLoaded(p.id, own, likes = p.builtin == PlaylistBuiltin.LIKES, entries = p.entries.size)
        mutableState.value = mutableState.value.copy(
            load = ListLoad.READY,
            title = p.name,
            summary = playlistSummary(p.entries, owner),
            playlistHeader = true,
            coverUrl = coverOf(p),
            sections = listOf(LibrarySection(null, playlistRows(mutableState.value.sort))),
            emptyText = if (own && !StoreBuild.enabled) EMPTY_OWN_PLAYLIST else EMPTY_PLAYLIST,
            othersPlaylist = !own,
            ownPlaylist = own,
            addLink = addLinkShown(),
            upload = uploadShown(),
        )
    }

    private fun coverOf(p: PlaylistWithEntries): String? = p.entries.firstOrNull()?.item?.let { coverUrl(it) }

    private fun playlistSummary(entries: List<PlaylistEntry>, owner: String?): String =
        songCount(entries.size) + " · " + formatTotal(totalDuration(entries.map { it.item })) + (owner?.let { " · $it's playlist" } ?: "")

    /** A playlist's entries as rows of the edit model (keyed by entry id). */
    private fun entriesOf(p: PlaylistWithEntries): List<EditEntry<PlaylistEntry>> = p.entries.map { EditEntry(it.id, it.id, it.item.id, it) }

    /** The playlist's entries shown: an own playlist's edits, else as loaded. */
    private fun shownEntries(): List<EditEntry<PlaylistEntry>> = edits?.shown ?: playlist?.let { entriesOf(it) }.orEmpty()

    /** The playlist's rows shown, in the sort [s] (keyed by the entry's key: its id, or a local key until an add is answered). */
    private fun playlistRows(s: SortState): List<LibraryRow> {
        val shown = shownEntries()
        val rows = shown.mapIndexed { i, e -> row(e.value.item, i + 1, e.value.addedAt, key = e.key, entryId = e.key) }
        val byKey = shown.associateBy { it.key }
        return sortRows(rows, s) { r ->
            val e = byKey.getValue(r.key).value
            SortFields(e.item.title, e.item.artist, e.item.album, e.item.durationMs, e.addedAt)
        }
    }

    private fun entryRows(entries: List<LibraryEntry>, before: Int): List<LibraryRow> =
        entries.mapIndexed { i, e -> row(e.item, before + i + 1, e.addedAt, key = (before + i + 1).toString()) }

    private fun row(item: ItemSummary, num: Int, addedAt: Long?, key: String, entryId: String? = null) =
        itemRow(item, num, addedAt?.takeIf { it > 0 }?.let(dateText).orEmpty(), key, api::absoluteUrl, entryId)

    private fun coverUrl(item: ItemSummary): String? = itemCoverUrl(item, api::absoluteUrl)

    private fun loadSort(): SortState {
        val key = sortKey ?: return SortState.DEFAULT
        chosen[key]?.let { return it }
        return SortState.parse(prefs?.getOrNull(key), columns)
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** Rows per page of the paged lists (the web's). */
        const val PAGE_SIZE = 100
        const val LIBRARY_PATH = "/api/library"
        const val UNCATEGORIZED_PATH = "/api/library/uncategorized"

        const val LOADING = "Loading…"
        const val LOAD_FAILED = "Couldn't load this list: "
        const val TRY_AGAIN = "Try again"
        const val LOAD_MORE = "Load more"
        const val FAILED = "Failed"
        const val BACK_TO_SHOWS = "← Shows"
        /** A sortable heading's accessibility label (the web's `title="Sort by …"`), before the column's name. */
        const val SORT_BY = "Sort by "
        const val UNCATEGORIZED_SUMMARY = "Items in your library that have no type yet: open one to give it one."
        const val EMPTY_SONGS = LinkTexts.EMPTY_SONGS
        /** All My Songs' empty text in a store build (no Add from link). */
        const val EMPTY_SONGS_STORE = "No songs or music videos in your library yet. Drop audio and video files here."
        const val EMPTY_MOVIES = "No movies in your library yet. Drop video files here to add them."
        const val EMPTY_VIDEOS = "No videos in your library yet. Videos are clips and other videos that aren't music videos, " +
            "movies or shows: drop video files here to add them."
        const val EMPTY_UNCATEGORIZED = "No uncategorized items in your library. Files dropped here are added without a type."
        const val NO_SHOWS = "No shows in your library yet. Episodes of a show are grouped here by show and season: " +
            "drop video files here to add them."
        const val NO_EPISODES = "No episodes of this show in your library."
        const val EMPTY_OWN_PLAYLIST = LinkTexts.EMPTY_OWN_PLAYLIST
        const val EMPTY_PLAYLIST = "This playlist is empty."
        const val ALREADY_LIKED = "Already in Liked Songs."

        /** The web's list name of [route] (the sort's key). */
        fun listName(route: Route): String = when (route) {
            is Route.Songs -> ListName.SONGS
            is Route.Movies -> ListName.MOVIES
            is Route.Shows, is Route.Show -> ListName.SHOWS
            is Route.Videos -> ListName.VIDEOS
            is Route.Uncategorized -> ListName.UNCATEGORIZED
            is Route.Liked -> ListName.LIKED
            is Route.Search -> ListName.SEARCH
            else -> ListName.PLAYLIST
        }

        /** The empty text of a paged list. */
        fun emptyText(route: Route): String = when (route) {
            is Route.Movies -> EMPTY_MOVIES
            is Route.Videos -> EMPTY_VIDEOS
            is Route.Uncategorized -> EMPTY_UNCATEGORIZED
            else -> if (StoreBuild.enabled) EMPTY_SONGS_STORE else EMPTY_SONGS
        }
    }
}

/**
 * The library lists of one account (the frame's middle): [list] gives the view model of a list route,
 * kept while that route shows and replaced (its requests stopped) when another list shows, so a list
 * loads again each time it is opened, as on the web. The remembered sorts live in [prefs] (and for the
 * app's run in memory). Runs on [scope] (the main thread).
 */
class LibraryLists(
    private val api: LibraryApi,
    private val scope: CoroutineScope,
    private val prefs: KeyValueStore? = null,
    private val dateText: (Long) -> String = ::addedDateText,
    /** The title shown before the list has loaded (the frame's, which knows the playlists' names). */
    private val titleOf: (Route) -> String = ::screenTitle,
    /** The frame, for the song interactions. */
    private val host: SongHost? = null,
    /** The search's server calls (null: no search screen). */
    private val search: SearchApi? = null,
    /** The account's "Available offline" (null until its downloads start, or without offline storage). */
    private val offline: StateFlow<OfflinePlaylists?>? = null,
) {
    private val chosen = mutableMapOf<String, SortState>()
    private var current: LibraryListViewModel? = null

    /** The view model of [route], started; null when [route] isn't a library list. */
    fun list(route: Route): LibraryListViewModel? {
        if (!isLibraryList(route) || (route is Route.Search && search == null)) return null
        current?.let { if (it.route == route) return it }
        current?.close()
        val vm = LibraryListViewModel(route, api, scope, prefs, chosen, dateText, titleOf(route), host, search = search, offline = offline)
        current = vm
        vm.start()
        return vm
    }

    /** The loaded title of [route] while its list is the one kept (another person's playlist), else null. */
    fun loadedTitle(route: Route): String? =
        current?.takeIf { it.route == route && it.state.value.load == ListLoad.READY }?.state?.value?.title

    /** Loads the list shown again (after a change elsewhere). */
    fun reload() {
        current?.reload()
    }

    /** The list shown when it is [route]'s (no new list is made). */
    fun shown(route: Route): LibraryListViewModel? = current?.takeIf { it.route == route }

    /** Songs went into the playlist [id] (a drop): the list shown loads again when it is that playlist. */
    fun playlistChanged(id: String) {
        val vm = current ?: return
        if ((vm.dropTarget() as? ListDropTarget.Playlist)?.id == id) vm.reload()
    }

    /** The account's rights loaded: the list shown updates what depends on them ("+ Add from link"). */
    fun hostChanged() {
        current?.hostChanged()
    }

    /** Files were uploaded to [target]: the list shown loads again when it is where they went. */
    fun uploaded(target: UploadTarget) {
        val vm = current ?: return
        if (vm.state.value.upload == target) vm.reload()
    }

    /** An upload batch's summary line ("2 files added to Movies."): shown on the list shown, as its notice or error. */
    fun uploadReport(text: String, error: Boolean) {
        val vm = current ?: return
        if (error) vm.songs.showError(text) else vm.songs.showNotice(text)
    }

    /** A link was added from the list shown: it loads again with [text] ("Added.") as its notice. */
    fun linkAdded(text: String) {
        val vm = current ?: return
        vm.reload()
        vm.songs.showNotice(text)
    }

    /** Stops the list's requests. */
    fun close() {
        current?.close()
        current = null
    }
}

/** "Nov 30, 2026": a date as the web's lists show it (the device's time zone). */
@OptIn(ExperimentalTime::class)
fun addedDateText(ms: Long): String {
    val d = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault()).date
    return MONTHS[d.month.ordinal] + " " + d.day + ", " + d.year
}

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** A list's total time (`panels.ts` `formatTotal`): "20s" under a minute, "23m", "4h 20m". */
fun formatTotal(ms: Double): String {
    val total = if (ms.isFinite()) max(0.0, ms) else 0.0
    if (total > 0 && total < 59_500) return jsRound(total / 1000).toString() + "s"
    val minutes = jsRound(total / 60000)
    val h = minutes / 60
    val m = minutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

/** The sum of the known durations (`panels.ts` `totalDuration`). */
fun totalDuration(items: List<ItemSummary>): Double =
    items.sumOf { i -> i.durationMs?.takeIf { it > 0 }?.toDouble() ?: 0.0 }

/** "1 song" / "69 songs" (`panels.ts` `songCount`). */
fun songCount(n: Int): String = n.toString() + if (n == 1) " song" else " songs"

private fun jsRound(x: Double): Long = floor(x + 0.5).roundToLong()
