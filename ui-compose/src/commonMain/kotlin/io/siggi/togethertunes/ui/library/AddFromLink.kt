package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.viewmodel.AddFromLinkViewModel
import io.siggi.togethertunes.shared.viewmodel.AddFromLinkViewModel.Companion as A
import io.siggi.togethertunes.shared.viewmodel.AddLinkClassify
import io.siggi.togethertunes.shared.viewmodel.AddLinkState
import io.siggi.togethertunes.shared.viewmodel.ClassifyFields

// "Add from link" (the web's `addlink.ts` and the classify prompt of `classifyprompt.ts`) as Material alert
// dialogs: the link field with the generic hint (never naming a service), the show fields of a dropped link
// on Shows, the lookup's stages with their seconds and the server's errors; over it, when the server asks, the
// "Media type" question with the types as radio buttons, the show fields for a show episode, Add to library,
// Leave uncategorized and Cancel. What they show is the shared AddFromLinkViewModel's.

/** The Add from link dialog and, while the server asks for a type, the classify dialog over it. */
@Composable
fun AddFromLinkDialogs(vm: AddFromLinkViewModel?) {
    if (vm == null) return
    val state by vm.state.collectAsState()
    if (!state.open) return
    AddLinkDialog(state, vm)
    state.classify?.let { ClassifyDialog(it, vm) }
}

@Composable
private fun AddLinkDialog(state: AddLinkState, vm: AddFromLinkViewModel) {
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = vm::cancel,
        title = { Text(A.TITLE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.prompt, modifier = Modifier.testTag("addLink.prompt"))
                OutlinedTextField(
                    value = state.url,
                    onValueChange = vm::setUrl,
                    label = { Text(A.LINK_LABEL) },
                    placeholder = { Text(A.PLACEHOLDER) },
                    singleLine = true,
                    enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { vm.submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("addLink.url"),
                )
                Note(A.HINT, "addLink.hint")
                if (state.showFields) {
                    ShowFields(state.show, "addLink", enabled = !state.busy, vm::setShowName, vm::setSeason, vm::setEpisode)
                }
                state.status?.let { Note(it, "addLink.status") }
                state.error?.let { ErrorText(it, "addLink.error") }
            }
            LaunchedEffect(Unit) {
                try {
                    focus.requestFocus()
                } catch (_: IllegalStateException) {
                    // Not focusable yet.
                }
            }
        },
        confirmButton = {
            TextButton(onClick = vm::submit, enabled = state.canSubmit, modifier = Modifier.testTag("addLink.add")) { Text(A.ADD) }
        },
        dismissButton = {
            TextButton(onClick = vm::cancel, modifier = Modifier.testTag("addLink.cancel")) { Text(A.CANCEL) }
        },
        modifier = Modifier.testTag("addLink.dialog"),
    )
}

@Composable
private fun ClassifyDialog(c: AddLinkClassify, vm: AddFromLinkViewModel) {
    AlertDialog(
        onDismissRequest = vm::cancelClassify,
        title = { Text(A.MEDIA_TYPE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(c.question, modifier = Modifier.testTag("classify.question"))
                Column(Modifier.selectableGroup().testTag("classify.types")) {
                    for (t in c.types) {
                        val selected = c.fields.mediaType == t.type
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(selected = selected, onClick = { vm.setClassifyType(t.type) }, role = Role.RadioButton)
                                .padding(vertical = 2.dp)
                                .testTag("classify.type." + t.type),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(t.label, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
                if (c.showFieldsShown) {
                    ShowFields(c.fields, "classify", enabled = true, vm::setClassifyShowName, vm::setClassifySeason, vm::setClassifyEpisode)
                }
                c.error?.let { ErrorText(it, "classify.error") }
            }
        },
        confirmButton = {
            TextButton(onClick = vm::submitClassify, modifier = Modifier.testTag("classify.ok")) { Text(A.ADD_TO_LIBRARY) }
        },
        dismissButton = {
            Row {
                if (c.allowLeave) {
                    TextButton(onClick = vm::leaveUncategorized, modifier = Modifier.testTag("classify.leave")) { Text(A.LEAVE_UNCATEGORIZED) }
                }
                TextButton(onClick = vm::cancelClassify, modifier = Modifier.testTag("classify.cancel")) { Text(A.CANCEL) }
            }
        },
        modifier = Modifier.testTag("classify.dialog"),
    )
}

/** Show name, season ("none" when empty) and episode. */
@Composable
internal fun ShowFields(
    fields: ClassifyFields,
    tag: String,
    enabled: Boolean,
    onName: (String) -> Unit,
    onSeason: (String) -> Unit,
    onEpisode: (String) -> Unit,
) {
    OutlinedTextField(
        value = fields.showName,
        onValueChange = { onName(it.take(300)) },
        label = { Text(A.SHOW_NAME) },
        singleLine = true,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("$tag.showName"),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = fields.season,
            onValueChange = onSeason,
            label = { Text(A.SEASON) },
            placeholder = { Text(A.SEASON_PLACEHOLDER) },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f).testTag("$tag.season"),
        )
        OutlinedTextField(
            value = fields.episode,
            onValueChange = onEpisode,
            label = { Text(A.EPISODE) },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.weight(1f).testTag("$tag.episode"),
        )
    }
}

@Composable
private fun Note(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(tag))
}

@Composable
private fun ErrorText(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(tag))
}
