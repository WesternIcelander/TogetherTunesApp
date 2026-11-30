package io.siggi.togethertunes.ui.frame

import androidx.compose.ui.input.pointer.PointerIcon
import java.awt.Point
import java.awt.Toolkit
import java.awt.image.BufferedImage

private val hidden: PointerIcon by lazy {
    try {
        PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "hidden"))
    } catch (_: Exception) {
        // Headless (tests): the default pointer.
        PointerIcon.Default
    }
}

internal actual fun hiddenPointerIcon(): PointerIcon = hidden
