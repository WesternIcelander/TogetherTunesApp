package io.siggi.togethertunes.ui.dnd

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropSourceModifierNode
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.DragDrop
import io.siggi.togethertunes.shared.viewmodel.DragPayload
import io.siggi.togethertunes.shared.viewmodel.DropContent
import io.siggi.togethertunes.shared.viewmodel.DropTarget
import io.siggi.togethertunes.shared.viewmodel.Dropped
import io.siggi.togethertunes.shared.viewmodel.dragLabel
import io.siggi.togethertunes.ui.library.DragSink
import io.siggi.togethertunes.ui.library.ReorderState
import kotlin.math.roundToInt

// Drag and drop across the frame (ui.md "Library rules": dragging songs to playlists, the queue and other apps; files
// and links dropped in from outside), on the shared rules (DragDrop, DragRules.kt). A row dragged with the mouse (on
// touch: after a long press) carries its songs ([DragPayload]); the frame's drop targets ([rememberDropZone]) take it
// where the shared rules say, showing a line before the row it would land before (a [ReorderState]'s rows), or the
// whole target marked. A drag that leaves the window goes on as the system's drag, carrying the songs' links to other
// apps (and our payload, so it can come back). Drags from other apps (files, links, our own coming back) arrive
// through the platform's drag and drop ([SystemDragDrop]) at the frame's root and go to the same targets.

/** The platform's side of drags that cross the window's edge (desktop: AWT; Android: the View's drag and drop). */
interface SystemDragDrop {
    /** What a system drag carries (from its data types; all that is readable before the drop). */
    fun content(event: DragAndDropEvent): DropContent

    /** Our own payload, when the drag started in this app (and left the window and came back). */
    fun payload(event: DragAndDropEvent): DragPayload?

    /** Where the drag is, in the window's (root) coordinates. */
    fun position(event: DragAndDropEvent): Offset

    /** What was dropped (read at the drop): our payload, the files, or the link; null: nothing usable. */
    fun dropped(event: DragAndDropEvent): Dropped?

    /** The system drag that carries [payload] and the songs' [links] out of the window (null: not supported here). */
    fun transfer(payload: DragPayload, links: List<String>, label: String): DragAndDropTransferData?
}

/** The platform's system drags (provided by the apps; null: drags stay inside the window). */
val LocalSystemDragDrop = staticCompositionLocalOf<SystemDragDrop?> { null }

/** The frame's drag (null: no drag and drop here, e.g. the narrow layout; rows only reorder their own list). */
val LocalAppDrag = staticCompositionLocalOf<AppDrag?> { null }

/**
 * A drop target of the frame: [target] says what it is to the shared rules; its area is the union of its [parts]
 * (one composable, or a queue section's heading and rows in a lazy list); [rows] shows where in its rows a drop lands.
 */
class DropZone internal constructor(var target: DropTarget) {
    var rows: ReorderState? = null
    internal val parts = LinkedHashMap<Any, LayoutCoordinates>()

    /** The area shown now, in the window's coordinates (null: none of it is on screen). */
    internal fun bounds(): Rect? {
        var r: Rect? = null
        for (c in parts.values) {
            if (!c.isAttached) continue
            val b = c.boundsInRoot()
            if (b.width <= 0f || b.height <= 0f) continue
            r = r?.let { Rect(minOf(it.left, b.left), minOf(it.top, b.top), maxOf(it.right, b.right), maxOf(it.bottom, b.bottom)) } ?: b
        }
        return r
    }
}

/**
 * The frame's drag and drop: the drag in progress (what it carries, where the pointer is, the target it is over) and
 * the drop targets. [dragDrop] is the shared rules and actions; [system] the platform's system drags.
 */
@Stable
class AppDrag(val dragDrop: DragDrop, private val system: SystemDragDrop?) : DragSink {
    /** What the drag in progress carries (null: none). */
    var payload: DragPayload? by mutableStateOf(null)
        private set

    /** The label beside the pointer ("Alpha", "3 songs"). */
    var label: String by mutableStateOf("")
        private set

    /** Where the pointer is (the window's coordinates), for the label. */
    var pointer: Offset? by mutableStateOf(null)
        private set

    /** The target the drag is over and that takes it (null: none). */
    var over: DropZone? by mutableStateOf(null)
        private set

    /** [over] shows a position (a line between its rows) rather than being marked as a whole. */
    var overPositioned: Boolean by mutableStateOf(false)
        private set

    /** The last drag handed over to the system's (its payload and links; tests read it). */
    var handedOff: Pair<DragPayload, List<String>>? = null
        private set

    private var links: List<String> = emptyList()
    private var titles: List<String> = emptyList()
    private var origin: ReorderState? = null
    private val zones = mutableListOf<DropZone>()
    internal var root: LayoutCoordinates? = null
    internal var source: ExternalDragNode? = null

    /** A system drag over the window: what it carries. */
    private var systemContent: DropContent = DropContent.NONE
    private var systemPayload: DragPayload? = null

    internal fun add(z: DropZone) {
        zones += z
    }

    internal fun remove(z: DropZone) {
        zones -= z
        if (over === z) leave()
    }

    /**
     * Starts dragging [payload] (from a row of [origin], whose [keys] fade while they are dragged); [links] go to
     * other apps, [titles] name the songs.
     */
    fun begin(payload: DragPayload, links: List<String>, titles: List<String>, origin: ReorderState? = null, keys: List<String> = emptyList()) {
        this.payload = payload
        this.links = links
        this.titles = titles
        this.label = dragLabel(titles)
        this.origin = origin
        origin?.start(keys)
    }

    override fun moveTo(root: Offset): Boolean {
        val p = payload ?: return false
        pointer = root
        if (outside(root) && handOff(p)) return false
        hover(DropContent.INTERNAL, p, root)
        return true
    }

    override fun drop() {
        val p = payload
        val z = over
        val before = z?.let { landing(it) }
        end()
        if (p != null && z != null) dragDrop.drop(z.target, Dropped.Internal(p, titles), before)
    }

    override fun cancel() = end()

    private fun end() {
        payload = null
        pointer = null
        origin?.endOrigin()
        origin = null
        leave()
    }

    /** The window's edge: the drag goes on as the system's (to other apps), where the platform can. */
    private fun outside(p: Offset): Boolean {
        val r = root?.takeIf { it.isAttached } ?: return false
        val b = r.boundsInRoot()
        return !b.contains(p)
    }

    private fun handOff(p: DragPayload): Boolean {
        val s = system ?: return false
        val node = source ?: return false
        if (p !is DragPayload.Items || links.isEmpty()) return false
        val data = s.transfer(p, links, label) ?: return false
        handedOff = p to links
        val at = pointer ?: Offset.Zero
        end()
        node.start(data, at)
        return true
    }

    /** The innermost target under [p] that takes [content] ([payload]); it shows the drag, the others don't. */
    private fun hover(content: DropContent, payload: DragPayload?, p: Offset) {
        val hit = zones.mapNotNull { z -> z.bounds()?.takeIf { it.contains(p) }?.let { z to it } }
            .sortedBy { it.second.width * it.second.height }
            .firstOrNull { (z, _) -> dragDrop.accepts(z.target, content, payload) }?.first
        val positioned = hit != null && dragDrop.positioned(hit.target, content, payload)
        if (over !== hit) over?.rows?.clearHover()
        over = hit
        overPositioned = positioned
        if (hit != null) {
            val rows = hit.rows
            if (positioned && rows != null) rows.hover(p.y) else rows?.clearHover()
        }
    }

    private fun leave() {
        over?.rows?.clearHover()
        over = null
        overPositioned = false
    }

    /** Where a drop on [z] lands: before a row (a positioned target with rows), else null. */
    private fun landing(z: DropZone): String? {
        if (!overPositioned) return null
        return z.rows?.line?.before
    }

    // ---- System drags (from other apps, or ours coming back) ----

    /** A system drag entered the window: what it carries. False: nothing here takes it. */
    fun systemStarted(content: DropContent, payload: DragPayload?): Boolean {
        systemContent = content
        systemPayload = payload
        return content != DropContent.NONE
    }

    /** A system drag is at [p]. */
    fun systemMoved(p: Offset) {
        if (p.isSpecified) hover(systemContent, systemPayload, p) else leave()
    }

    /** A system drag left the window or ended. */
    fun systemEnded() {
        systemContent = DropContent.NONE
        systemPayload = null
        leave()
    }

    /** [dropped] let go at [p]: true when a target took it. */
    fun systemDrop(dropped: Dropped, p: Offset): Boolean {
        val payload = (dropped as? Dropped.Internal)?.payload
        if (p.isSpecified) hover(dropped.content, payload, p)
        val z = over
        val before = z?.let { landing(it) }
        systemEnded()
        if (z == null) {
            if (dropped is Dropped.Files) dropped.files.forEach { it.close() }
            return false
        }
        dragDrop.drop(z.target, dropped, before)
        return true
    }

    internal fun systemTarget(): DragAndDropTarget? {
        val s = system ?: return null
        return object : DragAndDropTarget {
            override fun onStarted(event: DragAndDropEvent) {
                systemStarted(s.content(event), s.payload(event))
            }

            override fun onEntered(event: DragAndDropEvent) {
                if (systemContent == DropContent.NONE) systemStarted(s.content(event), s.payload(event))
                systemMoved(s.position(event))
            }

            override fun onMoved(event: DragAndDropEvent) = systemMoved(s.position(event))

            override fun onExited(event: DragAndDropEvent) = leave()

            override fun onEnded(event: DragAndDropEvent) = systemEnded()

            override fun onDrop(event: DragAndDropEvent): Boolean {
                val d = s.dropped(event) ?: return false.also { systemEnded() }
                return systemDrop(d, s.position(event))
            }
        }
    }
}

/** Tests hear of each frame's [AppDrag] (to drop files and links as the system would). */
internal var appDragCreated: ((AppDrag) -> Unit)? = null

/** The frame's [AppDrag] for [dragDrop] (null: none), kept while the frame shows. */
@Composable
fun rememberAppDrag(dragDrop: DragDrop?): AppDrag? {
    val system = LocalSystemDragDrop.current
    return remember(dragDrop, system) { dragDrop?.let { AppDrag(it, system).also { d -> appDragCreated?.invoke(d) } } }
}

/**
 * The frame's root: where the window's edge is, the system drags coming in (files, links, our own coming back), the
 * drags going out, and the label that follows the pointer while a row is dragged.
 */
fun Modifier.appDragRoot(drag: AppDrag?): Modifier {
    if (drag == null) return this
    val target = drag.systemTarget()
    val base = this.onPlaced { drag.root = it }.then(ExternalDragElement(drag))
    return if (target == null) base else base.dragAndDropTarget(shouldStartDragAndDrop = { true }, target = target)
}

/** The label beside the pointer while a row is dragged (drawn over the frame, in its root Box). */
@Composable
fun AppDragLabel(drag: AppDrag?) {
    val d = drag ?: return
    val p = d.pointer ?: return
    if (d.payload == null) return
    Box(Modifier.offset { IntOffset(p.x.roundToInt() + 14, p.y.roundToInt() + 10) }) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            tonalElevation = 6.dp,
            shadowElevation = 4.dp,
            modifier = Modifier.widthIn(max = 240.dp),
        ) {
            Text(d.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp).testTag("drag.label"))
        }
    }
}

/** A drop target of [drag] for [target] (null without a drag); [rows] shows where in its rows a drop lands. */
@Composable
fun rememberDropZone(drag: AppDrag?, target: DropTarget, rows: ReorderState? = null): DropZone? {
    if (drag == null) return null
    val zone = remember(drag) { DropZone(target) }
    zone.target = target
    zone.rows = rows
    DisposableEffect(drag, zone) {
        drag.add(zone)
        onDispose { drag.remove(zone) }
    }
    return zone
}

/**
 * A part of [zone]'s area ([key] apart from its other parts), marked while a drag that [zone] takes as a whole (no
 * position) is over it.
 */
fun Modifier.dropPart(zone: DropZone?, key: Any = Unit, drag: AppDrag? = null): Modifier {
    if (zone == null) return this
    return composed {
        val color = MaterialTheme.colorScheme.primary
        val d = drag ?: LocalAppDrag.current
        DisposableEffect(zone, key) {
            onDispose { zone.parts.remove(key) }
        }
        val marked = d != null && d.over === zone && !d.overPositioned
        this
            .onPlaced { zone.parts[key] = it }
            .drawWithContent {
                drawContent()
                if (marked) {
                    drawRect(color.copy(alpha = 0.12f))
                    if (zone.parts.size == 1) {
                        val w = 2.dp.toPx()
                        drawRect(color, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = Stroke(w))
                    }
                }
            }
    }
}

// ---- The system drag going out ----

private class ExternalDragElement(val drag: AppDrag) : ModifierNodeElement<ExternalDragNode>() {
    override fun create() = ExternalDragNode(drag)

    override fun update(node: ExternalDragNode) {
        node.attachTo(drag)
    }

    override fun equals(other: Any?): Boolean = other is ExternalDragElement && other.drag === drag

    override fun hashCode(): Int = drag.hashCode()
}

/** Starts the system's drag (at the frame's root) once a row's drag leaves the window. */
internal class ExternalDragNode(private var drag: AppDrag) : DelegatingNode() {
    private var pending: DragAndDropTransferData? = null
    private val source = delegate(DragAndDropSourceModifierNode { _ ->
        val data = pending ?: return@DragAndDropSourceModifierNode
        pending = null
        startDragAndDropTransfer(data, Size(1f, 1f)) {}
    })

    override fun onAttach() {
        drag.source = this
    }

    override fun onDetach() {
        if (drag.source === this) drag.source = null
    }

    fun attachTo(d: AppDrag) {
        if (drag.source === this) drag.source = null
        drag = d
        if (isAttached) d.source = this
    }

    /** Starts the system drag of [data] with the pointer at [rootPos]. */
    fun start(data: DragAndDropTransferData, rootPos: Offset) {
        pending = data
        val local = rootPos - (drag.root?.takeIf { it.isAttached }?.boundsInRoot()?.topLeft ?: Offset.Zero)
        source.requestDragAndDropTransfer(local)
    }
}
