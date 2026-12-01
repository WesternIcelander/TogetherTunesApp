@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package io.siggi.togethertunes.ui.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.AdminUserDialog
import io.siggi.togethertunes.shared.viewmodel.AdminUserPanel
import io.siggi.togethertunes.shared.viewmodel.AdminUserRow
import io.siggi.togethertunes.shared.viewmodel.AdminUsersState
import io.siggi.togethertunes.shared.viewmodel.AdminUsersViewModel
import io.siggi.togethertunes.shared.viewmodel.AdminRules as A
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.LetterAvatar
import io.siggi.togethertunes.ui.frame.UserAvatar
import io.siggi.togethertunes.ui.library.LocalItemToolsEnv
import io.siggi.togethertunes.ui.settings.AvatarCropDialog
import io.siggi.togethertunes.ui.settings.cropPicture
import io.siggi.togethertunes.ui.settings.decodePicture
import io.siggi.togethertunes.ui.settings.encodePng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Administration → Users: the table with profile pictures and a user's panel (beside it when wide, instead of it when
// narrow), with the questions (Disable, Remove picture, Delete user… / Delete and purge… with the username typed out,
// Purge…).

@Composable
internal fun UsersSection(vm: AdminUsersViewModel, cover: CoverImage, wide: Boolean) {
    val s by vm.state.collectAsState()
    val panel = s.panel
    Column(Modifier.fillMaxWidth().testTag("admin.users"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Notice(s.notice, s.error, "admin.users")
        when {
            wide && panel != null -> Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { UserList(s, vm, cover) }
                Column(Modifier.weight(1f)) { UserPanel(panel, vm, cover) }
            }
            panel != null -> {
                TextButton(onClick = vm::closePanel, modifier = Modifier.testTag("admin.user.back")) { Text("‹ " + A.BACK_TO_USERS) }
                UserPanel(panel, vm, cover)
            }
            else -> UserList(s, vm, cover)
        }
    }
    UserDialogs(s.dialog, vm)
}

@Composable
private fun UserList(s: AdminUsersState, vm: AdminUsersViewModel, cover: CoverImage) {
    var query by remember { mutableStateOf(s.query) }
    SearchRow(query, { query = it }, A.USERS_SEARCH, "admin.users.search") { vm.search(query) }
    CheckRow(A.SHOW_DELETED, s.showDeleted, "admin.users.showDeleted") { vm.setShowDeleted(it) }
    if (!s.loaded) Muted(FrameViewModel.LOADING)
    if (s.loaded && s.rows.isEmpty() && s.error == null) Muted(s.emptyText, "admin.users.empty")
    Column(Modifier.fillMaxWidth()) {
        for (r in s.rows) {
            UserRowView(r, vm, cover)
            HorizontalDivider()
        }
    }
    LoadMore(s.hasMore, s.loadingMore, "admin.users.more", vm::loadMore)
    if (!s.showDeleted) CreateUser(s, vm)
}

@Composable
private fun UserRowView(r: AdminUserRow, vm: AdminUsersViewModel, cover: CoverImage) {
    val tag = "admin.user." + r.id
    Row(
        Modifier.fillMaxWidth()
            .let { if (r.deleted) it else it.clickable(role = Role.Button) { vm.select(r.id) } }
            .semantics { selected = r.selected }
            .padding(vertical = 8.dp, horizontal = 4.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (r.deleted) LetterAvatar("", 0, 36.dp, "$tag.avatar", deleted = true) else UserAvatar(r.pictureUrl, r.letter, r.colour, cover, 36.dp, "$tag.avatar")
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (r.deleted) {
                Text(r.displayName, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Small(r.id)
                Small(r.deletedText)
            } else {
                Text(r.username, fontWeight = if (r.selected) FontWeight.Bold else FontWeight.SemiBold)
                if (r.displayName.isNotEmpty()) Small(r.displayName)
                Small(listOf(r.roles, r.status).filter { it.isNotEmpty() }.joinToString(" · "), "$tag.status")
            }
        }
        if (r.deleted) DangerButton(A.PURGE_BUTTON, "$tag.purge") { vm.askPurge(r.id) }
    }
}

@Composable
private fun CreateUser(s: AdminUsersState, vm: AdminUsersViewModel) {
    var username by remember(s.createdCount) { mutableStateOf("") }
    var displayName by remember(s.createdCount) { mutableStateOf("") }
    var password by remember(s.createdCount) { mutableStateOf("") }
    Group(Modifier.padding(top = 8.dp).testTag("admin.users.create")) {
        SectionTitle(A.CREATE_USER_HEADING)
        Field(username, { username = it }, A.USERNAME, "admin.users.create.username", Modifier.fillMaxWidth(), A.USERNAME_MAX)
        Field(displayName, { displayName = it }, A.DISPLAY_NAME_OPTIONAL, "admin.users.create.displayName", Modifier.fillMaxWidth(), A.DISPLAY_NAME_MAX)
        Field(password, { password = it }, A.TEMPORARY_PASSWORD, "admin.users.create.password", Modifier.fillMaxWidth())
        Small(A.TEMPORARY_PASSWORD_HINT)
        Button(onClick = { vm.createUser(username, displayName, password) }, enabled = !s.creating && username.isNotBlank(), modifier = Modifier.testTag("admin.users.create.go")) {
            Text(A.CREATE_USER)
        }
        s.createError?.let { ErrorLine(it, "admin.users.create.error") }
    }
}

@Composable
private fun UserPanel(p: AdminUserPanel, vm: AdminUsersViewModel, cover: CoverImage) {
    OutlinedCard(Modifier.fillMaxWidth().testTag("admin.user.panel")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text(p.username, style = MaterialTheme.typography.titleLarge, modifier = Modifier.testTag("admin.user.panel.title"))
                Small(p.detail, "admin.user.panel.detail")
            }
            PictureGroup(p, vm, cover)
            NameGroup(p, vm)
            RolesGroup(p, vm)
            PasswordGroup(p, vm)
            Group {
                OutlinedButton(onClick = vm::toggleDisabled, enabled = !p.busy, modifier = Modifier.testTag("admin.user.disable")) {
                    Text(if (p.disabled) A.ENABLE_ACCOUNT else A.DISABLE_ACCOUNT)
                }
                p.disableError?.let { ErrorLine(it, "admin.user.disable.error") }
            }
            p.ipSessions?.let { ip ->
                HorizontalDivider()
                Group(Modifier.testTag("admin.user.ip")) {
                    SectionTitle(A.SESSIONS_HEADING)
                    if (!ip.loaded) {
                        OutlinedButton(onClick = vm::loadIpSessions, enabled = !ip.loading, modifier = Modifier.testTag("admin.user.ip.show")) { Text(A.SHOW_SESSIONS) }
                    }
                    ip.error?.let { ErrorLine(it, "admin.user.ip.error") }
                    if (ip.loaded && ip.error == null && ip.rows.isEmpty()) Muted(A.NO_LIVE_SESSIONS)
                    for (r in ip.rows) {
                        Column(Modifier.testTag("admin.user.ip." + r.id)) {
                            Text(r.lines.first(), style = MaterialTheme.typography.bodyMedium)
                            for (l in r.lines.drop(1)) Small(l)
                        }
                    }
                }
            }
            HorizontalDivider()
            LibraryImportSection(vm.importer(p.id))
            HorizontalDivider()
            Group {
                SectionTitle(A.DELETE_USER_HEADING)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DangerButton(A.DELETE_USER_BUTTON, "admin.user.delete", !p.busy, vm::askDelete)
                    DangerButton(A.DELETE_AND_PURGE_BUTTON, "admin.user.deletePurge", !p.busy, vm::askDeleteAndPurge)
                }
            }
        }
    }
}

@Composable
private fun PictureGroup(p: AdminUserPanel, vm: AdminUsersViewModel, cover: CoverImage) {
    val env = LocalItemToolsEnv.current
    val picker = env.avatarPicker ?: env.imagePicker
    val scope = rememberCoroutineScope()
    var cropping by remember(p.id) { mutableStateOf<ImageBitmap?>(null) }
    Group {
        SectionTitle(A.PROFILE_PICTURE)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            UserAvatar(p.pictureUrl, p.letter, p.colour, cover, 72.dp, "admin.user.avatar")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (picker != null) {
                    OutlinedButton(
                        onClick = {
                            picker.pick { picked ->
                                if (picked == null) return@pick
                                scope.launch {
                                    val image = try {
                                        withContext(Dispatchers.Default) { decodePicture(picked.read()) }
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (image == null) {
                                        vm.pictureUnreadable()
                                    } else {
                                        vm.pictureChosen()
                                        cropping = image
                                    }
                                }
                            }
                        },
                        enabled = !p.pictureBusy,
                        modifier = Modifier.testTag("admin.user.avatar.change"),
                    ) { Text(A.CHANGE_PICTURE) }
                }
                if (p.pictureUrl != null) {
                    OutlinedButton(onClick = vm::askRemovePicture, enabled = !p.pictureBusy, modifier = Modifier.testTag("admin.user.avatar.remove")) { Text(A.REMOVE_PICTURE) }
                }
            }
        }
        p.pictureError?.let { ErrorLine(it, "admin.user.avatar.error") }
    }
    cropping?.let { image ->
        AvatarCropDialog(
            image = image,
            error = p.cropError,
            busy = p.pictureBusy,
            onCancel = { cropping = null },
            onSave = { crop ->
                scope.launch {
                    val png = withContext(Dispatchers.Default) { encodePng(cropPicture(image, crop)) }
                    vm.savePicture(png) { cropping = null }
                }
            },
        )
    }
}

@Composable
private fun NameGroup(p: AdminUserPanel, vm: AdminUsersViewModel) {
    var name by remember(p.id, p.displayName) { mutableStateOf(p.displayName) }
    Group {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(name, { name = it }, A.DISPLAY_NAME, "admin.user.displayName", Modifier.weight(1f), A.DISPLAY_NAME_MAX)
            Button(onClick = { vm.saveDisplayName(name) }, enabled = !p.busy, modifier = Modifier.testTag("admin.user.displayName.save")) { Text(A.SAVE) }
        }
        p.nameError?.let { ErrorLine(it, "admin.user.displayName.error") }
    }
}

@Composable
private fun RolesGroup(p: AdminUserPanel, vm: AdminUsersViewModel) {
    var held by remember(p.id, p.roles) { mutableStateOf(p.roles.filter { it.held }.map { it.id }.toSet()) }
    Group(Modifier.testTag("admin.user.roles")) {
        SectionTitle(A.ROLES)
        for (r in p.roles) {
            CheckRow(r.name, r.id in held, "admin.user.role." + r.id) { on -> held = if (on) held + r.id else held - r.id }
        }
        OutlinedButton(onClick = { vm.saveRoles(p.roles.map { it.id }.filter { it in held }) }, enabled = !p.busy, modifier = Modifier.testTag("admin.user.roles.save")) {
            Text(A.SAVE_ROLES)
        }
        p.rolesError?.let { ErrorLine(it, "admin.user.roles.error") }
    }
}

@Composable
private fun PasswordGroup(p: AdminUserPanel, vm: AdminUsersViewModel) {
    var password by remember(p.id) { mutableStateOf("") }
    Group {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field(password, { password = it }, A.TEMPORARY_PASSWORD, "admin.user.password", Modifier.weight(1f))
            OutlinedButton(onClick = { vm.setTemporaryPassword(password) }, enabled = !p.busy, modifier = Modifier.testTag("admin.user.password.set")) { Text(A.SET_PASSWORD) }
        }
        p.passwordError?.let { ErrorLine(it, "admin.user.password.error") }
    }
}

@Composable
private fun UserDialogs(d: AdminUserDialog?, vm: AdminUsersViewModel) {
    when (d) {
        null -> Unit
        is AdminUserDialog.Disable -> Confirm(d.text, A.DISABLE, "admin.user.disable.confirm") { if (it) vm.confirm() else vm.cancelDialog() }
        is AdminUserDialog.RemovePicture -> Confirm(d.text, A.REMOVE_PICTURE, "admin.user.avatar.remove.confirm") { if (it) vm.confirm() else vm.cancelDialog() }
        is AdminUserDialog.Purge -> AlertDialog(
            onDismissRequest = vm::cancelDialog,
            title = { Text(A.PURGE_TITLE) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(d.text, modifier = Modifier.testTag("admin.user.purge.text"))
                    d.error?.let { ErrorLine(it, "admin.user.purge.error") }
                }
            },
            confirmButton = {
                Button(
                    onClick = { vm.confirm() },
                    enabled = !d.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    modifier = Modifier.testTag("admin.user.purge.ok"),
                ) { Text(A.PURGE) }
            },
            dismissButton = { TextButton(onClick = vm::cancelDialog, enabled = !d.busy) { Text(A.CANCEL) } },
        )
        is AdminUserDialog.Delete -> {
            var typed by remember(d.username, d.purge) { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = vm::cancelDialog,
                title = { Text(d.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(d.text, modifier = Modifier.testTag("admin.user.delete.text"))
                        OutlinedTextField(
                            value = typed,
                            onValueChange = { typed = it.take(64) },
                            singleLine = true,
                            placeholder = { Text(d.username) },
                            isError = d.error != null,
                            modifier = Modifier.fillMaxWidth().testTag("admin.user.delete.field"),
                        )
                        d.error?.let { ErrorLine(it, "admin.user.delete.error") }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { vm.confirm(typed) },
                        enabled = !d.busy,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                        modifier = Modifier.testTag("admin.user.delete.ok"),
                    ) { Text(d.okLabel) }
                },
                dismissButton = { TextButton(onClick = vm::cancelDialog, enabled = !d.busy) { Text(A.CANCEL) } },
            )
        }
    }
}
