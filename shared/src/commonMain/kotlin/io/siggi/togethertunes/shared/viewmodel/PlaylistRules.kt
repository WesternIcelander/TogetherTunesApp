package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.AutoplaySelection

// The playlist rules of the web's `interactions.ts` (the sidebar's clicks and the playlist menu), `panels.ts`
// (the autoplay dots and the others' autoplay playlists) and the reordering parts of `dragdrop.ts` (where a
// drop lands, what a drag carries, moves that change nothing, the order call). ui.md "Autoplay from playlists"
// and "Library rules". Pure logic, ported with the web's test cases (PlaylistRulesTest); the server enforces
// every rule.

/** What a click on a playlist in the sidebar does. */
enum class PlaylistClick { OPEN, TOGGLE }

/**
 * A click on a playlist in the sidebar (with a room open): a plain click opens it, Ctrl-click (Cmd-click)
 * toggles it for autoplay; a double-click makes it the only one. Without a room every click opens it.
 */
fun playlistClick(mods: Mods, roomOpen: Boolean): PlaylistClick =
    if (roomOpen && mods.toggle) PlaylistClick.TOGGLE else PlaylistClick.OPEN

/** The playlist menu's actions (the web's `PlaylistAction`), with their labels. */
enum class PlaylistAction(val label: String) {
    USE("Use for autoplay"),
    STOP_USING("Stop using for autoplay"),
    ONLY("Use only this one for autoplay"),
    OPEN("Open"),
    RENAME("Rename…"),
    DELETE("Delete…"),
}

/**
 * The playlist's menu (right-click, ⋯, long press without a room): the autoplay choices while a room is open,
 * Open, and Rename / Delete for the user's own playlists (never for Liked Songs, [builtin]).
 */
fun playlistMenu(roomOpen: Boolean, selected: Boolean, builtin: Boolean): List<PlaylistAction> = buildList {
    if (roomOpen) {
        add(if (selected) PlaylistAction.STOP_USING else PlaylistAction.USE)
        add(PlaylistAction.ONLY)
    }
    add(PlaylistAction.OPEN)
    if (!builtin) {
        add(PlaylistAction.RENAME)
        add(PlaylistAction.DELETE)
    }
}

/** A playlist name typed in the Rename / New Playlist question: trimmed, or null when blank or unchanged ([old]). */
fun playlistNameInput(input: String?, old: String? = null): String? {
    if (input == null) return null
    val name = input.trim()
    if (name.isEmpty() || name == old) return null
    return name
}

/** Another person's playlist selected for autoplay in the room (the Library tab's bottom section). */
data class OthersAutoplay(val owner: String, val ownerId: String, val id: String, val name: String)

/**
 * The playlists other people selected for autoplay in the current room, each with whose it is (the caller's
 * own selections show as dots on their playlists).
 */
fun othersAutoplay(selections: List<AutoplaySelection>, myUserId: String?): List<OthersAutoplay> =
    selections.filterNot { it.user.kind == ActorKind.USER && it.user.id == myUserId }
        .flatMap { sel -> sel.playlists.map { OthersAutoplay(sel.user.name, sel.user.id, it.id, it.name) } }

/** The ids of the caller's own playlists selected for autoplay in the current room. */
fun mySelectedPlaylists(selections: List<AutoplaySelection>, myUserId: String?): Set<String> =
    selections.filter { it.user.kind == ActorKind.USER && it.user.id == myUserId }
        .flatMap { sel -> sel.playlists.map { it.id } }.toSet()

// ---- Reordering by dragging ----

/**
 * Where a drop over the row [over] lands in [keys]: before it, or (on its lower half, [lowerHalf]) before the
 * next one; null: at the end (also over no row, or an unknown one).
 */
fun dropBefore(keys: List<String>, over: String?, lowerHalf: Boolean): String? {
    if (over == null) return null
    val i = keys.indexOf(over)
    if (i < 0) return null
    if (!lowerHalf) return over
    return keys.getOrNull(i + 1)
}

/** The rows a drag starting on [key] carries: every selected row (in list order) when [key] is one of them, else [key]. */
fun draggedKeys(selected: (String) -> Boolean, rows: List<String>, key: String): List<String> {
    if (!selected(key)) return listOf(key)
    val out = rows.filter(selected)
    return out.ifEmpty { listOf(key) }
}

/** Whether a move is a no-op: [moved] already sit, in that order, right before [before] (null: at the end) in [order]. */
fun moveIsNoop(order: List<String>, moved: List<String>, before: String?): Boolean {
    if (moved.isEmpty()) return true
    val first = order.indexOf(moved[0])
    if (first < 0) return false
    for (i in moved.indices) if (order.getOrNull(first + i) != moved[i]) return false
    val next = order.getOrNull(first + moved.size)
    return if (before == null) next == null else next == before || before in moved
}

/**
 * `PUT /api/playlists/order` for dropping [moved] before [before] (null: to the end): the ids moved and the
 * one they go before.
 */
fun playlistOrderBody(moved: String, before: String?): Pair<List<String>, String?> =
    listOf(moved) to (if (before == moved) null else before)

/**
 * [order] after moving [moved] (in that order) before [before] (null: to the end), as the server does it
 * (`…/entries/move`, `PUT /api/playlists/order`): before one of the moved ones means before the next one that
 * isn't moved. Ids of [moved] that aren't in [order] are left out. Shown at once, until the server's answer.
 */
fun applyMove(order: List<String>, moved: List<String>, before: String?): List<String> {
    val set = moved.toSet()
    val movedHere = moved.filter { it in order }.distinct()
    var target = before
    if (target != null && target in set) {
        val i = order.indexOf(target)
        target = if (i < 0) null else order.drop(i + 1).firstOrNull { it !in set }
    }
    val rest = order.filter { it !in set }
    val at = target?.let { rest.indexOf(it) }?.takeIf { it >= 0 } ?: rest.size
    return rest.take(at) + movedHere + rest.drop(at)
}
