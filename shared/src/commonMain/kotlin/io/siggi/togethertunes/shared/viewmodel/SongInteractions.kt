package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.alone.doubleClickAction
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.frame.displayName
import io.siggi.togethertunes.shared.frame.isAlone
import io.siggi.togethertunes.shared.frame.OFFLINE_ACTION
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.offline.Availability
import io.siggi.togethertunes.shared.offline.NOT_ON_DEVICE
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// The song interactions of a library list (the web's `libview.ts` with the rules of `interactions.ts` and
// `songmenu.ts`; ui.md "Interaction rules (all layouts)"): a click on a title opens the item after 300 ms, a
// second click in that time is a double-click, which requests the song in the room open here (alone: Play now
// or Add to Queue by `doubleClickAlone`); the desktop's multi-select (a plain click selects a row, Ctrl/Cmd
// toggles, Shift selects a range) and the touch Select mode, with the bar's Add to Queue in list order; the song
// menu (right-click, ⋯, long press) with its linked media; Add All of an own playlist; and the notices and errors
// with the web's texts. UI-free: every platform draws [SongInteractionState] and calls the actions.

/** What the song interactions need from the frame (FrameViewModel): the room open here, the account, refreshes. */
interface SongHost {
    /** The room open here (local alone mode too, A6), or null. */
    val room: FrameRoom?

    /** Signed in as a user (the app always is once the frame shows). */
    val signedIn: Boolean

    /** May import links (`library.youtube`): the menu offers Find a music video…. */
    val canImportLinks: Boolean

    /** The library changed (a song removed): the sidebar loads again. */
    fun libraryChanged()

    /** [itemId] isn't liked any more (Remove from Liked Songs): the player bar's heart follows. */
    fun unliked(itemId: String)

    /** "+ Add from link" can be offered: links can be imported (`library.youtube`) and the frame has the dialog. */
    val canAddFromLink: Boolean get() = false

    /** Opens the Add from link dialog for [options]. */
    fun addFromLink(options: AddLinkOptions) = Unit

    /** Find a music video… for [itemId]: its item page opens next with the search started. */
    fun findVideo(itemId: String) = Unit

    /** "+ Upload files" can be offered: the account may upload files (`library.upload`) and the frame has uploads. */
    val canUpload: Boolean get() = false

    /** Uploads [files] (picked or dropped) to [target]. */
    fun upload(target: UploadTarget, files: List<io.siggi.togethertunes.shared.upload.UploadSource>) = Unit

    /**
     * What can play on this device now (PLAN.md A10 "Alone mode offline"): offline, songs without a local copy can't
     * be played or queued, and edits are refused with "You're offline.".
     */
    val availability: Availability get() = Availability.ONLINE
}

/** A song row's open menu: the row, its title (the menu's heading) and the entries. */
data class SongMenuState(val key: String, val title: String, val entries: List<SongMenuEntry>)

/** A question before an action (Remove from library…): [text], the [okLabel] button (danger), and Cancel. */
data class SongConfirm(val text: String, val okLabel: String)

/** What the platform does for a menu entry it can't do in shared code. */
sealed class SongEffect {
    /** Copy [text] to the clipboard, then call [SongInteractions.copied]. */
    data class Copy(val text: String) : SongEffect()

    /** Open [url] in the system browser (an external link). */
    data class OpenUrl(val url: String) : SongEffect()

    /** Show the system's share sheet with [text] (the item's link). */
    data class Share(val text: String) : SongEffect()
}

/** What the list's interactions show. */
data class SongInteractionState(
    /** The selected rows' keys. */
    val selected: Set<String> = emptySet(),
    /** The touch Select mode (checkboxes on the rows; a tap toggles a row). */
    val selecting: Boolean = false,
    /** The selection bar's text, or null when the bar is hidden. */
    val barText: String? = null,
    /** The bar's Add to Queue can be used (something is selected). */
    val canAddSelected: Boolean = false,
    /** The open song menu. */
    val menu: SongMenuState? = null,
    /** A question waiting for an answer. */
    val confirm: SongConfirm? = null,
    /** What the last action did ("1 song added to Lounge."), until the next one. */
    val notice: String? = null,
    /** Why the last action failed, until the next one. */
    val error: String? = null,
    /** Add All (In Order / Shuffled) shows: an own playlist (or Liked Songs) with songs. */
    val addAll: Boolean = false,
    /** Add All is running (its buttons are disabled). */
    val addingAll: Boolean = false,
    /** Counts the items whose linked media have loaded ([SongInteractions.loadLinks]): a native menu built from [SongInteractions.menuFor] is built again. */
    val linksLoaded: Int = 0,
)

/**
 * The song interactions of one list ([route]). [rows] gives the list's rows in order (its view model's),
 * [playlistId] the own playlist (or Liked Songs) shown, once loaded. [host] is the frame (null: no room and no
 * account, as in tests of the lists alone). Runs on [scope] (the main thread); [nowMs] is a monotonic clock
 * for telling a double-click from two clicks.
 */
class SongInteractions(
    route: Route,
    private val api: LibraryApi,
    private val scope: CoroutineScope,
    private val host: SongHost?,
    private val rows: () -> List<LibraryRow>,
    private val nowMs: () -> Double = MonotonicClock::nowMs,
    /** After a removal: the list loads again. */
    private val reload: () -> Unit = {},
    /** The menu offers Select (not in the search field's dropdown). */
    private val canSelect: Boolean = true,
    /** The menu offers Share beside Copy link (the platform has a share sheet). */
    private val canShare: Boolean = io.siggi.togethertunes.shared.getPlatform().canShare,
    /**
     * Remove from playlist / Remove from Liked Songs of the row with this entry key, by the list's edits shown at once
     * (LibraryListViewModel); false: removed here with a reload.
     */
    private val removeEntry: (String) -> Boolean = { false },
) {
    private val selection = RowSelection()
    private var anchor: String? = null
    private var lastClickKey: String? = null
    private var lastClickAt = Double.NEGATIVE_INFINITY
    private var openJob: Job? = null
    private var pendingConfirm: (suspend () -> Unit)? = null
    private var setting: String? = null
    private var settingLoaded = false
    private val links = HashMap<String, List<ItemLink>>()
    private val loadingLinks = HashSet<String>()
    private var playlistId: String? = null
    private var closed = false

    /** Where the menus open (the list's kind); a playlist turns into [SongPlace.LIKED] / [SongPlace.OTHERS_PLAYLIST] once loaded. */
    var place: SongPlace = placeOf(route)
        private set

    private val mutableState = MutableStateFlow(SongInteractionState())

    /** What the interactions show. */
    val state: StateFlow<SongInteractionState> = mutableState.asStateFlow()

    /** The list loaded a playlist: [own] (its id [id], [likes] for Liked Songs) or another person's; [entries] songs. */
    fun playlistLoaded(id: String, own: Boolean, likes: Boolean, entries: Int) {
        playlistId = if (own) id else null
        place = when {
            !own -> SongPlace.OTHERS_PLAYLIST
            likes -> SongPlace.LIKED
            else -> SongPlace.PLAYLIST
        }
        update { it.copy(addAll = own && entries > 0) }
    }

    /**
     * The rows changed in place (a playlist edit): the selection goes (as on the web; the Select mode stays), the menu
     * of a row no longer there closes.
     */
    fun rowsChanged() {
        val keys = rows().map { it.key }.toSet()
        selection.clear()
        anchor = null
        update { s -> (if (s.menu != null && s.menu.key !in keys) s.copy(menu = null) else s).withSelection() }
    }

    /** The list shows again from the top: the selection, the Select mode and the open menu go. */
    fun reset() {
        openJob?.cancel()
        selection.clear()
        anchor = null
        lastClickKey = null
        update { it.copy(selecting = false, menu = null, confirm = null).withSelection() }
    }

    /** Stops the pending open. */
    fun close() {
        closed = true
        openJob?.cancel()
    }

    // ---- Clicks ----

    /**
     * A click (tap) on [row]: in the Select mode it toggles the row; with Shift / Ctrl / Cmd it multi-selects;
     * a second click on the same row within [OPEN_CLICK_DELAY_MS] is a double-click ([doubleClick]). Otherwise a
     * click [onTitle] (or any tap on the [wide] = false layout, whose rows are the title) opens the item after
     * the wait through [open]; a plain click elsewhere on a wide row selects only that row.
     */
    fun click(row: LibraryRow, mods: Mods, onTitle: Boolean, wide: Boolean, open: (Route) -> Unit) {
        if (closed) return
        val s = mutableState.value
        if (s.selecting) {
            toggleSelected(row.key)
            return
        }
        if (mods.shift || mods.toggle) {
            anchor = clickSelect(selection, keys(), row.key, mods, anchor)
            update { it.withSelection() }
            return
        }
        val now = nowMs()
        if (lastClickKey == row.key && now - lastClickAt <= OPEN_CLICK_DELAY_MS) {
            lastClickKey = null
            openJob?.cancel()
            doubleClick(row)
            return
        }
        lastClickKey = row.key
        lastClickAt = now
        openJob?.cancel()
        if (onTitle || !wide) {
            val route = row.route
            openJob = scope.launch {
                delay(OPEN_CLICK_DELAY_MS)
                if (!closed) open(route)
            }
        } else {
            anchor = clickSelect(selection, keys(), row.key, Mods.NONE, anchor)
            update { it.withSelection() }
        }
    }

    /**
     * Double-click (double-tap) on [row]: request it in the room open here; alone play it now or queue it (the
     * user setting `doubleClickAlone`), unless [how] says which. Ignored in the Select mode.
     */
    fun doubleClick(row: LibraryRow, how: DoubleClickAction? = null) {
        if (closed || mutableState.value.selecting) return
        val item = row.summary
        scope.launch { addOne(item, how, OPEN_ROOM_FIRST_DOUBLE) }
    }

    /** A long press on [row] (touch): its menu, unless the Select mode is on. */
    fun longPress(row: LibraryRow) {
        if (!mutableState.value.selecting) openMenu(row)
    }

    // ---- Selection ----

    /** The Select mode on (the narrow layout's Select button) or off (Cancel: the selection goes too). */
    fun setSelecting(on: Boolean) {
        if (!on) selection.clear()
        anchor = null
        update { it.copy(selecting = on).withSelection() }
    }

    /**
     * The selection is now exactly [keys] (a native list's or table's own selection: Shift / Cmd-click and the arrow
     * keys in a Mac table, the checkmarks of an edit mode). Rows still selected keep their place in the selection;
     * the new ones follow in the list's order. Keys of rows the list doesn't have are ignored.
     */
    fun setSelected(keys: Set<String>) {
        val order = keys()
        val now = selection.toSet()
        if (now == keys.intersect(order.toSet())) return
        for (k in now) if (k !in keys) selection.toggle(k)
        val added = order.filter { it in keys && !selection.has(it) }
        for (k in added) selection.toggle(k)
        if (added.isNotEmpty()) anchor = added.last() else if (selection.size == 0) anchor = null
        update { it.withSelection() }
    }

    /** Selects or deselects [key] (a checkbox, a tap in the Select mode). */
    fun toggleSelected(key: String) {
        selection.toggle(key)
        update { it.withSelection() }
    }

    /** Clears the selection (the bar's Cancel, Escape) and ends the Select mode. */
    fun clearSelection() = setSelecting(false)

    /** The bar's Add to Queue: the selected songs in the list's order; the selection goes once all were added. */
    fun addSelected() {
        val byKey = rows().associateBy { it.key }
        val items = selection.inOrder(keys()).mapNotNull { byKey[it]?.summary }
        if (items.isEmpty()) return
        scope.launch { if (addToQueue(items)) setSelecting(false) }
    }

    // ---- Add All ----

    /** Add All (In Order, or [shuffle]d) of the own playlist shown, to the room open here. */
    fun addAll(shuffle: Boolean) {
        val id = playlistId ?: return
        if (mutableState.value.addingAll) return
        val room = host?.room
        if (room == null) {
            showError(OPEN_ROOM_FIRST_ADD_ALL)
            return
        }
        val here = availability()
        val all = rows().map { it.summary }
        val items = all.filter { here.playable(it.id) }
        val notHere = all.size - items.size
        if (items.isEmpty()) {
            showError(NOT_ON_DEVICE_ALL)
            return
        }
        update { it.copy(error = null, notice = null, addingAll = true) }
        scope.launch {
            try {
                val r = room.addPlaylist(id, items, shuffle)
                update {
                    it.copy(
                        notice = songCount(r.added) + (if (r.suggested) " suggested to " else " added to ") + room.displayName() +
                            (if (r.leftOut > 0) " (${r.leftOut} left out by the room's rules)" else "") +
                            (if (notHere > 0) " (${notHere} not on this device)" else "") + ".",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(message(e))
            } finally {
                update { it.copy(addingAll = false) }
            }
        }
    }

    // ---- The song menu ----

    /** Opens [row]'s menu (right-click, ⋯, long press) once its linked media are known (none when that fails). */
    fun openMenu(row: LibraryRow) {
        if (closed) return
        scope.launch {
            val linked = links[row.itemId] ?: try {
                api.itemLinks(row.itemId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }.also { links[row.itemId] = it }
            if (rows().none { it.key == row.key }) return@launch
            update { it.copy(menu = SongMenuState(row.key, row.title, menuEntries(row, linked))) }
        }
    }

    /** The menu was closed without a choice. */
    fun closeMenu() = update { it.copy(menu = null) }

    /**
     * [row]'s menu as known now, for a native menu that is built when it shows (SwiftUI's `contextMenu` and `Menu`):
     * the song's own entries and, once [loadLinks] has loaded them, its linked media's (until then neither those
     * nor Find a music video…, which needs to know there is no linked video). Choose with [chooseFor].
     */
    fun menuFor(row: LibraryRow): List<SongMenuEntry> = menuEntries(row, links[row.itemId])

    /** Whether [row]'s linked media are known ([menuFor] has its whole menu). */
    fun linksKnown(row: LibraryRow): Boolean = links.containsKey(row.itemId)

    /**
     * Loads [row]'s linked media once (none when that fails), for [menuFor]; [SongInteractionState.linksLoaded] then
     * counts up so the menu is built again. Called when a native menu shows or is about to (the pointer over a row).
     */
    fun loadLinks(row: LibraryRow) {
        val id = row.itemId
        if (closed || links.containsKey(id) || !loadingLinks.add(id)) return
        scope.launch {
            val linked = try {
                api.itemLinks(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            } finally {
                loadingLinks.remove(id)
            }
            links[id] = linked
            update { it.copy(linksLoaded = it.linksLoaded + 1) }
        }
    }

    /**
     * [entry] of the open menu was chosen: does it (adds, Open through [open], removals, Select); a copy or an
     * external link is returned for the platform to do.
     */
    fun choose(entry: SongMenuEntry, wide: Boolean, open: (Route) -> Unit): SongEffect? {
        val menu = mutableState.value.menu ?: return null
        update { it.copy(menu = null) }
        val row = rows().firstOrNull { it.key == menu.key } ?: return null
        return chooseFor(row, entry, wide, open)
    }

    /**
     * [entry] of [row]'s native menu ([menuFor]) was chosen: as [choose]. The menu was the system's, so nothing
     * of [SongInteractionState.menu] is involved.
     */
    fun chooseFor(row: LibraryRow, entry: SongMenuEntry, wide: Boolean, open: (Route) -> Unit): SongEffect? {
        if (closed || rows().none { it.key == row.key }) return null
        if (mutableState.value.menu != null) update { it.copy(menu = null) }
        val item = row.summary
        val linked = links[row.itemId].orEmpty()
        fun target(id: String): ItemSummary = linked.firstOrNull { it.item?.id == id }?.item?.let { l ->
            ItemSummary(id = l.id, kind = "", title = l.title, artist = l.artist, source = "", status = l.status, mediaType = l.mediaType)
        } ?: ItemSummary(id = id, kind = "", title = "", source = "", status = "", mediaType = "")
        when (entry) {
            is SongMenuEntry.Request -> scope.launch { addToQueue(listOf(target(entry.itemId))) }
            is SongMenuEntry.PlayNow -> scope.launch { addOne(target(entry.itemId), DoubleClickAction.PLAY_NOW, OPEN_ROOM_FIRST_DOUBLE) }
            is SongMenuEntry.Queue -> scope.launch { addOne(target(entry.itemId), DoubleClickAction.QUEUE, OPEN_ROOM_FIRST_DOUBLE) }
            is SongMenuEntry.OpenUrl -> return SongEffect.OpenUrl(entry.url)
            // The search runs on the song's item page (its dialog there; ItemTools).
            SongMenuEntry.FindVideo -> {
                if (availability().offline) {
                    showError(OFFLINE_ACTION)
                    return null
                }
                host?.findVideo(row.itemId)
                open(row.route)
            }
            is SongMenuEntry.Song -> when (entry.action) {
                SongAction.REQUEST -> scope.launch { addToQueue(listOf(item)) }
                SongAction.PLAY_NOW -> scope.launch { addOne(item, DoubleClickAction.PLAY_NOW, OPEN_ROOM_FIRST_DOUBLE) }
                SongAction.QUEUE -> scope.launch { addOne(item, DoubleClickAction.QUEUE, OPEN_ROOM_FIRST_DOUBLE) }
                SongAction.OPEN -> open(row.route)
                SongAction.COPY_LINK -> return SongEffect.Copy(api.absoluteUrl(row.route.path))
                SongAction.SHARE -> return SongEffect.Share(api.absoluteUrl(row.route.path))
                SongAction.REMOVE_FROM_PLAYLIST, SongAction.UNLIKE, SongAction.REMOVE_FROM_LIBRARY ->
                    if (availability().offline) showError(OFFLINE_ACTION) else remove(row, entry.action)
                SongAction.SELECT -> {
                    if (!wide) update { it.copy(selecting = true) }
                    toggleSelected(row.key)
                }
            }
        }
        return null
    }

    /** The platform copied the link ([ok]) or couldn't. */
    fun copied(ok: Boolean) = update { it.copy(notice = if (ok) COPIED else null, error = if (ok) null else COPY_FAILED) }

    /** The confirmation's OK. */
    fun confirm() {
        val action = pendingConfirm ?: return
        pendingConfirm = null
        update { it.copy(confirm = null) }
        scope.launch { action() }
    }

    /** The confirmation's Cancel. */
    fun cancelConfirm() {
        pendingConfirm = null
        update { it.copy(confirm = null) }
    }

    // ---- Internals ----

    /** [row]'s menu with its linked media [linked]; null: not known yet (no linked entries, no Find a music video…). */
    private fun menuEntries(row: LibraryRow, linked: List<ItemLink>?): List<SongMenuEntry> {
        val room = host?.room
        return songMenuEntries(
            room = room != null,
            alone = room?.isAlone() == true,
            place = place,
            signedIn = host?.signedIn == true,
            importLinks = host?.canImportLinks == true && linked != null,
            links = linked.orEmpty(),
            share = canShare,
        ).filter { e ->
            // Remove from playlist needs the entry (a playlist's row).
            !(e is SongMenuEntry.Song && e.action == SongAction.REMOVE_FROM_PLAYLIST && row.entryId == null) &&
                (canSelect || !(e is SongMenuEntry.Song && e.action == SongAction.SELECT))
        }
    }

    /** Adds one song as a double-click does ([how], else by the room and the setting). */
    private suspend fun addOne(item: ItemSummary, how: DoubleClickAction?, noRoom: String) {
        val room = host?.room
        if (room == null) {
            showError(noRoom)
            return
        }
        if (!availability().playable(item.id)) {
            showError(item.title + ": " + NOT_ON_DEVICE)
            return
        }
        val alone = room.isAlone()
        val action = how ?: doubleClickAction(alone, if (alone) doubleClickSetting() else null)
        if (action != DoubleClickAction.PLAY_NOW) {
            addToQueue(listOf(item), action)
            return
        }
        update { it.copy(error = null, notice = null) }
        try {
            room.queueItem(item, DoubleClickAction.PLAY_NOW)
            update { it.copy(notice = doubleClickText(QueueOutcome.PLAYING, item.title, room.displayName())) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError(item.title + ": " + message(e))
        }
    }

    /** Adds [items] to the room's queue in order; says how it went. True when every one was added. */
    private suspend fun addToQueue(items: List<ItemSummary>, how: DoubleClickAction = DoubleClickAction.REQUEST): Boolean {
        val room = host?.room
        if (room == null) {
            showError(OPEN_ROOM_FIRST_ADD)
            return false
        }
        update { it.copy(error = null, notice = null) }
        var added = 0
        var suggested = 0
        val failed = mutableListOf<String>()
        val here = availability()
        for (item in items) {
            if (!here.playable(item.id)) {
                failed += item.title + ": " + NOT_ON_DEVICE
                continue
            }
            try {
                if (room.queueItem(item, how) == QueueOutcome.SUGGESTED) suggested++ else added++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += item.title + ": " + message(e)
            }
        }
        val name = room.displayName()
        val parts = buildList {
            if (added > 0) add(songCount(added) + " added to " + name)
            if (suggested > 0) add(songCount(suggested) + " suggested to " + name)
        }
        update {
            it.copy(
                notice = if (parts.isEmpty()) null else parts.joinToString("; ") + ".",
                error = if (failed.isEmpty()) null else failed.joinToString("; "),
            )
        }
        return failed.isEmpty()
    }

    private suspend fun doubleClickSetting(): String? {
        if (settingLoaded) return setting
        setting = try {
            api.doubleClickAlone()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        settingLoaded = true
        return setting
    }

    private fun remove(row: LibraryRow, action: SongAction) {
        update { it.copy(error = null, notice = null) }
        when (action) {
            SongAction.REMOVE_FROM_PLAYLIST -> {
                if (row.entryId != null && removeEntry(row.entryId)) return
                val id = playlistId ?: return
                val entryId = row.entryId ?: return
                scope.launch { removing { api.removePlaylistEntry(id, entryId) } }
            }
            SongAction.UNLIKE -> {
                if (row.entryId != null && removeEntry(row.entryId)) return
                scope.launch {
                    removing {
                        api.unlike(row.itemId)
                        host?.unliked(row.itemId)
                    }
                }
            }
            else -> scope.launch {
                val names = try {
                    api.playlistsHolding(row.itemId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showError(message(e))
                    return@launch
                }
                pendingConfirm = { removing { api.removeFromLibrary(row.itemId) } }
                update { it.copy(confirm = SongConfirm(removeFromLibraryText(row.title, names), REMOVE)) }
            }
        }
    }

    private suspend fun removing(block: suspend () -> Unit) {
        try {
            block()
            host?.libraryChanged()
            reload()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showError(message(e))
        }
    }

    private fun keys(): List<String> = rows().map { it.key }

    /** What can play here now (online: everything). */
    private fun availability(): Availability = host?.availability ?: Availability.ONLINE

    /** Whether [row] is greyed out: offline and its song isn't on the device (it can't be played or queued). */
    fun greyed(row: LibraryRow): Boolean = availability().greyed(row.itemId)

    /** Shows why an action on the list failed (the error line), until the next action. */
    fun showError(text: String) = update { it.copy(error = text, notice = null) }

    /** Shows what an action on the list did (the notice line, "Added."), until the next one. */
    fun showNotice(text: String) = update { it.copy(notice = text, error = null) }

    private fun update(f: (SongInteractionState) -> SongInteractionState) {
        mutableState.value = f(mutableState.value)
    }

    private fun SongInteractionState.withSelection(): SongInteractionState {
        val n = selection.size
        val bar = selecting || n > 0
        return copy(
            selected = selection.toSet(),
            barText = if (!bar) null else if (selecting) selectedText(n) else selectionText(n),
            canAddSelected = n > 0,
        )
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        const val OPEN_ROOM_FIRST_DOUBLE = "Open a room first: double-click adds the song to the room's queue."
        const val OPEN_ROOM_FIRST_ADD = "Open a room first: Add to Queue adds the songs to the room's queue."
        const val OPEN_ROOM_FIRST_ADD_ALL = "Open a room first: Add All adds the songs to the room's queue."
        const val COPIED = "Copied."
        const val COPY_FAILED = "Couldn't copy the link."

        /** Add All offline when none of the playlist's songs is on the device. */
        const val NOT_ON_DEVICE_ALL = "None of these songs are on this device."
        const val REMOVE = "Remove"
        const val CANCEL = "Cancel"
        const val ADD_TO_QUEUE = "Add to Queue"
        const val SELECT = "Select"
        const val ADD_ALL = "Add All:"
        const val IN_ORDER = "In Order"
        const val SHUFFLED = "Shuffled"
        const val MORE = "More"

        /** "More for <title>" (the ⋯ button's accessibility label). */
        fun moreFor(title: String): String = "More for $title"

        /** "Select <title>" (a row's checkbox label). */
        fun selectLabel(title: String): String = "Select $title"

        /** The question before Remove from library…, naming the playlists it also leaves. */
        fun removeFromLibraryText(title: String, playlists: List<String>): String =
            "Remove \"$title\" from your library?" +
                if (playlists.isNotEmpty()) " It is also removed from " + playlists.joinToString(", ") + "." else ""

        /** Where a list's menus open, before a playlist has loaded. */
        fun placeOf(route: Route): SongPlace = when (route) {
            is Route.Liked -> SongPlace.LIKED
            is Route.Playlist -> if (route.room != null) SongPlace.OTHERS_PLAYLIST else SongPlace.PLAYLIST
            is Route.Search -> SongPlace.SEARCH
            else -> SongPlace.LIBRARY
        }
    }
}
