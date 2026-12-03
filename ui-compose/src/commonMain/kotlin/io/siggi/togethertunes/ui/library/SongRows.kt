package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.ui.dnd.LocalAppDrag
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.shared.viewmodel.IconName
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.AddFromLinkViewModel
import io.siggi.togethertunes.shared.viewmodel.LibraryListState
import io.siggi.togethertunes.shared.viewmodel.LibraryRow
import io.siggi.togethertunes.shared.viewmodel.Mods
import io.siggi.togethertunes.shared.viewmodel.SongEffect
import io.siggi.togethertunes.shared.viewmodel.SongInteractionState
import io.siggi.togethertunes.shared.viewmodel.SongInteractions
import io.siggi.togethertunes.shared.viewmodel.SongInteractions.Companion as S
import io.siggi.togethertunes.ui.frame.FrameIcons

// The song rows' interactions on the shared SongInteractions (ui.md "Interaction rules (all layouts)"): a press
// on a row is read here (the button, the modifier keys, a long press on touch) and handed to the view model,
// which tells a click from a double-click and opens the item after its wait. The song menu is a dropdown at the
// row (at the pointer for right-click and long press, at the ⋯ button otherwise); Copy link goes to the
// clipboard and an external link to the system browser. The selection bar (Add to Queue, Cancel), the header's
// Add All and Select, and the question before Remove from library… are here too.

/** Where a row's parts are, to tell a press on the title from one beside it. */
private class RowPlaces {
    var row: LayoutCoordinates? = null
    var title: LayoutCoordinates? = null

    fun onTitle(position: Offset): Boolean {
        val r = row ?: return false
        val t = title ?: return false
        if (!r.isAttached || !t.isAttached) return false
        return r.localBoundingBoxOf(t).contains(position)
    }
}

/**
 * A song row with its interactions and its menu: [content] draws the row with the [gestures] modifier on the
 * whole row, the title modifier on the title cell (wide), and the ⋯ button's action. With [reorder] (an own
 * playlist in its own order) the row drags into a new place: with the mouse by moving it while pressed, on touch
 * by moving it after a long press (a long press let go without moving opens the menu, as before); the rows a drag
 * carries are [dragKeys]'s.
 */
@Composable
internal fun SongRowBox(
    row: LibraryRow,
    actions: LibraryListActions,
    songState: SongInteractionState,
    wide: Boolean,
    reorder: ReorderState? = null,
    dragKeys: (String) -> List<String> = { listOf(it) },
    content: @Composable (gestures: Modifier, titleModifier: Modifier, onMore: () -> Unit) -> Unit,
) {
    val songs = actions.songs
    if (songs == null) {
        content(Modifier.clickable { actions.navigate(row.route) }, Modifier, {})
        return
    }
    val places = remember { RowPlaces() }
    var menuAt by remember { mutableStateOf(DpOffset.Zero) }
    val density = LocalDensity.current
    val currentRow by rememberUpdatedState(row)
    val currentActions by rememberUpdatedState(actions)
    val currentReorder by rememberUpdatedState(reorder)
    val currentDragKeys by rememberUpdatedState(dragKeys)
    val pin = rememberDragPin()
    // The frame's drag (wide): rows drag across the frame (to playlists, the queue, other apps).
    val app = LocalAppDrag.current
    val currentApp by rememberUpdatedState(app)
    val gestures = Modifier
        .onPlaced { places.row = it }
        .let { m -> reorder?.let { m.reorderRow(it, row.key) } ?: m }
        .pointerInput(songs, wide) {
            awaitEachGesture {
                // Every button's press (awaitFirstDown takes only the primary button's).
                var event: PointerEvent
                do {
                    event = awaitPointerEvent()
                } while (event.type != PointerEventType.Press)
                val down = event.changes.first()
                val height = size.height
                val width = size.width
                fun menuHere(p: Offset) {
                    menuAt = with(density) { DpOffset(p.x.toDp(), (p.y - height).toDp()) }
                }
                if (event.buttons.isSecondaryPressed) {
                    down.consume()
                    menuHere(down.position)
                    songs.openMenu(currentRow)
                    waitForUpOrCancellation()?.consume()
                    return@awaitEachGesture
                }
                val k = event.keyboardModifiers
                val mods = Mods(shift = k.isShiftPressed, ctrl = k.isCtrlPressed, meta = k.isMetaPressed)
                val onTitle = places.onTitle(down.position)
                fun canDrag(): Boolean = currentReorder != null || (currentApp != null && currentActions.dragPayload(currentRow.key) != null)
                /** Starts the drag: the frame's (carrying the songs), else the list's own reorder. */
                fun drag(): DragSink? {
                    val key = currentRow.key
                    val a = currentApp
                    val payload = a?.let { currentActions.dragPayload(key) }
                    if (a != null && payload != null) {
                        a.begin(payload, currentActions.dragLinks(key), currentActions.dragTitles(key), currentReorder, currentDragKeys(key))
                        return a
                    }
                    val r = currentReorder ?: return null
                    r.start(currentDragKeys(key))
                    return r
                }
                if (down.type == PointerType.Mouse) {
                    when (val end = awaitUpOrDrag(down.id, down.position, size, canDrag = canDrag())) {
                        is PressEnd.Up -> if (end.inside) {
                            end.change.consume()
                            songs.click(currentRow, mods, onTitle, wide, currentActions::navigate)
                        }
                        is PressEnd.Dragged -> drag()?.let { followDrag(down.id, { places.row }, it, end.change, pin) }
                        PressEnd.Cancelled -> Unit
                    }
                    return@awaitEachGesture
                }
                // Touch (and pen): a long press opens the menu (or, moved before it is let go, drags the row).
                var long = false
                val up = try {
                    withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                } catch (_: PointerEventTimeoutCancellationException) {
                    long = true
                    null
                }
                if (long) {
                    val draggable = canDrag()
                    if (draggable) {
                        val end = awaitUpOrDrag(down.id, down.position, size, canDrag = true)
                        if (end is PressEnd.Dragged) {
                            drag()?.let { followDrag(down.id, { places.row }, it, end.change, pin) }
                            return@awaitEachGesture
                        }
                        if (end is PressEnd.Up) end.change.consume()
                        if (end == PressEnd.Cancelled) return@awaitEachGesture
                    }
                    menuHere(Offset(minOf(down.position.x, width.toFloat()), down.position.y))
                    songs.longPress(currentRow)
                    if (!draggable) waitForUpOrCancellation()?.consume()
                    return@awaitEachGesture
                }
                if (up == null) return@awaitEachGesture
                up.consume()
                songs.click(currentRow, mods, onTitle, wide, currentActions::navigate)
            }
        }
    val titleModifier = Modifier.onPlaced { places.title = it }
    Box {
        content(gestures, titleModifier) {
            val w = places.row?.takeIf { it.isAttached }?.size?.width ?: 0
            menuAt = with(density) { DpOffset((w.toDp() - 220.dp).coerceAtLeast(0.dp), 0.dp) }
            songs.openMenu(row)
        }
        SongMenu(row, songState, songs, wide, actions, menuAt)
    }
}

/** The row's song menu, while it is the open one. */
@Composable
private fun SongMenu(row: LibraryRow, songState: SongInteractionState, songs: SongInteractions, wide: Boolean, actions: LibraryListActions,
    offset: DpOffset) {
    val menu = songState.menu?.takeIf { it.key == row.key }
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val share = io.siggi.togethertunes.ui.rooms.rememberShareText()
    DropdownMenu(expanded = menu != null, onDismissRequest = { songs.closeMenu() }, offset = offset, modifier = Modifier.testTag("songmenu")) {
        for ((i, entry) in menu?.entries.orEmpty().withIndex()) {
            DropdownMenuItem(
                text = { Text(entry.label) },
                onClick = {
                    when (val effect = songs.choose(entry, wide, actions::navigate)) {
                        is SongEffect.Copy -> songs.copied(
                            try {
                                clipboard.setText(AnnotatedString(effect.text))
                                true
                            } catch (_: Exception) {
                                false
                            },
                        )
                        is SongEffect.Share -> share?.invoke(effect.text)
                        is SongEffect.OpenUrl -> try {
                            uri.openUri(effect.url)
                        } catch (_: Exception) {
                            // No browser to open it with.
                        }
                        null -> Unit
                    }
                },
                modifier = Modifier.testTag("songmenu.$i"),
            )
        }
    }
}

/** The row's ⋯ button (its menu, as on right-click and long press). */
@Composable
internal fun SongMoreButton(row: LibraryRow, onMore: () -> Unit) {
    IconButton(onClick = onMore, modifier = Modifier.semantics { contentDescription = S.moreFor(row.title) }.testTag("list.more." + row.key)) {
        TTIcon(IconName.MORE, contentDescription = null, size = 20.dp)
    }
}

/** The Select mode's checkbox (the row's tap toggles it too). */
@Composable
internal fun SelectBox(row: LibraryRow, checked: Boolean, onToggle: () -> Unit) {
    Checkbox(
        checked = checked,
        onCheckedChange = { onToggle() },
        modifier = Modifier.width(28.dp).semantics { contentDescription = S.selectLabel(row.title) }.testTag("list.check." + row.key),
    )
}

/** A selected row's background ([color]: the scheme's secondary container). */
internal fun Modifier.selectedBackground(selected: Boolean, color: Color): Modifier = if (selected) background(color) else this

/** The header's song actions: Add All: In Order / Shuffled (an own playlist with songs), and Select (narrow). */
@Composable
internal fun SongHeaderActions(
    state: LibraryListState,
    songState: SongInteractionState,
    songs: SongInteractions,
    wide: Boolean,
    /** "+ Add from link" (shown while [LibraryListState.addLink] is set). */
    onAddLink: () -> Unit = {},
    /** "+ Upload files" (null: not shown; [LibraryListState.upload] and a file picker). */
    onUpload: (() -> Unit)? = null,
) {
    val select = !wide && state.rows.isNotEmpty()
    val addLink = !StoreBuild.enabled && state.addLink != null
    if (!songState.addAll && !select && !addLink && onUpload == null) return
    FlowRow(
        Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (addLink) {
            // A captured label: a lambda without captures would be a singleton that R8 keeps in a store build.
            val label = AddFromLinkViewModel.BUTTON
            OutlinedButton(onClick = onAddLink, modifier = Modifier.testTag("list.addLink")) { Text(label) }
        }
        if (onUpload != null) {
            OutlinedButton(onClick = onUpload, modifier = Modifier.testTag("list.upload")) { Text(io.siggi.togethertunes.shared.viewmodel.UploadsViewModel.UPLOAD_FILES) }
        }
        if (songState.addAll) {
            Text(S.ADD_ALL, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton(onClick = { songs.addAll(shuffle = false) }, enabled = !songState.addingAll, modifier = Modifier.testTag("list.addAll.inOrder")) {
                Text(S.IN_ORDER)
            }
            OutlinedButton(onClick = { songs.addAll(shuffle = true) }, enabled = !songState.addingAll, modifier = Modifier.testTag("list.addAll.shuffled")) {
                Text(S.SHUFFLED)
            }
        }
        if (select) {
            FilterChip(
                selected = songState.selecting,
                onClick = { songs.setSelecting(!songState.selecting) },
                label = { Text(S.SELECT) },
                modifier = Modifier.testTag("list.select"),
            )
        }
    }
}

/** The selection bar while something is selected (or the Select mode is on): the count, Add to Queue and Cancel. */
@Composable
fun SongSelectionBar(songState: SongInteractionState, songs: SongInteractions) {
    val text = songState.barText ?: return
    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().testTag("list.selectBar")) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("list.selectCount"))
            Button(onClick = songs::addSelected, enabled = songState.canAddSelected, modifier = Modifier.testTag("list.selectQueue")) {
                Text(S.ADD_TO_QUEUE)
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = songs::clearSelection, modifier = Modifier.testTag("list.selectCancel")) { Text(S.CANCEL) }
        }
    }
    HorizontalDivider()
}

/** The question before Remove from library… (an alert with Remove and Cancel). */
@Composable
fun SongDialogs(songState: SongInteractionState, songs: SongInteractions) {
    val confirm = songState.confirm ?: return
    AlertDialog(
        onDismissRequest = songs::cancelConfirm,
        text = { Text(confirm.text, modifier = Modifier.testTag("list.confirmText")) },
        confirmButton = {
            TextButton(
                onClick = songs::confirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("list.confirmOk"),
            ) { Text(confirm.okLabel) }
        },
        dismissButton = { TextButton(onClick = songs::cancelConfirm, modifier = Modifier.testTag("list.confirmCancel")) { Text(S.CANCEL) } },
    )
}
