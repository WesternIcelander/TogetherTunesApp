package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AutoplaySelection
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import io.siggi.togethertunes.shared.frame.LocalAutoplay
import io.siggi.togethertunes.shared.library.PlaylistApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// The playlist management of the Library tab (the web's `frame.ts` sidebar with the rules of `interactions.ts`,
// `panels.ts` and `dragdrop.ts`; ui.md "Autoplay from playlists" and "Library rules"): the user's playlists
// (Liked Songs among them) with the autoplay dot of the room open here, + New Playlist, Rename… and Delete…, the
// playlists' order (dragged in the sidebar, `PUT /api/playlists/order`), the autoplay selection (the dot, Ctrl /
// Cmd-click toggles, double-click = only this one, a long press toggles on touch) and the playlists other people
// selected in the room (the tab's bottom section). UI-free: the frame (FrameViewModel) puts it in its
// SidebarState, and every platform draws that and calls the actions here. The server enforces every rule.

/** What the playlist management needs from the frame. */
interface PlaylistHost {
    /** The id of the room open here once its state is known, else null (no dots, no others' playlists). */
    val roomId: String?

    /**
     * Local alone mode's autoplay (no room open here, [roomId] null): the dots pick its playlists on the device
     * instead of the server's selection. Null in a room and without local alone mode.
     */
    val localAutoplay: LocalAutoplay? get() = null

    /** The server can't be reached: New Playlist, Rename, Delete and reordering are refused with "You're offline.". */
    val offline: Boolean get() = false

    /** The signed-in user's id (whose selections are the dots). */
    val myId: String?

    /** The screen shown (the wide layout's). */
    val route: Route

    fun navigate(route: Route)

    /** [route] is gone (a deleted playlist): out of the back stacks; shown, All My Songs instead. */
    fun forget(route: Route)

    /** Loads the playlists (and the Uncategorized count) again; [PlaylistManager.playlists] is set by it. */
    suspend fun reloadLibrary()

    /** The list shown is [route]: it loads again (a renamed playlist's title). */
    fun reloadList(route: Route)

    /** Something shown changed: draw again. */
    fun changed()
}

/** The question a playlist action asks: a name ([input]) or a yes / no ([danger] for Delete), or an alert. */
data class PlaylistDialog(
    val kind: Kind,
    /** The question or the alert's text. */
    val text: String,
    /** The field's starting text (a name question). */
    val value: String = "",
    val okLabel: String,
    /** The playlist it is about (Rename, Delete). */
    val playlistId: String? = null,
) {
    enum class Kind { NEW, RENAME, DELETE, ALERT }

    /** A text field shows. */
    val input: Boolean get() = kind == Kind.NEW || kind == Kind.RENAME

    /** The OK button is the dangerous kind (Delete). */
    val danger: Boolean get() = kind == Kind.DELETE

    /** Cancel shows (not for an alert). */
    val cancel: Boolean get() = kind != Kind.ALERT
}

/** The open playlist menu: the playlist and its actions. */
data class PlaylistMenuState(val id: String, val name: String, val actions: List<PlaylistAction>)

/** Another person's autoplay playlist in the Library tab: its name, whose it is, and its screen (with `?room=`). */
data class OthersAutoplayRow(val id: String, val name: String, val owner: String, val route: Route.Playlist) {
    /** "Lofi · Leif". */
    val label: String get() = "$name · $owner"
}

/**
 * The playlist management for one account. [playlists] is set by the frame's library load ([setPlaylists]);
 * [api] null: the playlists only open (no management, as in tests of the frame alone). Runs on [scope] (the main
 * thread); [nowMs] is a monotonic clock for telling a double-click from two clicks.
 */
class PlaylistManager(
    private val api: PlaylistApi?,
    private val scope: CoroutineScope,
    private val host: PlaylistHost,
    private val nowMs: () -> Double = MonotonicClock::nowMs,
) {
    /** The user's playlists, Liked Songs first, as the server ordered them. */
    var playlists: List<Playlist> = emptyList()
        private set

    private var selections: List<AutoplaySelection> = emptyList()
    private var selectionsRoom: String? = null
    private var menu: PlaylistMenuState? = null
    private var dialog: PlaylistDialog? = null
    private var error: String? = null
    private var lastClickId: String? = null
    private var lastClickAt = Double.NEGATIVE_INFINITY

    /** Whether the playlists can be managed (created, renamed, deleted, reordered). */
    val manages: Boolean get() = api != null

    /** The playlists the frame loaded. */
    fun setPlaylists(list: List<Playlist>) {
        playlists = list
    }

    // ---- What the sidebar shows ----

    /** Liked Songs' row (in the Library entries' place), once it exists. */
    fun likesRow(route: Route): SidebarPlaylist? = playlists.firstOrNull { it.builtin == PlaylistBuiltin.LIKES }?.let { row(it, route) }

    /** The user's own playlists in their order (Liked Songs isn't one of them). */
    fun ownRows(route: Route): List<SidebarPlaylist> = playlists.filter { it.builtin == null }.map { row(it, route) }

    /** Other people's playlists selected for autoplay in the room open here. */
    fun othersRows(): List<OthersAutoplayRow> {
        val room = host.roomId ?: return emptyList()
        return othersAutoplay(selections, host.myId).map { OthersAutoplayRow(it.id, it.name, it.owner, Route.Playlist(it.id, room)) }
    }

    val openMenu: PlaylistMenuState? get() = menu
    val openDialog: PlaylistDialog? get() = dialog

    /** Why the last playlist action failed, until the next one. */
    val lastError: String? get() = error

    private fun row(p: Playlist, route: Route): SidebarPlaylist {
        val likes = p.builtin == PlaylistBuiltin.LIKES
        val r = routeOf(p)
        val mine = mine()
        return SidebarPlaylist(
            id = p.id,
            name = if (likes) LIKED_SONGS else p.name,
            route = r,
            selected = route == r,
            builtin = likes,
            autoplay = mine?.let { p.id in it },
            draggable = api != null && !likes,
        )
    }

    // ---- The autoplay selections ----

    /** Local alone mode's autoplay while no room is open here. */
    private val local: LocalAutoplay? get() = if (host.roomId == null) host.localAutoplay else null

    /** The dots can be used: a room is open here, or local alone mode plays. */
    private val dotsShown: Boolean get() = host.roomId != null || local != null

    /** The user's playlists picked for autoplay where the dots are (the room's or local), null without dots. */
    private fun mine(): Set<String>? = when {
        host.roomId != null -> mySelectedPlaylists(selections, host.myId)
        else -> local?.playlists?.value
    }

    /**
     * Loads the room's selections (for the dots and the others' playlists): with [force] always (after the
     * library loaded), else only when the room open here changed. No room: none.
     */
    suspend fun loadSelections(force: Boolean) {
        val id = host.roomId
        if (!force && id == selectionsRoom) return
        selectionsRoom = id
        if (id == null || api == null) {
            selections = emptyList()
            host.changed()
            return
        }
        selections = try {
            api.autoplay(id).selections
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        if (host.roomId == id) host.changed()
    }

    /** The room open here changed (or its state arrived): its selections load. */
    fun roomChanged() {
        if (host.roomId == selectionsRoom) return
        scope.launch { loadSelections(false) }
    }

    /**
     * A click on playlist [id] (the web's `playlistClick`): opens it, or with a room open toggles it for autoplay
     * with Ctrl / Cmd; a second plain click on it within [DOUBLE_CLICK_MS] makes it the only one.
     */
    fun click(id: String, mods: Mods = Mods.NONE) {
        val p = playlists.firstOrNull { it.id == id } ?: return
        val roomOpen = dotsShown
        if (playlistClick(mods, roomOpen) == PlaylistClick.TOGGLE) {
            lastClickId = null
            toggle(id)
            return
        }
        val now = nowMs()
        if (roomOpen && lastClickId == id && now - lastClickAt <= DOUBLE_CLICK_MS) {
            lastClickId = null
            autoplay(id, Autoplay.ONLY)
            return
        }
        lastClickId = id
        lastClickAt = now
        error = null
        host.navigate(routeOf(p))
    }

    /** A double-click the platform told apart itself: the only one for autoplay (with a room). */
    fun doubleClick(id: String) {
        if (!dotsShown) return
        lastClickId = null
        autoplay(id, Autoplay.ONLY)
    }

    /** The dot in front of a playlist: toggles it for autoplay in the room open here. */
    fun toggle(id: String) {
        val on = id in mine().orEmpty()
        autoplay(id, if (on) Autoplay.OFF else Autoplay.ON)
    }

    /** A long press on touch: toggles it for autoplay with a room open, else opens its menu. */
    fun longPress(id: String) {
        if (dotsShown) toggle(id) else openMenu(id)
    }

    // ---- The menu ----

    /**
     * Playlist [id]'s menu as it is now, without opening it: for native menus the platform builds when they show
     * (SwiftUI's `contextMenu` and `Menu`), answered by [chooseFor]. Null: no such playlist.
     */
    fun menuFor(id: String): PlaylistMenuState? {
        val p = playlists.firstOrNull { it.id == id } ?: return null
        val likes = p.builtin == PlaylistBuiltin.LIKES
        val roomOpen = (host.roomId != null && api != null) || local != null
        val selected = id in mine().orEmpty()
        val actions = playlistMenu(roomOpen, selected, builtin = likes || api == null)
        return PlaylistMenuState(id, if (likes) LIKED_SONGS else p.name, actions)
    }

    /** Opens playlist [id]'s menu (right-click, ⋯, a long press without a room). */
    fun openMenu(id: String) {
        menu = menuFor(id) ?: return
        host.changed()
    }

    fun closeMenu() {
        if (menu == null) return
        menu = null
        host.changed()
    }

    /** A menu action chosen. */
    fun choose(action: PlaylistAction) {
        val m = menu ?: return
        menu = null
        chooseFor(m.id, action)
    }

    /**
     * [action] chosen from playlist [id]'s native menu ([menuFor]); only an action that menu has now (the room may
     * have changed since it was built).
     */
    fun chooseFor(id: String, action: PlaylistAction) {
        if (menuFor(id)?.actions?.contains(action) != true) {
            host.changed()
            return
        }
        when (action) {
            PlaylistAction.USE -> autoplay(id, Autoplay.ON)
            PlaylistAction.STOP_USING -> autoplay(id, Autoplay.OFF)
            PlaylistAction.ONLY -> autoplay(id, Autoplay.ONLY)
            PlaylistAction.OPEN -> playlists.firstOrNull { it.id == id }?.let { host.navigate(routeOf(it)) }
            PlaylistAction.RENAME -> rename(id)
            PlaylistAction.DELETE -> delete(id)
        }
        host.changed()
    }

    // ---- New, Rename, Delete ----

    /** + New Playlist: asks for the name. */
    fun newPlaylist() {
        if (api == null || refusedOffline()) return
        dialog = PlaylistDialog(PlaylistDialog.Kind.NEW, NEW_PLAYLIST_QUESTION, okLabel = CREATE)
        host.changed()
    }

    /** Rename…: asks for the new name. */
    fun rename(id: String) {
        val p = playlists.firstOrNull { it.id == id && it.builtin == null } ?: return
        if (api == null || refusedOffline()) return
        dialog = PlaylistDialog(PlaylistDialog.Kind.RENAME, RENAME_QUESTION, value = p.name, okLabel = RENAME, playlistId = id)
        host.changed()
    }

    /** Delete…: asks first. */
    fun delete(id: String) {
        val p = playlists.firstOrNull { it.id == id && it.builtin == null } ?: return
        if (api == null || refusedOffline()) return
        dialog = PlaylistDialog(PlaylistDialog.Kind.DELETE, deleteQuestion(p.name), okLabel = DELETE, playlistId = id)
        host.changed()
    }

    /** The question answered: OK with the field's [text] (a name question), or OK (Delete, an alert). */
    fun submitDialog(text: String? = null) {
        val d = dialog ?: return
        val a = api
        dialog = null
        host.changed()
        if (a == null) return
        when (d.kind) {
            PlaylistDialog.Kind.NEW -> {
                val name = playlistNameInput(text) ?: return
                scope.launch {
                    try {
                        val p = a.create(name)
                        error = null
                        host.reloadLibrary()
                        host.navigate(Route.Playlist(p.id))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        dialog = PlaylistDialog(PlaylistDialog.Kind.ALERT, message(e), okLabel = OK)
                        host.changed()
                    }
                }
            }
            PlaylistDialog.Kind.RENAME -> {
                val id = d.playlistId ?: return
                val name = playlistNameInput(text, d.value) ?: return
                attempt {
                    a.rename(id, name)
                    host.reloadLibrary()
                    val r = Route.Playlist(id)
                    if (host.route == r) host.reloadList(r)
                }
            }
            PlaylistDialog.Kind.DELETE -> {
                val id = d.playlistId ?: return
                attempt {
                    a.delete(id)
                    host.reloadLibrary()
                    host.forget(Route.Playlist(id))
                }
            }
            PlaylistDialog.Kind.ALERT -> Unit
        }
    }

    /** While offline: says "You're offline." (an alert) and is true. */
    private fun refusedOffline(): Boolean {
        if (!host.offline) return false
        dialog = PlaylistDialog(PlaylistDialog.Kind.ALERT, io.siggi.togethertunes.shared.frame.OFFLINE_ACTION, okLabel = OK)
        host.changed()
        return true
    }

    /** The question cancelled (or the alert closed). */
    fun cancelDialog() {
        if (dialog == null) return
        dialog = null
        host.changed()
    }

    // ---- The order ----

    /** The ids of the playlists that drag in the sidebar, in their order (not Liked Songs). */
    val order: List<String> get() = playlists.filter { it.builtin == null }.map { it.id }

    /**
     * Playlist [id] dropped before [before] (null: at the end) in the sidebar: shown there at once, saved with
     * `PUT /api/playlists/order`, and loaded again (a refusal shows and the server's order comes back).
     */
    fun move(id: String, before: String?) {
        val a = api ?: return
        if (host.offline) {
            error = io.siggi.togethertunes.shared.frame.OFFLINE_ACTION
            host.changed()
            return
        }
        val current = order
        if (id !in current || moveIsNoop(current, listOf(id), before)) return
        val (ids, beforeId) = playlistOrderBody(id, before)
        val next = applyMove(current, ids, beforeId)
        val byId = playlists.associateBy { it.id }
        playlists = playlists.filter { it.builtin != null } + next.mapNotNull { byId[it] }
        error = null
        host.changed()
        scope.launch {
            try {
                a.order(ids, beforeId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = message(e)
            }
            host.reloadLibrary()
            host.changed()
        }
    }

    // ---- Internals ----

    private enum class Autoplay { ON, OFF, ONLY }

    /** The autoplay selection of one of the user's playlists in the room open here: on, off, or the only one. */
    private fun autoplay(id: String, how: Autoplay) {
        val l = local
        if (l != null) {
            // Local alone mode: on the device (the frame loads the picked playlists' songs).
            val now = l.playlists.value
            l.setPlaylists(
                when (how) {
                    Autoplay.ONLY -> setOf(id)
                    Autoplay.ON -> now + id
                    Autoplay.OFF -> now - id
                },
            )
            error = null
            host.changed()
            return
        }
        val a = api ?: return
        val room = host.roomId ?: return
        scope.launch {
            try {
                val r = when (how) {
                    Autoplay.ONLY -> a.setOnlyAutoplay(room, listOf(id))
                    Autoplay.ON -> a.setAutoplay(room, id, on = true)
                    Autoplay.OFF -> a.setAutoplay(room, id, on = false)
                }
                if (host.roomId == room) {
                    selections = r.selections
                    selectionsRoom = room
                }
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = message(e)
            }
            host.changed()
        }
    }

    private fun attempt(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = message(e)
            }
            host.changed()
        }
    }

    private fun routeOf(p: Playlist): Route = if (p.builtin == PlaylistBuiltin.LIKES) Route.Liked else Route.Playlist(p.id)

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** How close two clicks on a playlist are to be a double-click (ms), as the song rows' wait. */
        const val DOUBLE_CLICK_MS = OPEN_CLICK_DELAY_MS.toDouble()

        const val LIKED_SONGS = "Liked Songs"
        const val NEW_PLAYLIST = "+ New Playlist"
        const val NEW_PLAYLIST_QUESTION = "Name of the new playlist"
        const val CREATE = "Create"
        const val RENAME_QUESTION = "Rename the playlist"
        const val RENAME = "Rename"
        const val DELETE = "Delete"
        const val OK = "OK"
        const val CANCEL = "Cancel"
        const val OTHERS_HEADING = "Autoplay from others"
        const val USE_FOR_AUTOPLAY = "Use for autoplay"
        const val STOP_USING_FOR_AUTOPLAY = "Stop using for autoplay"
        const val SELECTED_HINT = "Selected for autoplay in this room. "
        const val CLICK_HINT = "Double-click: the only one for autoplay; Ctrl/Cmd-click: toggle for autoplay"

        fun deleteQuestion(name: String): String = "Delete the playlist \"$name\"? The songs stay in your library."

        /** The dot's accessibility label. */
        fun dotLabel(name: String, on: Boolean): String = (if (on) "Stop using " else "Use ") + name + " for autoplay"

        /** The dot's tooltip. */
        fun dotHint(on: Boolean): String = if (on) STOP_USING_FOR_AUTOPLAY else USE_FOR_AUTOPLAY

        /** The row's tooltip with a room open (null without one). */
        fun rowHint(autoplay: Boolean?): String? = autoplay?.let { (if (it) SELECTED_HINT else "") + CLICK_HINT }

        /** The ⋯ button's label. */
        fun moreFor(name: String): String = "More for $name"
    }
}
