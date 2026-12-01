package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.layout.PinnableContainer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.dropBefore

// Reordering a list by dragging its rows (ui.md "Library rules": a playlist's entries, the playlists in the
// sidebar): a row dragged with the mouse (on touch: after a long press) shows, while it moves, a line before the
// row it would land before (or after the last one), as the web's drop zones do; the list scrolls near its edges.
// Where it lands follows the shared `dropBefore` rule; what a drop does is the caller's (the shared view models).

/** Where a dragged row would land: before the row [before], or at the end (null). */
data class DropLine(val before: String?)

/** Where a drag that follows the pointer reports to (a list's own [ReorderState], or the frame's drag). */
interface DragSink {
    /** The pointer is at [root] (the window's coordinates); false: the drag went on elsewhere (stop following it). */
    fun moveTo(root: Offset): Boolean

    /** Let go. */
    fun drop()

    /** The pointer went away. */
    fun cancel()
}

/**
 * The drag of one reorderable list. [keys] are the rows that take part, in their order (set while composing);
 * [onDrop] gets the rows dragged and where they land. [list] scrolls near its edges while a row is dragged.
 */
@Stable
class ReorderState(private val list: LazyListState?) : DragSink {
    /** The rows being dragged, or null. */
    var dragging: List<String>? by mutableStateOf(null)
        private set

    /** Where they would land now. */
    var line: DropLine? by mutableStateOf(null)
        private set

    var keys: List<String> = emptyList()
    var onDrop: (moved: List<String>, before: String?) -> Unit = { _, _ -> }

    internal val rows = HashMap<String, LayoutCoordinates>()
    internal var container: LayoutCoordinates? = null
    /** Where the pointer is (the window's y), as state: the scrolling near the edges waits for it to get there. */
    private var lastY by mutableFloatStateOf(Float.NaN)

    /** A drag from elsewhere (the frame's) is over the list: [line] shows where it lands. */
    var hovering: Boolean by mutableStateOf(false)
        private set

    /** Starts dragging [moved] (from the row under the pointer). */
    fun start(moved: List<String>) {
        dragging = moved
        line = null
        lastY = Float.NaN
    }

    /** The pointer is at [rootY] (the window's coordinates). */
    fun moveTo(rootY: Float) {
        lastY = rootY
        if (dragging == null) return
        line = DropLine(landing(rootY))
    }

    override fun moveTo(root: Offset): Boolean {
        moveTo(root.y)
        return true
    }

    /** A drag of the frame's is over the list at [rootY]: the line shows where it would land. */
    fun hover(rootY: Float) {
        lastY = rootY
        hovering = true
        line = DropLine(landing(rootY))
    }

    /** The frame's drag left the list (or ended). */
    fun clearHover() {
        if (!hovering) return
        hovering = false
        if (dragging == null) line = null
    }

    /** Where a drop at [rootY] lands now (before a row, null: the end). */
    fun landingAt(rootY: Float): String? = landing(rootY)

    /** Let go: [onDrop] with where it lands (nothing when it was never over the list). */
    override fun drop() {
        val moved = dragging
        val l = line
        dragging = null
        line = null
        if (moved != null && l != null) onDrop(moved, l.before)
    }

    override fun cancel() {
        dragging = null
        hovering = false
        line = null
    }

    /** The frame's drag that started on this list ended: the rows aren't faded any more. */
    fun endOrigin() {
        dragging = null
        if (!hovering) line = null
    }

    /** The row [rootY] is over (by the rows shown): before it, or before the next one on its lower half. */
    private fun landing(rootY: Float): String? {
        val shown = keys.mapNotNull { k -> rows[k]?.takeIf { it.isAttached }?.let { k to it.boundsInRoot() } }
        if (shown.isEmpty()) return null
        val over = shown.firstOrNull { (_, b) -> rootY >= b.top && rootY < b.bottom }
        return when {
            over != null -> dropBefore(keys, over.first, rootY >= over.second.center.y)
            rootY < shown.first().second.top -> shown.first().first
            else -> dropBefore(keys, shown.last().first, true)
        }
    }

    /** The pointer is near the list's top or bottom edge (where dragging scrolls it). */
    internal fun nearEdge(): Boolean {
        if (list == null || lastY.isNaN()) return false
        val c = container?.takeIf { it.isAttached } ?: return false
        val b = c.boundsInRoot()
        val edge = minOf(48f, b.height / 4)
        return lastY < b.top + edge || lastY > b.bottom - edge
    }

    /** One step of scrolling near the list's edges while dragging; true while it scrolls. */
    internal suspend fun autoScroll(): Boolean {
        val l = list ?: return false
        val c = container?.takeIf { it.isAttached } ?: return false
        if ((dragging == null && !hovering) || lastY.isNaN()) return false
        val b = c.boundsInRoot()
        val edge = minOf(48f, b.height / 4)
        val delta = when {
            lastY < b.top + edge -> -(b.top + edge - lastY).coerceAtMost(edge) / 3
            lastY > b.bottom - edge -> (lastY - (b.bottom - edge)).coerceAtMost(edge) / 3
            else -> 0f
        }
        if (delta == 0f) return false
        val moved = l.scrollBy(delta)
        if (hovering) line = DropLine(landing(lastY)) else moveTo(lastY)
        return moved != 0f
    }
}

/** A [ReorderState] for [list], kept while the list shows. */
@Composable
fun rememberReorderState(list: LazyListState?): ReorderState {
    val state = remember(list) { ReorderState(list) }
    val dragging = state.dragging != null || state.hovering
    LaunchedEffect(state, dragging) {
        while (dragging) {
            // Frames only while the pointer is near an edge (no frames at all otherwise, so the window can idle).
            snapshotFlow { state.nearEdge() }.first { it }
            withFrameNanos { }
            state.autoScroll()
        }
    }
    return state
}

/** The list a [ReorderState] scrolls (its bounds decide the edges). */
fun Modifier.reorderContainer(state: ReorderState): Modifier = onPlaced { state.container = it }

/**
 * A row of a reorderable list: where it is (for where a drag lands), the drop line before it (or after it, the
 * last row, for the end), and faded while it is dragged.
 */
fun Modifier.reorderRow(state: ReorderState, key: String): Modifier = composed {
    val color = MaterialTheme.colorScheme.primary
    val line = state.line
    val dragged = state.dragging?.contains(key) == true
    val last = state.keys.lastOrNull() == key
    this
        .onPlaced { state.rows[key] = it }
        .alpha(if (dragged) 0.4f else 1f)
        .drawWithContent {
            drawContent()
            if (line == null) return@drawWithContent
            val h = 2.dp.toPx()
            if (line.before == key) drawRect(color, Offset.Zero, Size(size.width, h))
            if (line.before == null && last) drawRect(color, Offset(0f, size.height - h), Size(size.width, h))
        }
}

/** How a press ended: let go ([inside] the row), taken by someone else (a scroll), or dragged past the touch slop. */
internal sealed class PressEnd {
    data class Up(val change: PointerInputChange, val inside: Boolean) : PressEnd()
    data object Cancelled : PressEnd()
    data class Dragged(val change: PointerInputChange) : PressEnd()
}

/**
 * After a press of [id] at [start]: waits for it to be let go, or (with [canDrag]) moved further than the touch
 * slop, which is consumed so nothing else scrolls. [size] is the row's, for whether the release is inside it.
 */
internal suspend fun AwaitPointerEventScope.awaitUpOrDrag(id: PointerId, start: Offset, size: IntSize, canDrag: Boolean): PressEnd {
    val slop = viewConfiguration.touchSlop
    while (true) {
        val event = awaitPointerEvent()
        val c = event.changes.firstOrNull { it.id == id } ?: return PressEnd.Cancelled
        // Taken by a child (a button in the row) or by a scroll.
        if (c.isConsumed) return PressEnd.Cancelled
        if (!c.pressed) {
            val p = c.position
            return PressEnd.Up(c, p.x >= 0 && p.y >= 0 && p.x < size.width && p.y < size.height)
        }
        if (canDrag && (c.position - start).getDistance() > slop) {
            c.consume()
            return PressEnd.Dragged(c)
        }
    }
}

/**
 * Follows a drag of [id] (started on the row at [row]) until it is let go: [state] gets the pointer's place and
 * drops at the end (or cancels when the pointer goes away). Every move is consumed.
 */
internal suspend fun AwaitPointerEventScope.followDrag(
    id: PointerId,
    row: () -> LayoutCoordinates?,
    state: DragSink,
    first: PointerInputChange,
    pin: DragPin,
) {
    /** False: the drag went on elsewhere (handed over to the system's). */
    fun place(c: PointerInputChange): Boolean {
        val r = row()?.takeIf { it.isAttached } ?: return true
        return state.moveTo(r.localToRoot(c.position))
    }
    // The row stays composed while it is dragged, also when the list scrolls it out of sight.
    pin.pin()
    var done = false
    try {
        if (!place(first)) {
            done = true
            return
        }
        while (true) {
            val event = awaitPointerEvent()
            val c = event.changes.firstOrNull { it.id == id } ?: break
            c.consume()
            if (!c.pressed) {
                done = true
                state.drop()
                break
            }
            if (!place(c)) {
                done = true
                break
            }
        }
    } finally {
        pin.release()
        if (!done) state.cancel()
    }
}

/** Keeps a lazy list's row composed while it is dragged ([LocalPinnableContainer]). */
internal class DragPin(private val container: PinnableContainer?) {
    private var handle: PinnableContainer.PinnedHandle? = null

    fun pin() {
        if (handle == null) handle = container?.pin()
    }

    fun release() {
        handle?.release()
        handle = null
    }
}

@Composable
internal fun rememberDragPin(): DragPin {
    val container = LocalPinnableContainer.current
    return remember(container) { DragPin(container) }
}
