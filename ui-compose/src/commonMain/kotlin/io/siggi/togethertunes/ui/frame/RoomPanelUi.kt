package io.siggi.togethertunes.ui.frame

import io.siggi.togethertunes.shared.viewmodel.DropTarget
import io.siggi.togethertunes.shared.viewmodel.Mods
import io.siggi.togethertunes.ui.dnd.DropZone
import io.siggi.togethertunes.ui.dnd.LocalAppDrag
import io.siggi.togethertunes.ui.dnd.dropPart
import io.siggi.togethertunes.ui.dnd.rememberDropZone
import io.siggi.togethertunes.ui.library.DragSink
import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import io.siggi.togethertunes.ui.songTitleColor
import io.siggi.togethertunes.ui.LocalTTColours
import io.siggi.togethertunes.ui.icons.TTIcon
import androidx.compose.material3.LocalContentColor
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.heartIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.AvatarPalette
import io.siggi.togethertunes.shared.viewmodel.EntryAction
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.PanelPerson
import io.siggi.togethertunes.shared.viewmodel.PanelRow
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PanelTab
import io.siggi.togethertunes.shared.viewmodel.PersonDialog
import io.siggi.togethertunes.shared.viewmodel.RoomPanel
import io.siggi.togethertunes.shared.viewmodel.SuggestionsPlace
import io.siggi.togethertunes.ui.library.PressEnd
import io.siggi.togethertunes.ui.library.ReorderState
import io.siggi.togethertunes.ui.library.awaitUpOrDrag
import io.siggi.togethertunes.ui.library.followDrag
import io.siggi.togethertunes.ui.library.rememberDragPin
import io.siggi.togethertunes.ui.library.rememberReorderState
import io.siggi.togethertunes.ui.library.reorderContainer
import io.siggi.togethertunes.ui.library.reorderRow
import kotlinx.coroutines.withTimeout

// The right panel's lists (ui.md "Layout (desktop)"; the web's frame.ts panel): Queue (suggestions above or below,
// Now Playing with vote to skip and Next episode, Requests with votes and ↑, From Playlist with ↑ and × and the
// "Autoplay stopped…" notice), Recents (Now Playing, Earlier) and Room (Manage Room, the presence line, the people
// with their avatars and moderation menus), for the wide right panel and the narrow Now Playing and This Room
// screens. Rows drag to other places in their queue section where the control mode allows. Everything shown and
// every rule is the shared RoomPanel's.

/**
 * The queue's two sections as places to drag to: their rows' order (where a move lands, while the queue may be moved
 * here) and, on the wide layout, the frame's drop targets (queue entries move, songs are requested, links and files
 * from outside are requested by the request rules).
 */
@Stable
class PanelDrag(
    val requests: ReorderState,
    val fromPlaylist: ReorderState,
    val requestsZone: DropZone? = null,
    val fromPlaylistZone: DropZone? = null,
) {
    fun of(section: String?): ReorderState = if (section == QueueSection.AUTOPLAY) fromPlaylist else requests
}

/** The [PanelDrag] of [panel]'s queue in [list] (null without a panel). */
@Composable
fun rememberPanelDrag(panel: PanelState?, vm: RoomPanel?, list: LazyListState?): PanelDrag? {
    val requests = rememberReorderState(list)
    val fromPlaylist = rememberReorderState(list)
    val app = LocalAppDrag.current.takeIf { panel != null && vm != null }
    val movable = panel?.canMoveQueue == true
    val requestsZone = rememberDropZone(app, DropTarget.Queue(QueueSection.MANUAL), requests.takeIf { movable })
    val fromPlaylistZone = rememberDropZone(app, DropTarget.Queue(QueueSection.AUTOPLAY), fromPlaylist.takeIf { movable })
    if (panel == null || vm == null) return null
    if (!movable && app == null) return null
    requests.keys = panel.requests.mapNotNull { it.entryId }
    requests.onDrop = { moved, before -> vm.moveQueue(moved, before, QueueSection.MANUAL) }
    fromPlaylist.keys = panel.fromPlaylist.mapNotNull { it.entryId }
    fromPlaylist.onDrop = { moved, before -> vm.moveQueue(moved, before, QueueSection.AUTOPLAY) }
    return remember(requests, fromPlaylist, requestsZone, fromPlaylistZone) { PanelDrag(requests, fromPlaylist, requestsZone, fromPlaylistZone) }
}

/** The list that holds a [PanelDrag]'s rows (where dragging near its edges scrolls). */
fun Modifier.panelDragContainer(drag: PanelDrag?): Modifier =
    if (drag == null) this else reorderContainer(drag.requests).reorderContainer(drag.fromPlaylist)

/**
 * The rows of the panel's [tab] (the wide right panel; the narrow Now Playing and This Room screens). [drag] moves
 * the queue's rows; [prefix] keeps the keys apart when one list shows several tabs.
 */
fun LazyListScope.panelItems(
    panel: PanelState,
    tab: PanelTab,
    cover: CoverImage,
    actions: FrameActions,
    drag: PanelDrag? = null,
    prefix: String = "",
    /** The status and the read-only notice show (false: another tab in the same list showed them). */
    header: Boolean = true,
    /** Vote to skip and Next episode under Now Playing (false: the room view has them under the video). */
    nowButtons: Boolean = true,
) {
    if (header) panel.status?.let { s -> item(key = prefix + "status") { Muted(s) } }
    if (panel.status != null && panel.nowPlaying == null && panel.requests.isEmpty() && panel.people.isEmpty()) return
    if (header && tab != PanelTab.RECENTS) {
        panel.readOnly?.let { r ->
            item(key = prefix + "readOnly") {
                Text(r, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(8.dp).testTag("panel.readOnly"))
            }
        }
    }
    when (tab) {
        PanelTab.QUEUE -> queueItems(panel, cover, actions, drag, prefix, nowButtons)
        PanelTab.RECENTS -> {
            nowPlayingItems(panel, cover, actions, prefix, buttons = false)
            earlierItems(panel, cover, actions, prefix)
        }
        PanelTab.ROOM -> peopleItems(panel, cover, actions, prefix)
    }
}

private fun LazyListScope.queueItems(panel: PanelState, cover: CoverImage, actions: FrameActions, drag: PanelDrag?, prefix: String, nowButtons: Boolean) {
    if (panel.suggestionsPlace == SuggestionsPlace.ABOVE) suggestionItems(panel, cover, actions, prefix)
    nowPlayingItems(panel, cover, actions, prefix, buttons = true, voteSkip = nowButtons)
    val req = drag?.requestsZone
    val auto = drag?.fromPlaylistZone
    item(key = prefix + "h:req") { SectionTitle(T.REQUESTS, Modifier.dropPart(req, "h")) }
    if (panel.requests.isEmpty()) {
        item(key = prefix + "req.empty") { Muted(RoomPanel.NO_REQUESTS, Modifier.fillMaxWidth().dropPart(req, "empty")) }
    } else {
        items(panel.requests, key = { prefix + it.key }) { EntryRow(it, cover, actions, drag?.requests, req) }
    }
    item(key = prefix + "h:auto") { SectionTitle(T.FROM_PLAYLIST, Modifier.dropPart(auto, "h")) }
    panel.autoplayStopped?.let { text -> item(key = prefix + "autoplayStopped") { AutoplayStoppedRow(panel, text, actions, Modifier.dropPart(auto, "stopped")) } }
    if (panel.fromPlaylist.isEmpty()) {
        item(key = prefix + "auto.empty") { Muted(RoomPanel.NOTHING_FROM_PLAYLISTS, Modifier.fillMaxWidth().dropPart(auto, "empty")) }
    } else {
        items(panel.fromPlaylist, key = { prefix + it.key }) { EntryRow(it, cover, actions, drag?.fromPlaylist, auto) }
    }
    if (panel.suggestionsPlace == SuggestionsPlace.BELOW) suggestionItems(panel, cover, actions, prefix)
}

private fun LazyListScope.suggestionItems(panel: PanelState, cover: CoverImage, actions: FrameActions, prefix: String) {
    item(key = prefix + "h:sug") { SectionTitle(panel.suggestionsTitle) }
    items(panel.suggestions, key = { prefix + it.key }) { EntryRow(it, cover, actions) }
}

private fun LazyListScope.nowPlayingItems(
    panel: PanelState,
    cover: CoverImage,
    actions: FrameActions,
    prefix: String,
    buttons: Boolean,
    voteSkip: Boolean = buttons,
) {
    item(key = prefix + "h:now") { SectionTitle(T.NOW_PLAYING) }
    val now = panel.nowPlaying
    if (now == null) {
        item(key = prefix + "now.empty") { Muted(RoomPanel.NOTHING_IS_PLAYING) }
    } else {
        item(key = prefix + now.key) { EntryRow(if (buttons) now else now.copy(skip = false), cover, actions) }
    }
    if (voteSkip && (panel.voteSkip != null || panel.nextEpisode)) {
        item(key = prefix + "now.buttons") { NowButtons(panel, actions) }
    }
}

/** Vote to skip and Next episode (under Now Playing, or under the room view's video). */
@Composable
internal fun NowButtons(panel: PanelState, actions: FrameActions, modifier: Modifier = Modifier) {
    val vs = panel.voteSkip
    if (vs == null && !panel.nextEpisode) return
    Row(modifier.padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (vs != null) {
            OutlinedButton(onClick = { actions.panel?.voteSkip() }, enabled = vs.enabled, modifier = Modifier.testTag("panel.voteSkip")) {
                Text(vs.label)
            }
        }
        if (panel.nextEpisode) {
            OutlinedButton(onClick = { actions.panel?.nextEpisode() }, modifier = Modifier.testTag("panel.nextEpisode")
                .semantics { contentDescription = RoomPanel.NEXT_EPISODE_HINT }) {
                Text(RoomPanel.NEXT_EPISODE)
            }
        }
    }
}

/** "Autoplay stopped…" in From Playlist, with Resume autoplay where the user may. */
@Composable
private fun AutoplayStoppedRow(panel: PanelState, text: String, actions: FrameActions, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$text.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f).testTag("panel.autoplayStopped"))
        if (panel.resumeAutoplay) {
            TextButton(onClick = { actions.panel?.resumeAutoplay() }, modifier = Modifier.testTag("panel.resumeAutoplay")) {
                Text(RoomPanel.RESUME_AUTOPLAY)
            }
        }
    }
}

/** Earlier: the room's history with hearts (the room view's people column; the narrow This Room). */
fun LazyListScope.earlierItems(panel: PanelState, cover: CoverImage, actions: FrameActions, prefix: String = "") {
    item(key = prefix + "h:earlier") { SectionTitle(T.EARLIER) }
    when {
        panel.earlierStatus != null -> item(key = prefix + "earlier.status") { Muted(panel.earlierStatus!!) }
        panel.earlier.isEmpty() -> item(key = prefix + "earlier.empty") { Muted(RoomPanel.NOTHING_PLAYED_YET) }
        else -> items(panel.earlier, key = { prefix + it.key }) { EntryRow(it, cover, actions) }
    }
}

// ---- The same parts outside a lazy list (the room view's columns) ----

/**
 * The queue as a plain column (the wide room view): suggestions above or below, Now Playing (its vote to skip is
 * under the video), Requests and From Playlist; [drag] moves the rows.
 */
@Composable
internal fun QueueColumn(panel: PanelState, cover: CoverImage, actions: FrameActions, drag: PanelDrag?, modifier: Modifier = Modifier) {
    Column(modifier.testTag("rv.queue")) {
        if (panel.suggestionsPlace == SuggestionsPlace.ABOVE) SuggestionsColumn(panel, cover, actions)
        SectionTitle(T.NOW_PLAYING)
        val now = panel.nowPlaying
        if (now == null) Muted(RoomPanel.NOTHING_IS_PLAYING) else EntryRow(now, cover, actions)
        val req = drag?.requestsZone
        val auto = drag?.fromPlaylistZone
        SectionTitle(T.REQUESTS, Modifier.dropPart(req, "h"))
        if (panel.requests.isEmpty()) Muted(RoomPanel.NO_REQUESTS, Modifier.fillMaxWidth().dropPart(req, "empty"))
        for (r in panel.requests) androidx.compose.runtime.key(r.key) { EntryRow(r, cover, actions, drag?.requests, req) }
        SectionTitle(T.FROM_PLAYLIST, Modifier.dropPart(auto, "h"))
        panel.autoplayStopped?.let { AutoplayStoppedRow(panel, it, actions, Modifier.dropPart(auto, "stopped")) }
        if (panel.fromPlaylist.isEmpty()) Muted(RoomPanel.NOTHING_FROM_PLAYLISTS, Modifier.fillMaxWidth().dropPart(auto, "empty"))
        for (r in panel.fromPlaylist) androidx.compose.runtime.key(r.key) { EntryRow(r, cover, actions, drag?.fromPlaylist, auto) }
        if (panel.suggestionsPlace == SuggestionsPlace.BELOW) SuggestionsColumn(panel, cover, actions)
    }
}

@Composable
private fun SuggestionsColumn(panel: PanelState, cover: CoverImage, actions: FrameActions) {
    SectionTitle(panel.suggestionsTitle)
    for (r in panel.suggestions) androidx.compose.runtime.key(r.key) { EntryRow(r, cover, actions) }
}

/** The people with Manage Room above them, as a plain column (the room view). */
@Composable
internal fun PeopleColumn(panel: PanelState, cover: CoverImage, actions: FrameActions, modifier: Modifier = Modifier) {
    Column(modifier.testTag("rv.people")) {
        val manage = panel.manage
        val route = panel.manageRoute
        if (manage != null && route != null) {
            TextButton(onClick = { actions.navigate(route) }, modifier = Modifier.testTag("panel.manage")) { Text(manage.label) }
        }
        if (panel.presence.isNotEmpty()) Muted(panel.presence)
        for (p in panel.people) androidx.compose.runtime.key(p.key) { PersonRow(p, panel, cover, actions) }
    }
}

/** Earlier as a plain column (the room view). */
@Composable
internal fun EarlierColumn(panel: PanelState, cover: CoverImage, actions: FrameActions, modifier: Modifier = Modifier) {
    Column(modifier.testTag("rv.earlier")) {
        SectionTitle(T.EARLIER)
        when {
            panel.earlierStatus != null -> Muted(panel.earlierStatus!!)
            panel.earlier.isEmpty() -> Muted(RoomPanel.NOTHING_PLAYED_YET)
            else -> for (r in panel.earlier) androidx.compose.runtime.key(r.key) { EntryRow(r, cover, actions) }
        }
    }
}

private fun LazyListScope.peopleItems(panel: PanelState, cover: CoverImage, actions: FrameActions, prefix: String) {
    val manage = panel.manage
    val route = panel.manageRoute
    if (manage != null && route != null) {
        item(key = prefix + "manage") {
            TextButton(onClick = { actions.navigate(route) }, modifier = Modifier.testTag("panel.manage")) { Text(manage.label) }
        }
    }
    if (panel.presence.isNotEmpty()) item(key = prefix + "presence") { Muted(panel.presence) }
    items(panel.people, key = { prefix + "p:" + it.key }) { p -> PersonRow(p, panel, cover, actions) }
}

// ---- A song's row ----

/**
 * A song of the panel: cover, title and artist (a click opens the item), its status line (what ingest is doing,
 * **Failed** with Retry), Pinned or where it played, and its buttons (heart, the vote with its count, ↑, ×, Accept /
 * Reject); ⋯, a right-click or a long press opens its menu. With [reorder] it drags within its queue section.
 */
@Composable
internal fun EntryRow(row: PanelRow, cover: CoverImage, actions: FrameActions, reorder: ReorderState? = null, zone: DropZone? = null) {
    var menu by remember { mutableStateOf(false) }
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val current by rememberUpdatedState(row)
    val r = reorder?.takeIf { row.movable && row.entryId != null }
    val currentReorder by rememberUpdatedState(r)
    val pin = rememberDragPin()
    // The frame's drag (wide): every row drags its song out (to playlists, other apps; with the multi-select's rows),
    // and queue rows move within the queue where the rights allow.
    val app = LocalAppDrag.current
    val currentApp by rememberUpdatedState(app)
    val currentActions by rememberUpdatedState(actions)
    val open = { actions.navigate(Route.Item(current.itemId)) }
    fun canDrag(): Boolean = currentReorder != null || (currentApp != null && currentActions.panel?.dragPayload(current.key) != null)
    /** Starts the drag: the frame's (carrying the songs), else the section's own reorder. */
    fun drag(): DragSink? {
        val a = currentApp
        val vm = currentActions.panel
        val payload = if (a != null && vm != null) vm.dragPayload(current.key) else null
        if (a != null && vm != null && payload != null) {
            a.begin(payload, vm.dragLinks(current.key), vm.dragTitles(current.key), currentReorder, payload.entryIds.orEmpty())
            return a
        }
        val d = currentReorder ?: return null
        d.start(listOf(current.entryId!!))
        return d
    }
    val selectedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    val gestures = Modifier
        .onPlaced { coords = it }
        .let { m -> r?.let { m.reorderRow(it, row.entryId!!) } ?: m }
        .dropPart(zone, row.key)
        .let { m -> if (row.selected) m.background(selectedColor) else m }
        .pointerInput(row.key) {
            awaitEachGesture {
                var event: PointerEvent
                do {
                    event = awaitPointerEvent()
                } while (event.type != PointerEventType.Press)
                val down = event.changes.first()
                if (event.buttons.isSecondaryPressed) {
                    down.consume()
                    if (current.menu.isNotEmpty()) menu = true
                    waitForUpOrCancellation()?.consume()
                    return@awaitEachGesture
                }
                if (down.type == PointerType.Mouse) {
                    val k = event.keyboardModifiers
                    val mods = Mods(shift = k.isShiftPressed, ctrl = k.isCtrlPressed, meta = k.isMetaPressed)
                    when (val end = awaitUpOrDrag(down.id, down.position, size, canDrag = canDrag())) {
                        is PressEnd.Up -> if (end.inside) {
                            end.change.consume()
                            // Shift / Ctrl / Cmd-click selects (the queue's or Recents' rows); a plain click opens.
                            if (currentApp == null || currentActions.panel?.click(current.key, mods) != true) open()
                        }
                        is PressEnd.Dragged -> drag()?.let { followDrag(down.id, { coords }, it, end.change, pin) }
                        PressEnd.Cancelled -> Unit
                    }
                    return@awaitEachGesture
                }
                // Touch: a tap opens the item; a long press opens the menu, or, moved, drags the row.
                var long = false
                val up = try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                } catch (_: PointerEventTimeoutCancellationException) {
                    long = true
                    null
                }
                if (!long) {
                    if (up == null) return@awaitEachGesture
                    up.consume()
                    open()
                    return@awaitEachGesture
                }
                if (canDrag()) {
                    when (val end = awaitUpOrDrag(down.id, down.position, size, canDrag = true)) {
                        is PressEnd.Dragged -> {
                            drag()?.let { followDrag(down.id, { coords }, it, end.change, pin) }
                            return@awaitEachGesture
                        }
                        is PressEnd.Up -> end.change.consume()
                        PressEnd.Cancelled -> return@awaitEachGesture
                    }
                } else {
                    waitForUpOrCancellation()?.consume()
                }
                if (current.menu.isNotEmpty()) menu = true
            }
        }
    Box {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).then(gestures).padding(6.dp).testTag("entry." + row.key),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cover(row.coverUrl, 40.dp, row.coverKind)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    row.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = songTitleColor(row.itemId, row.entryId, if (row.skipped) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier.testTag("entry.title." + row.key),
                )
                if (row.artist.isNotEmpty()) {
                    Text(row.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (row.pinned) Small(RoomPanel.PINNED, tag = "entry.pinned." + row.key)
                row.place?.let { place ->
                    val route = row.placeRoute
                    Small(place, tag = "entry.place." + row.key, modifier = if (route != null) Modifier.clickable { actions.navigate(route) } else Modifier)
                }
                row.status?.let { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s, style = MaterialTheme.typography.bodySmall,
                            color = if (row.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = if (row.failed) FontWeight.Medium else null,
                            modifier = Modifier.testTag("entry.status." + row.key))
                        if (row.retry) {
                            TextButton(onClick = { actions.panel?.entryAction(row.entryId, row.itemId, EntryAction.RETRY) },
                                modifier = Modifier.testTag("entry.retry." + row.key).semantics { contentDescription = RoomPanel.RETRY_HINT }) {
                                Text(RoomPanel.RETRY)
                            }
                        }
                    }
                }
            }
            EntryButtons(row, actions)
            if (row.menu.isNotEmpty() && row.menu != listOf(EntryAction.OPEN)) {
                IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp).testTag("entry.more." + row.key)) {
                    TTIcon(IconName.MORE, contentDescription = row.moreLabel, size = 20.dp)
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            for (a in row.menu) {
                DropdownMenuItem(
                    text = { Text(a.label) },
                    onClick = {
                        menu = false
                        actions.panel?.entryAction(row.entryId, row.itemId, a) ?: if (a == EntryAction.OPEN) open() else Unit
                    },
                    modifier = Modifier.testTag("entry.menu." + a.name),
                )
            }
        }
    }
}

@Composable
private fun EntryButtons(row: PanelRow, actions: FrameActions) {
    val vm = actions.panel
    if (row.heart) {
        IconButton(onClick = { actions.toggleLikeOf(row.itemId) }, modifier = Modifier.size(36.dp).testTag("entry.heart." + row.key)) {
            TTIcon(
                heartIcon(row.liked),
                contentDescription = row.heartLabel,
                size = 20.dp,
                tint = LocalTTColours.current.heart(row.liked),
            )
        }
    }
    row.vote?.let { v ->
        TextButton(onClick = { vm?.vote(row) }, enabled = v.enabled,
            modifier = Modifier.testTag("entry.vote." + row.key).semantics { contentDescription = v.label }) {
            val color = if (v.voted) MaterialTheme.colorScheme.primary else LocalContentColor.current
            Text(v.votes.toString(), fontWeight = if (v.voted) FontWeight.Bold else null, color = color)
            Spacer(Modifier.width(4.dp))
            TTIcon(IconName.UPVOTE, contentDescription = null, size = 16.dp, tint = color)
        }
    }
    if (row.request) {
        IconButton(onClick = { vm?.entryAction(row.entryId, row.itemId, EntryAction.REQUEST) }, modifier = Modifier.size(36.dp).testTag("entry.request." + row.key)) {
            TTIcon(IconName.UPVOTE, contentDescription = RoomPanel.REQUEST_IT, size = 20.dp)
        }
    }
    if (row.accept) {
        TextButton(onClick = { vm?.entryAction(row.entryId, row.itemId, EntryAction.ACCEPT) }, modifier = Modifier.testTag("entry.accept." + row.key)) {
            Text(RoomPanel.ACCEPT)
        }
        TextButton(onClick = { vm?.entryAction(row.entryId, row.itemId, EntryAction.REJECT) }, modifier = Modifier.testTag("entry.reject." + row.key)) {
            Text(RoomPanel.REJECT)
        }
    }
    if (row.remove) {
        val action = if (row.section == null) EntryAction.WITHDRAW else EntryAction.REMOVE
        IconButton(onClick = { vm?.entryAction(row.entryId, row.itemId, action) }, modifier = Modifier.size(36.dp).testTag("entry.remove." + row.key)) {
            TTIcon(IconName.DELETE, contentDescription = row.removeLabel, size = 18.dp)
        }
    }
    if (row.skip) {
        IconButton(onClick = { vm?.entryAction(row.entryId, row.itemId, EntryAction.SKIP) }, modifier = Modifier.size(36.dp).testTag("entry.skip." + row.key)) {
            TTIcon(IconName.SKIP, contentDescription = RoomPanel.SKIP, size = 20.dp)
        }
    }
}

@Composable
private fun Small(text: String, tag: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.testTag(tag))
}

// ---- People ----

/** A person: the avatar (picture or letter), the name (with the guest badge), how they follow the room, and ⋯. */
@Composable
internal fun PersonRow(p: PanelPerson, panel: PanelState, cover: CoverImage, actions: FrameActions) {
    val vm = actions.panel
    val open = panel.personMenu?.takeIf { it.key == p.key }
    val press = if (p.moderate && vm != null) {
        Modifier.pointerInput(p.key) {
            awaitEachGesture {
                var event: PointerEvent
                do {
                    event = awaitPointerEvent()
                } while (event.type != PointerEventType.Press)
                val down = event.changes.first()
                if (event.buttons.isSecondaryPressed) {
                    down.consume()
                    vm.openPersonMenu(p.key)
                    waitForUpOrCancellation()?.consume()
                    return@awaitEachGesture
                }
                if (down.type == PointerType.Mouse) return@awaitEachGesture
                // A long press on touch opens the same menu.
                try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                } catch (_: PointerEventTimeoutCancellationException) {
                    vm.openPersonMenu(p.key)
                    waitForUpOrCancellation()?.consume()
                }
            }
        }
    } else {
        Modifier
    }
    Box {
        Row(
            Modifier.fillMaxWidth().then(press).padding(horizontal = 8.dp, vertical = 6.dp).testTag("person." + p.key),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PersonAvatar(p, cover, 32.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(p.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (p.guest) {
                        Text(RoomPanel.GUEST, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp).testTag("person.guest." + p.key))
                    }
                }
                Text(p.modeText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (p.moderate && vm != null) {
                IconButton(onClick = { vm.openPersonMenu(p.key) }, modifier = Modifier.size(36.dp).testTag("person.more." + p.key)) {
                    TTIcon(IconName.MORE, contentDescription = p.moderateLabel, size = 20.dp)
                }
            }
        }
        if (vm != null) {
            DropdownMenu(expanded = open != null, onDismissRequest = vm::closePersonMenu) {
                val acts = open?.actions.orEmpty()
                if (open != null && acts.isEmpty()) {
                    DropdownMenuItem(text = { Text(RoomPanel.NOTHING_YOU_CAN_DO) }, onClick = vm::closePersonMenu, enabled = false)
                }
                for (a in acts) {
                    DropdownMenuItem(text = { Text(a.label) }, onClick = { vm.personAction(a) }, modifier = Modifier.testTag("person.menu." + a.name))
                }
            }
        }
    }
}

/** A person's picture in a circle, or their letter on their colour (a grey circle for a deleted account). */
@Composable
fun PersonAvatar(p: PanelPerson, cover: CoverImage, size: Dp) {
    val url = p.avatarUrl
    if (url != null) {
        Box(Modifier.size(size).clip(CircleShape).testTag("person.avatar." + p.key)) { cover(url, size, CoverKind.MUSIC) }
        return
    }
    LetterAvatar(p.letter, p.colour, size, "person.letter." + p.key, p.deleted)
}

/**
 * The "no picture" circle (`avatar.ts avatarPlaceholder`): [letter] on the palette colour [colour] (light or dark by the
 * scheme shown), or a grey circle without a letter for a deleted account.
 */
@Composable
fun LetterAvatar(letter: String, colour: Int, size: Dp, tag: String, deleted: Boolean = false) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val circle = when {
        deleted -> if (dark) AvatarPalette.DELETED_DARK else AvatarPalette.DELETED_LIGHT
        dark -> AvatarPalette.dark[colour % AvatarPalette.size]
        else -> AvatarPalette.light[colour % AvatarPalette.size]
    }
    Box(
        Modifier.size(size).clip(CircleShape).background(hexColor(circle)).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        if (!deleted) {
            Text(letter, color = hexColor(if (dark) AvatarPalette.LETTER_DARK else AvatarPalette.LETTER_LIGHT),
                style = if (size >= 48.dp) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold)
        }
    }
}

/** A user's picture ([url], absolute) in a circle, or their letter avatar without one. */
@Composable
fun UserAvatar(url: String?, letter: String, colour: Int, cover: CoverImage, size: Dp, tag: String) {
    if (url != null) {
        Box(Modifier.size(size).clip(CircleShape).testTag("$tag.picture")) { cover(url, size, CoverKind.MUSIC) }
    } else {
        LetterAvatar(letter, colour, size, "$tag.letter")
    }
}

private fun hexColor(hex: String): Color = Color(("ff" + hex.removePrefix("#")).toLong(16).toInt())

/** The moderation question: how long a timeout lasts (checked as typed), or whether to ban. */
@Composable
fun PersonDialogs(dialog: PersonDialog?, vm: RoomPanel?) {
    if (dialog == null || vm == null) return
    var text by remember(dialog.key, dialog.action) { mutableStateOf(dialog.value) }
    AlertDialog(
        onDismissRequest = vm::cancelPersonDialog,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(dialog.text, modifier = Modifier.testTag("person.dialog.text"))
                if (dialog.input) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it.take(40) },
                        singleLine = true,
                        isError = dialog.error != null,
                        supportingText = dialog.error?.let { e -> { Text(e, modifier = Modifier.testTag("person.dialog.error")) } },
                        modifier = Modifier.fillMaxWidth().testTag("person.dialog.field"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { vm.submitPersonDialog(if (dialog.input) text else null) },
                colors = if (dialog.danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(),
                modifier = Modifier.testTag("person.dialog.ok"),
            ) { Text(dialog.okLabel) }
        },
        dismissButton = {
            TextButton(onClick = vm::cancelPersonDialog, modifier = Modifier.testTag("person.dialog.cancel")) { Text(T.CANCEL) }
        },
        modifier = Modifier.testTag("person.dialog"),
    )
}

/**
 * A double-click (or double tap) seen without taking the clicks from the control underneath (a tab heading keeps
 * selecting its tab): [action] on the second release within the double-tap time.
 */
internal fun Modifier.onDoubleClickSeen(action: () -> Unit): Modifier = pointerInput(Unit) {
    var last = Long.MIN_VALUE / 2
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            if (e.type != PointerEventType.Release) continue
            val t = e.changes.firstOrNull()?.uptimeMillis ?: continue
            if (t - last <= viewConfiguration.doubleTapTimeoutMillis) {
                last = Long.MIN_VALUE / 2
                action()
            } else {
                last = t
            }
        }
    }
}
