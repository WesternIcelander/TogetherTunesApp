package io.siggi.togethertunes.shared.viewmodel

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// The profile picture crop (the web's `avatarcrop.ts`, ui.md#profile-pictures): a square anywhere in the image, in the
// image's own pixels, with the whole image shown scaled to fit ([AvatarCrop.fitScale] display px per source px).
// Pure maths; the crop screens of both platforms draw it.

/** A square in the image's own pixels. */
data class Crop(val x: Int, val y: Int, val size: Int)

/** A corner handle of the square. */
enum class CropCorner { NW, NE, SW, SE }

/** What a press grabs: a corner, the square itself (a move), or nothing (null). */
sealed class CropGrab {
    data class Corner(val corner: CropCorner) : CropGrab()

    data object Move : CropGrab()
}

/** A key on the focused square. */
enum class CropKey { LEFT, RIGHT, UP, DOWN }

object AvatarCrop {
    /** The smallest square, in source pixels (smaller images: their short side). */
    const val MIN_CROP = 32

    /** The largest picture uploaded (the server makes 256×256 from it). */
    const val MAX_UPLOAD = 512

    /** The scale that shows an [iw]×[ih] image whole inside a [boxW]×[boxH] area (small images are enlarged). */
    fun fitScale(iw: Int, ih: Int, boxW: Double, boxH: Double): Double {
        if (iw <= 0 || ih <= 0 || boxW <= 0 || boxH <= 0) return 1.0
        return min(boxW / iw, boxH / ih)
    }

    /** The smallest square size this image allows. */
    fun minSize(iw: Int, ih: Int): Int = max(1, min(MIN_CROP, min(iw, ih)))

    /** The largest centred square: the starting crop. */
    fun initialCrop(iw: Int, ih: Int): Crop {
        val size = max(1, min(iw, ih))
        return Crop(floorDiv2(iw - size), floorDiv2(ih - size), size)
    }

    /** [c] made valid: whole pixels, at least [minSize], inside the image. */
    fun clampCrop(x: Double, y: Double, size: Double, iw: Int, ih: Int): Crop {
        val mx = max(1, min(iw, ih))
        val s = clamp(jsRound(size), minSize(iw, ih), mx)
        return Crop(clamp(jsRound(x), 0, iw - s), clamp(jsRound(y), 0, ih - s), s)
    }

    fun clampCrop(c: Crop, iw: Int, ih: Int): Crop = clampCrop(c.x.toDouble(), c.y.toDouble(), c.size.toDouble(), iw, ih)

    /** The crop moved by ([dx], [dy]) source pixels from [start] (a drag inside it); stays inside the image. */
    fun moveCrop(start: Crop, dx: Double, dy: Double, iw: Int, ih: Int): Crop =
        clampCrop(start.x + dx, start.y + dy, start.size.toDouble(), iw, ih)

    /**
     * The crop resized by dragging [corner] by ([dx], [dy]) source pixels from [start]: the opposite corner stays, the
     * square grows by the drag's component along the diagonal, never past the image's edges and never below [minSize].
     */
    fun resizeCorner(start: Crop, corner: CropCorner, dx: Double, dy: Double, iw: Int, ih: Int): Crop {
        val right = start.x + start.size
        val bottom = start.y + start.size
        val sx = if (corner == CropCorner.NE || corner == CropCorner.SE) 1 else -1
        val sy = if (corner == CropCorner.SW || corner == CropCorner.SE) 1 else -1
        val ax = if (sx > 0) start.x else right
        val ay = if (sy > 0) start.y else bottom
        val roomX = if (sx > 0) iw - ax else ax
        val roomY = if (sy > 0) ih - ay else ay
        val mx = max(1, min(roomX, roomY))
        val wanted = start.size + (sx * dx + sy * dy) / 2
        val size = clamp(jsRound(wanted), min(minSize(iw, ih), mx), mx)
        return Crop(if (sx > 0) ax else ax - size, if (sy > 0) ay else ay - size, size)
    }

    /** How far one arrow key moves or resizes the square: about 1% of the image's short side, at least 1 px. */
    fun keyStep(iw: Int, ih: Int): Int = max(1, jsRound(min(iw, ih) / 100.0))

    /** The crop after an arrow key: it moves; with Shift it resizes around its centre (Right/Down grow it). */
    fun keyCrop(c: Crop, key: CropKey, shift: Boolean, iw: Int, ih: Int): Crop {
        val step = keyStep(iw, ih)
        val dx = when (key) { CropKey.LEFT -> -1; CropKey.RIGHT -> 1; else -> 0 }
        val dy = when (key) { CropKey.UP -> -1; CropKey.DOWN -> 1; else -> 0 }
        if (!shift) return moveCrop(c, (dx * step).toDouble(), (dy * step).toDouble(), iw, ih)
        val grow = (if (dx > 0 || dy > 0) 1 else -1) * 2 * step
        val mx = max(1, min(iw, ih))
        val size = clamp(c.size + grow, minSize(iw, ih), mx)
        val half = (size - c.size) / 2.0
        return clampCrop(c.x - half, c.y - half, size.toDouble(), iw, ih)
    }

    /**
     * What a press at ([px], [py]) display pixels (from the shown image's top-left) grabs: a corner within [grab] px of
     * it, the square itself, or nothing.
     */
    fun hitTest(c: Crop, scale: Double, px: Double, py: Double, grab: Double): CropGrab? {
        val left = c.x * scale
        val top = c.y * scale
        val size = c.size * scale
        val corners = listOf(
            Triple(CropCorner.NW, left, top), Triple(CropCorner.NE, left + size, top),
            Triple(CropCorner.SW, left, top + size), Triple(CropCorner.SE, left + size, top + size),
        )
        var best: CropCorner? = null
        var bestDist = Double.POSITIVE_INFINITY
        for ((name, cx, cy) in corners) {
            val d = max(abs(px - cx), abs(py - cy))
            if (d <= grab && d < bestDist) {
                best = name
                bestDist = d
            }
        }
        if (best != null) return CropGrab.Corner(best)
        if (px >= left && px <= left + size && py >= top && py <= top + size) return CropGrab.Move
        return null
    }

    /** The uploaded picture's width and height: the square's size, at most [MAX_UPLOAD]. */
    fun uploadSize(c: Crop): Int = max(1, min(c.size, MAX_UPLOAD))

    /** The square as a screen reader hears it. */
    fun cropText(c: Crop, iw: Int, ih: Int): String = "${c.size} by ${c.size} pixels at ${c.x}, ${c.y} of $iw by $ih"

    /** The grab distance (display px): bigger for fingers. */
    const val GRAB_MOUSE = 12.0
    const val GRAB_TOUCH = 24.0

    private fun clamp(v: Int, lo: Int, hi: Int): Int = if (v < lo) lo else if (v > hi) hi else v

    private fun floorDiv2(v: Int): Int = floor(v / 2.0).toInt()

    /** JavaScript's `Math.round` (halves up). */
    private fun jsRound(x: Double): Int = floor(x + 0.5).roundToInt()
}
