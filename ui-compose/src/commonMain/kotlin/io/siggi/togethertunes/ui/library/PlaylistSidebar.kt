package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.shared.viewmodel.DragPayload
import io.siggi.togethertunes.shared.viewmodel.DropTarget
import io.siggi.togethertunes.ui.dnd.LocalAppDrag
import io.siggi.togethertunes.ui.dnd.dropPart
import io.siggi.togethertunes.ui.dnd.rememberDropZone
import io.siggi.togethertunes.ui.LocalTTColours
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.autoplayIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.Mods
import io.siggi.togethertunes.shared.viewmodel.PlaylistDialog
import io.siggi.togethertunes.shared.viewmodel.PlaylistManager
import io.siggi.togethertunes.shared.viewmodel.PlaylistManager.Companion as P
import io.siggi.togethertunes.shared.viewmodel.SidebarPlaylist
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.ui.frame.FrameIcons

// The Library tab's playlists on the shared PlaylistManager (ui.md "Autoplay from playlists", "Library rules"):
// each row has the autoplay dot of the room open here (a button that toggles it), a click opens the playlist,
// Ctrl / Cmd-click toggles it for autoplay, a double-click makes it the only one, right-click and ⋯ open its menu
// (Use / Stop using / Use only this one for autoplay, Open, Rename…, Delete…), and on touch a long press toggles
// it (without a room: opens the menu). The user's own playlists drag up and down (the mouse moving while pressed;
// on touch, moving after the long press). + New Playlist, the error line, the others' autoplay playlists, and the
// questions (native alerts) are here too. The wide sidebar and the narrow Library pane both use these.

/**
 * The playlists' part of the Library tab after the library entries: + New Playlist, the user's playlists (dragged
 * into a new order through [reorder]), the error line and "Autoplay from others". [narrow] draws the rows as the
 * narrow layout's list rows. Liked Songs' row is [LibraryPlaylistRow] in the entries above.
 */
fun LazyListScope.playlistItems(
    sidebar: SidebarState,
    manager: PlaylistManager?,
    reorder: ReorderState?,
    narrow: Boolean,
    navigate: (Route) -> Unit,
) {
    if (sidebar.newPlaylist && manager != null) {
        item(key = "pl.new") {
            SideRow(narrow, selected = false, modifier = Modifier.clickable { manager.newPlaylist() }.testTag("sidebar.newPlaylist")) {
                Spacer(Modifier.width(DOT))
                Text(P.NEW_PLAYLIST, style = rowText(narrow), maxLines = 1, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    items(sidebar.playlists, key = { "pl:" + it.id }) { p ->
        PlaylistRow(p, sidebar, manager, reorder?.takeIf { p.draggable }, narrow, navigate)
    }
    sidebar.playlistError?.let { e ->
        item(key = "pl.error") {
            Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag("sidebar.playlistError"))
        }
    }
    if (sidebar.others.isNotEmpty()) {
        item(key = "pl.others") {
            Text(P.OTHERS_HEADING, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).testTag("sidebar.others"))
        }
        items(sidebar.others, key = { "others:" + it.id }) { o ->
            SideRow(narrow, selected = false, modifier = Modifier.clickable { navigate(o.route) }.testTag("sidebar.others." + o.id)) {
                Dot(on = true)
                Text(o.name, style = rowText(narrow), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Text(" · " + o.owner, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/** Liked Songs among the library entries: a playlist row (its dot and menu), never dragged. */
@Composable
fun LibraryPlaylistRow(p: SidebarPlaylist, sidebar: SidebarState, manager: PlaylistManager?, narrow: Boolean, navigate: (Route) -> Unit) {
    PlaylistRow(p, sidebar, manager, null, narrow, navigate)
}

/** The [ReorderState] of the sidebar's playlists: its keys are their ids, a drop moves one through [manager]. */
@Composable
fun rememberPlaylistReorder(sidebar: SidebarState, manager: PlaylistManager?, list: androidx.compose.foundation.lazy.LazyListState?): ReorderState? {
    val reorder = rememberReorderState(list)
    if (manager == null || !manager.manages) return null
    reorder.keys = sidebar.playlists.filter { it.draggable }.map { it.id }
    reorder.onDrop = { moved, before -> moved.firstOrNull()?.let { manager.move(it, before) } }
    return reorder
}

private val DOT = 28.dp

@Composable
private fun rowText(@Suppress("UNUSED_PARAMETER") narrow: Boolean) = MaterialTheme.typography.bodyLarge

/** A row of the Library tab, as the sidebar's (wide) or the narrow list's. */
@Composable
private fun SideRow(narrow: Boolean, selected: Boolean, modifier: Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val shape = RoundedCornerShape(if (narrow) 0.dp else 20.dp)
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = if (narrow) 56.dp else 40.dp)
            .clip(shape)
            // The open view or playlist: the accent at 30 % over the background (ui.md, Accent colour).
            .background(if (selected) LocalTTColours.current.sidebarMark else androidx.compose.ui.graphics.Color.Transparent)
            .then(modifier)
            .padding(start = if (narrow) 4.dp else 0.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** The dot: Siggi's autoplay on (filled) for autoplay, off (a ring) not; nothing without a room open here ([on] null). */
@Composable
private fun Dot(on: Boolean?) {
    Box(Modifier.size(DOT), contentAlignment = Alignment.Center) {
        if (on == null) return@Box
        TTIcon(autoplayIcon(on), contentDescription = null, size = 12.dp, tint = MaterialTheme.colorScheme.primary)
    }
}

/**
 * One playlist row: the dot (a button with a room open here), the name, ⋯, and its menu. A press is read here
 * (button, modifier keys, a long press on touch) and handed to [manager]; with [reorder] the row drags.
 */
@Composable
private fun PlaylistRow(
    p: SidebarPlaylist,
    sidebar: SidebarState,
    manager: PlaylistManager?,
    reorder: ReorderState?,
    narrow: Boolean,
    navigate: (Route) -> Unit,
) {
    if (manager == null) {
        SideRow(narrow, p.selected, Modifier.clickable { navigate(p.route) }.testTag("sidebar.playlist." + p.id)) {
            Spacer(Modifier.width(DOT))
            Text(p.name, style = rowText(narrow), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var menuAt by remember { mutableStateOf<DpOffset?>(null) }
    val density = LocalDensity.current
    val current by rememberUpdatedState(p)
    val currentReorder by rememberUpdatedState(reorder)
    val pin = rememberDragPin()
    // The frame's drag (wide): the row drags across the frame and takes songs, files and links.
    val app = LocalAppDrag.current
    val currentApp by rememberUpdatedState(app)
    val zone = rememberDropZone(app, DropTarget.SidebarPlaylist(p.id, p.name))
    /** Where a drag of this row reports: the frame's drag (it carries the playlist), else the list's own. */
    fun sink(r: ReorderState): DragSink {
        val a = currentApp ?: return r.also { it.start(listOf(current.id)) }
        a.begin(DragPayload.Playlist(current.id), emptyList(), listOf(current.name), origin = r, keys = listOf(current.id))
        return a
    }
    val gestures = Modifier
        .onPlaced { coords = it }
        .let { m -> reorder?.let { m.reorderRow(it, p.id) } ?: m }
        .dropPart(zone)
        .pointerInput(manager) {
            awaitEachGesture {
                var event: PointerEvent
                do {
                    event = awaitPointerEvent()
                } while (event.type != PointerEventType.Press)
                val down = event.changes.first()
                val height = size.height
                fun menuHere(at: Offset) {
                    menuAt = with(density) { DpOffset(at.x.toDp(), (at.y - height).toDp()) }
                }
                if (event.buttons.isSecondaryPressed) {
                    down.consume()
                    menuHere(down.position)
                    manager.openMenu(current.id)
                    waitForUpOrCancellation()?.consume()
                    return@awaitEachGesture
                }
                val k = event.keyboardModifiers
                val mods = Mods(shift = k.isShiftPressed, ctrl = k.isCtrlPressed, meta = k.isMetaPressed)
                val r = currentReorder
                if (down.type == PointerType.Mouse) {
                    when (val end = awaitUpOrDrag(down.id, down.position, size, canDrag = r != null)) {
                        is PressEnd.Up -> if (end.inside) {
                            end.change.consume()
                            manager.click(current.id, mods)
                        }
                        is PressEnd.Dragged -> if (r != null) {
                            followDrag(down.id, { coords }, sink(r), end.change, pin)
                        }
                        PressEnd.Cancelled -> Unit
                    }
                    return@awaitEachGesture
                }
                // Touch: a tap opens; a long press toggles for autoplay (no room: the menu), or, moved, drags the row.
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
                    manager.click(current.id, mods)
                    return@awaitEachGesture
                }
                if (r != null) {
                    when (val end = awaitUpOrDrag(down.id, down.position, size, canDrag = true)) {
                        is PressEnd.Dragged -> {
                            followDrag(down.id, { coords }, sink(r), end.change, pin)
                            return@awaitEachGesture
                        }
                        is PressEnd.Up -> end.change.consume()
                        PressEnd.Cancelled -> return@awaitEachGesture
                    }
                } else {
                    waitForUpOrCancellation()?.consume()
                }
                menuHere(down.position)
                manager.longPress(current.id)
            }
        }
    Box {
        SideRow(
            narrow,
            p.selected,
            gestures.semantics(mergeDescendants = true) {
                selected = p.selected
                role = Role.Button
                p.hint?.let { stateDescription = it }
                onClick {
                    manager.click(p.id)
                    true
                }
            }.testTag("sidebar.playlist." + p.id),
        ) {
            if (p.autoplay != null) {
                Box(
                    Modifier.width(DOT).height(DOT).clip(CircleShape).clickable { manager.toggle(p.id) }
                        .semantics {
                            contentDescription = p.dotLabel
                            role = Role.Checkbox
                        }
                        .testTag("sidebar.dot." + p.id),
                    contentAlignment = Alignment.Center,
                ) { Dot(p.autoplay) }
            } else {
                Spacer(Modifier.width(DOT))
            }
            Text(p.name, style = rowText(narrow), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconButton(
                onClick = {
                    val w = coords?.takeIf { it.isAttached }?.size?.width ?: 0
                    menuAt = with(density) { DpOffset((w.toDp() - 220.dp).coerceAtLeast(0.dp), 0.dp) }
                    manager.openMenu(p.id)
                },
                modifier = Modifier.size(if (narrow) 40.dp else 32.dp).semantics { contentDescription = p.moreLabel }.testTag("sidebar.more." + p.id),
            ) {
                TTIcon(IconName.MORE, contentDescription = null, size = 18.dp)
            }
        }
        val menu = sidebar.playlistMenu?.takeIf { it.id == p.id }
        DropdownMenu(
            expanded = menu != null,
            onDismissRequest = { manager.closeMenu() },
            offset = menuAt ?: DpOffset.Zero,
            modifier = Modifier.testTag("playlistmenu"),
        ) {
            for (a in menu?.actions.orEmpty()) {
                DropdownMenuItem(text = { Text(a.label) }, onClick = { manager.choose(a) }, modifier = Modifier.testTag("playlistmenu." + a.name))
            }
        }
    }
}

/** The question a playlist action asks (an alert with a name field, or Delete), or a failure's alert. */
@Composable
fun PlaylistDialogs(dialog: PlaylistDialog?, manager: PlaylistManager?) {
    if (dialog == null || manager == null) return
    var text by remember(dialog) { mutableStateOf(dialog.value) }
    val focus = remember(dialog) { FocusRequester() }
    AlertDialog(
        onDismissRequest = manager::cancelDialog,
        title = if (dialog.input) ({ Text(dialog.text, modifier = Modifier.testTag("playlistDialog.text")) }) else null,
        text = {
            if (dialog.input) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(200) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("playlistDialog.field"),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { manager.submitDialog(text) }),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                )
                LaunchedEffect(dialog) {
                    try {
                        focus.requestFocus()
                    } catch (_: IllegalStateException) {
                        // Not focusable yet.
                    }
                }
            } else {
                Text(dialog.text, modifier = Modifier.testTag("playlistDialog.text"))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { manager.submitDialog(if (dialog.input) text else null) },
                colors = if (dialog.danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(),
                modifier = Modifier.testTag("playlistDialog.ok"),
            ) { Text(dialog.okLabel) }
        },
        dismissButton = if (dialog.cancel) ({
            TextButton(onClick = manager::cancelDialog, modifier = Modifier.testTag("playlistDialog.cancel")) { Text(P.CANCEL) }
        }) else null,
        modifier = Modifier.testTag("playlistDialog"),
    )
}
