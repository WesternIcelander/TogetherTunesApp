package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.withExtrasFrom
import io.siggi.togethertunes.shared.api.model.ItemKind
import io.siggi.togethertunes.shared.api.model.CoverFiles
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.RoomItem

// The items local alone mode plays, and what a double-tap on a song does alone (`interactions.ts`).

/**
 * [summary] (a library, playlist or search row) as the queue's [RoomItem], with the media URLs a room
 * state would carry for it (relative, versioned: `/media/{id}/v/{N}/…`, the server's `MediaApi.url`)
 * once it is ready: `audio.m4a`, and `mezz.mp4` for a video item. The list rows don't say whether
 * there's a cover or a playable original, so the cover URL is always given for a ready item (the UI
 * shows its placeholder when it isn't there) and originals aren't offered (alone plays `audio.m4a`).
 * Nor do they name a separate audio-only file: audio-only mode plays a video's `audio.m4a`.
 */
fun roomItemOf(summary: ItemSummary): RoomItem {
    val ready = summary.status == ItemStatus.READY
    val version = summary.mediaVersion
    return RoomItem(
        id = summary.id,
        kind = summary.kind,
        presentAsAudio = summary.presentAsAudio,
        mediaType = summary.mediaType,
        show = summary.show,
        title = summary.title,
        artist = summary.artist,
        album = summary.album,
        durationMs = summary.durationMs,
        status = summary.status,
        coverUrl = if (ready) mediaUrl(summary.id, version, CoverFiles.COVER) else null,
        coverThumbUrl = if (ready) mediaUrl(summary.id, version, CoverFiles.THUMB) else null,
        audioUrl = if (ready) mediaUrl(summary.id, version, "audio.m4a") else null,
        videoUrl = if (ready && summary.kind == ItemKind.VIDEO) mediaUrl(summary.id, version, "mezz.mp4") else null,
    ).withExtrasFrom(summary)
}

/** The served URL of an item's file in one version (the server's `MediaApi.url`). */
fun mediaUrl(itemId: String, version: Int, file: String): String = "/media/$itemId/v/$version/$file"

/**
 * Whether an item may go into the local queue: ready, or still on its way (`pending`, `processing`;
 * it waits in the queue and is passed over until it's ready), as the server's alone copy keeps them.
 * Failed and purged items can't play.
 */
fun queueable(item: RoomItem): Boolean = when (item.status ?: ItemStatus.READY) {
    ItemStatus.READY, ItemStatus.PENDING, ItemStatus.PROCESSING -> true
    else -> false
}

/** Whether an item can play now (ready). */
fun playable(item: RoomItem): Boolean = (item.status ?: ItemStatus.READY) == ItemStatus.READY && item.audioUrl != null

/** The user setting `doubleClickAlone` (`GET /api/me/settings`): `play` or `queue`. */
object DoubleClickAlone {
    const val PLAY = "play"
    const val QUEUE = "queue"
}

/** What a double-click / double-tap on a song does: request it (in a room), or alone play it now / queue it. */
enum class DoubleClickAction { REQUEST, PLAY_NOW, QUEUE }

/**
 * The web's `doubleClickAction`: in a room double-tap requests the song; alone it follows the user's
 * setting, Play immediately (the default, also for an unknown value) or Queue it.
 */
fun doubleClickAction(alone: Boolean, setting: String?): DoubleClickAction = when {
    !alone -> DoubleClickAction.REQUEST
    setting == DoubleClickAlone.QUEUE -> DoubleClickAction.QUEUE
    else -> DoubleClickAction.PLAY_NOW
}
