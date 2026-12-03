package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.RoomState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// The drag-and-drop rules (port of the web's `dragdrop.ts`; ui.md "Library rules", "Drag and drop" and "Reordering
// by dragging"): what a drag carries, what a drop target accepts, where in a list a drop lands, and what the drop does
// (move playlist entries, add items to a playlist, reorder the user's playlists, move queue entries between positions
// and sections, add items to the queue, upload files, open Add from link for a link). The reordering parts
// (`dropBefore`, `draggedKeys`, `moveIsNoop`, `playlistOrderBody`) are in PlaylistRules.kt, `canMoveQueue` /
// `queueMoveRefusal` in QueueRules.kt, the file rules in UploadRules.kt. Pure logic, no UI; the server enforces every
// rule (queue.move's control mode and rights, playlist ownership).

/** The data type of a drag that starts in the app (also put on a system drag as JSON). */
const val DRAG_TYPE = "application/x-togethertunes"

/** Where a dragged song comes from (`DragSource`). */
enum class DragSource(val wire: String) {
    LIBRARY("library"),
    PLAYLIST("playlist"),
    LIKED("liked"),
    OTHERS_PLAYLIST("othersPlaylist"),
    SEARCH("search"),
    QUEUE("queue"),
    RECENTS("recents"),
    ;

    companion object {
        fun of(wire: String): DragSource? = entries.firstOrNull { it.wire == wire }
    }
}

/** What a drag carries (`DragPayload`). */
sealed class DragPayload {
    /**
     * Songs (one or several: multi-select drags all selected rows, in list order). [playlistId] is the playlist they
     * are entries of (an own playlist, Liked Songs), with [entryIds] in the same order; queue rows carry their queue
     * entry ids (source [DragSource.QUEUE]; none for Now Playing and suggestions, which only drag out).
     */
    data class Items(
        val source: DragSource,
        val itemIds: List<String>,
        val playlistId: String? = null,
        val entryIds: List<String>? = null,
    ) : DragPayload()

    /** One of the user's playlists dragged in the sidebar (to reorder them). */
    data class Playlist(val playlistId: String) : DragPayload()
}

private val json = Json { encodeDefaults = false }

/** The payload as a drag's data (`encodePayload`). */
fun encodePayload(p: DragPayload): String = json.encodeToString(
    JsonObject.serializer(),
    when (p) {
        is DragPayload.Playlist -> buildJsonObject {
            put("kind", "playlist")
            put("playlistId", p.playlistId)
        }
        is DragPayload.Items -> buildJsonObject {
            put("kind", "items")
            put("source", p.source.wire)
            put("itemIds", JsonArray(p.itemIds.map { JsonPrimitive(it) }))
            p.playlistId?.let { put("playlistId", it) }
            p.entryIds?.let { put("entryIds", JsonArray(it.map { id -> JsonPrimitive(id) })) }
        }
    },
)

private fun strings(v: JsonElement?): List<String>? {
    val a = v as? JsonArray ?: return null
    if (a.isEmpty()) return null
    return a.map { e ->
        val p = e as? JsonPrimitive ?: return null
        if (!p.isString || p.content.isEmpty()) return null
        p.content
    }
}

private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** A drag's data read back; null when it isn't one of ours (or is malformed) (`decodePayload`). */
fun decodePayload(s: String?): DragPayload? {
    if (s.isNullOrEmpty()) return null
    val o = try {
        json.parseToJsonElement(s) as? JsonObject
    } catch (_: Exception) {
        null
    } ?: return null
    if (o.text("kind") == "playlist") {
        val id = o.text("playlistId")
        return if (!id.isNullOrEmpty()) DragPayload.Playlist(id) else null
    }
    if (o.text("kind") != "items") return null
    val source = o.text("source")?.let { DragSource.of(it) } ?: return null
    val itemIds = strings(o["itemIds"]) ?: return null
    var entryIds: List<String>? = null
    if (o["entryIds"] != null) {
        entryIds = strings(o["entryIds"])
        if (entryIds == null || entryIds.size != itemIds.size) return null
    }
    val playlistId = o.text("playlistId")?.takeIf { it.isNotEmpty() }
    return DragPayload.Items(source, itemIds, playlistId, entryIds)
}

/** What is being dragged over a target, from the drag's data types (all that is readable before the drop). */
enum class DropContent { INTERNAL, FILES, LINK, NONE }

/**
 * The drag's content from its data types (`dropContent`): ours first, then files, then links. The web's types are
 * [DRAG_TYPE], "Files", "text/uri-list" and "text/plain"; the platforms name theirs the same way.
 */
fun dropContent(types: List<String>): DropContent = when {
    DRAG_TYPE in types -> DropContent.INTERNAL
    "Files" in types -> DropContent.FILES
    "text/uri-list" in types || "text/plain" in types -> DropContent.LINK
    else -> DropContent.NONE
}

private val LINK = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)

/** The first http(s) link of a dropped `text/uri-list` (comments start with #) or plain text (`linkFromDrop`). */
fun linkFromDrop(uriList: String, text: String): String? {
    for (raw in (uriList + "\n" + text).split(Regex("\\r?\\n"))) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        if (LINK.matches(line)) return line
    }
    return null
}

// ---- Playlists as drop targets ----

/**
 * A playlist as a drop target: its id, and whether the drop is on its open view's rows (a position) rather than on its
 * name in the sidebar. [ordered] false: the open view is sorted by another column than # ascending (`canReorder`), so
 * its own rows don't move within it.
 */
data class PlaylistTarget(val playlistId: String, val inView: Boolean, val ordered: Boolean = true)

/** What a drop on a playlist does. */
sealed class PlaylistDrop {
    data class Move(val entryIds: List<String>) : PlaylistDrop()
    data class Add(val itemIds: List<String>) : PlaylistDrop()
    data object None : PlaylistDrop()
}

/**
 * What dropping songs on one of the user's playlists does (`playlistDrop`): entries of the same playlist dropped on
 * its open view move there (`POST …/entries/move`); songs from anywhere else (another playlist, the queue, Recents,
 * search results, the library) are added (`POST …/entries`, each, in order). The same playlist's entries dropped on
 * its name in the sidebar change nothing, and neither do they on its view while it is sorted otherwise.
 */
fun playlistDrop(t: PlaylistTarget, p: DragPayload?): PlaylistDrop {
    if (p !is DragPayload.Items) return PlaylistDrop.None
    val same = p.playlistId == t.playlistId && p.entryIds != null && p.source != DragSource.QUEUE
    if (same) return if (t.inView && t.ordered) PlaylistDrop.Move(p.entryIds!!) else PlaylistDrop.None
    return PlaylistDrop.Add(p.itemIds)
}

// ---- The queue ----

/** What a drop on a queue section does. */
sealed class QueueDrop {
    data class Move(val message: JsonObject) : QueueDrop()
    data class Add(val itemIds: List<String>) : QueueDrop()
    data class Refused(val reason: String) : QueueDrop()
    data object None : QueueDrop()
}

/**
 * What dropping on a queue section (`manual` = Requests, `autoplay` = From Playlist) at [before] (an entry id of that
 * section, null: its end) does (`queueDrop`): queue entries move (`queue.move`, which may change their section; only
 * with the rights, [canMoveQueue]); songs from elsewhere are requested (`queue.add`, each, in order; the server's
 * request rules apply).
 */
fun queueDrop(s: RoomState, p: DragPayload?, section: String, before: String?): QueueDrop {
    if (p !is DragPayload.Items) return QueueDrop.None
    if (p.source == DragSource.QUEUE) {
        // Now Playing and suggestions drag out only (to playlists).
        val ids = p.entryIds ?: return QueueDrop.None
        if (!canMoveQueue(s)) return QueueDrop.Refused(queueMoveRefusal(s))
        return QueueDrop.Move(queueMoveMessage(ids, before, section))
    }
    return QueueDrop.Add(p.itemIds)
}

/** Whether a drag over a queue section shows a position marker (a move it may make there) (`queueShowsPosition`). */
fun queueShowsPosition(s: RoomState, p: DragPayload?): Boolean =
    p is DragPayload.Items && p.source == DragSource.QUEUE && canMoveQueue(s)

/**
 * What a link or files dragged in from outside do on the queue (`queueExternalDrop`): a link is requested
 * (`queue.add {youtubeUrl}`, needs `you.canYoutube`), files are uploaded as requests in the room and then requested
 * (`queue.add {uploadId}`, needs `you.canUpload`). Only for people the room knows and who aren't banned or timed out.
 * [DropContent.NONE]: the queue isn't a drop target for it. The server checks everything again.
 */
fun queueExternalDrop(s: RoomState, content: DropContent): DropContent {
    val you = s.room.you
    if (!you.identified || you.restriction != null) return DropContent.NONE
    return when (content) {
        DropContent.LINK -> if (you.canYoutube && !StoreBuild.enabled) DropContent.LINK else DropContent.NONE
        DropContent.FILES -> if (you.canUpload) DropContent.FILES else DropContent.NONE
        else -> DropContent.NONE
    }
}

// ---- The library views as drop targets ----

/**
 * Whether a library view takes a drag (`libraryAccepts`): files and links from outside (links not in a store build: they
 * open Add from link), nothing from inside the app.
 */
fun libraryAccepts(content: DropContent): Boolean = content == DropContent.FILES || (content == DropContent.LINK && !StoreBuild.enabled)

/**
 * What Add from link (opened by a link dropped on [t]) presets (`libraryLinkPreset`): All My Songs nothing (the server
 * asks for an uncategorized video's type as usual); Movies and Videos their type; Uncategorized Items "leave
 * uncategorized"; Shows the show fields. The dialog names the view.
 */
fun libraryLinkPreset(t: LibraryTarget, url: String = ""): AddLinkOptions = when (t) {
    LibraryTarget.SONGS -> AddLinkOptions(url = url, targetName = t.title)
    LibraryTarget.MOVIES -> AddLinkOptions(url = url, targetName = t.title, mediaType = MediaType.MOVIE)
    LibraryTarget.VIDEOS -> AddLinkOptions(url = url, targetName = t.title, mediaType = MediaType.VIDEO)
    LibraryTarget.UNCATEGORIZED -> AddLinkOptions(url = url, targetName = t.title, mediaType = MediaType.UNCATEGORIZED)
    LibraryTarget.SHOWS -> AddLinkOptions(url = url, targetName = t.title, showFields = true)
}

/** "1 song", "3 songs" dragged (the drag's label beside the pointer): the title for one, else the count. */
fun dragLabel(titles: List<String>): String = if (titles.size == 1) titles[0] else songCount(titles.size)
