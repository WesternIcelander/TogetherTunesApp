package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemTrim
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// The trim timelines' logic (the web's `trim.ts`; library-and-ingest.md#trim, #audio-trim): time parsing and
// formatting (m:ss.mmm), the handles (clamping; they move freely, frame-accurate), and which kind of re-encode a
// choice needs. The server decides for real (TrimPlan.java); this mirrors it for the page's hint. A trim view is
// the item's `trim` ([ItemTrim]): the current trims on the original's timeline.

/** Frames per second of every encode. */
const val TRIM_FPS = 30

/** GOP length in frames: after its first GOP (60 frames, or fewer after a smart trim), a keyframe every 2 s. */
const val GOP_FRAMES = 60

/** The shortest trim the server accepts. */
const val MIN_TRIM_MS = 1000L

/** How much of the selection's end "Preview end" plays. */
const val PREVIEW_END_MS = 8000L

/** A selection on the original's timeline (end exclusive), in whole ms. */
data class TrimRange(val startMs: Long, val endMs: Long)

/** A part of the version the player plays, in seconds of that version. */
data class PreviewSpan(val fromS: Double, val toS: Double)

/** What saving the selection does ([AUDIO]: only audio is encoded again, from the original). */
enum class TrimKind { NONE, CUT, SMART, FULL, AUDIO }

/** What saving does and how many seconds of video (or audio, for [TrimKind.AUDIO]) are encoded from the original. */
data class TrimEstimate(val kind: TrimKind, val encodeSeconds: Double)

private fun jsRound(v: Double): Long = v.roundToLong()

/** "1:05.250", "0:00.000", "61:01.001" (minutes aren't wrapped into hours). */
fun formatTrimTime(ms: Double): String {
    val v = max(0L, jsRound(ms))
    val m = v / 60000
    val s = (v % 60000) / 1000
    val rest = v % 1000
    return m.toString() + ":" + s.toString().padStart(2, '0') + "." + rest.toString().padStart(3, '0')
}

fun formatTrimTime(ms: Long): String = formatTrimTime(ms.toDouble())

private val TIME = Regex("""^(?:(?:(\d+):)?(\d+):)?(\d+)(?:\.(\d{1,3}))?$""")

/**
 * Parses "m:ss.mmm", "m:ss", "ss.mmm", "ss", "h:mm:ss.mmm" (fraction 1 to 3 digits; seconds and minutes after the
 * first field below 60). Returns ms, or null if it isn't a time.
 */
fun parseTrimTime(text: String): Long? {
    val m = TIME.matchEntire(text.trim()) ?: return null
    val (hRaw, minRaw, sRaw, fracRaw) = m.destructured
    val h = if (hRaw.isNotEmpty()) hRaw.toLongOrNull() ?: return null else 0L
    val minutes = if (minRaw.isNotEmpty()) minRaw.toLongOrNull() ?: return null else 0L
    val s = sRaw.toLongOrNull() ?: return null
    if (minRaw.isNotEmpty() && s >= 60) return null
    if (hRaw.isNotEmpty() && minutes >= 60) return null
    val frac = if (fracRaw.isNotEmpty()) fracRaw.padEnd(3, '0').toLong() else 0L
    return ((h * 60 + minutes) * 60 + s) * 1000 + frac
}

/** The current selection of a trim view (an absent end is the original's end). */
fun currentRange(view: ItemTrim): TrimRange = TrimRange(view.videoStartMs, view.videoEndMs ?: view.originalMs)

/** Moves the start handle to [ms]: whole milliseconds, within [0, end − 1 s]. */
fun moveStart(range: TrimRange, ms: Double): TrimRange {
    val maxStart = range.endMs - MIN_TRIM_MS
    val v = max(0L, min(maxStart, jsRound(ms)))
    return TrimRange(max(0L, v), range.endMs)
}

/** Moves the end handle to [ms]: whole milliseconds, within [start + 1 s, the original's end]. */
fun moveEnd(range: TrimRange, ms: Double, view: ItemTrim): TrimRange {
    val v = max(range.startMs + MIN_TRIM_MS, min(view.originalMs, jsRound(ms)))
    return TrimRange(range.startMs, v)
}

/** Frames of an encode [ms] long (those with k / 30 s < length). */
fun trimFrames(ms: Double): Long = max(0L, ceil(ms * TRIM_FPS / 1000.0 - 1e-9).toLong())

/**
 * Which kind of re-encode [range] needs from the current encode ([view]), like the server's plan (TrimPlan.java):
 * [TrimKind.NONE] (unchanged), [TrimKind.CUT] (only frames dropped at the front or cut at the end),
 * [TrimKind.SMART] (frames before the first kept keyframe, or after the last, encoded again), [TrimKind.FULL]
 * (nothing of the current encode can be kept). The audio is always encoded again, which is quick and not counted.
 */
fun trimEstimate(view: ItemTrim, range: TrimRange): TrimEstimate {
    val cur = currentRange(view)
    val endSame = range.endMs == cur.endMs || (range.endMs >= view.originalMs && cur.endMs >= view.originalMs)
    if (range.startMs == cur.startMs && endSame) return TrimEstimate(TrimKind.NONE, 0.0)
    val n = trimFrames((range.endMs - range.startMs).toDouble())
    val full = TrimEstimate(TrimKind.FULL, n.toDouble() / TRIM_FPS)
    val curFrames = trimFrames((cur.endMs - cur.startMs).toDouble())
    if (curFrames <= 0) return full
    val fg = view.firstGopFrames
    val f = if (fg != null && fg >= 1 && fg < GOP_FRAMES) fg.toLong() else GOP_FRAMES.toLong()
    val delta = range.startMs - cur.startMs
    // b: the first keyframe after the current first GOP (or frame 0 for a normal one) at or after the new start,
    // within half a frame; h: the frames encoded before it
    var b = -1L
    var h = 0L
    if (delta == 0L) {
        b = 0
    } else {
        var k = if (f == GOP_FRAMES.toLong()) 0L else f
        while (k < curFrames) {
            val x = 100 * k - 3 * delta + 50
            if (x >= 0) {
                b = k
                h = x / 100
                break
            }
            k += GOP_FRAMES
        }
    }
    if (b < 0) return full
    val end = b + n - h
    val lastGopStart = if (curFrames - 1 < f) 0L else f + (curFrames - 1 - f) / GOP_FRAMES * GOP_FRAMES
    val reuseEnd = if (end <= curFrames) end else lastGopStart
    val midTo = min(end, reuseEnd)
    if (midTo <= b) return full
    val encoded = h + (if (end > midTo) end - midTo else 0)
    return if (encoded == 0L) TrimEstimate(TrimKind.CUT, 0.0) else TrimEstimate(TrimKind.SMART, encoded.toDouble() / TRIM_FPS)
}

/** The page's line about what Save does. */
fun trimEstimateText(e: TrimEstimate): String {
    val secs = max(1L, jsRound(e.encodeSeconds))
    return when (e.kind) {
        TrimKind.NONE -> "No change."
        TrimKind.CUT -> "No video re-encode: frames are only dropped at the start or cut at the end."
        TrimKind.SMART -> "Smart re-encode: about $secs s of video is encoded again, the rest is kept."
        TrimKind.FULL -> "Full re-encode: about $secs s of video (nothing of the current encode can be kept)."
        TrimKind.AUDIO -> "Audio re-encode: about $secs s of audio from the original; the video isn't touched."
    }
}

/** The body of `POST /api/items/{id}/trim` (an end at the original's end is sent as null: to the end). */
fun trimBody(view: ItemTrim, range: TrimRange): JsonObject = JsonObject(
    mapOf(
        "videoStartMs" to JsonPrimitive(range.startMs),
        "videoEndMs" to if (range.endMs >= view.originalMs) JsonNull else JsonPrimitive(range.endMs),
    ),
)

/** A position on the timeline (0..1 of its width) as ms on the original's timeline. */
fun fractionToMs(fraction: Double, view: ItemTrim): Long = jsRound(fraction.coerceIn(0.0, 1.0) * view.originalMs)

/** A time on the original's timeline as a position on the timeline (0..1). */
fun msToFraction(ms: Double, view: ItemTrim): Double =
    if (view.originalMs <= 0) 0.0 else (ms / view.originalMs).coerceIn(0.0, 1.0)

/** The player's position (seconds into the current version) on the original's timeline, in ms. */
fun playheadMs(view: ItemTrim, currentTimeS: Double): Double = view.videoStartMs + max(0.0, currentTimeS) * 1000

/** "Set start": the start moved to the player's position, within [moveStart]'s limits. */
fun startAtPlayhead(range: TrimRange, player: ItemTrim, currentTimeS: Double): TrimRange =
    moveStart(range, playheadMs(player, currentTimeS))

/** "Set end": the end moved to the player's position, within [moveEnd]'s limits on the timeline [view]. */
fun endAtPlayhead(range: TrimRange, player: ItemTrim, currentTimeS: Double, view: ItemTrim): TrimRange =
    moveEnd(range, playheadMs(player, currentTimeS), view)

/**
 * What Preview plays from the current version (no encode): the part of the selection the current encode has, in
 * seconds of the current version, or null if it has none of it.
 */
fun previewSpan(view: ItemTrim, range: TrimRange): PreviewSpan? {
    val cur = currentRange(view)
    val from = max(range.startMs, cur.startMs)
    val to = min(range.endMs, cur.endMs)
    if (to <= from) return null
    return PreviewSpan((from - cur.startMs) / 1000.0, (to - cur.startMs) / 1000.0)
}

/** What "Preview end" plays: the selection's last [lastMs], mapped like [previewSpan]. */
fun previewEndSpan(view: ItemTrim, range: TrimRange, lastMs: Long = PREVIEW_END_MS): PreviewSpan? =
    previewSpan(view, TrimRange(max(range.startMs, range.endMs - lastMs), range.endMs))

// ---- The audio trim ----

/**
 * The current audio selection: the audio trim; without one, a video's audio-only file follows its video trim and
 * an audio item has the whole original.
 */
fun audioRange(view: ItemTrim, video: Boolean): TrimRange {
    val start = view.audioStartMs
    if (start != null) return TrimRange(start, view.audioEndMs ?: view.originalMs)
    return if (video) currentRange(view) else TrimRange(0, view.originalMs)
}

/**
 * What the item page's player plays, as a view whose video range is the player's span on the original's timeline:
 * a video's current version (its video trim), or an audio item's audio.m4a (its audio trim).
 */
fun playerView(view: ItemTrim, video: Boolean): ItemTrim {
    if (video) return view
    val r = audioRange(view, false)
    return ItemTrim(videoStartMs = r.startMs, videoEndMs = if (r.endMs >= view.originalMs) null else r.endMs, originalMs = view.originalMs)
}

/** What saving an audio selection does: nothing, or an audio encode of its length from the original. */
fun audioEstimate(view: ItemTrim, video: Boolean, range: TrimRange): TrimEstimate {
    val cur = audioRange(view, video)
    val endSame = range.endMs == cur.endMs || (range.endMs >= view.originalMs && cur.endMs >= view.originalMs)
    // a video without an audio trim follows its video trim: choosing that same range still sets one
    if (range.startMs == cur.startMs && endSame && (view.audioStartMs != null || !video)) return TrimEstimate(TrimKind.NONE, 0.0)
    return TrimEstimate(TrimKind.AUDIO, max(0L, range.endMs - range.startMs) / 1000.0)
}

/** The body of `POST /api/items/{id}/trim` for an audio selection; [range] null removes the audio trim. */
fun audioTrimBody(view: ItemTrim, range: TrimRange?): JsonObject {
    if (range == null) return JsonObject(mapOf("audioStartMs" to JsonNull))
    return JsonObject(
        mapOf(
            "audioStartMs" to JsonPrimitive(range.startMs),
            "audioEndMs" to if (range.endMs >= view.originalMs) JsonNull else JsonPrimitive(range.endMs),
        ),
    )
}
