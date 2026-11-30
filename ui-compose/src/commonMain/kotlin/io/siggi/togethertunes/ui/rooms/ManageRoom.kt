package io.siggi.togethertunes.ui.rooms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.BansState
import io.siggi.togethertunes.shared.viewmodel.ManageLoad
import io.siggi.togethertunes.shared.viewmodel.ManageQuestion
import io.siggi.togethertunes.shared.viewmodel.ManageRoomState
import io.siggi.togethertunes.shared.viewmodel.ManageRoomViewModel
import io.siggi.togethertunes.shared.viewmodel.ManageRoomViewModel.Companion as M
import io.siggi.togethertunes.shared.viewmodel.ManageTab
import io.siggi.togethertunes.shared.viewmodel.MembersState
import io.siggi.togethertunes.shared.viewmodel.OutputBlock
import io.siggi.togethertunes.shared.viewmodel.OutputsState
import io.siggi.togethertunes.shared.viewmodel.RoomFields
import io.siggi.togethertunes.shared.viewmodel.RtmpForm
import io.siggi.togethertunes.shared.viewmodel.SettingField
import io.siggi.togethertunes.shared.viewmodel.SettingKind
import io.siggi.togethertunes.shared.viewmodel.SettingsForm

// Manage Room in the middle (the web's `roommanage.ts` and `outputspanel.ts`; ui.md "Manage Room"): the room's name
// and the viewer's role, Back to the room, then the tabs Settings | Members | Bans | Outputs. Settings: the room's
// fields and the setting groups (switches, numbers, menus, the server's greyed-out reasons and caps), Save settings,
// Delete room. Members: each member with the role menu, Make owner, Time out, Remove / Lift ban or Leave; Add by
// username. Bans: each ban or timeout with Unban. Outputs: each output's URL with Copy (and Share where the platform has
// a share sheet), the plain-HTTP URL and warning, Rotate URL, Turn on / off, Remove, the RTMP push with its target, key
// (Reveal, Copy) and status, its form; the notes; then the output and QR overlay settings. A member who doesn't
// moderate gets only Leave the room. Questions are AlertDialogs. What it shows is the shared ManageRoomViewModel's.

/** The wide layout's Manage Room: its own scrolling column. */
@Composable
fun ManageRoomScreen(vm: ManageRoomViewModel, navigate: (Route) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("manage.screen")) {
        ManageRoomContent(vm, navigate, wide = true, showTitle = true)
    }
}

/**
 * Manage Room's content (the wide screen's column, an item of the narrow screen's list). [showTitle]: the room's name
 * is drawn here (narrow: the screen's large title is above it).
 */
@Composable
fun ManageRoomContent(vm: ManageRoomViewModel, navigate: (Route) -> Unit, wide: Boolean, showTitle: Boolean) {
    val s by vm.state.collectAsState()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (wide) 0.dp else 16.dp).testTag("manage.page"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showTitle) {
            Text(
                s.title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() }.testTag("manage.title"),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            s.roomRoute?.let { r ->
                TextButton(onClick = { navigate(r) }, modifier = Modifier.testTag("manage.back")) { Text(s.backLabel) }
            }
            s.roleLine?.let { Muted(it, "manage.role") }
        }
        when (s.load) {
            ManageLoad.LOADING -> Muted(M.LOADING, "manage.loading")
            ManageLoad.FAILED -> {
                s.failure?.let { ErrorLine(it, "manage.failure") }
                OutlinedButton(onClick = vm::reload, modifier = Modifier.testTag("manage.tryAgain")) { Text(M.TRY_AGAIN) }
            }
            ManageLoad.NOT_MANAGER -> Text(M.NOT_MANAGER, modifier = Modifier.testTag("manage.notManager"))
            ManageLoad.MEMBERSHIP -> s.membership?.let { m ->
                Text(m.text, modifier = Modifier.testTag("manage.membership"))
                Button(
                    onClick = vm::leaveMembership,
                    enabled = !m.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("manage.leaveRoom"),
                ) { Text(m.leaveLabel) }
                m.error?.let { ErrorLine(it, "manage.membership.error") }
            }
            ManageLoad.READY -> Ready(s, vm)
        }
    }
    QuestionDialog(s.question, vm)
}

@Composable
private fun Ready(s: ManageRoomState, vm: ManageRoomViewModel) {
    PrimaryScrollableTabRow(selectedTabIndex = s.tabs.indexOf(s.tab), edgePadding = 0.dp, modifier = Modifier.testTag("manage.tabs")) {
        for (t in s.tabs) {
            Tab(selected = s.tab == t, onClick = { vm.selectTab(t) }, text = { Text(t.label) }, modifier = Modifier.testTag("manage.tab." + t.name.lowercase()))
        }
    }
    when (s.tab) {
        ManageTab.SETTINGS -> SettingsTab(s, vm)
        ManageTab.MEMBERS -> MembersTab(s.members, vm)
        ManageTab.BANS -> BansTab(s.bans, vm)
        ManageTab.OUTPUTS -> OutputsTab(s, vm)
    }
}

// ---- Settings ----

@Composable
private fun SettingsTab(s: ManageRoomState, vm: ManageRoomViewModel) {
    val form = s.settings ?: return
    Column(Modifier.widthIn(max = 720.dp).testTag("manage.settings"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (form.readOnly) Muted(form.readOnlyText, "manage.settings.readOnly")
        s.room?.let { RoomFieldsSection(it, vm) }
        SettingGroups(form, vm)
        SaveRow(form, "manage.settings", vm::saveSettings)
        if (s.canDelete) {
            OutlinedCard(Modifier.fillMaxWidth().testTag("manage.delete")) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle(M.DELETE_THE_ROOM)
                    Muted(M.DELETE_TEXT, "manage.delete.text")
                    Button(
                        onClick = vm::deleteRoom,
                        enabled = !s.deleting,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("manage.delete.button"),
                    ) { Text(M.DELETE_ROOM) }
                    s.deleteError?.let { ErrorLine(it, "manage.delete.error") }
                }
            }
        }
    }
}

@Composable
private fun RoomFieldsSection(f: RoomFields, vm: ManageRoomViewModel) {
    SectionTitle(M.ROOM)
    OutlinedTextField(
        value = f.name,
        onValueChange = vm::setName,
        label = { Text(M.NAME) },
        enabled = f.enabled,
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("manage.field.name"),
    )
    OutlinedTextField(
        value = f.slug,
        onValueChange = vm::setSlug,
        label = { Text(M.LINK_NAME) },
        enabled = f.enabled,
        singleLine = true,
        supportingText = { Text(f.addressText) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth().testTag("manage.field.slug"),
    )
    Choice(M.VISIBILITY, f.visibilityChoices, f.visibility, f.enabled, "manage.field.visibility", vm::setVisibility)
    Choice(M.CONTROL, f.controlChoices, f.controlMode, f.enabled, "manage.field.control", vm::setControlMode)
}

@Composable
private fun SettingGroups(form: SettingsForm, vm: ManageRoomViewModel) {
    for (g in form.groups) {
        Column(Modifier.fillMaxWidth().testTag("manage.group." + g.id), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider()
            SectionTitle(g.title)
            for (f in g.fields) SettingRow(f, vm)
            for ((i, n) in g.notes.withIndex()) Muted(n, "manage.group." + g.id + ".note.$i")
        }
    }
}

private fun settingTag(key: String) = "manage.setting." + key

@Composable
private fun SettingRow(f: SettingField, vm: ManageRoomViewModel) {
    val tag = settingTag(f.key)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        when (f.kind) {
            SettingKind.BOOL -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(checked = f.checked, onCheckedChange = { vm.setChecked(f.key, it) }, enabled = f.enabled, modifier = Modifier.testTag(tag))
                Text(f.label, modifier = Modifier.weight(1f))
            }
            SettingKind.SELECT -> Choice(f.label, f.options, f.text, f.enabled, tag) { vm.setValue(f.key, it) }
            SettingKind.INT, SettingKind.THRESHOLD, SettingKind.TEXT -> OutlinedTextField(
                value = f.text,
                onValueChange = { vm.setValue(f.key, it) },
                label = { Text(f.label) },
                placeholder = f.placeholder?.let { p -> { Text(p) } },
                enabled = f.enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when (f.kind) {
                        SettingKind.INT -> KeyboardType.Number
                        SettingKind.THRESHOLD -> KeyboardType.Decimal
                        else -> KeyboardType.Uri
                    },
                    autoCorrectEnabled = false,
                ),
                modifier = Modifier.fillMaxWidth().testTag(tag),
            )
        }
        Small(f.defaultText, "$tag.default")
        f.disabledReason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("$tag.disabled")) }
        f.capNote?.let { Small(it, "$tag.cap") }
        f.help?.let { Small(it, "$tag.help") }
    }
}

@Composable
private fun SaveRow(form: SettingsForm, tag: String, save: () -> Unit) {
    if (form.readOnly) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = save, enabled = !form.saving, modifier = Modifier.testTag("$tag.save")) { Text(form.saveLabel) }
        form.saved?.let { Muted(it, "$tag.saved") }
    }
    form.error?.let { ErrorLine(it, "$tag.error") }
}

// ---- Members ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MembersTab(m: MembersState, vm: ManageRoomViewModel) {
    Column(Modifier.fillMaxWidth().testTag("manage.members"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (r in m.rows) {
            val tag = "manage.member." + r.id
            Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(r.user.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
                    Text(r.roleText, modifier = Modifier.testTag("$tag.role"))
                    Small(r.since, "$tag.since")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (r.roleChoices.isNotEmpty()) {
                        RoleMenu(r.roleChoices, r.role, !r.busy, "$tag.roleMenu") { vm.setMemberRole(r.id, it) }
                    }
                    if (r.canMakeOwner) OutlinedButton(onClick = { vm.makeOwner(r.id) }, enabled = !r.busy, modifier = Modifier.testTag("$tag.makeOwner")) { Text(M.MAKE_OWNER) }
                    if (r.canTimeOut) OutlinedButton(onClick = { vm.timeOut(r.id) }, enabled = !r.busy, modifier = Modifier.testTag("$tag.timeOut")) { Text(M.TIME_OUT) }
                    r.removeLabel?.let { l ->
                        OutlinedButton(onClick = { vm.removeMember(r.id) }, enabled = !r.busy, modifier = Modifier.testTag("$tag.remove")) { Text(l) }
                    }
                    if (r.canLeave) OutlinedButton(onClick = vm::leaveRole, modifier = Modifier.testTag("$tag.leave")) { Text(M.LEAVE) }
                }
            }
            HorizontalDivider()
        }
        if (m.loading && m.rows.isEmpty()) Muted(M.LOADING, "manage.members.loading")
        if (m.more) OutlinedButton(onClick = vm::moreMembers, enabled = !m.loading, modifier = Modifier.testTag("manage.members.more")) { Text(M.LOAD_MORE) }
        m.error?.let { ErrorLine(it, "manage.members.error") }
        if (m.addRoles.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = m.addUsername,
                    onValueChange = vm::setAddUsername,
                    label = { Text(M.USERNAME) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { vm.addMember() }),
                    modifier = Modifier.widthIn(min = 200.dp, max = 320.dp).testTag("manage.add.username"),
                )
                RoleMenu(m.addRoles, m.addRole, true, "manage.add.role", vm::setAddRole)
                Button(onClick = vm::addMember, enabled = !m.adding && m.addUsername.isNotBlank(), modifier = Modifier.testTag("manage.add")) { Text(M.ADD) }
            }
            m.addError?.let { ErrorLine(it, "manage.add.error") }
        }
    }
}

@Composable
private fun RoleMenu(choices: List<Pair<String, String>>, value: String, enabled: Boolean, tag: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.testTag(tag)) {
            Text(M.ROLE + ": " + (choices.firstOrNull { it.first == value }?.second ?: value))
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
}

// ---- Bans ----

@Composable
private fun BansTab(b: BansState, vm: ManageRoomViewModel) {
    Column(Modifier.fillMaxWidth().testTag("manage.bans"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Muted(b.intro, "manage.bans.intro")
        for (r in b.rows) {
            val tag = "manage.ban." + r.key
            Row(Modifier.fillMaxWidth().testTag(tag), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(r.person.name, fontWeight = FontWeight.SemiBold)
                    Text(r.restriction, modifier = Modifier.testTag("$tag.restriction"))
                    Small(r.identifiedBy + (r.ip?.let { " $it" } ?: ""), "$tag.identifiedBy")
                    r.coveredNote?.let { Small(it, "$tag.covered") }
                    Small(r.since, "$tag.since")
                }
                OutlinedButton(onClick = { vm.unban(r.key) }, modifier = Modifier.testTag("$tag.unban")) { Text(M.UNBAN) }
            }
            HorizontalDivider()
        }
        b.emptyText?.let { Muted(it, "manage.bans.empty") }
        if (b.more) OutlinedButton(onClick = vm::moreBans, modifier = Modifier.testTag("manage.bans.more")) { Text(M.LOAD_MORE) }
        b.error?.let { ErrorLine(it, "manage.bans.error") }
    }
}

// ---- Outputs ----

@Composable
private fun OutputsTab(s: ManageRoomState, vm: ManageRoomViewModel) {
    val o = s.outputs
    val share = rememberShareText()
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().testTag("manage.outputs"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(o.intro, "manage.outputs.intro")
        SectionTitle(M.STREAM_OUTPUTS)
        o.error?.let { ErrorLine(it, "manage.outputs.error") }
        val blocks = o.blocks
        if (blocks == null) {
            if (o.loading) Muted(M.LOADING, "manage.outputs.loading")
        } else {
            if (o.ownerOnly) Muted(M.OWNER_ONLY, "manage.outputs.ownerOnly")
            for (b in blocks) OutputBlockView(b, o, vm, share)
            for ((i, n) in o.notes.withIndex()) Small(n, "manage.outputs.note.$i")
        }
        s.outputSettings?.let { form ->
            if (form.readOnly) Muted(form.readOnlyText, "manage.outputSettings.readOnly")
            SettingGroups(form, vm)
            SaveRow(form, "manage.outputSettings", vm::saveOutputSettings)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutputBlockView(b: OutputBlock, o: OutputsState, vm: ManageRoomViewModel, share: ((String) -> Unit)?) {
    val tag = "manage.output." + b.kind
    OutlinedCard(Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(b.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            b.stateLine?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("$tag.state")) }
            b.description?.let { Small(it, "$tag.description") }
            b.url?.let { CopyField("${b.kind}.url", it, b.title, o.copiedField, vm, share) }
            b.insecureUrl?.let {
                Small(M.FOR_PLAIN_HTTP, "$tag.insecureLabel")
                CopyField("${b.kind}.insecure", it, b.title, o.copiedField, vm, share)
            }
            b.cleartextWarning?.let { ErrorLine(it, "$tag.cleartext") }
            b.rtmp?.let { r ->
                r.status?.let { Text(M.STATUS + it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("$tag.status")) }
                r.detail?.let { Small(it, "$tag.detail") }
                r.target?.let { Text(M.TARGET + it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("$tag.target")) }
                r.key?.let { key ->
                    Small(M.STREAM_KEY, "$tag.keyLabel")
                    SecretField("rtmp.key", key, o.copiedField, vm)
                }
                if (r.noKey) Small(M.NO_STREAM_KEY, "$tag.noKey")
                r.viewerUrl?.let {
                    Small(M.VIEWER_URL, "$tag.viewerLabel")
                    CopyField("rtmp.viewer", it, M.VIEWER_URL, o.copiedField, vm, share)
                }
                if (r.noViewerUrl) Small(M.NO_VIEWER_URL, "$tag.noViewer")
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (b.canCreate || b.canTurnOn) OutlinedButton(onClick = { vm.turnOnOutput(b.kind) }, modifier = Modifier.testTag("$tag.turnOn")) { Text(M.TURN_ON) }
                if (b.rtmp?.canSetUp == true) OutlinedButton(onClick = vm::openRtmpForm, modifier = Modifier.testTag("$tag.setUp")) { Text(M.SET_UP_RTMP) }
                if (b.rtmp?.canChange == true) OutlinedButton(onClick = vm::openRtmpForm, modifier = Modifier.testTag("$tag.change")) { Text(M.CHANGE_TARGET) }
                if (b.canRotate) OutlinedButton(onClick = { vm.rotateOutput(b.kind) }, modifier = Modifier.testTag("$tag.rotate")) { Text(M.ROTATE_URL) }
                if (b.canTurnOff) OutlinedButton(onClick = { vm.turnOffOutput(b.kind) }, modifier = Modifier.testTag("$tag.turnOff")) { Text(M.TURN_OFF) }
                if (b.canRemove) {
                    OutlinedButton(onClick = { vm.removeOutput(b.kind) }, modifier = Modifier.testTag("$tag.remove")) {
                        Text(M.REMOVE, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            b.rtmp?.form?.let { RtmpFormView(it, vm) }
        }
    }
}

@Composable
private fun CopyField(id: String, url: String, label: String, copiedField: String?, vm: ManageRoomViewModel, share: ((String) -> Unit)?) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val tag = "manage.copy.$id"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = url,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(url))
                vm.copied(id)
            }, modifier = Modifier.testTag("$tag.copy")) { Text(M.COPY) }
            if (share != null) OutlinedButton(onClick = { share(url) }, modifier = Modifier.testTag("$tag.share")) { Text(M.SHARE) }
            if (copiedField == id) Muted(M.COPIED, "$tag.copied")
        }
    }
}

/** The RTMP key: hidden until Reveal; Copy copies it either way. */
@Composable
private fun SecretField(id: String, secret: String, copiedField: String?, vm: ManageRoomViewModel) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    var shown by remember { mutableStateOf(false) }
    val tag = "manage.copy.$id"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = secret,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(M.STREAM_KEY_LABEL) },
            visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { shown = !shown }, modifier = Modifier.testTag("$tag.reveal")) { Text(if (shown) M.HIDE else M.REVEAL) }
            OutlinedButton(onClick = {
                clipboard.setText(AnnotatedString(secret))
                vm.copied(id)
            }, modifier = Modifier.testTag("$tag.copy")) { Text(M.COPY) }
            if (copiedField == id) Muted(M.COPIED, "$tag.copied")
        }
    }
}

@Composable
private fun RtmpFormView(f: RtmpForm, vm: ManageRoomViewModel) {
    Column(Modifier.fillMaxWidth().testTag("manage.rtmpForm"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = f.url,
            onValueChange = vm::setRtmpUrl,
            label = { Text(M.INGEST_URL) },
            placeholder = { Text(M.INGEST_PLACEHOLDER) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("manage.rtmpForm.url"),
        )
        OutlinedTextField(
            value = f.key,
            onValueChange = vm::setRtmpKey,
            label = { Text(M.STREAM_KEY_LABEL) },
            placeholder = { Text(f.keyPlaceholder) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().testTag("manage.rtmpForm.key"),
        )
        if (f.hasKey) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = f.removeKey, onCheckedChange = vm::setRtmpRemoveKey, modifier = Modifier.testTag("manage.rtmpForm.removeKey"))
                Text(M.REMOVE_KEY)
            }
        }
        Small(f.note, "manage.rtmpForm.note")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::saveRtmp, enabled = !f.saving, modifier = Modifier.testTag("manage.rtmpForm.save")) { Text(f.saveLabel) }
            TextButton(onClick = vm::closeRtmpForm, modifier = Modifier.testTag("manage.rtmpForm.cancel")) { Text(M.CANCEL) }
        }
        f.error?.let { ErrorLine(it, "manage.rtmpForm.error") }
    }
}

// ---- Questions and small parts ----

@Composable
private fun QuestionDialog(q: ManageQuestion?, vm: ManageRoomViewModel) {
    if (q == null) return
    AlertDialog(
        onDismissRequest = { vm.answer(false) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(q.text, modifier = Modifier.testTag("manage.question.text"))
                q.input?.let { input ->
                    OutlinedTextField(
                        value = input,
                        onValueChange = vm::setQuestionInput,
                        label = { Text(M.MINUTES) },
                        singleLine = true,
                        isError = q.inputError != null,
                        supportingText = q.inputError?.let { e -> { Text(e) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { vm.answer(true) }),
                        modifier = Modifier.testTag("manage.question.input"),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.answer(true) }, modifier = Modifier.testTag("manage.question.ok")) {
                Text(q.okLabel, color = if (q.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = {
            TextButton(onClick = { vm.answer(false) }, modifier = Modifier.testTag("manage.question.cancel")) { Text(q.cancelLabel) }
        },
        modifier = Modifier.testTag("manage.question"),
    )
}

/** A labelled choice (the web's select) as a button with a menu. */
@Composable
private fun Choice(label: String, choices: List<Pair<String, String>>, value: String, enabled: Boolean, tag: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.testTag(tag)) {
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
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
}

@Composable
private fun Muted(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(tag))
}

@Composable
private fun Small(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(tag))
}

@Composable
private fun ErrorLine(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(tag))
}
