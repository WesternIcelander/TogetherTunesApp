package io.siggi.togethertunes.desktop

import java.awt.GraphicsEnvironment

/**
 * Fits the window to the screen (test VMs, 2026-12-02: the first window ran off a 1024×768 screen): its size is
 * at most the screen's usable area (the screen without the taskbar, dock or panels), at least the window's
 * minimum, and its position keeps it inside that area (centred when there is none yet). All in AWT's units,
 * which are Compose's dp on the desktop (the OS's scale applied).
 */
internal object WindowFit {
    const val DEFAULT_WIDTH = 1280
    const val DEFAULT_HEIGHT = 820
    const val MIN_WIDTH = 640
    const val MIN_HEIGHT = 480

    data class Area(val x: Int, val y: Int, val width: Int, val height: Int)

    /**
     * The window's place for [width] × [height] in [usable] (null: unknown, e.g. headless; then nothing is
     * changed). [x] / [y]: where it was (a restored position), kept as far as it stays inside; null centres it.
     */
    fun fit(width: Int, height: Int, usable: Area?, x: Int? = null, y: Int? = null): Area? {
        usable ?: return null
        val w = width.coerceAtMost(usable.width).coerceAtLeast(MIN_WIDTH)
        val h = height.coerceAtMost(usable.height).coerceAtLeast(MIN_HEIGHT)
        val left = x?.let { clampInto(it, w, usable.x, usable.width) } ?: (usable.x + (usable.width - w) / 2).coerceAtLeast(usable.x)
        val top = y?.let { clampInto(it, h, usable.y, usable.height) } ?: (usable.y + (usable.height - h) / 2).coerceAtLeast(usable.y)
        return Area(left, top, w, h)
    }

    /** [pos] moved so [size] from it stays within [start] .. [start] + [length] (the start wins when it can't). */
    private fun clampInto(pos: Int, size: Int, start: Int, length: Int): Int =
        pos.coerceAtMost(start + length - size).coerceAtLeast(start)

    /** The main screen's usable area, or null when there is no screen. */
    fun usableArea(): Area? = try {
        if (GraphicsEnvironment.isHeadless()) null
        else GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds.let { Area(it.x, it.y, it.width, it.height) }
            .takeIf { it.width > 0 && it.height > 0 }
    } catch (_: Exception) {
        null
    }
}
