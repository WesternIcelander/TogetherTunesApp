package io.siggi.togethertunes.ui.rooms

import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.shared.viewmodel.IconName
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.alone.LeaveChoice
import io.siggi.togethertunes.shared.alone.LeaveOffer
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.CreateRoomField
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.NewRoomForm
import io.siggi.togethertunes.shared.viewmodel.OpenLinkForm
import io.siggi.togethertunes.shared.viewmodel.RoomListRules
import io.siggi.togethertunes.shared.viewmodel.RoomRow
import io.siggi.togethertunes.shared.viewmodel.RoomsState
import io.siggi.togethertunes.shared.viewmodel.RoomsViewModel
import io.siggi.togethertunes.shared.viewmodel.RoomsViewModel.Companion as T
import io.siggi.togethertunes.ui.frame.FrameIcons

// The room list (ui.md "Layout (desktop)": the sidebar's Rooms tab with "New Room +" (and the app's Open link), a search box and the
// rooms with their listener counts) and the Rooms screen (the web's rooms view: New Room's form, the search
// and every room with its owner, visibility, control, your role and listeners, Load more), on the shared
// RoomsViewModel. Leave's fork / restore question is a native dialog.

/** The search box of the room list (an unlisted room's exact link name or link finds it too). */
@Composable
fun RoomSearchField(state: RoomsState, vm: RoomsViewModel, modifier: Modifier = Modifier, tag: String = "rooms.search") {
    OutlinedTextField(
        value = state.query,
        onValueChange = vm::setQuery,
        modifier = modifier.testTag(tag),
        singleLine = true,
        placeholder = { Text(T.FIND_A_ROOM, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { TTIcon(IconName.SEARCH, contentDescription = null, size = 20.dp) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { vm.load() }),
        shape = RoundedCornerShape(24.dp),
    )
}

/**
 * The sidebar's Rooms tab (wide) or the Rooms pane (narrow): New Room + (users who may create rooms), the
 * search, the rooms with their listener counts, the status line. [row] draws one room ([RoomRow.current]
 * is the room open here).
 */
fun LazyListScope.roomListItems(
    state: RoomsState,
    vm: RoomsViewModel,
    tagPrefix: String,
    row: @Composable (RoomRow) -> Unit,
) {
    item(key = "rooms.new") {
        Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (state.canCreate) {
                TextButton(onClick = vm::openNewRoom, modifier = Modifier.testTag("$tagPrefix.newRoom")) {
                    Text(T.NEW_ROOM + " +")
                }
            }
            // The app's addition: a room or item URL pasted (the app has no address bar).
            TextButton(onClick = vm::showOpenLink, modifier = Modifier.testTag("$tagPrefix.openLink")) { Text(T.OPEN_LINK) }
        }
        OpenLinkDialog(state.openLink, vm)
    }
    item(key = "rooms.search") {
        RoomSearchField(state, vm, Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), "$tagPrefix.search")
    }
    items(state.rows, key = { "room:" + it.id }) { r -> row(r) }
    state.status?.let { s ->
        item(key = "rooms.status") {
            Text(s, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp).testTag("$tagPrefix.status"))
        }
    }
    if (state.more) {
        item(key = "rooms.more") {
            TextButton(onClick = vm::loadMore, enabled = !state.loadingMore, modifier = Modifier.padding(horizontal = 8.dp).testTag("$tagPrefix.more")) {
                Text(T.LOAD_MORE)
            }
        }
    }
}

/**
 * The Rooms screen ([Route.Rooms]): the intro, New Room's form (focused when New Room was chosen), the search,
 * every room with its details, and Load more. As items of the screen's list, after its title.
 */
fun LazyListScope.roomsScreenItems(state: RoomsState, vm: RoomsViewModel, navigate: (Route) -> Unit) {
    item(key = "rooms.intro") {
        Text(state.intro, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    }
    if (state.canCreate) {
        item(key = "rooms.create") { NewRoomForm(state.form, state.focusCreate, vm, Modifier.padding(16.dp).widthIn(max = 560.dp)) }
    }
    item(key = "rooms.search") {
        RoomSearchField(state, vm, Modifier.fillMaxWidth().widthIn(max = 560.dp).padding(horizontal = 16.dp, vertical = 8.dp), "roomsScreen.search")
    }
    items(state.rows, key = { "room:" + it.id }) { r -> RoomDetailsRow(r) { navigate(r.route) } }
    state.status?.let { s ->
        item(key = "rooms.status") {
            Text(s, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp).testTag("roomsScreen.status"))
        }
    }
    if (state.more) {
        item(key = "rooms.more") {
            OutlinedButton(onClick = vm::loadMore, enabled = !state.loadingMore, modifier = Modifier.padding(16.dp).testTag("roomsScreen.more")) {
                Text(T.LOAD_MORE)
            }
        }
    }
}

/** A room with its owner, visibility, control, the caller's role and how many are in it now. */
@Composable
fun RoomDetailsRow(r: RoomRow, onClick: () -> Unit) {
    val details = buildList {
        add(if (r.ownerIsGuest) r.owner + " (" + T.GUEST + ")" else r.owner)
        add(r.visibility)
        add(r.control)
        if (r.role.isNotEmpty()) add(r.role)
    }.joinToString(" · ")
    ListItem(
        headlineContent = {
            Text(r.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (r.current) FontWeight.SemiBold else null)
        },
        supportingContent = { Text(details, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                Text(r.listeners.toString(), style = MaterialTheme.typography.titleSmall)
                Text(T.LISTENING, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        modifier = Modifier.clickable(onClick = onClick).testTag("roomsScreen.room." + r.id),
    )
}

/** New Room's form: name, link name (checked as typed), visibility, control, Create room, the errors. */
@Composable
fun NewRoomForm(form: NewRoomForm, focusCreate: Int, vm: RoomsViewModel, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(focusCreate) {
        if (focusCreate > 0) {
            try {
                focus.requestFocus()
            } catch (_: IllegalStateException) {
                // Not on screen yet.
            }
        }
    }
    Column(modifier.testTag("rooms.form"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(T.CREATE_ROOM, style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = form.name,
            onValueChange = { vm.editForm(name = it) },
            label = { Text(T.NAME) },
            singleLine = true,
            isError = CreateRoomField.NAME in form.errors,
            supportingText = form.errors[CreateRoomField.NAME]?.let { e -> { Text(e) } },
            modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("rooms.form.name"),
        )
        OutlinedTextField(
            value = form.slug,
            onValueChange = { vm.editForm(slug = it) },
            label = { Text(T.LINK_NAME) },
            placeholder = { Text(T.LINK_NAME_PLACEHOLDER) },
            singleLine = true,
            isError = CreateRoomField.SLUG in form.errors,
            supportingText = { Text(form.errors[CreateRoomField.SLUG] ?: T.LINK_NAME_HINT) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("rooms.form.slug"),
        )
        Choice(T.VISIBILITY, RoomListRules.VISIBILITY_CHOICES, form.visibility, form.errors[CreateRoomField.VISIBILITY], "rooms.form.visibility") {
            vm.editForm(visibility = it)
        }
        Choice(T.CONTROL, RoomListRules.CONTROL_MODE_CHOICES, form.controlMode, form.errors[CreateRoomField.CONTROL_MODE], "rooms.form.control") {
            vm.editForm(controlMode = it)
        }
        Button(onClick = vm::create, enabled = !form.busy, modifier = Modifier.testTag("rooms.form.create")) { Text(T.CREATE_ROOM) }
        form.error?.let { e ->
            Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("rooms.form.error"))
        }
    }
}

/** A labelled choice (the web's select) as a button with a menu. */
@Composable
private fun Choice(label: String, choices: List<Pair<String, String>>, value: String, error: String?, tag: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.testTag(tag)) {
                Text(choices.firstOrNull { it.first == value }?.second ?: value)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((v, l) in choices) {
                    DropdownMenuItem(text = { Text(l) }, onClick = {
                        open = false
                        onPick(v)
                    }, modifier = Modifier.testTag("$tag.$v"))
                }
            }
        }
        error?.let { e -> Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}

/** Open link's dialog: the link field (Return opens), the hint or why it couldn't be opened, Open and Cancel. */
@Composable
fun OpenLinkDialog(form: OpenLinkForm?, vm: RoomsViewModel) {
    if (form == null) return
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (_: IllegalStateException) {
            // Not on screen yet.
        }
    }
    AlertDialog(
        onDismissRequest = vm::closeOpenLink,
        title = { Text(T.OPEN_LINK) },
        text = {
            OutlinedTextField(
                value = form.text,
                onValueChange = vm::editOpenLink,
                label = { Text(T.OPEN_LINK_LABEL) },
                singleLine = true,
                isError = form.error != null,
                supportingText = { Text(form.error ?: T.OPEN_LINK_HINT, modifier = Modifier.testTag("openLink.message")) },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { vm.submitOpenLink() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("openLink.field"),
            )
        },
        confirmButton = { TextButton(onClick = vm::submitOpenLink, modifier = Modifier.testTag("openLink.open")) { Text(T.OPEN) } },
        dismissButton = { TextButton(onClick = vm::closeOpenLink, modifier = Modifier.testTag("openLink.cancel")) { Text(T.CANCEL) } },
        modifier = Modifier.testTag("openLink"),
    )
}

/**
 * Leave's question ([LeaveOffer]): fork (the room's song and queue come along), restore (what played before),
 * and Cancel unless the room was deleted.
 */
@Composable
fun LeaveDialog(offer: LeaveOffer?, answer: (LeaveChoice?) -> Unit) {
    if (offer == null) return
    AlertDialog(
        onDismissRequest = { if (offer.cancellable) answer(null) },
        title = { Text(FrameViewModel.LEAVE_TITLE) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(offer.question, modifier = Modifier.testTag("leave.question"))
                TextButton(onClick = { answer(LeaveChoice.FORK) }, modifier = Modifier.fillMaxWidth().testTag("leave.fork")) {
                    Text(offer.fork, modifier = Modifier.fillMaxWidth())
                }
                TextButton(onClick = { answer(LeaveChoice.RESTORE) }, modifier = Modifier.fillMaxWidth().testTag("leave.restore")) {
                    Text(offer.restore, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {},
        dismissButton = if (offer.cancellable) {
            { TextButton(onClick = { answer(null) }, modifier = Modifier.testTag("leave.cancel")) { Text(FrameViewModel.CANCEL) } }
        } else {
            null
        },
    )
}

