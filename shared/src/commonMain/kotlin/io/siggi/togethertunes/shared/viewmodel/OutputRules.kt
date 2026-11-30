package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomSettings

// The room's program outputs as the room view shows them (`outputs.ts`, `outputs.test.mjs`; rooms.md#outputs):
// the quick output buttons (Turn on / Copy link) for the owner and moderators, the RTMP viewer URL for everyone,
// and the keys that say when the stream URLs must be loaded again. UI-free; Manage Room (its own step) adds the rest.

/** The output kinds in the order the web shows them. */
val OUTPUT_KINDS: List<String> = listOf("rtmp", "ts", "hls", "mp3")

/** The short names the quick output buttons use. */
val QUICK_OUTPUT_LABELS: Map<String, String> = mapOf("rtmp" to "stream", "ts" to ".ts", "hls" to "HLS", "mp3" to "MP3")

/** What a quick output button does. */
enum class QuickOutputAction { TURN_ON, COPY }

/** One quick output button in the room view: Turn on (an output that is off) or Copy link (one that is on). */
data class QuickOutput(
    val kind: String,
    val action: QuickOutputAction,
    /** The button's text. */
    val label: String,
    /** Turn on: the existing (off) output to switch on; null: create it. */
    val rowId: String? = null,
    /** Copy link: the URL to copy (a capability for private rooms: never logged). */
    val url: String? = null,
)

/**
 * The room view's quick output buttons (`quickOutputs`), for the owner and moderators: an output the server allows
 * but the room has off gets **Turn on** (only the [owner] may switch outputs; a new RTMP push needs its target, so
 * that one stays in Manage Room), one that is on gets **Copy link** (the stream URL; for RTMP the viewer URL
 * [rtmpPlayback], when one is saved).
 */
fun quickOutputs(rows: List<OutputRow>, serverOn: (String) -> Boolean, owner: Boolean, rtmpPlayback: String?): List<QuickOutput> {
    val out = ArrayList<QuickOutput>()
    for (kind in OUTPUT_KINDS) {
        val row = rows.firstOrNull { it.kind == kind }
        val name = QUICK_OUTPUT_LABELS[kind] ?: kind
        if (row != null && row.active) {
            val url = if (kind == "rtmp") rtmpPlayback else row.url
            if (!url.isNullOrEmpty()) out += QuickOutput(kind, QuickOutputAction.COPY, "Copy $name link", url = url)
            continue
        }
        if (!owner) continue
        if (row == null) {
            if (kind != "rtmp" && serverOn(kind)) out += QuickOutput(kind, QuickOutputAction.TURN_ON, "Turn on $name")
        } else if (!row.enabled && row.serverEnabled) {
            out += QuickOutput(kind, QuickOutputAction.TURN_ON, "Turn on $name", rowId = row.id)
        }
    }
    return out
}

/**
 * The URL viewers paste into their video player for the RTMP output (`rtmpPlaybackUrl`): the room setting
 * `outputs.rtmp.playbackUrl`, only while the RTMP output is active.
 */
fun rtmpPlaybackUrl(outputs: List<OutputView>?, settings: RoomSettings?): String? {
    if (outputs.orEmpty().none { it.kind == "rtmp" }) return null
    return settings?.outputs?.rtmp?.playbackUrl?.trim()?.ifEmpty { null }
}

/** Which outputs are active, as one string: the stream URLs load again when it changes (`activeKey`). */
fun activeKey(outputs: List<OutputView>?): String = outputs.orEmpty().map { it.kind }.sorted().joinToString(",")

/** The stream URLs depend on the room's slug and visibility (`urlKey`). */
fun urlKey(slug: String?, visibility: String?): String = visibility.orEmpty() + "/" + slug.orEmpty()
