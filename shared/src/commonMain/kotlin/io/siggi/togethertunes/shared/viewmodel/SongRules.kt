package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.WaitingEntry

// The song interaction rules of the web's `interactions.ts` (ui.md "Interaction rules (all layouts)") and
// the song menu's linked media (`links.ts` `linkMenuEntries`, used by `songmenu.ts`): the click wait before
// a title opens its item page, what double-click adds, Play now's place in the queue, the desktop's
// multi-select (Shift / Ctrl / Cmd-click) and the Select mode's selection (`mobile.ts` `Selection`), and the
// song menu's entries by place and room. The double-click action itself is `doubleClickAction`
// (alone/AloneItems.kt). The playlist rules are PlaylistRules.kt; the queue-entry menu comes with A6.
// Pure logic, ported with the web's test cases (SongRulesTest); the server enforces every rule.

/**
 * How long a click on a song's title waits before it opens the item page (ms): a second click in that time
 * is a double-click, which adds the song instead.
 */
const val OPEN_CLICK_DELAY_MS: Long = 300

/**
 * The notice after a double-click added one song, as the lists word it: "1 song added to <room>.",
 * "1 song suggested to <room>." (owner mode), alone with Play immediately "Playing <title>.".
 */
fun doubleClickText(outcome: QueueOutcome, title: String, roomName: String): String = when (outcome) {
    QueueOutcome.PLAYING -> "Playing $title."
    QueueOutcome.SUGGESTED -> songCount(1) + " suggested to " + roomName + "."
    QueueOutcome.ADDED -> songCount(1) + " added to " + roomName + "."
}

/**
 * "Play immediately" alone: after `queue.add` (the end of the manually added section) the new entry moves
 * before the first manually added entry that was waiting before the add ([queueBefore]: the queue before
 * the add, in play order), then `next` starts it. Null: nothing manual was waiting, no move is needed.
 */
fun playNowBefore(queueBefore: List<WaitingEntry>): String? =
    queueBefore.firstOrNull { it.section != QueueSection.AUTOPLAY }?.entryId

// ---- Multi-select ----

/** The modifier keys of a click (Ctrl, or Cmd on macOS, toggles; both are accepted everywhere). */
data class Mods(val shift: Boolean = false, val ctrl: Boolean = false, val meta: Boolean = false) {
    /** The "toggle" modifier: Ctrl or Cmd. */
    val toggle: Boolean get() = ctrl || meta

    companion object {
        val NONE = Mods()
    }
}

/** The selected rows' keys, in the order they were selected (`mobile.ts` `Selection`). */
class RowSelection {
    private val keys = mutableListOf<String>()

    val size: Int get() = keys.size

    fun has(key: String): Boolean = key in keys

    /** Selects or deselects [key]; returns whether it is selected now. */
    fun toggle(key: String): Boolean {
        if (keys.remove(key)) return false
        keys += key
        return true
    }

    fun clear() = keys.clear()

    /** The selected keys in the list's order ([rows]: every row's key in order). */
    fun inOrder(rows: List<String>): List<String> = rows.filter { it in keys }

    /** The selected keys as a set. */
    fun toSet(): Set<String> = keys.toSet()
}

/**
 * A click on a list row with the desktop's multi-select: Shift-click selects the range from [anchor] (added
 * to the selection with Ctrl/Cmd too), Ctrl/Cmd-click toggles the row, a plain click selects only that row.
 * [rows] are the row keys in list order. Returns the new anchor.
 */
fun clickSelect(sel: RowSelection, rows: List<String>, key: String, mods: Mods, anchor: String?): String {
    if (mods.shift && anchor != null && anchor in rows) {
        val a = rows.indexOf(anchor)
        val b = rows.indexOf(key)
        if (b >= 0) {
            if (!mods.toggle) sel.clear()
            for (i in minOf(a, b)..maxOf(a, b)) {
                val k = rows[i]
                if (!sel.has(k)) sel.toggle(k)
            }
            return anchor
        }
    }
    if (mods.toggle) {
        sel.toggle(key)
        return key
    }
    sel.clear()
    sel.toggle(key)
    return key
}

/** The selection bar's text on the desktop: "1 song selected", "3 songs selected". */
fun selectionText(n: Int): String = if (n == 1) "1 song selected" else "$n songs selected"

/** The Select mode's bar text (touch): "Tap songs to select them", "3 selected". */
fun selectedText(n: Int): String = if (n == 0) "Tap songs to select them" else "$n selected"

// ---- The song menu ----

/** One of the song's own menu actions, with its label. */
enum class SongAction(val label: String) {
    REQUEST("Add to Queue"),
    PLAY_NOW("Play now"),
    QUEUE("Add to Queue"),
    OPEN("Open"),
    COPY_LINK("Copy link"),
    /** The system's share sheet with the item's link (where the platform has one). */
    SHARE("Share…"),
    REMOVE_FROM_PLAYLIST("Remove from playlist"),
    UNLIKE("Remove from Liked Songs"),
    REMOVE_FROM_LIBRARY("Remove from library…"),
    SELECT("Select"),
}

/**
 * Where a song menu opens: one of the lists, or [ITEM], the item page's own ⋯ menu, which has only the adds
 * (the page is already open and has its own Copy link).
 */
enum class SongPlace { LIBRARY, PLAYLIST, LIKED, OTHERS_PLAYLIST, SEARCH, ITEM }

/**
 * A song row's menu (right-click, ⋯, long press): Add to Queue in a room (alone: Play now and Add to Queue),
 * Open, Copy link, removing it from the list it is in where the user may (their own playlist, Liked Songs,
 * their library), and Select.
 */
fun songMenu(room: Boolean, alone: Boolean, place: SongPlace, share: Boolean = false): List<SongAction> = buildList {
    if (room) {
        if (alone) {
            add(SongAction.PLAY_NOW)
            add(SongAction.QUEUE)
        } else {
            add(SongAction.REQUEST)
        }
    }
    if (place == SongPlace.ITEM) return@buildList
    add(SongAction.OPEN)
    add(SongAction.COPY_LINK)
    // The app's addition: Share beside Copy link where the system has a share sheet.
    if (share) add(SongAction.SHARE)
    when (place) {
        SongPlace.PLAYLIST -> add(SongAction.REMOVE_FROM_PLAYLIST)
        SongPlace.LIKED -> add(SongAction.UNLIKE)
        SongPlace.LIBRARY -> add(SongAction.REMOVE_FROM_LIBRARY)
        else -> Unit
    }
    add(SongAction.SELECT)
}

/** One entry of the whole song menu: one of the song's own actions, or one its linked media give. */
sealed class SongMenuEntry {
    abstract val label: String

    /** The song's own [action]. */
    data class Song(val action: SongAction) : SongMenuEntry() {
        override val label: String get() = action.label
    }

    /** A linked video requested in the room instead of the song. */
    data class Request(val itemId: String, override val label: String) : SongMenuEntry()

    /** Alone: a linked video played now. */
    data class PlayNow(val itemId: String, override val label: String) : SongMenuEntry()

    /** Alone: a linked video added to the queue. */
    data class Queue(val itemId: String, override val label: String) : SongMenuEntry()

    /** An external link, opened in the system browser. */
    data class OpenUrl(val url: String, override val label: String) : SongMenuEntry()

    /** Find a music video… (no linked video yet). */
    data object FindVideo : SongMenuEntry() {
        override val label: String get() = if (StoreBuild.enabled) "" else FIND_VIDEO
    }

    companion object {
        const val FIND_VIDEO = LinkTexts.FIND_A_MUSIC_VIDEO
    }
}

/** The link types of [ItemLink.type]. */
object LinkType {
    const val MUSIC_VIDEO = "music_video"
    const val LYRIC_VIDEO = "lyric_video"
    const val EXTERNAL = "external"
}

/** "Music Video", "Lyric Video", "External link". */
fun linkTypeLabel(type: String): String = when (type) {
    LinkType.MUSIC_VIDEO -> "Music Video"
    LinkType.LYRIC_VIDEO -> "Lyric Video"
    else -> "External link"
}

/** Each link's name: its type, numbered from the second one of a type that occurs several times ("Music Video 2"). */
fun linkNames(links: List<ItemLink>): List<String> {
    val total = links.groupingBy { it.type }.eachCount()
    val seen = HashMap<String, Int>()
    return links.map { l ->
        val n = (seen[l.type] ?: 0) + 1
        seen[l.type] = n
        val base = linkTypeLabel(l.type)
        if ((total[l.type] ?: 0) > 1 && n > 1) "$base $n" else base
    }
}

private val HOST = Regex("^[a-z][a-z0-9+.-]*://(?:[^@/?#]*@)?([^/?#:]+)", RegexOption.IGNORE_CASE)

/** The URL's host ("www." dropped), or the URL itself if it can't be read. */
fun hostOf(url: String): String {
    val m = HOST.find(url.trim()) ?: return url
    return m.groupValues[1].lowercase().removePrefix("www.")
}

/** What an external link shows: its label, else its host. */
fun externalText(url: String?, label: String?): String {
    val l = label.orEmpty().trim()
    return l.ifEmpty { hostOf(url.orEmpty()) }
}

/**
 * The song menu's entries from its linked media (`links.ts`): each music or lyric video (in a room "Add Music
 * Video to Queue" as a request; alone "Play Music Video now" and "Add Music Video to Queue"), numbered when
 * there are several of a type; each external link "Open <label or host>". Without a music or lyric video,
 * signed-in users who may import links ([importLinks]: `library.youtube`) get Find a music video….
 */
fun linkMenuEntries(links: List<ItemLink>, alone: Boolean, signedIn: Boolean, importLinks: Boolean): List<SongMenuEntry> {
    val out = mutableListOf<SongMenuEntry>()
    val names = linkNames(links)
    var videos = 0
    links.forEachIndexed { i, l ->
        val name = names[i]
        if (l.type == LinkType.EXTERNAL) {
            l.url?.let { out += SongMenuEntry.OpenUrl(it, "Open " + externalText(it, l.label)) }
            return@forEachIndexed
        }
        val item = l.item ?: return@forEachIndexed
        videos++
        if (alone) {
            out += SongMenuEntry.PlayNow(item.id, "Play $name now")
            out += SongMenuEntry.Queue(item.id, "Add $name to Queue")
        } else {
            out += SongMenuEntry.Request(item.id, "Add $name to Queue")
        }
    }
    if (videos == 0 && signedIn && importLinks && !StoreBuild.enabled) out += SongMenuEntry.FindVideo
    return out
}

/**
 * The whole song menu (`interactions.ts` `songMenuEntries`): the song's own adds ([songMenu]), then its linked
 * media ([linkMenuEntries]), then the rest of the song's own entries. Without a room the video entries are
 * left out (there is nothing to add them to); the external links and Find a music video… stay.
 */
fun songMenuEntries(
    room: Boolean,
    alone: Boolean,
    place: SongPlace,
    signedIn: Boolean,
    importLinks: Boolean,
    links: List<ItemLink>,
    share: Boolean = false,
): List<SongMenuEntry> {
    val own = songMenu(room, alone, place, share).map { SongMenuEntry.Song(it) }
    val adds = own.takeWhile { it.action == SongAction.REQUEST || it.action == SongAction.PLAY_NOW || it.action == SongAction.QUEUE }
    val rest = own.drop(adds.size)
    val linked = linkMenuEntries(links, alone, signedIn, importLinks)
        .filter { room || it is SongMenuEntry.OpenUrl || it is SongMenuEntry.FindVideo }
    return adds + linked + rest
}
