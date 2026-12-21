package io.siggi.togethertunes.ui.frame

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import io.siggi.togethertunes.shared.viewmodel.KeyName
import io.siggi.togethertunes.shared.viewmodel.PlaybackKey
import io.siggi.togethertunes.shared.viewmodel.PlaybackKeys

// Accessibility helpers (PLAN.md A9 "Accessibility"): the playback keys, heights that grow with the font scale, and
// the system's reduced motion.

/**
 * The system asks for reduced motion: the app's own animations (fades) jump to their end. On Android the system's
 * animation scale already does this for every Compose animation; the desktop app reads its OS's setting and provides it.
 */
val LocalReduceMotion = compositionLocalOf { false }

/** [spec], or no animation at all under [LocalReduceMotion]. */
@Composable
fun <T> motion(spec: FiniteAnimationSpec<T>): FiniteAnimationSpec<T> = if (LocalReduceMotion.current) snap() else spec

/** A fixed [height] that grows with the font scale (a bar holding text keeps its text whole at large sizes). */
@Composable
fun Modifier.textHeight(height: Dp): Modifier = this.height(height * LocalDensity.current.fontScale.coerceAtLeast(1f))

/** The [PlaybackKey] of a key press ([KeyEventType.KeyDown]), or null. Ctrl or Cmd is the command key. */
fun playbackKeyOf(e: KeyEvent): PlaybackKey? {
    if (e.type != KeyEventType.KeyDown) return null
    val name = when (e.key) {
        Key.Spacebar -> KeyName.SPACE
        Key.DirectionLeft -> KeyName.LEFT
        Key.DirectionRight -> KeyName.RIGHT
        Key.DirectionUp -> KeyName.UP
        Key.DirectionDown -> KeyName.DOWN
        else -> return null
    }
    return PlaybackKeys.of(name, command = e.isCtrlPressed || e.isMetaPressed, alt = e.isAltPressed, shift = e.isShiftPressed)
}

/**
 * The frame's keyboard root around [content]: the playback keys ([PlaybackKeys]) for every key press nobody inside
 * used, except while a text field is being typed in (the field keeps its spaces and arrows, as on the Mac), and a focus
 * target that holds the keyboard whenever nothing inside has it (at the start, and after the focused control went
 * away), so the keys work without clicking first. [onKey] says whether the key did something. [onHistoryKey] gets
 * Alt+← / Alt+→ ([historyKeyOf]).
 */
/**
 * Back or forward from a key press: Alt+← / Alt+→ (Windows' and Linux's browser keys); true: forward, false: back,
 * null: another key.
 */
fun historyKeyOf(e: KeyEvent): Boolean? {
    if (e.type != KeyEventType.KeyDown || !e.isAltPressed || e.isCtrlPressed || e.isMetaPressed || e.isShiftPressed) return null
    return when (e.key) {
        Key.DirectionLeft -> false
        Key.DirectionRight -> true
        else -> null
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun KeyboardRoot(
    onKey: (PlaybackKey) -> Boolean,
    modifier: Modifier = Modifier,
    onHistoryKey: (forward: Boolean) -> Boolean = { false },
    content: @Composable () -> Unit,
) {
    // A text field inside is being typed in while its input session runs (they start through this interceptor).
    val typing = remember { TypingWatch() }
    val requester = remember { FocusRequester() }
    val key by rememberUpdatedState(onKey)
    val historyKey by rememberUpdatedState(onHistoryKey)
    var lost by remember { mutableStateOf(0) }
    LaunchedEffect(lost) { runCatching { requester.requestFocus() } }
    Box(
        modifier
            // Alt+← / Alt+→ go back and forward before anything inside sees them, also from a text field (as in a
            // browser on Windows and Linux, whose fields don't use them; the Mac app is SwiftUI).
            .onPreviewKeyEvent { e -> historyKeyOf(e)?.let { historyKey(it) } ?: false }
            .onKeyEvent { e ->
                if (typing.sessions > 0) return@onKeyEvent false
                playbackKeyOf(e)?.let { key(it) } ?: false
            }
            .onFocusChanged { if (!it.hasFocus) lost++ }
            .focusRequester(requester)
            .focusTarget(),
    ) {
        InterceptPlatformTextInput(typing, content)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
private class TypingWatch : PlatformTextInputInterceptor {
    var sessions = 0

    override suspend fun interceptStartInputMethod(request: PlatformTextInputMethodRequest, nextHandler: PlatformTextInputSession): Nothing {
        sessions++
        try {
            nextHandler.startInputMethod(request)
        } finally {
            sessions--
        }
    }
}
