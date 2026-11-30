package io.siggi.togethertunes.ui.frame

import android.view.PointerIcon as AndroidPointerIcon
import androidx.compose.ui.input.pointer.PointerIcon

/** A mouse on Android: the system's null pointer type hides it. */
internal actual fun hiddenPointerIcon(): PointerIcon = PointerIcon(AndroidPointerIcon.TYPE_NULL)
