package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomSettings

// The room's program outputs as the room view shows them (`outputs.ts`, `outputs.test.mjs`; rooms.md#outputs):
// the quick output buttons (Turn on / Copy link) for the owner and moderators, the RTMP viewer URL for everyone,
// and the keys that say when the stream URLs must be loaded again; Manage Room's Outputs tab: the labels, the state and
// push lines, the plain-HTTP warning, the notes, and what the owner may create or rotate. UI-free.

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
    /** Copy link: the text of the Share button beside it, where the system has a share sheet (the app's addition). */
    val shareLabel: String? = null,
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
            if (!url.isNullOrEmpty()) out += QuickOutput(kind, QuickOutputAction.COPY, "Copy $name link", url = url, shareLabel = "Share $name link")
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

/** The outputs' names in Manage Room. */
val OUTPUT_LABELS: Map<String, String> = mapOf("rtmp" to "RTMP push", "ts" to "MPEG-TS (.ts)", "hls" to "HLS", "mp3" to "MP3 audio")

/** What an output kind is for, shown under its title (none for kinds that need no explanation). */
val OUTPUT_DESCRIPTIONS: Map<String, String> = mapOf(
    "mp3" to "MP3 audio stream for internet-radio players. Audio only; the station title shows what is playing.",
)

fun outputLabel(kind: String): String = OUTPUT_LABELS[kind] ?: kind

/** The line for an output the server's auto turn-off turned off, or null (`autoOffLine`). */
fun autoOffLine(row: OutputRow): String? {
    val stopped = row.stopped ?: return null
    if (row.enabled) return null
    val n = stopped.idleMinutes
    val minutes = n.toString() + if (n == 1) " minute" else " minutes"
    return when (stopped.reason) {
        "not_playing" -> "Off: not playing for $minutes. Turn on to start again."
        "idle" -> "Off: queue empty for $minutes. Turn on to start again."
        "no_listeners" -> "Off: no listeners for $minutes. Turn on to start again."
        else -> null
    }
}

/**
 * The warning for a token URL that has been used over unencrypted HTTP (`tokenCleartextAt`), or null (`cleartextWarning`).
 * Slug URLs have no token and never get one. [date] formats the day (the device's date by default).
 */
fun cleartextWarning(row: OutputRow, date: (Long) -> String = ::addedDateText): String? {
    val at = row.tokenCleartextAt ?: return null
    if (row.urlKind != "token") return null
    return "This URL has been used over unencrypted HTTP (since " + date(at) +
        "), so others on the network could have seen it. Rotate it if that matters."
}

/** Whether the output's URL has a token the owner can rotate (only private rooms' URLs do). */
fun canRotate(row: OutputRow): Boolean = row.urlKind == "token"

/** "Connected", "Connecting…", "Retrying", "Error", "Ready" (unknown states as they are). */
fun outputStatusLabel(status: String?): String = when (status) {
    "connected" -> "Connected"
    "connecting" -> "Connecting…"
    "retrying" -> "Retrying"
    "error" -> "Error"
    "ready" -> "Ready"
    "off", null -> "Off"
    else -> status
}

/**
 * The RTMP push line for the owner and moderators (`pushLine`): the live status from the room state ([live], the
 * freshest) or else the API's, the failures in a row and, when a retry is pending, in how many seconds ([nowMs]: the
 * wall clock, as `retryAt`).
 */
fun pushLine(live: OutputView?, row: OutputRow, nowMs: Long): String {
    if (!row.active) {
        if (!row.serverEnabled) return "Off (disabled by the server admin)"
        return autoOffLine(row) ?: "Off"
    }
    if (row.rtmpAvailable == false) return "Error: this server can't push RTMP (ffmpeg isn't configured)"
    val state = live?.status ?: row.status?.state ?: "connecting"
    var text = outputStatusLabel(state)
    val st = row.status
    if (st != null && st.state == state && (state == "retrying" || state == "error")) {
        if (st.failures > 0) text += " (" + st.failures + (if (st.failures == 1) " failure" else " failures") + " in a row)"
        val retryAt = st.retryAt
        if (retryAt != null && retryAt > nowMs) text += ", next try in " + ((retryAt - nowMs + 999) / 1000) + " s"
    }
    return text
}

/** The last message of the push (stream key masked by the server), if any (`pushDetail`). */
fun pushDetail(live: OutputView?, row: OutputRow): String? {
    if (!row.active) return null
    return live?.detail ?: row.status?.detail
}

const val ALLOWLIST_NOTE = "Some players only play URLs from an allowlist. For these self-hosted URLs, " +
    "viewers may need to allow untrusted URLs in their player's settings, or the place they watch in may need " +
    "to allow this server's domain."

const val HLS_DESYNC_NOTE = "HLS players start a few segments behind the live edge, and not all at the same " +
    "segment, so viewers on HLS can be a few seconds apart from each other. Use the .ts URL (or RTMP) " +
    "when everyone should hear the same moment."

/** The notes under the outputs: the player allowlist (any self-hosted URL) and HLS desync (HLS on). */
fun outputNotes(rows: List<OutputRow>): List<String> {
    val notes = ArrayList<String>()
    if (rows.any { it.kind == "ts" || it.kind == "hls" }) notes += ALLOWLIST_NOTE
    if (rows.any { it.kind == "hls" && it.active }) notes += HLS_DESYNC_NOTE
    return notes
}

/** Whether the owner may create an output of [kind]: the room has none yet and the server allows it. */
fun canCreateOutput(kind: String, rows: List<OutputRow>, serverEnabled: Boolean): Boolean = serverEnabled && rows.none { it.kind == kind }

private val RTMP_URL = Regex("^rtmps?://[^/\\s]+", RegexOption.IGNORE_CASE)

/** An RTMP ingest URL the server will take: rtmp:// or rtmps:// with a host (the server checks again). */
fun validRtmpUrl(url: String): Boolean = RTMP_URL.containsMatchIn(url.trim()) && url.trim().length <= 2048
