package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NeedsClassificationException
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.upload.UploadSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// What the drop targets of the frame take and what a drop on them does (the web's drop zones in `frame.ts` and
// `libview.ts`, on the rules of `dragdrop.ts` in DragRules.kt; ui.md "Library rules"). The platforms say where a drag
// is (a [DropTarget]), what it carries ([DropContent], our [DragPayload]) and hand over the drop ([Dropped], and the
// row it goes before); everything else is here. UI-free.

/** A place a drag can be dropped on. */
sealed class DropTarget {
    /** One of the user's playlists (or Liked Songs) in the sidebar: songs are added at its end, files and links go into it. */
    data class SidebarPlaylist(val id: String, val name: String) : DropTarget()

    /** The sidebar's own playlists as a list: a playlist dragged among them moves (`PUT /api/playlists/order`). */
    data object SidebarPlaylists : DropTarget()

    /** A library view's sidebar entry (All My Songs, Movies, Shows, Videos, Uncategorized Items): files and links. */
    data class SidebarLibrary(val target: LibraryTarget) : DropTarget()

    /** The list shown in the middle ([route]): an own playlist at a position, or a library view (files and links). */
    data class List(val route: Route) : DropTarget()

    /** A section of the queue of the room open here (`manual` = Requests, `autoplay` = From Playlist). */
    data class Queue(val section: String) : DropTarget()
}

/** What is dropped. */
sealed class Dropped {
    /** A drag that started in the app; [titles] name its songs (the classify question). */
    data class Internal(val payload: DragPayload, val titles: kotlin.collections.List<String> = emptyList()) : Dropped()

    /** Files from outside (the platform's file manager). */
    data class Files(val files: kotlin.collections.List<UploadSource>) : Dropped()

    /** A link from outside (null: the text dropped wasn't one). */
    data class Link(val url: String?) : Dropped()

    val content: DropContent
        get() = when (this) {
            is Internal -> DropContent.INTERNAL
            is Files -> DropContent.FILES
            is Link -> DropContent.LINK
        }
}

/** What the drops need from the frame. */
interface DragDropHost {
    /** The state of the room open here (null: none, or not yet). */
    val roomState: RoomState?

    /** The account may upload files (`library.upload`) and import links. */
    val canUpload: Boolean
    val canImportLinks: Boolean

    /** The list view model of [route] while it is the list shown. */
    fun list(route: Route): LibraryListViewModel?

    /** Uploads [files] to a playlist or a library view (the uploads box shows them). */
    fun upload(target: UploadTarget, files: kotlin.collections.List<UploadSource>)

    /** Uploads [files] as requests in the room open here, each requested once uploaded. */
    fun uploadRequests(files: kotlin.collections.List<UploadSource>)

    /** Opens Add from link. */
    fun addFromLink(options: AddLinkOptions)

    /** Moves the user's playlist [id] before [before] (null: the end). */
    fun movePlaylist(id: String, before: String?)

    /** Moves queue entries (`queue.move`; refused with the reason without the rights). */
    fun moveQueue(entryIds: kotlin.collections.List<String>, before: String?, section: String)

    /** Sends a room action of the room open here and returns its `ack` (throws the refusal). */
    suspend fun request(msg: JsonObject): JsonObject

    /** `POST /api/playlists/{id}/entries {itemId, beforeEntryId?, mediaType?, show?}`. */
    suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?)

    /**
     * `POST /api/playlists/{id}/entries {itemIds, beforeEntryId?}`: several songs in one change (checked up front).
     * [UnsupportedOperationException]: not offered, the songs go one at a time.
     */
    suspend fun addItemsToPlaylist(playlistId: String, itemIds: kotlin.collections.List<String>, beforeEntryId: String?): Unit =
        throw UnsupportedOperationException("itemIds")

    /** The server's classify question for an item going into a playlist: the chosen type, or null (Cancel). */
    suspend fun askClassify(title: String?, suggested: ClassificationSuggestion?): MediaTypeChoice?

    /** Songs went into the playlist [id]: the sidebar's counts follow, the list shown loads again where it shows it. */
    fun playlistChanged(id: String)

    /** What a drop did, on the list shown ("2 songs added to Focus.") or its error. */
    fun report(text: String, error: Boolean)

    /** The frame's error line (the queue's refusals), null: clears it. */
    fun showError(text: String?)
}

/**
 * The frame's drop targets ([accepts], [positioned]) and drops ([drop]) for one account, on [host]. Runs on [scope]
 * (the main thread).
 */
class DragDrop(private val host: DragDropHost, private val scope: CoroutineScope) {
    /**
     * Whether [target] takes a drag of [content] ([payload]: ours, for drags that started in the app). Refused drags
     * aren't taken (the platform shows no drop there; an outer target may take it).
     */
    fun accepts(target: DropTarget, content: DropContent, payload: DragPayload?): Boolean = when (target) {
        is DropTarget.SidebarPlaylist -> when (content) {
            DropContent.FILES -> host.canUpload
            DropContent.LINK -> host.canImportLinks
            DropContent.INTERNAL -> playlistDrop(PlaylistTarget(target.id, inView = false), payload) !is PlaylistDrop.None
            DropContent.NONE -> false
        }
        DropTarget.SidebarPlaylists -> content == DropContent.INTERNAL && payload is DragPayload.Playlist
        is DropTarget.SidebarLibrary -> libraryTakes(content)
        is DropTarget.List -> when (val t = host.list(target.route)?.dropTarget()) {
            null -> false
            is ListDropTarget.Library -> libraryTakes(content)
            is ListDropTarget.Playlist -> when (content) {
                DropContent.FILES -> host.canUpload
                DropContent.LINK -> host.canImportLinks
                DropContent.INTERNAL -> playlistDrop(PlaylistTarget(t.id, inView = true, ordered = t.ordered), payload) !is PlaylistDrop.None
                DropContent.NONE -> false
            }
        }
        is DropTarget.Queue -> {
            val s = host.roomState
            when {
                s == null -> false
                content == DropContent.INTERNAL -> when (queueDrop(s, payload, target.section, null)) {
                    is QueueDrop.Move, is QueueDrop.Add -> true
                    else -> false
                }
                content == DropContent.NONE -> false
                // Local alone mode is no server room: it takes neither links nor uploads (its queue is on the device).
                s.room.alone -> false
                content == DropContent.FILES && !host.canUpload -> false
                else -> queueExternalDrop(s, content) == content
            }
        }
    }

    /** Whether a drag over [target] shows where in its rows it lands (a line before a row); else the whole target is marked. */
    fun positioned(target: DropTarget, content: DropContent, payload: DragPayload?): Boolean = when (target) {
        DropTarget.SidebarPlaylists -> true
        is DropTarget.List -> (host.list(target.route)?.dropTarget() as? ListDropTarget.Playlist)?.ordered == true
        is DropTarget.Queue -> content == DropContent.INTERNAL && host.roomState?.let { queueShowsPosition(it, payload) } == true
        else -> false
    }

    /** [dropped] let go on [target], before the row [before] (null: at the end, or no position). */
    fun drop(target: DropTarget, dropped: Dropped, before: String?) {
        if (!accepts(target, dropped.content, (dropped as? Dropped.Internal)?.payload)) {
            if (dropped is Dropped.Files) dropped.files.forEach { it.close() }
            return
        }
        val at = if (positioned(target, dropped.content, (dropped as? Dropped.Internal)?.payload)) before else null
        when (target) {
            is DropTarget.SidebarPlaylist -> toPlaylist(target.id, target.name, inView = false, ordered = true, dropped, null)
            DropTarget.SidebarPlaylists -> {
                val p = (dropped as? Dropped.Internal)?.payload as? DragPayload.Playlist ?: return
                host.movePlaylist(p.playlistId, at)
            }
            is DropTarget.SidebarLibrary -> toLibrary(target.target, null, dropped)
            is DropTarget.List -> {
                val vm = host.list(target.route) ?: return
                when (val t = vm.dropTarget()) {
                    null -> Unit
                    is ListDropTarget.Library -> toLibrary(t.target, t.showName, dropped)
                    is ListDropTarget.Playlist -> {
                        val d = dropped as? Dropped.Internal
                        val what = d?.let { playlistDrop(PlaylistTarget(t.id, inView = true, ordered = t.ordered), it.payload) }
                        if (what is PlaylistDrop.Move) {
                            if (!moveIsNoop(vm.entryOrder(), what.entryIds, at)) vm.moveEntries(what.entryIds, at)
                        } else if (what is PlaylistDrop.Add && d != null) {
                            // Shown at once and sent as one change with the order hash (the list's edits); songs the
                            // server needs a type for go one at a time, asking.
                            val titleOf = what.itemIds.zip(d.titles).toMap()
                            val shown = vm.addEntries(what.itemIds, d.titles, at) { ids, before ->
                                addOneByOne(t.id, t.name, ids, ids.map { titleOf[it].orEmpty() }, before, inView = true)
                            }
                            if (!shown) toPlaylist(t.id, t.name, inView = true, ordered = t.ordered, dropped, at)
                        } else {
                            toPlaylist(t.id, t.name, inView = true, ordered = t.ordered, dropped, at)
                        }
                    }
                }
            }
            is DropTarget.Queue -> toQueue(target.section, dropped, at)
        }
    }

    private fun libraryTakes(content: DropContent): Boolean = libraryAccepts(content) &&
        (if (content == DropContent.FILES) host.canUpload else host.canImportLinks)

    private fun toLibrary(t: LibraryTarget, showName: String?, dropped: Dropped) {
        when (dropped) {
            is Dropped.Files -> host.upload(UploadTarget.Library(t, showName), dropped.files)
            is Dropped.Link -> host.addFromLink(libraryLinkPreset(t, dropped.url.orEmpty()))
            is Dropped.Internal -> Unit
        }
    }

    private fun toPlaylist(id: String, name: String, inView: Boolean, ordered: Boolean, dropped: Dropped, before: String?) {
        when (dropped) {
            is Dropped.Files -> host.upload(UploadTarget.Playlist(id, name, before), dropped.files)
            is Dropped.Link -> host.addFromLink(AddLinkOptions(playlistId = id, beforeEntryId = before, url = dropped.url.orEmpty()))
            is Dropped.Internal -> {
                val what = playlistDrop(PlaylistTarget(id, inView, ordered), dropped.payload) as? PlaylistDrop.Add ?: return
                scope.launch { addAll(id, name, what.itemIds, dropped.titles, before, inView) }
            }
        }
    }

    /**
     * Adds songs to a playlist in order before [before]: several as one change (`POST …/entries {itemIds}`, checked up
     * front, so a refusal changes nothing); one, or when the server needs a type for one of them, one at a time with
     * the server's classify question.
     */
    private suspend fun addAll(id: String, name: String, itemIds: kotlin.collections.List<String>, titles: kotlin.collections.List<String>, before: String?, inView: Boolean) {
        if (itemIds.size > 1) {
            try {
                host.addItemsToPlaylist(id, itemIds, before)
                host.playlistChanged(id)
                host.report(songCount(itemIds.size) + (if (inView) " added." else " added to $name."), false)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (_: UnsupportedOperationException) {
                // one at a time
            } catch (_: NeedsClassificationException) {
                // one at a time, asking
            } catch (e: Exception) {
                // A refetch failing or the playlist filling up can stop it part-way: the counts load again.
                host.playlistChanged(id)
                host.report(message(e), true)
                return
            }
        }
        addOneByOne(id, name, itemIds, titles, before, inView)
    }

    /** Adds songs to a playlist one at a time, in order (`POST …/entries`, before [before]); the server's classify question is asked. */
    private suspend fun addOneByOne(id: String, name: String, itemIds: kotlin.collections.List<String>, titles: kotlin.collections.List<String>, before: String?, inView: Boolean) {
        var added = 0
        val failed = mutableListOf<String>()
        for ((i, itemId) in itemIds.withIndex()) {
            try {
                try {
                    host.addToPlaylist(id, itemId, before, null)
                    added++
                } catch (e: NeedsClassificationException) {
                    val c = host.askClassify(titles.getOrNull(i), e.suggested) ?: continue
                    host.addToPlaylist(id, itemId, before, c)
                    added++
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += message(e)
            }
        }
        if (added > 0) host.playlistChanged(id)
        when {
            failed.isNotEmpty() -> host.report(failed.joinToString("; "), true)
            added > 0 -> host.report(songCount(added) + (if (inView) " added." else " added to $name."), false)
        }
    }

    private fun toQueue(section: String, dropped: Dropped, before: String?) {
        val s = host.roomState ?: return
        host.showError(null)
        when (dropped) {
            is Dropped.Files -> host.uploadRequests(dropped.files)
            is Dropped.Link -> {
                // A store build never requests a link (StoreBuild; the queue doesn't take one there).
                if (StoreBuild.enabled) return
                val url = dropped.url
                if (url == null) {
                    host.showError(NOT_A_LINK)
                    return
                }
                scope.launch {
                    try {
                        host.request(buildJsonObject {
                            put("type", "queue.add")
                            put("youtubeUrl", url) // not-ui
                        })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        host.showError(message(e))
                    }
                }
            }
            is Dropped.Internal -> when (val what = queueDrop(s, dropped.payload, section, before)) {
                is QueueDrop.Move -> {
                    val ids = (dropped.payload as DragPayload.Items).entryIds.orEmpty()
                    host.moveQueue(ids, before, section)
                }
                is QueueDrop.Add -> scope.launch { requestAll(what.itemIds) }
                is QueueDrop.Refused -> host.showError(what.reason)
                QueueDrop.None -> Unit
            }
        }
    }

    /** Requests songs dropped on the queue, in order (the room's request rules apply). */
    private suspend fun requestAll(itemIds: kotlin.collections.List<String>) {
        val failed = mutableListOf<String>()
        for (itemId in itemIds) {
            try {
                host.request(buildJsonObject {
                    put("type", "queue.add")
                    put("itemId", itemId)
                })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += message(e)
            }
        }
        if (failed.isNotEmpty()) host.showError(failed.joinToString("; "))
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** A text dropped on the queue that isn't a link. */
        const val NOT_A_LINK = "That isn't a link."
    }
}
