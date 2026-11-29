package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.EstimatedDelays
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.math.floor

// Requests-only mode (rooms.md#remote-mode, ui.md#requests-only-mode; the wire name stays "remote"),
// ported from the web's remote.ts.
//
// A requests-only listener hears the room through one of its program outputs, which runs a few seconds
// behind the timeline. The app therefore loads no media (only covers) and shows the timeline as it was
// `estimatedDelayMs` ago (the active output's delay plus the user's own nudge), so the progress bar and
// the "now playing" entry match what the user hears. The owner can force the mode for everyone
// (`room.settings.requestsOnly`).

/** A connection's mode (rooms.md#web-and-app-playback), with its wire name. */
enum class RoomMode(val wire: String) {
    /** Plays the room here, in sync. */
    LISTEN("listen"),

    /** Requests-only mode: no media, the delayed view. */
    REMOTE("remote");

    companion object {
        /** The mode for a wire name; null for anything else. */
        fun of(wire: String?): RoomMode? = entries.firstOrNull { it.wire == wire }
    }
}

/** The output kinds, most preferred first, when the room has more than one. */
val OUTPUT_PREFERENCE: List<String> = listOf("rtmp", "ts", "hls", "mp3")

/** The defaults of `estimatedDelayMs.*` (rooms.md#room-settings-settings_json). */
val DEFAULT_DELAYS_MS: Map<String, Long> = mapOf("rtmp" to 5000L, "ts" to 2000L, "hls" to 8000L, "mp3" to 3000L)

/** The settings' upper bound for a delay, also the bound of delay + nudge. */
const val MAX_DELAY_MS: Long = 120_000

/** One nudge step. */
const val NUDGE_STEP_MS: Long = 500

/** Output states in which the output isn't carrying the room (so its delay doesn't apply). */
private val INACTIVE = setOf("error", "disabled", "stopped", "off")

/** How far back snapshots are kept beyond the largest possible delay. */
private const val KEEP_EXTRA_MS = 30_000.0

/** How far before its arrival a change's anchor time is still trusted as the time it happened. */
private const val MAX_ANCHOR_LAG_MS = 10_000.0

/**
 * The mode to open a room in: the link's `?mode=` (the QR short link asks for remote), else the mode
 * remembered for this room, else listen.
 */
fun chooseMode(fromLink: String?, stored: String?): RoomMode =
    RoomMode.of(fromLink) ?: RoomMode.of(stored) ?: RoomMode.LISTEN

/** Whether the room's owner forces requests-only mode (its `requestsOnly` setting). */
fun forcedRequestsOnly(settings: RoomSettings?): Boolean = settings?.requestsOnly == true

/**
 * The mode the app actually runs in: remote (requests-only) while the room forces it, else the mode
 * the user chose. The user's choice is kept, so it comes back when the room stops forcing.
 */
fun effectiveMode(chosen: RoomMode, forced: Boolean): RoomMode = if (forced) RoomMode.REMOTE else chosen

/** The name a mode is shown under (the wire name `remote` is "Requests-only mode" to users). */
fun modeLabel(mode: RoomMode): String = if (mode == RoomMode.REMOTE) "Requests-only mode" else "Listen mode"

/** Storage key of the mode remembered for a room. */
fun modeKey(roomId: String): String = "togethertunes.mode.$roomId"

/** Storage key of the user's delay nudge for a room. */
fun nudgeKey(roomId: String): String = "togethertunes.remoteNudge.$roomId"

private fun validDelay(v: Long?): Boolean = v != null && v in 0..MAX_DELAY_MS

/** The active output's kind and its estimated delay ([outputDelay]). */
data class OutputDelay(val kind: String, val delayMs: Long)

/** A room setting's delay for an output kind; null for kinds the settings don't have. */
fun EstimatedDelays.forKind(kind: String): Long? = when (kind) {
    "rtmp" -> rtmp
    "ts" -> ts
    "hls" -> hls
    "mp3" -> mp3
    else -> null
}

/**
 * The active output and its estimated delay. The active output is the most preferred one (RTMP, `.ts`,
 * HLS, MP3) that isn't in an error or off state (all of them failing: still the most preferred one);
 * its delay is the one the server sent with it, else the room setting `estimatedDelayMs.<kind>`, else
 * the default. A room without any output is treated as RTMP, the primary output. Delays outside
 * 0..[MAX_DELAY_MS] are ignored.
 */
fun outputDelay(outputs: List<OutputView>?, settings: RoomSettings?): OutputDelay {
    val list = outputs.orEmpty()
    val live = list.filter { it.status == null || it.status !in INACTIVE }
    fun rank(kind: String): Int = OUTPUT_PREFERENCE.indexOf(kind).let { if (it < 0) OUTPUT_PREFERENCE.size else it }
    // sortedBy is stable, like the web's sort: equal ranks keep the server's order.
    val pick = (live.ifEmpty { list }).sortedBy { rank(it.kind) }.firstOrNull()
    val kind = pick?.kind ?: "rtmp"
    pick?.estimatedDelayMs?.let { if (validDelay(it)) return OutputDelay(kind, it) }
    val fromSettings = settings?.estimatedDelayMs?.forKind(kind)
    if (validDelay(fromSettings)) return OutputDelay(kind, fromSettings!!)
    return OutputDelay(kind, DEFAULT_DELAYS_MS[kind] ?: DEFAULT_DELAYS_MS.getValue("rtmp"))
}

/** A stored nudge, read back (0 for anything that isn't a number; rounded to whole steps within bounds). */
fun parseNudge(stored: String?): Long {
    if (stored.isNullOrEmpty()) return 0
    val n = jsNumberOf(stored)
    if (!n.isFinite()) return 0
    return clampNudge(n)
}

/** Rounds a nudge to whole steps and keeps it within ±[MAX_DELAY_MS]. */
fun clampNudge(n: Double): Long {
    val steps = jsRound(n / NUDGE_STEP_MS)
    val ms = (steps * NUDGE_STEP_MS).coerceIn(-MAX_DELAY_MS.toDouble(), MAX_DELAY_MS.toDouble())
    return ms.toLong()
}

/**
 * The nudge after one step ([direction] +1 = later, −1 = earlier), kept so that the total delay stays
 * within 0..[MAX_DELAY_MS] (otherwise the nudge stays as it is).
 */
fun stepNudge(nudge: Long, direction: Int, outputDelayMs: Long): Long {
    require(direction == 1 || direction == -1) { "direction is +1 or -1" }
    val next = clampNudge((nudge + direction * NUDGE_STEP_MS).toDouble())
    val total = outputDelayMs + next
    if (total < 0 || total > MAX_DELAY_MS) return nudge
    return next
}

/** The delay the timeline is shown with: the output's plus the nudge, within 0..[MAX_DELAY_MS]. */
fun effectiveDelay(outputDelayMs: Long, nudge: Long): Long = (outputDelayMs + nudge).coerceIn(0, MAX_DELAY_MS)

/**
 * "5.0 s", "+0.5 s", "−1.0 s" (a real minus sign). Rounds half up on the ms value (the web's `toFixed`
 * rounds the binary fraction, which differs only for values like 1150 ms: "1.1 s" there, "1.2 s" here).
 */
fun formatSeconds(ms: Long, signed: Boolean = false): String {
    val tenths = (abs(ms) + 50) / 100
    val s = "${tenths / 10}.${tenths % 10} s"
    if (!signed) return (if (ms < 0) "−" else "") + s
    return (if (ms < 0) "−" else "+") + s
}

/** The delays of requests-only mode for a room: the active output's and the one shown (with the nudge). */
data class RequestsOnlyDelay(
    /** The active output's kind (`rtmp`, `ts`, `hls`, `mp3`). */
    val kind: String,
    /** The output's estimated delay. */
    val outputMs: Long,
    /** What the view is delayed by: [outputMs] plus the nudge, within 0..[MAX_DELAY_MS]. */
    val totalMs: Long,
    /** The user's nudge (whole [NUDGE_STEP_MS] steps). */
    val nudgeMs: Long,
) {
    /** Whether one step earlier would change the nudge (the "−0.5 s" button is enabled). */
    val canNudgeEarlier: Boolean get() = stepNudge(nudgeMs, -1, outputMs) != nudgeMs

    /** Whether one step later would change the nudge (the "+0.5 s" button is enabled). */
    val canNudgeLater: Boolean get() = stepNudge(nudgeMs, 1, outputMs) != nudgeMs

    companion object {
        fun of(outputs: List<OutputView>?, settings: RoomSettings?, nudgeMs: Long): RequestsOnlyDelay {
            val out = outputDelay(outputs, settings)
            return RequestsOnlyDelay(out.kind, out.delayMs, effectiveDelay(out.delayMs, nudgeMs), nudgeMs)
        }
    }
}

/**
 * What requests-only mode shows at one moment: the entry and the position as heard through the stream
 * ([RoomStore.requestsOnly]). [position] is the delayed timeline at `serverNow − delay.totalMs`; its
 * [RoomPosition.shownMs] is the progress bar.
 */
data class RequestsOnlyNow(
    /** The entry heard through the stream; null: nothing is playing there. */
    val current: CurrentEntry?,
    val timeline: Timeline,
    val position: RoomPosition,
    val delay: RequestsOnlyDelay,
)

/** What a [DelayedTimeline] had in effect at one time. */
data class DelayedSnapshot<T>(val timeline: Timeline, val value: T)

/**
 * The room's timeline as it was some time ago. Every change of the timeline (another entry, another
 * anchor or state) is recorded with the server time it happened at; [atTime] returns what was in effect
 * at server time `t`. A snapshot recorded first (the state received on joining) counts as having always
 * been in effect, since the app doesn't know what came before it.
 *
 * [T] is what goes with the timeline (the current entry); a newer [T] for an unchanged timeline (e.g. the
 * item became ready) replaces the stored one without counting as a change.
 *
 * One thread pushes ([RoomStore.update]); [atTime] and [nextChangeAfter] may be read from any thread
 * (the snapshots are replaced, never changed).
 */
class DelayedTimeline<T> {
    private class Snap<T>(val at: Double, val timeline: Timeline, val value: T)

    @Volatile
    private var snaps: List<Snap<T>> = emptyList()

    /**
     * Records the timeline as received at server time [receivedAt]. The change is dated at its
     * `anchorServerMs` when that is plausible (not in the future, at most 10 s old, not before the
     * previous change), else at [receivedAt].
     */
    fun push(timeline: Timeline, value: T, receivedAt: Double) {
        val list = snaps
        val last = list.lastOrNull()
        if (last != null && last.timeline == timeline) {
            snaps = list.subList(0, list.size - 1) + Snap(last.at, last.timeline, value)
            return
        }
        var at = receivedAt
        val a = timeline.anchorServerMs.toDouble()
        if (a <= receivedAt && a >= receivedAt - MAX_ANCHOR_LAG_MS) at = a
        if (last == null) at = Double.NEGATIVE_INFINITY else if (at < last.at) at = last.at
        snaps = prune(list + Snap(at, timeline, value), receivedAt)
    }

    /** What was in effect at server time [t] (null before anything was pushed). */
    fun atTime(t: Double): DelayedSnapshot<T>? {
        val list = snaps
        var found = list.firstOrNull() ?: return null
        for (s in list) {
            if (s.at > t) break
            found = s
        }
        return DelayedSnapshot(found.timeline, found.value)
    }

    /** When the next change after [t] comes into effect (server time); null: none is known yet. */
    fun nextChangeAfter(t: Double): Double? = snaps.firstOrNull { it.at > t }?.at

    /** Forgets everything (the app left the room). */
    fun clear() {
        snaps = emptyList()
    }

    /** The number of snapshots kept (for tests). */
    val size: Int get() = snaps.size

    private fun prune(list: List<Snap<T>>, now: Double): List<Snap<T>> {
        val horizon = now - MAX_DELAY_MS - KEEP_EXTRA_MS
        // Drop a snapshot once the one after it was already in effect at the horizon.
        var from = 0
        while (list.size - from > 1 && list[from + 1].at <= horizon) from++
        return if (from == 0) list else list.subList(from, list.size).toList()
    }
}

/**
 * The room mode and the requests-only nudge remembered per room on this device (the web keeps them in
 * `localStorage` under [modeKey] and [nudgeKey]). A store that fails reads as empty.
 */
class RoomModePrefs(private val store: KeyValueStore) {
    /** The mode the user chose for [roomId] ([chooseMode]: a link's `mode` wins, else the stored one, else listen). */
    fun chosenMode(roomId: String, fromLink: String? = null): RoomMode = chooseMode(fromLink, store.getOrNull(modeKey(roomId)))

    /** Remembers the user's choice (the mode toggle). */
    fun setChosenMode(roomId: String, mode: RoomMode) = store.setQuietly(modeKey(roomId), mode.wire)

    /** The user's nudge for [roomId] (ms, whole 0.5 s steps). */
    fun nudge(roomId: String): Long = parseNudge(store.getOrNull(nudgeKey(roomId)))

    /** Remembers the nudge (0 removes it). */
    fun setNudge(roomId: String, nudgeMs: Long) = store.setQuietly(nudgeKey(roomId), if (nudgeMs == 0L) null else nudgeMs.toString())
}

/** JavaScript's `Math.round`: halves round up (towards +∞). */
internal fun jsRound(x: Double): Double {
    if (!x.isFinite()) return x
    val f = floor(x)
    return if (x - f >= 0.5) f + 1 else f
}

private val DECIMAL = Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?$")
private val HEX = Regex("^0[xX][0-9a-fA-F]+$")
private val OCTAL = Regex("^0[oO][0-7]+$")
private val BINARY = Regex("^0[bB][01]+$")

/** JavaScript's `Number(string)`: trimmed, empty is 0, decimals, `0x`/`0o`/`0b` and ±Infinity; else NaN. */
internal fun jsNumberOf(s: String): Double {
    val t = s.trim()
    return when {
        t.isEmpty() -> 0.0
        t == "Infinity" || t == "+Infinity" -> Double.POSITIVE_INFINITY
        t == "-Infinity" -> Double.NEGATIVE_INFINITY
        DECIMAL.matches(t) -> t.toDouble()
        HEX.matches(t) -> radix(t.substring(2), 16)
        OCTAL.matches(t) -> radix(t.substring(2), 8)
        BINARY.matches(t) -> radix(t.substring(2), 2)
        else -> Double.NaN
    }
}

private fun radix(digits: String, base: Int): Double {
    var v = 0.0
    for (c in digits) v = v * base + c.digitToInt(base)
    return v
}
