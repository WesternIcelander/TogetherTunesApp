package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.OverlayFrame
import io.siggi.togethertunes.shared.api.model.OverlayLayout
import io.siggi.togethertunes.shared.api.model.OverlaySettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.TimelineState
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// The Now Playing View and the narrow Now Playing tab (ui.md "Now Playing View", "Show QR code", the Now Playing
// tab): ports of the web's `overlayshow.ts` (when the stream shows the QR overlay, where the output frame lies
// over the shown video or card, the QR's modules), `panels.ts AutoHide` (the view's player bar hides 5 s after
// the last mouse move or tap) and `mobile.ts nowPlayerSize` (the narrow full-screen player's artwork or video).

/** A rectangle (output-frame pixels, or the view's dp / pt for [frameRect]). */
data class LayoutRect(val x: Double, val y: Double, val width: Double, val height: Double)

/**
 * Whether the stream shows the QR overlay at this moment (`overlayshow.ts overlayShown`, the rule of OverlayCards /
 * OverlayDecisions):
 * - the server's switch off, or mode `off`: never;
 * - nothing playing (the queue-empty card): in `always` and `idleOnly`;
 * - otherwise only in `always`: the paused card and the loading card (an entry not ready yet) always have it; a
 *   playing entry per its recorded decision: shown as a card (an audio item, a video played as audio or
 *   audio-only) with `cards` or `video`, played as video only with `video` (movies and shows are always `off`).
 */
fun overlayShown(state: RoomState?, layout: OverlayLayout?): Boolean {
    if (state == null || layout == null || !layout.enabled) return false
    val mode = layout.mode
    if (mode != "always" && mode != "idleOnly") return false
    val c = state.current
    if (c == null || state.timeline.state == TimelineState.IDLE) return true
    if (mode != "always") return false
    if (state.timeline.state != TimelineState.PLAYING) return true // the paused card
    if (c.status != "ready") return true // the loading card
    val d = c.overlay
    val asCard = c.audioOnly || c.item.kind != "video" || c.item.presentAsAudio
    return if (asCard) d == "cards" || d == "video" else d == "video"
}

/** What the layout depends on in the room state: load it again when this changes (slug, overlay settings). */
fun overlayLayoutKey(roomId: String, slug: String, overlay: OverlaySettings?): String =
    roomId + "|" + slug + "|" + (overlay?.toString() ?: "")

/**
 * Where the output frame lies in [box] (`overlayshow.ts frameRect`). [media] is the shown video's own size, or
 * null for the card. The stream fits the video into the frame (letterboxed or pillarboxed), so the frame is the
 * output-aspect rectangle around the video as it shows (fitted into the box); a card fills a frame-aspect
 * rectangle fitted into the box. When the frame around the video wouldn't fit the box, the frame-aspect
 * rectangle fitted into the box is used.
 */
fun frameRect(box: LayoutRect, frame: OverlayFrame, media: Pair<Double, Double>? = null): LayoutRect {
    val aspect = frame.width / frame.height
    val fitted = contain(box, aspect)
    if (media == null || media.first <= 0 || media.second <= 0) return fitted
    val shown = contain(box, media.first / media.second)
    val w: Double
    val h: Double
    if (shown.width / shown.height < aspect) {
        h = shown.height
        w = h * aspect
    } else {
        w = shown.width
        h = w / aspect
    }
    if (w > box.width + 0.5 || h > box.height + 0.5) return fitted
    return LayoutRect(shown.x + (shown.width - w) / 2, shown.y + (shown.height - h) / 2, w, h)
}

private fun contain(box: LayoutRect, aspect: Double): LayoutRect {
    if (box.width <= 0 || box.height <= 0) return LayoutRect(box.x, box.y, 0.0, 0.0)
    var w = box.width
    var h = w / aspect
    if (h > box.height) {
        h = box.height
        w = h * aspect
    }
    return LayoutRect(box.x + (box.width - w) / 2, box.y + (box.height - h) / 2, w, h)
}

/** One horizontal run of drawn modules (`1`s) in a QR row, in module units (`overlayshow.ts modulePath`'s subpaths). */
data class ModuleRun(val x: Int, val y: Int, val length: Int)

/** The matrix's `1` modules as horizontal runs, one rectangle each. */
fun moduleRuns(rows: List<String>): List<ModuleRun> {
    val runs = ArrayList<ModuleRun>()
    for ((y, row) in rows.withIndex()) {
        var x = 0
        while (x < row.length) {
            if (row[x] != '1') {
                x++
                continue
            }
            val start = x
            while (x < row.length && row[x] == '1') x++
            runs += ModuleRun(start, y, x - start)
        }
    }
    return runs
}

/** A colour (each 0..255, [alpha] 0..1). */
data class CssColor(val red: Int, val green: Int, val blue: Int, val alpha: Double = 1.0) {
    /** As 0xAARRGGBB. */
    val argb: Long
        get() = ((alpha.coerceIn(0.0, 1.0) * 255 + 0.5).toLong() shl 24) or (red.toLong() shl 16) or (green.toLong() shl 8) or blue.toLong()
}

/** The layout's CSS colours (`rgba(r, g, b, a)` or `rgb(r, g, b)`); [fallback] when it can't be read. */
fun parseCssRgba(css: String, fallback: CssColor): CssColor {
    val m = Regex("""^\s*rgba?\(\s*([0-9.]+)\s*,\s*([0-9.]+)\s*,\s*([0-9.]+)\s*(?:,\s*([0-9.]+)\s*)?\)\s*$""").find(css) ?: return fallback
    val (r, g, b) = m.destructured
    val a = m.groupValues[4]
    fun channel(s: String) = s.toDoubleOrNull()?.let { it.coerceIn(0.0, 255.0).toInt() }
    return CssColor(
        channel(r) ?: return fallback,
        channel(g) ?: return fallback,
        channel(b) ?: return fallback,
        if (a.isEmpty()) 1.0 else a.toDoubleOrNull()?.coerceIn(0.0, 1.0) ?: return fallback,
    )
}

/** How long the Now Playing View's player bar stays after the last mouse move or tap (ms; ui.md). */
const val NOW_VIEW_HIDE_MS = 5000L

/**
 * The Now Playing View's auto-hiding player bar (`panels.ts AutoHide`): shown while the mouse moved (or the screen
 * was tapped, or a key pressed) within the last [delayMs], or while something holds it (the pointer over the bar,
 * one of its menus open, keyboard focus in it); hidden otherwise, the cursor over the video with it. Times are ms
 * on any one clock.
 */
class AutoHide(val delayMs: Long = NOW_VIEW_HIDE_MS) {
    private var last: Long? = null

    /** A mouse move, tap or key press at [now]: the bar shows for another [delayMs]. */
    fun activity(now: Long) {
        last = now
    }

    /** Whether the bar shows at [now]; [hold]: the pointer is over it, a menu of it is open, or it has keyboard focus. */
    fun shown(now: Long, hold: Boolean = false): Boolean {
        if (hold) return true
        val l = last ?: return false
        return now - l < delayMs
    }

    /** How long until the bar hides at [now] (0: hidden already). */
    fun remaining(now: Long): Long {
        val l = last ?: return 0
        return max(0L, delayMs - (now - l))
    }
}

/** The narrow Now Playing player's media: the space above the controls, a video's height, the artwork's side. */
data class NowPlayerSize(val area: Int, val height: Int, val artwork: Int)

/**
 * The narrow Now Playing player (`mobile.ts nowPlayerSize`; ui.md, the Now Playing tab): the screen between the top
 * bar and the tabs ([available], [width]), the controls at its bottom ([controls] high), the video or artwork
 * centred in the space above them, shrunk to fit so the controls are never pushed off. A **video** ([media] its
 * size, null before it is known: 16:9) is as wide as the screen at the height that width needs, at most the area
 * (a tall video is letterboxed at the sides). Without a video, the **artwork** is a square with [margin] around
 * it, as large as the width and the area allow.
 */
fun nowPlayerSize(width: Double, available: Double, controls: Double, margin: Double, video: Boolean, media: Pair<Double, Double>? = null): NowPlayerSize {
    val w = max(0.0, width)
    val area = max(0.0, available - controls)
    if (video) {
        val ratio = if (media != null && media.first > 0 && media.second > 0) media.second / media.first else 9.0 / 16.0
        return NowPlayerSize(floor(area).toInt(), floor(min(w * ratio, area)).toInt(), 0)
    }
    val artwork = max(0.0, min(w - 2 * margin, area - 2 * margin))
    return NowPlayerSize(floor(area).toInt(), 0, floor(artwork).toInt())
}

/** The artwork's margin on the narrow Now Playing player: 24 (dp / pt), 12 on windows under 500 high (as the web's 1.5rem / 0.75rem). */
fun nowPlayerMargin(windowHeight: Double): Double = if (windowHeight < 500) 12.0 else 24.0
