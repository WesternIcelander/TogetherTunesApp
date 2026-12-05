package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Links dragged in from outside (PLAN.md A12, "Store builds with no trace of the link features"): a link dropped on a
// library view or a playlist opens Add from link, one dropped on the queue is requested. Full builds only; the store
// build's copy (src/linkFeatures/store/) takes no text.

/** Shown when the text dropped on the queue isn't a link. */
const val NOT_A_LINK = "That isn't a link."

/** Library views take text (links). */
internal const val TEXT_DROPS = true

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

/** The link of a dropped `text/uri-list` or plain text ([linkFromDrop]). */
fun textFromDrop(uriList: String, text: String): String? = linkFromDrop(uriList, text)

/** The queue takes a link from those who may request links in the room. */
internal fun extraQueueTextDrop(you: RoomStateYou): Boolean = you.canYoutube

/** Playlists and library views take a link where Add from link can be offered. */
internal fun textDropAllowed(host: DragDropHost): Boolean = host.frameExtras?.canAddFromLink == true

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

/** A link dropped on the library view [t]: Add from link with its presets. */
internal fun extraTextToLibrary(host: DragDropHost, t: LibraryTarget, url: String?) {
    host.frameExtras?.addFromLink(libraryLinkPreset(t, url.orEmpty()))
}

/** A link dropped on the playlist [id] before [before]: Add from link into it there. */
internal fun extraTextToPlaylist(host: DragDropHost, id: String, before: String?, url: String?) {
    host.frameExtras?.addFromLink(AddLinkOptions(playlistId = id, beforeEntryId = before, url = url.orEmpty()))
}

/** A link dropped on the queue: requested (`queue.add {youtubeUrl}`). */
internal fun DragDrop.extraTextToQueue(url: String?) {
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
