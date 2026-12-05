package io.siggi.togethertunes.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.colour.ColourRole
import io.siggi.togethertunes.shared.colour.Colours
import io.siggi.togethertunes.shared.colour.Scheme
import io.siggi.togethertunes.shared.colour.ThemeColour
import io.siggi.togethertunes.shared.viewmodel.AboutPane
import io.siggi.togethertunes.shared.viewmodel.AboutRules
import io.siggi.togethertunes.shared.viewmodel.AccountPane
import io.siggi.togethertunes.shared.viewmodel.ColourFieldState
import io.siggi.togethertunes.shared.viewmodel.ColourFields
import io.siggi.togethertunes.shared.viewmodel.ColourSlider
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.InvitesPane
import io.siggi.togethertunes.shared.viewmodel.PrefOption
import io.siggi.togethertunes.shared.viewmodel.PrefsPane
import io.siggi.togethertunes.shared.viewmodel.SessionsPane
import io.siggi.togethertunes.shared.viewmodel.SettingsDialog
import io.siggi.togethertunes.shared.viewmodel.SettingsRules as R
import io.siggi.togethertunes.shared.viewmodel.SettingsTab
import io.siggi.togethertunes.shared.viewmodel.SettingsViewModel
import io.siggi.togethertunes.shared.viewmodel.SliderState
import io.siggi.togethertunes.shared.viewmodel.StorageRules
import io.siggi.togethertunes.shared.viewmodel.StorageViewModel
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.UserAvatar
import io.siggi.togethertunes.ui.icons.AppLogo
import io.siggi.togethertunes.ui.library.LocalItemToolsEnv
import io.siggi.togethertunes.ui.platformColorScheme
import io.siggi.togethertunes.ui.rooms.rememberShareText
import io.siggi.togethertunes.ui.toColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

// The user settings (the web's `/account/`; ui.md): the tabs Preferences | Account | Sessions | Invites, drawn from the
// shared SettingsViewModel with Material 3 controls. The wide layout shows them in the middle (the account menu's
// Settings and Invites), the narrow one in the Account tab's screen.

/** The settings in the wide layout's middle: the title, then [SettingsContent]. */
@Composable
fun SettingsScreen(vm: SettingsViewModel, title: String, cover: CoverImage, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("middle.title"))
        Spacer(Modifier.size(16.dp))
        SettingsContent(vm, cover, wide = true)
    }
}

/** The settings' tabs and the tab shown (in a scrolling column or a list item). */
@Composable
fun SettingsContent(vm: SettingsViewModel, cover: CoverImage, wide: Boolean) {
    val s by vm.state.collectAsState()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (wide) 0.dp else 16.dp).widthIn(max = 760.dp).testTag("settings"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PrimaryScrollableTabRow(selectedTabIndex = s.tabs.indexOf(s.tab).coerceAtLeast(0), edgePadding = 0.dp) {
            for (t in s.tabs) {
                Tab(selected = s.tab == t, onClick = { vm.selectTab(t) }, text = { Text(t.label) }, modifier = Modifier.testTag("settings.tab." + t.name))
            }
        }
        when (s.tab) {
            SettingsTab.PREFERENCES -> PrefsView(s.prefs, vm)
            SettingsTab.ACCOUNT -> AccountView(s.account, vm, cover)
            SettingsTab.SESSIONS -> SessionsView(s.sessions, vm)
            SettingsTab.INVITES -> InvitesView(s.invites, vm)
            SettingsTab.STORAGE -> vm.storage?.let { StorageView(it) }
            SettingsTab.ABOUT -> AboutView(s.about)
        }
    }
    SettingsDialogs(s.dialog, vm)
}

// ---- Preferences ----

/** The longest device name the server keeps. */
private const val DEVICE_NAME_MAX = 40

@Composable
private fun PrefsView(p: PrefsPane, vm: SettingsViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("settings.prefs")) {
        if (!p.loaded) {
            p.error?.let { ErrorLine(it, "settings.prefs.error") } ?: Muted(FrameViewModel.LOADING, "settings.prefs.loading")
            return
        }
        Field {
            Choice(R.doubleClickLabel(touchFirst), p.doubleClickOptions, p.prefs.doubleClickAlone, "settings.doubleClick", vm::setDoubleClick)
            Small(R.doubleClickHint(touchFirst))
        }
        Field {
            Choice(R.APPEARANCE, p.themeOptions, p.theme, "settings.theme", vm::setTheme)
            Small(R.APPEARANCE_HINT)
        }
        for (f in p.colours) ColourFieldView(f, vm)
        Field {
            Choice(R.LOGO, p.logoOptions, p.logo, "settings.logo", vm::setLogo)
            Small(R.LOGO_HINT)
        }
        Field {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = p.prefs.debug, onCheckedChange = vm::setDebug, modifier = Modifier.testTag("settings.debug"))
                Spacer(Modifier.width(12.dp))
                Text(R.DEBUG)
            }
            Small(R.DEBUG_HINT)
            if (p.prefs.debug) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = vm::sendDiagnostics, enabled = !p.sendingDiagnostics, modifier = Modifier.testTag("settings.diagnostics")) {
                        Text(R.SEND_DIAGNOSTICS)
                    }
                    p.diagnosticsStatus?.let { Muted(it, "settings.diagnostics.status") }
                }
                p.diagnosticsError?.let { ErrorLine(it, "settings.diagnostics.error") }
            }
        }
        // This device's name in the devices list (play on several devices).
        p.device?.let { d ->
            Field {
                SectionTitle(d.heading)
                var name by remember(d.name) { mutableStateOf(d.name) }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(DEVICE_NAME_MAX) },
                        singleLine = true,
                        label = { Text(d.label) },
                        modifier = Modifier.weight(1f).testTag("settings.device"),
                    )
                    Button(onClick = { vm.saveDeviceName(name) }, enabled = !d.busy, modifier = Modifier.testTag("settings.device.save")) { Text(d.save) }
                }
                Small(d.hint)
                d.status?.let { Muted(it, "settings.device.status") }
                d.error?.let { ErrorLine(it, "settings.device.error") }
            }
        }
        // This device's own setting (desktop only).
        LocalDiscordStatus.current?.let { DiscordStatusSetting(it) }
        p.status?.let { Muted(it, "settings.prefs.status") }
        p.error?.let { ErrorLine(it, "settings.prefs.error") }
    }
}

/** A colour setting: its choice and Default, the light / dark preview, and Custom's swatches, mode and sliders. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColourFieldView(f: ColourFieldState, vm: SettingsViewModel) {
    val tag = "settings.colour." + f.kind.name
    Field(Modifier.testTag(tag)) {
        Text(f.label, style = MaterialTheme.typography.labelMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice(null, f.options, f.selected, "$tag.select") { vm.colourOption(f.kind, it) }
            TextButton(onClick = { vm.colourDefault(f.kind) }, modifier = Modifier.testTag("$tag.default")) { Text(ColourFields.DEFAULT_BUTTON) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Preview(Scheme.LIGHT, f.previewLight, "$tag.preview.light", Modifier.weight(1f))
            Preview(Scheme.DARK, f.previewDark, "$tag.preview.dark", Modifier.weight(1f))
        }
        if (f.custom) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.semantics { contentDescription = ColourFields.PRESETS }) {
                for (sw in f.swatches) {
                    Box(
                        Modifier.size(28.dp).clip(CircleShape).background(sw.light.toColor())
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            .clickable { vm.colourSwatch(f.kind, sw.index) }
                            .semantics { contentDescription = sw.label }
                            .testTag("$tag.swatch.${sw.index}"),
                    )
                }
            }
            Choice(ColourFields.COLOUR_MODE, f.modes, f.mode, "$tag.mode") { vm.colourMode(f.kind, it) }
            if (f.advanced) {
                SliderGroup(ColourFields.LIGHT_MODE, f.schemeSliders(Scheme.LIGHT), f, vm, tag)
                SliderGroup(ColourFields.DARK_MODE, f.schemeSliders(Scheme.DARK), f, vm, tag)
                f.warningLight?.let { Warning(it, "$tag.warning.light") }
                f.warningDark?.let { Warning(it, "$tag.warning.dark") }
            } else {
                for (sl in f.sliders) ColourSliderRow(sl, f, vm, tag)
            }
        }
        f.help?.let { Small(it) }
    }
}

@Composable
private fun SliderGroup(title: String, sliders: List<SliderState>, f: ColourFieldState, vm: SettingsViewModel, tag: String) {
    Text(title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    for (sl in sliders) ColourSliderRow(sl, f, vm, tag)
}

/** One slider: previews while dragging, saves when let go. */
@Composable
private fun ColourSliderRow(sl: SliderState, f: ColourFieldState, vm: SettingsViewModel, tag: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(sl.label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(80.dp))
        Slider(
            value = sl.value.toFloat(),
            onValueChange = { vm.colourSlide(f.kind, sl.slider, it.roundToInt()) },
            onValueChangeFinished = { vm.colourSlideDone(f.kind) },
            valueRange = 0f..sl.max.toFloat(),
            modifier = Modifier.weight(1f).testTag("$tag.slider.${sl.slider.name}").semantics { contentDescription = sl.label },
        )
        Text(sl.value.toString(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(32.dp).testTag("$tag.value.${sl.slider.name}"))
    }
}

/** The colour on a scheme's background (the web's sample): the mode's name, a swatch and "Sample text". */
@Composable
private fun Preview(scheme: Scheme, colour: ThemeColour, tag: String, modifier: Modifier) {
    val dark = scheme == Scheme.DARK
    val text = Colours.text(scheme).toColor()
    val c = when (colour.role) {
        ColourRole.TEXT -> text
        ColourRole.PLATFORM_ACCENT -> platformColorScheme(dark).primary
        ColourRole.RGB -> colour.rgb?.toColor() ?: text
    }
    Row(
        modifier.clip(RoundedCornerShape(8.dp)).background(Colours.background(scheme).toColor()).padding(horizontal = 12.dp, vertical = 8.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(if (dark) ColourFields.DARK else ColourFields.LIGHT, color = text, style = MaterialTheme.typography.bodySmall)
        Box(Modifier.size(16.dp).clip(CircleShape).background(c).testTag("$tag.swatch"))
        Text(ColourFields.SAMPLE_TEXT, color = c, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

// ---- Account ----

@Composable
private fun AccountView(a: AccountPane, vm: SettingsViewModel, cover: CoverImage) {
    val env = LocalItemToolsEnv.current
    val picker = env.avatarPicker ?: env.imagePicker
    val scope = rememberCoroutineScope()
    var cropping by remember { mutableStateOf<ImageBitmap?>(null) }
    val uri = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("settings.account")) {
        Field {
            SectionTitle(R.PROFILE_PICTURE)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                UserAvatar(a.avatarUrl, a.letter, a.colour, cover, 96.dp, "settings.avatar")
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
                            enabled = !a.pictureBusy,
                            modifier = Modifier.testTag("settings.avatar.change"),
                        ) { Text(R.CHANGE_PICTURE) }
                    }
                    if (a.avatarUrl != null) {
                        OutlinedButton(onClick = vm::askRemovePicture, enabled = !a.pictureBusy, modifier = Modifier.testTag("settings.avatar.remove")) {
                            Text(R.REMOVE_PICTURE)
                        }
                    }
                }
            }
            a.pictureStatus?.let { Muted(it, "settings.avatar.status") }
            a.pictureError?.let { ErrorLine(it, "settings.avatar.error") }
        }
        Field {
            Text(R.USERNAME + ": " + a.username, modifier = Modifier.testTag("settings.username"))
            Text(R.ROLES + ": " + a.roles, modifier = Modifier.testTag("settings.roles"))
            a.tokenNotice?.let { Muted(it, "settings.tokenNotice") }
        }
        Field {
            var name by remember(a.displayName) { mutableStateOf(a.displayName) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(R.DISPLAY_NAME_MAX) },
                    singleLine = true,
                    label = { Text(R.DISPLAY_NAME) },
                    modifier = Modifier.weight(1f).testTag("settings.displayName"),
                )
                Button(onClick = { vm.saveDisplayName(name) }, enabled = !a.nameBusy, modifier = Modifier.testTag("settings.displayName.save")) { Text(R.SAVE) }
            }
            a.nameStatus?.let { Muted(it, "settings.displayName.status") }
            a.nameError?.let { ErrorLine(it, "settings.displayName.error") }
        }
        if (a.hasPassword) {
            Field {
                OutlinedButton(onClick = vm::openChangePassword, modifier = Modifier.testTag("settings.password")) { Text(R.CHANGE_PASSWORD) }
                a.passwordStatus?.let { Muted(it, "settings.password.status") }
            }
        }
        HorizontalDivider()
        Field {
            SectionTitle(R.LINKED_LOGINS)
            a.identityError?.let { ErrorLine(it, "settings.identity.error") }
            if (a.identitiesLoaded && a.identities.isEmpty()) Muted(R.NO_LOGINS, "settings.identity.none")
            for (i in a.identities) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().testTag("settings.identity." + i.id)) {
                    Column(Modifier.weight(1f)) {
                        Text(i.provider, fontWeight = FontWeight.SemiBold)
                        if (i.email.isNotEmpty()) Small(i.email)
                        Small(i.linked + if (i.lastLogin.isNotEmpty()) " · " + i.lastLogin else "")
                    }
                    TextButton(onClick = { vm.removeIdentity(i.id) }, modifier = Modifier.testTag("settings.identity.${i.id}.remove")) { Text(R.REMOVE) }
                }
            }
            if (a.linkable.isNotEmpty()) {
                Text(R.LINK_ANOTHER)
                for (l in a.linkable) {
                    TextButton(onClick = { uri.openUri(l.url) }, modifier = Modifier.testTag("settings.link." + l.label)) { Text(l.label) }
                }
                Small(R.LINK_HINT)
            }
        }
        HorizontalDivider()
        Field {
            SectionTitle(R.DELETE_ACCOUNT)
            Muted(R.DELETE_ACCOUNT_HINT, "settings.delete.hint")
            OutlinedButton(
                onClick = vm::openDeleteAccount,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.testTag("settings.delete"),
            ) { Text(R.DELETE_ACCOUNT_BUTTON) }
        }
    }
    cropping?.let { image ->
        AvatarCropDialog(
            image = image,
            error = a.cropError,
            busy = a.pictureBusy,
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

// ---- Sessions ----

@Composable
private fun SessionsView(p: SessionsPane, vm: SettingsViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("settings.sessions")) {
        Muted(R.SESSIONS_HINT, "settings.sessions.hint")
        if (p.loaded && p.rows.isEmpty()) Muted(R.NO_SESSIONS, "settings.sessions.none")
        for (r in p.rows) {
            OutlinedCard(Modifier.fillMaxWidth().testTag("settings.session." + r.id)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(r.device, fontWeight = FontWeight.SemiBold)
                            if (r.current) {
                                Text(
                                    R.THIS_DEVICE,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.primary)
                                        .padding(horizontal = 6.dp, vertical = 2.dp).testTag("settings.session.${r.id}.current"),
                                )
                            }
                        }
                        Small(r.kind)
                        Small("Logged in " + r.loggedIn + " · Last seen " + r.lastSeen + " · Expires " + r.expires)
                    }
                    TextButton(onClick = { vm.revokeSession(r.id) }, enabled = !r.busy, modifier = Modifier.testTag("settings.session.${r.id}.revoke")) { Text(r.button) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (p.hasMore) OutlinedButton(onClick = vm::loadMoreSessions, enabled = !p.busy, modifier = Modifier.testTag("settings.sessions.more")) { Text(R.LOAD_MORE) }
            OutlinedButton(onClick = vm::revokeOtherSessions, enabled = !p.busy, modifier = Modifier.testTag("settings.sessions.others")) { Text(R.LOG_OUT_OTHERS) }
        }
        p.error?.let { ErrorLine(it, "settings.sessions.error") }
    }
}

// ---- Invites ----

@Composable
private fun InvitesView(p: InvitesPane, vm: SettingsViewModel) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val share = rememberShareText()
    var note by remember { mutableStateOf("") }
    var copied by remember(p.created) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("settings.invites")) {
        Small(R.INVITES_HINT)
        if (p.canCreate) {
            Choice(R.VALID_FOR, p.expiryOptions, p.expiryHours.toString(), "settings.invite.expiry") { v -> v.toIntOrNull()?.let(vm::setInviteExpiry) }
            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(R.MAX_NOTE) },
                singleLine = true,
                label = { Text(R.NOTE) },
                placeholder = { Text(R.NOTE_PLACEHOLDER) },
                modifier = Modifier.fillMaxWidth().testTag("settings.invite.note"),
            )
            Button(onClick = { vm.createInvite(note) { note = "" } }, enabled = !p.busy, modifier = Modifier.testTag("settings.invite.create")) { Text(R.CREATE_INVITE) }
        }
        p.error?.let { ErrorLine(it, "settings.invite.error") }
        p.created?.let { c ->
            OutlinedCard(Modifier.fillMaxWidth().testTag("settings.invite.new")) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Small(R.INVITE_LINK_TEXT)
                    OutlinedTextField(value = c.url, onValueChange = {}, readOnly = true, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("settings.invite.link"))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(c.url))
                            copied = true
                        }, modifier = Modifier.testTag("settings.invite.copy")) { Text(R.COPY) }
                        if (share != null) OutlinedButton(onClick = { share(c.url) }, modifier = Modifier.testTag("settings.invite.share")) { Text(R.SHARE) }
                        if (copied) Muted(R.COPIED, "settings.invite.copied")
                    }
                    Small(c.valid)
                }
            }
        }
        if (p.loaded && p.rows.isEmpty()) Muted(R.NO_INVITES, "settings.invites.none")
        for (r in p.rows) {
            OutlinedCard(Modifier.fillMaxWidth().testTag("settings.invite." + r.id)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (r.note.isNotEmpty()) Text(r.note, fontWeight = FontWeight.SemiBold)
                        Text(r.status, modifier = Modifier.testTag("settings.invite.${r.id}.status"))
                        Small("Created " + r.created + " · Expires " + r.expires)
                    }
                    if (r.canRevoke) {
                        TextButton(onClick = { vm.revokeInvite(r.id) }, enabled = !r.busy, modifier = Modifier.testTag("settings.invite.${r.id}.revoke")) { Text(R.REVOKE) }
                    }
                }
            }
        }
        if (p.hasMore) OutlinedButton(onClick = vm::loadMoreInvites, enabled = !p.busy, modifier = Modifier.testTag("settings.invites.more")) { Text(R.LOAD_MORE) }
    }
}

// ---- Dialogs ----

@Composable
private fun SettingsDialogs(d: SettingsDialog?, vm: SettingsViewModel) {
    when (d) {
        null -> Unit
        is SettingsDialog.ChangePassword -> {
            var current by remember { mutableStateOf("") }
            var new by remember { mutableStateOf("") }
            var again by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = vm::cancelDialog,
                title = { Text(R.CHANGE_PASSWORD) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PasswordField(current, { current = it }, R.CURRENT_PASSWORD, "settings.password.current")
                        PasswordField(new, { new = it }, R.NEW_PASSWORD, "settings.password.new")
                        PasswordField(again, { again = it }, R.NEW_PASSWORD_AGAIN, "settings.password.again")
                        d.error?.let { ErrorLine(it, "settings.password.error") }
                    }
                },
                confirmButton = {
                    Button(onClick = { vm.changePassword(current, new, again) }, enabled = !d.busy, modifier = Modifier.testTag("settings.password.save")) { Text(R.SAVE) }
                },
                dismissButton = { TextButton(onClick = vm::cancelDialog, enabled = !d.busy) { Text(R.CANCEL) } },
            )
        }
        is SettingsDialog.DeleteAccount -> {
            var typed by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = vm::cancelDialog,
                title = { Text(R.DELETE_ACCOUNT) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(d.text, modifier = Modifier.testTag("settings.delete.text"))
                        if (d.hasPassword) {
                            PasswordField(typed, { typed = it }, d.placeholder, "settings.delete.input")
                        } else {
                            OutlinedTextField(value = typed, onValueChange = { typed = it }, singleLine = true, placeholder = { Text(d.placeholder) },
                                modifier = Modifier.fillMaxWidth().testTag("settings.delete.input"))
                        }
                        d.error?.let { ErrorLine(it, "settings.delete.error") }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { vm.deleteAccount(typed) },
                        enabled = !d.busy,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                        modifier = Modifier.testTag("settings.delete.confirm"),
                    ) { Text(R.DELETE_ACCOUNT) }
                },
                dismissButton = { TextButton(onClick = vm::cancelDialog, enabled = !d.busy) { Text(R.CANCEL) } },
            )
        }
        SettingsDialog.RemovePicture -> AlertDialog(
            onDismissRequest = vm::cancelDialog,
            text = { Text(R.REMOVE_PICTURE_QUESTION) },
            confirmButton = {
                Button(
                    onClick = vm::removePicture,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                    modifier = Modifier.testTag("settings.avatar.remove.confirm"),
                ) { Text(R.REMOVE) }
            },
            dismissButton = { TextButton(onClick = vm::cancelDialog) { Text(R.CANCEL) } },
        )
    }
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String, tag: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag(tag),
    )
}

// ---- Storage (this device's; PLAN.md A10) ----

@Composable
private fun StorageView(vm: StorageViewModel) {
    val p by vm.state.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("settings.storage")) {
        if (!p.available) {
            Muted(FrameViewModel.LOADING, "settings.storage.loading")
            return
        }
        Field {
            SectionTitle(StorageRules.OFFLINE)
            Text(p.pinnedText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("settings.storage.pinned"))
            Small(StorageRules.OFFLINE_HINT)
        }
        Field {
            SectionTitle(StorageRules.CACHE)
            Text(p.cacheText, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("settings.storage.cache"))
            Small(StorageRules.CACHE_HINT)
            Choice(StorageRules.CACHE_LIMIT, p.cacheLimitOptions, p.cacheLimit, "settings.storage.limit", vm::setCacheLimit)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = vm::clearCache, enabled = !p.clearing, modifier = Modifier.testTag("settings.storage.clear")) {
                    Text(StorageRules.CLEAR_CACHE)
                }
            }
            Small(StorageRules.CLEAR_CACHE_HINT)
        }
        Field {
            Choice(StorageRules.PRECACHE_UNMETERED, p.precacheUnmeteredOptions, p.precacheUnmetered, "settings.storage.precacheUnmetered", vm::setPrecacheUnmetered)
            Choice(StorageRules.PRECACHE_METERED, p.precacheMeteredOptions, p.precacheMetered, "settings.storage.precacheMetered", vm::setPrecacheMetered)
            Small(StorageRules.PRECACHE_HINT)
        }
        Field {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = p.settings.downloadOnMobileData,
                    onCheckedChange = vm::setDownloadOnMobileData,
                    modifier = Modifier.semantics { contentDescription = StorageRules.DOWNLOAD_ON_MOBILE_DATA }.testTag("settings.storage.mobileData"),
                )
                Spacer(Modifier.width(12.dp))
                Text(StorageRules.DOWNLOAD_ON_MOBILE_DATA)
            }
            Small(StorageRules.DOWNLOAD_ON_MOBILE_DATA_HINT)
        }
        p.status?.let { Muted(it, "settings.storage.status") }
        p.error?.let { ErrorLine(it, "settings.storage.error") }
    }
}

// ---- About (the app's and the server's versions; PLAN.md A11) ----

@Composable
private fun AboutView(p: AboutPane) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("settings.about")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AppLogo(48.dp)
            Text(p.appName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("settings.about.name"))
        }
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Field {
                    SectionTitle(AboutRules.APP)
                    AboutRow(AboutRules.VERSION, p.appVersion, "settings.about.appVersion")
                }
                Field {
                    SectionTitle(AboutRules.SERVER)
                    AboutRow(AboutRules.ADDRESS, p.server, "settings.about.server")
                    AboutRow(AboutRules.VERSION, p.serverVersion, "settings.about.serverVersion")
                    p.serverError?.let { ErrorLine(it, "settings.about.error") }
                }
            }
        }
        // The third-party notices (PLAN.md A12), as plain text in a full-window dialog.
        var notices by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { notices = true }, modifier = Modifier.testTag("settings.about.notices")) {
            Text(AboutRules.NOTICES)
        }
        if (notices) NoticesDialog(onClose = { notices = false })
    }
}

@Composable
private fun AboutRow(label: String, value: String, tag: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 80.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag(tag))
    }
}

// ---- Parts ----

@Composable
private fun Field(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }
}

/** A labelled choice (the web's select) as a button with a menu. */
@Composable
private fun Choice(label: String?, choices: List<PrefOption>, value: String, tag: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column {
        if (label != null) Text(label, style = MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.testTag(tag)) {
                Text(choices.firstOrNull { it.value == value }?.label ?: value)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (c in choices) {
                    DropdownMenuItem(text = { Text(c.label) }, onClick = {
                        open = false
                        onPick(c.value)
                    }, modifier = Modifier.testTag("$tag.${c.value}"))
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
private fun Small(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ErrorLine(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(tag))
}

/** A contrast warning (Advanced): amber, never blocking. */
@Composable
private fun Warning(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (MaterialTheme.colorScheme.surface.luminanceOf() < 0.5f) Color(0xFFFFB74D) else Color(0xFF9A5B00),
        modifier = Modifier.testTag(tag))
}

private fun Color.luminanceOf(): Float = 0.2126f * red + 0.7152f * green + 0.0722f * blue
