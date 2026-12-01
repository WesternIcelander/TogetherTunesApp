package io.siggi.togethertunes.ui.admin

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.AdminRules as A
import io.siggi.togethertunes.shared.viewmodel.AdminSection
import io.siggi.togethertunes.shared.viewmodel.AdminViewModel
import io.siggi.togethertunes.ui.frame.CoverImage

// Administration (the web's `/admin/`; `admin.ts`), drawn from the shared AdminViewModel with Material 3 controls: the
// sections the user's permissions allow as tabs (Users, Guests, Roles, Login providers, Settings, Fonts, Card images,
// Jobs, Audit log), each section's own screen below. The wide layout shows it in the middle (the account menu's Administration), the narrow one in the
// Account tab's screen (a user's panel replaces the list there, with "All users" to go back).

/** Administration in the wide layout's middle: the title, then [AdminContent]. */
@Composable
fun AdminScreen(vm: AdminViewModel, title: String, cover: CoverImage, modifier: Modifier = Modifier, onOpen: (Route) -> Unit = {}) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("middle.title"))
        Spacer(Modifier.size(16.dp))
        AdminContent(vm, cover, wide = true, onOpen = onOpen)
    }
}

/** The sections' tabs and the section shown (in a scrolling column or a list item); [onOpen] follows a job's item link. */
@Composable
fun AdminContent(vm: AdminViewModel, cover: CoverImage, wide: Boolean, onOpen: (Route) -> Unit = {}) {
    val s by vm.state.collectAsState()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (wide) 0.dp else 16.dp).widthIn(max = 1100.dp).testTag("admin"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        s.message?.let { Muted(it, "admin.message") }
        if (s.sections.isNotEmpty()) {
            PrimaryScrollableTabRow(selectedTabIndex = s.sections.indexOf(s.section).coerceAtLeast(0), edgePadding = 0.dp) {
                for (t in s.sections) {
                    Tab(selected = s.section == t, onClick = { vm.select(t) }, text = { Text(t.label) }, modifier = Modifier.testTag("admin.tab." + t.name))
                }
            }
        }
        when (s.section) {
            AdminSection.USERS -> UsersSection(vm.users, cover, wide)
            AdminSection.GUESTS -> GuestsSection(vm.guests, wide)
            AdminSection.ROLES -> RolesSection(vm.roles)
            AdminSection.PROVIDERS -> ProvidersSection(vm.providers, wide)
            AdminSection.AUDIT -> AuditSection(vm.audit, wide)
            AdminSection.SETTINGS -> vm.settings?.let { SettingsSection(it, wide) }
            AdminSection.FONTS -> vm.fonts?.let { FontsSection(it, wide) }
            AdminSection.CARDS -> vm.cards?.let { CardsSection(it) }
            AdminSection.JOBS -> vm.jobs?.let {
                SectionTitle(io.siggi.togethertunes.shared.viewmodel.ServerAdminRules.JOBS_TITLE)
                io.siggi.togethertunes.ui.encodes.EncodesContent(it, onOpen, wide, inset = false)
            }
            null -> Unit
        }
    }
}

// ---- Small parts shared by the sections ----

@Composable
internal fun SectionTitle(text: String, tag: String? = null) {
    Text(
        text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() }.let { if (tag != null) it.testTag(tag) else it },
    )
}

@Composable
internal fun Muted(text: String, tag: String? = null) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (tag != null) Modifier.testTag(tag) else Modifier)
}

@Composable
internal fun Small(text: String, tag: String? = null) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (tag != null) Modifier.testTag(tag) else Modifier)
}

@Composable
internal fun ErrorLine(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(tag))
}

@Composable
internal fun Notice(text: String?, error: String?, prefix: String) {
    text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("$prefix.notice")) }
    error?.let { ErrorLine(it, "$prefix.error") }
}

/** A checkbox with its label; the whole row toggles it. */
@Composable
internal fun CheckRow(label: String, checked: Boolean, tag: String, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.clickable(enabled = enabled, role = Role.Checkbox) { onChange(!checked) }.padding(vertical = 2.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.size(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A single-line text field. */
@Composable
internal fun Field(value: String, onChange: (String) -> Unit, label: String, tag: String, modifier: Modifier = Modifier, max: Int = 1024, placeholder: String? = null) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(max)) },
        singleLine = true,
        label = { Text(label) },
        placeholder = placeholder?.let { p -> { Text(p) } },
        modifier = modifier.testTag(tag),
    )
}

/** A search field with its button (Enter searches too). */
@Composable
internal fun SearchRow(value: String, onChange: (String) -> Unit, placeholder: String, tag: String, onSearch: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            placeholder = { Text(placeholder) },
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.weight(1f).testTag(tag),
        )
        Button(onClick = onSearch, modifier = Modifier.testTag("$tag.go")) { Text(A.SEARCH) }
    }
}

/** A button in the error colours (deletes). */
@Composable
internal fun DangerButton(text: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
        modifier = Modifier.testTag(tag),
    ) { Text(text) }
}

/** A yes / no question; [ok] in the error colours when [danger]. */
@Composable
internal fun Confirm(text: String, ok: String, tag: String, danger: Boolean = true, cancel: String = A.CANCEL, title: String? = null, onAnswer: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        title = title?.let { t -> { Text(t) } },
        text = { Text(text, modifier = Modifier.testTag("$tag.text")) },
        confirmButton = {
            Button(
                onClick = { onAnswer(true) },
                colors = if (danger) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
                modifier = Modifier.testTag("$tag.ok"),
            ) { Text(ok) }
        },
        dismissButton = { TextButton(onClick = { onAnswer(false) }, modifier = Modifier.testTag("$tag.cancel")) { Text(cancel) } },
    )
}

/** Load more under a list. */
@Composable
internal fun LoadMore(visible: Boolean, busy: Boolean, tag: String, onClick: () -> Unit) {
    if (!visible) return
    OutlinedButton(onClick = onClick, enabled = !busy, modifier = Modifier.testTag(tag)) { Text(A.LOAD_MORE) }
}

/** A titled group of fields. */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}
