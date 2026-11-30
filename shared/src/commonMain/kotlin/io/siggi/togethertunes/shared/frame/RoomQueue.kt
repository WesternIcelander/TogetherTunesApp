package io.siggi.togethertunes.shared.frame

import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.viewmodel.playNowBefore
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// Adding songs to a room's queue through the room's normal request path (the web's `songmenu.ts`
// `queueItem` and libview.ts's Add All): a request (Add to Queue), alone Play now (added, moved before the
// first manually added entry, skipped to and played), and Add All of a playlist (`queue.addPlaylist`). The
// server decides (requests, suggestions in owner mode, its limits); its refusals come back as ApiException.

/** What adding a song did: added to the queue, suggested (owner mode), or playing now (alone). */
enum class QueueOutcome { ADDED, SUGGESTED, PLAYING }

/** What Add All did: [added] entries, whether they were [suggested] (owner mode), and how many the room's rules [leftOut]. */
data class AddAllOutcome(val added: Int, val suggested: Boolean, val leftOut: Int)

/**
 * Adds [itemId] to [room]'s queue (`queue.add`): [how] [DoubleClickAction.REQUEST] or [DoubleClickAction.QUEUE]
 * is a plain add; [DoubleClickAction.PLAY_NOW] (alone) adds it, moves it before the first manually added entry
 * that was waiting, skips to it and plays (only while something is current; an idle room starts it by itself).
 */
suspend fun requestQueueItem(room: FrameRoom, itemId: String, how: DoubleClickAction): QueueOutcome {
    val add = buildJsonObject {
        put("type", "queue.add")
        put("itemId", itemId)
    }
    if (how != DoubleClickAction.PLAY_NOW) {
        val ack = room.request(add)
        return if (ack.string("state") == "suggested") QueueOutcome.SUGGESTED else QueueOutcome.ADDED
    }
    val s = room.state.value
    val before = s?.let { playNowBefore(it.queue) }
    val hadCurrent = s?.current != null
    val ack = room.request(add)
    val entryId = ack.string("entryId")
    if (hadCurrent && entryId != null) {
        if (before != null) {
            room.request(buildJsonObject {
                put("type", "queue.move")
                put("entryIds", JsonArray(listOf(JsonPrimitive(entryId))))
                put("beforeEntryId", before)
            })
        }
        room.request(buildJsonObject { put("type", "next") })
        room.request(buildJsonObject { put("type", "play") })
    }
    return QueueOutcome.PLAYING
}

/** Add All of the playlist [playlistId] to [room]'s queue (`queue.addPlaylist`, in order or [shuffle]d). */
suspend fun requestAddPlaylist(room: FrameRoom, playlistId: String, shuffle: Boolean): AddAllOutcome {
    val ack = room.request(buildJsonObject {
        put("type", "queue.addPlaylist")
        put("playlistId", playlistId)
        put("shuffle", shuffle)
    })
    val added = (ack["entryIds"] as? JsonArray)?.size ?: 0
    val left = listOf("overLimit", "recentlyPlayed", "skipped").sumOf { ack.int(it) }
    return AddAllOutcome(added, ack.string("state") == "suggested", left)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.int(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0

/** The room's name for the notices: its name, or what was opened until the state arrives. */
fun FrameRoom.displayName(): String = state.value?.room?.name ?: ref

/** Whether the room open here is the user's alone room (local alone mode too). */
fun FrameRoom.isAlone(): Boolean = state.value?.room?.alone == true
