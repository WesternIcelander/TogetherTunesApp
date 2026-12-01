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
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.AdminAuditViewModel
import io.siggi.togethertunes.shared.viewmodel.AdminGuestsViewModel
import io.siggi.togethertunes.shared.viewmodel.AdminProvidersViewModel
import io.siggi.togethertunes.shared.viewmodel.AdminRolesViewModel
import io.siggi.togethertunes.shared.viewmodel.AdminRules as A
import io.siggi.togethertunes.shared.viewmodel.AuditRow
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.ProviderCard
import io.siggi.togethertunes.shared.viewmodel.RoleCard
import io.siggi.togethertunes.ui.frame.LetterAvatar

// Administration's other people sections: Guests (list and search), Roles (a card per role with its permissions, Create
// a role), Login providers (a form per provider and one to add) and the Audit log (filters, rows whose actor and action
// filter by themselves, Load more).

// ---- Guests ----

@Composable
internal fun GuestsSection(vm: AdminGuestsViewModel, wide: Boolean) {
    val s by vm.state.collectAsState()
    var query by remember { mutableStateOf(s.query) }
    Column(Modifier.fillMaxWidth().testTag("admin.guests"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SearchRow(query, { query = it }, A.GUESTS_SEARCH, "admin.guests.search") { vm.search(query) }
        s.error?.let { ErrorLine(it, "admin.guests.error") }
        if (!s.loaded) Muted(FrameViewModel.LOADING)
        if (s.loaded && s.rows.isEmpty() && s.error == null) Muted(A.NO_GUESTS, "admin.guests.empty")
        Column {
            for (g in s.rows) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("admin.guest." + g.id), verticalAlignment = Alignment.CenterVertically) {
                    LetterAvatar(g.letter, g.colour, 32.dp, "admin.guest.${g.id}.avatar")
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(g.name, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.width(6.dp))
                            Small(A.GUEST_BADGE)
                        }
                        Small(g.line, "admin.guest.${g.id}.line")
                    }
                }
                HorizontalDivider()
            }
        }
        LoadMore(s.hasMore, s.loadingMore, "admin.guests.more", vm::loadMore)
    }
}

// ---- Roles ----

@Composable
internal fun RolesSection(vm: AdminRolesViewModel) {
    val s by vm.state.collectAsState()
    Column(Modifier.fillMaxWidth().testTag("admin.roles"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(s.intro)
        Notice(s.notice, s.error, "admin.roles")
        if (!s.loaded) Muted(FrameViewModel.LOADING)
        for (r in s.roles) RoleCardView(r, vm)
        var name by remember(s.createdCount) { mutableStateOf("") }
        Group(Modifier.testTag("admin.roles.create")) {
            SectionTitle(A.CREATE_ROLE_HEADING)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(name, { name = it }, A.ROLE_NAME, "admin.roles.create.name", Modifier.weight(1f), A.ROLE_NAME_MAX)
                Button(onClick = { vm.create(name) }, enabled = !s.creating && name.isNotBlank(), modifier = Modifier.testTag("admin.roles.create.go")) { Text(A.CREATE_ROLE) }
            }
            s.createError?.let { ErrorLine(it, "admin.roles.create.error") }
        }
    }
    s.confirmDelete?.let { r ->
        Confirm(A.deleteRoleQuestion(r.name), A.DELETE, "admin.role.delete.confirm") { if (it) vm.confirmDelete() else vm.cancelDelete() }
    }
}

@Composable
private fun RoleCardView(r: RoleCard, vm: AdminRolesViewModel) {
    val tag = "admin.role." + r.id
    var name by remember(r) { mutableStateOf(r.name) }
    var isDefault by remember(r) { mutableStateOf(r.isDefault) }
    var held by remember(r) { mutableStateOf(r.permissions.filter { it.held }.map { it.name }.toSet()) }
    OutlinedCard(Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(r.title)
            if (r.nameEditable) Field(name, { name = it }, A.ROLE_NAME, "$tag.name", Modifier.fillMaxWidth(), A.ROLE_NAME_MAX)
            CheckRow(A.DEFAULT_ROLE, isDefault, "$tag.default", enabled = r.editable) { isDefault = it }
            Text(A.PERMISSIONS, style = MaterialTheme.typography.labelLarge)
            for (p in r.permissions) {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = r.editable, role = Role.Checkbox) {
                        held = if (p.name in held) held - p.name else held + p.name
                    }.padding(vertical = 2.dp).testTag("$tag.perm." + p.name),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(checked = p.name in held, onCheckedChange = null, enabled = r.editable)
                    Spacer(Modifier.size(8.dp))
                    Column {
                        Text(p.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Small(p.description + (p.offText ?: ""))
                    }
                }
            }
            if (r.editable) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { vm.save(r.id, name, isDefault, r.permissions.map { it.name }.filter { it in held }) },
                        enabled = !r.busy,
                        modifier = Modifier.testTag("$tag.save"),
                    ) { Text(A.SAVE) }
                    if (r.deletable) DangerButton(A.DELETE_ROLE, "$tag.delete", !r.busy) { vm.askDelete(r.id) }
                }
            }
            r.error?.let { ErrorLine(it, "$tag.error") }
        }
    }
}

// ---- Login providers ----

@Composable
internal fun ProvidersSection(vm: AdminProvidersViewModel, wide: Boolean) {
    val s by vm.state.collectAsState()
    Column(Modifier.fillMaxWidth().testTag("admin.providers"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(s.intro)
        Notice(s.notice, s.error, "admin.providers")
        if (!s.loaded) Muted(FrameViewModel.LOADING)
        for (c in s.cards) ProviderCardView(c, vm)
    }
    s.confirmDelete?.let { c ->
        Confirm(A.deleteProviderQuestion(c.title), A.DELETE, "admin.provider.delete.confirm") { if (it) vm.confirmDelete() else vm.cancelDelete() }
    }
}

@Composable
private fun ProviderCardView(c: ProviderCard, vm: AdminProvidersViewModel) {
    val tag = "admin.provider." + c.key
    var f by remember(c.key, c.version) { mutableStateOf(c.form) }
    OutlinedCard(Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle(c.title)
            c.info?.let { Small(it, "$tag.info") }
            Text(A.KIND, style = MaterialTheme.typography.labelLarge)
            for (kind in listOf(A.KIND_OIDC, A.KIND_OAUTH2)) {
                Row(
                    Modifier.clickable(enabled = c.kindEditable, role = Role.RadioButton) { f = f.copy(kind = kind) }.testTag("$tag.kind.$kind"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = f.kind == kind, onClick = null, enabled = c.kindEditable)
                    Spacer(Modifier.size(8.dp))
                    Text(A.kindLabel(kind), style = MaterialTheme.typography.bodyMedium)
                }
            }
            Field(f.slug, { f = f.copy(slug = it) }, A.SLUG, "$tag.slug", Modifier.fillMaxWidth(), A.SLUG_MAX)
            Field(f.displayName, { f = f.copy(displayName = it) }, A.BUTTON_LABEL, "$tag.displayName", Modifier.fillMaxWidth(), A.BUTTON_LABEL_MAX)
            Field(f.issuer, { f = f.copy(issuer = it) }, A.ISSUER, "$tag.issuer", Modifier.fillMaxWidth())
            Field(f.clientId, { f = f.copy(clientId = it) }, A.CLIENT_ID, "$tag.clientId", Modifier.fillMaxWidth())
            OutlinedTextField(
                value = f.clientSecret,
                onValueChange = { f = f.copy(clientSecret = it) },
                singleLine = true,
                label = { Text(A.CLIENT_SECRET) },
                placeholder = { Text(c.secretPlaceholder) },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("$tag.secret"),
            )
            if (c.canRemoveSecret) CheckRow(A.REMOVE_SECRET, f.removeSecret, "$tag.removeSecret") { f = f.copy(removeSecret = it) }
            Field(f.scopes, { f = f.copy(scopes = it) }, A.SCOPES, "$tag.scopes", Modifier.fillMaxWidth())
            OutlinedTextField(
                value = f.claimMapping,
                onValueChange = { f = f.copy(claimMapping = it) },
                label = { Text(A.CLAIM_MAPPING) },
                minLines = 3,
                modifier = Modifier.fillMaxWidth().testTag("$tag.claimMapping"),
            )
            CheckRow(A.ENABLED, f.enabled, "$tag.enabled") { f = f.copy(enabled = it) }
            CheckRow(A.ALLOW_SIGNUP, f.allowSignup, "$tag.allowSignup") { f = f.copy(allowSignup = it) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.save(c.id, f) }, enabled = !c.busy, modifier = Modifier.testTag("$tag.save")) { Text(c.saveLabel) }
                c.id?.let { id -> DangerButton(A.DELETE_PROVIDER, "$tag.delete", !c.busy) { vm.askDelete(id) } }
            }
            c.error?.let { ErrorLine(it, "$tag.error") }
        }
    }
}

// ---- Audit log ----

@Composable
internal fun AuditSection(vm: AdminAuditViewModel, wide: Boolean) {
    val s by vm.state.collectAsState()
    var action by remember(s.action) { mutableStateOf(s.action) }
    var actor by remember(s.actor) { mutableStateOf(s.actor) }
    Column(Modifier.fillMaxWidth().testTag("admin.audit"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted(s.intro)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Field(action, { action = it }, A.COL_ACTION, "admin.audit.action", placeholder = A.AUDIT_ACTION)
            Field(actor, { actor = it }, A.COL_ACTOR, "admin.audit.actor", placeholder = A.AUDIT_ACTOR)
            Button(onClick = { vm.setFilter(action, actor) }, modifier = Modifier.testTag("admin.audit.filter")) { Text(A.FILTER) }
            OutlinedButton(onClick = vm::clear, modifier = Modifier.testTag("admin.audit.clear")) { Text(A.CLEAR) }
        }
        val suggestions = if (action != s.action) A.actionSuggestions(action) else emptyList()
        if (suggestions.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("admin.audit.suggestions")) {
                for (a in suggestions) AssistChip(onClick = { action = a; vm.setFilter(a, actor) }, label = { Text(a) }, modifier = Modifier.testTag("admin.audit.suggest.$a"))
            }
        }
        s.error?.let { ErrorLine(it, "admin.audit.error") }
        if (!s.loaded) Muted(FrameViewModel.LOADING)
        if (s.empty) Muted(A.NO_ENTRIES, "admin.audit.empty")
        Column {
            for (r in s.rows) {
                AuditRowView(r, vm, wide)
                HorizontalDivider()
            }
        }
        LoadMore(s.hasMore, s.loadingMore, "admin.audit.more", vm::loadMore)
    }
}

@Composable
private fun AuditRowView(r: AuditRow, vm: AdminAuditViewModel, wide: Boolean) {
    val tag = "admin.audit.row." + r.id
    val actor: @Composable () -> Unit = {
        val id = r.actorId
        val label = r.actor + if (r.actorIsGuest) " · " + A.GUEST_BADGE else ""
        if (id == null) {
            Small(label)
        } else {
            Text(
                label,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.clickable(role = Role.Button, onClickLabel = A.ONLY_THIS_ACTOR) { vm.filterByActor(id) }.testTag("$tag.actor"),
            )
        }
    }
    val action: @Composable () -> Unit = {
        Text(
            r.action,
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.clickable(role = Role.Button, onClickLabel = A.ONLY_THIS_ACTION) { vm.filterByAction(r.action) }.testTag("$tag.action"),
        )
    }
    if (wide) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag(tag), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1.2f)) { Small(r.time) }
            Column(Modifier.weight(1.2f)) { actor() }
            Column(Modifier.weight(1.4f)) { action() }
            Column(Modifier.weight(1.2f)) { Small(r.target) }
            Column(Modifier.weight(2f)) { Small(r.details, "$tag.details") }
            r.ip?.let { ip -> Column(Modifier.weight(1f)) { Small(ip, "$tag.ip") } }
        }
    } else {
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag(tag)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                action()
                Spacer(Modifier.width(8.dp))
                Small(r.time)
            }
            actor()
            if (r.target.isNotEmpty()) Small(A.COL_TARGET + ": " + r.target)
            if (r.details.isNotEmpty()) Small(r.details, "$tag.details")
            r.ip?.let { Small(A.COL_IP + ": " + it, "$tag.ip") }
        }
    }
}
