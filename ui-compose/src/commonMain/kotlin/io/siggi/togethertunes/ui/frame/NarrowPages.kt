package io.siggi.togethertunes.ui.frame

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.NavEntry
import io.siggi.togethertunes.shared.viewmodel.NavState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

// The narrow layout's screen changes animate like a platform navigation stack: Material's shared axis X (the new
// screen comes in from the right as the old one goes to the left, both fading; the reverse going back). A tab
// switch just shows the tab's screen (as Material's bottom navigation may), and so does a new query on the search
// screen (its field stays). With the platform's back gesture ([LocalBackGesture], Android 14+'s predictive back) the
// screen below shows behind while the finger moves; letting go goes back, cancelling returns.

/** One screen of a narrow tab: [entry] with [depth] screens below it in [tab]'s stack. */
internal data class NarrowPage(val tab: MobileTab, val depth: Int, val entry: NavEntry) {
    /** The search screen keeps its page when its query changes. */
    val contentKey: Any
        get() = if (entry is NavEntry.Screen && entry.route is Route.Search) Triple(tab, depth, "search") else this
}

/** The platform's back gesture with its progress (Android's predictive back); none on the desktop. */
interface BackGesture {
    /**
     * While [enabled], the back gesture runs [onBack] with its progress (0 to 1): the flow ends when the gesture is
     * let go (back), and fails with a [CancellationException] when it is cancelled.
     */
    @Composable
    fun Handler(enabled: Boolean, onBack: suspend (progress: Flow<Float>) -> Unit)
}

/** The back gesture of the platform (null: none, e.g. the desktop). */
val LocalBackGesture = staticCompositionLocalOf<BackGesture?> { null }

/** How long a screen change takes (Material's shared axis). */
internal const val PAGE_MS = 300

/**
 * The narrow layout's screen ([nav]'s shown tab's top) through the transitions above; [content] draws a page. The
 * back gesture goes one screen back with [FrameActions.narrowBack].
 */
@Composable
internal fun NarrowPages(nav: NavState, actions: FrameActions, content: @Composable (NarrowPage) -> Unit) {
    // A tab switch: the tab's own pages, without an animation.
    key(nav.tab) {
        val stack = nav.stack(nav.tab)
        val page = NarrowPage(nav.tab, stack.size - 1, stack.last())
        val below = if (stack.size > 1) NarrowPage(nav.tab, stack.size - 2, stack[stack.size - 2]) else null
        val pages = remember { SeekableTransitionState(page) }
        val currentPage by rememberUpdatedState(page)
        LaunchedEffect(page) { pages.animateTo(page) }
        val scope = rememberCoroutineScope()
        val reduceMotion = LocalReduceMotion.current
        LocalBackGesture.current?.Handler(enabled = below != null) { progress ->
            val target = below ?: return@Handler
            try {
                progress.collect { f -> if (!reduceMotion) pages.seekTo(f.coerceIn(0f, 1f), target) }
            } catch (e: CancellationException) {
                // Cancelled: back to the screen shown.
                scope.launch { pages.animateTo(currentPage) }
                throw e
            }
            actions.narrowBack()
        }
        val transition = rememberTransition(pages, label = "narrow.pages")
        transition.AnimatedContent(
            modifier = Modifier.testTag("narrow.pages"),
            transitionSpec = { pageTransition(initialState, targetState, reduceMotion) },
            contentKey = { it.contentKey },
        ) { p -> content(p) }
    }
}

/** Forward (deeper): in from the right; back: in from the left; the same depth: a cross-fade. */
private fun pageTransition(from: NarrowPage, to: NarrowPage, reduceMotion: Boolean): ContentTransform {
    if (reduceMotion) return EnterTransition.None togetherWith ExitTransition.None
    val slide = tween<androidx.compose.ui.unit.IntOffset>(PAGE_MS, easing = FastOutSlowInEasing)
    // The outgoing screen fades out over the first 30 %, the incoming one in over the rest (Material's shared axis).
    val fadeOutSpec = tween<Float>(PAGE_MS * 3 / 10, easing = LinearEasing)
    val fadeInSpec = tween<Float>(PAGE_MS * 7 / 10, delayMillis = PAGE_MS * 3 / 10, easing = LinearEasing)
    // Material's 30 dp, as a share of the width.
    val shift = { w: Int -> w / 12 }
    return when {
        to.depth > from.depth ->
            (slideInHorizontally(slide) { shift(it) } + fadeIn(fadeInSpec)) togetherWith
                (slideOutHorizontally(slide) { -shift(it) } + fadeOut(fadeOutSpec))
        to.depth < from.depth ->
            (slideInHorizontally(slide) { -shift(it) } + fadeIn(fadeInSpec)) togetherWith
                (slideOutHorizontally(slide) { shift(it) } + fadeOut(fadeOutSpec))
        else -> fadeIn(fadeInSpec) togetherWith fadeOut(fadeOutSpec)
    }
}
