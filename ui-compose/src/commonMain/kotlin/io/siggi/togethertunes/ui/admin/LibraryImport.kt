package io.siggi.togethertunes.ui.admin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.viewmodel.ImportAction
import io.siggi.togethertunes.shared.viewmodel.LibraryImportRules as L
import io.siggi.togethertunes.shared.viewmodel.LibraryImportViewModel
import io.siggi.togethertunes.ui.library.FilePicker

// Import a music library in a user's panel (the web's `libimportui.ts`): the form (a zip from this device, or a folder
// or zip on the server when the server allows it; Also import smart playlists; Check), the upload's bar with Cancel,
// then the check's counts with Import / Cancel, the progress with Cancel import (asked first), the result, and the
// problems with Show all. The platform picks the zip ([LocalZipPicker]). It polls while it shows.

/** Picks the export's zip file (the first file picked counts); null: only the server path can be used. */
val LocalZipPicker = staticCompositionLocalOf<FilePicker?> { null }

@Composable
internal fun LibraryImportSection(vm: LibraryImportViewModel) {
    DisposableEffect(vm) {
        vm.show()
        onDispose { vm.hide() }
    }
    val s by vm.state.collectAsState()
    val picker = LocalZipPicker.current
    var picked by remember(vm) { mutableStateOf<UploadSource?>(null) }
    var useServer by remember(vm) { mutableStateOf(false) }
    var path by remember(vm) { mutableStateOf("") }
    var smart by remember(vm) { mutableStateOf(false) }
    val v = s.view
    Group(Modifier.testTag("admin.import")) {
        SectionTitle(L.HEADING)
        Muted(L.INTRO)
        v.otherText?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("admin.import.other")) }
        v.heading?.let { h ->
            Column {
                Text(h, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("admin.import.heading"))
                s.source?.let { Small(it) }
            }
        }
        v.error?.let { ErrorLine(it, "admin.import.importError") }
        v.progress?.let { p ->
            LinearProgressIndicator(progress = { p.value.toFloat() / p.max }, modifier = Modifier.fillMaxWidth().testTag("admin.import.progress"))
            Small(p.text, "admin.import.progress.text")
        }
        if (v.lines.isNotEmpty()) {
            Column(Modifier.testTag("admin.import.lines")) { for (l in v.lines) Text("• $l", style = MaterialTheme.typography.bodyMedium) }
        }
        s.problemsHeading?.let { h ->
            Column(Modifier.testTag("admin.import.problems")) {
                Text(h, style = MaterialTheme.typography.bodyMedium)
                for (p in s.problems) Small("• $p")
            }
        }
        s.moreProblems?.let { m -> OutlinedButton(onClick = vm::showAllProblems, enabled = !s.busy, modifier = Modifier.testTag("admin.import.showAll")) { Text(m) } }
        if (v.actions.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (a in v.actions) {
                    val tag = "admin.import.action." + a.name
                    if (a == ImportAction.IMPORT) {
                        Button(onClick = { vm.action(a) }, enabled = !s.busy, modifier = Modifier.testTag(tag)) { Text(a.label) }
                    } else {
                        OutlinedButton(onClick = { vm.action(a) }, enabled = !s.busy, modifier = Modifier.testTag(tag)) { Text(a.label) }
                    }
                }
            }
        }
        if (s.formShown) {
            Column(Modifier.fillMaxWidth().testTag("admin.import.form"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val upload = s.upload
                if (upload == null) {
                    if (v.showPathOption) Choice(L.UPLOAD_ZIP, !useServer, "admin.import.useZip") { useServer = false }
                    if (picker != null) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { picker.pick { files -> files.firstOrNull()?.let { f -> picked = f; useServer = false } } },
                                modifier = Modifier.testTag("admin.import.choose"),
                            ) { Text(L.CHOOSE_ZIP) }
                            picked?.let { Small(it.name, "admin.import.file") }
                        }
                    }
                    if (v.showPathOption) {
                        Choice(L.SERVER_PATH, useServer, "admin.import.useServer") { useServer = true }
                        Field(path, { path = it; useServer = true }, L.SERVER_PATH, "admin.import.path", Modifier.fillMaxWidth(), placeholder = L.PATH_PLACEHOLDER)
                        v.pathHint?.let { Small(it, "admin.import.pathHint") }
                    }
                    CheckRow(L.SMART_PLAYLISTS, smart, "admin.import.smart") { smart = it }
                    Button(
                        onClick = {
                            if (useServer && v.showPathOption) vm.checkPath(path, smart) else vm.uploadZip(picked, smart)
                        },
                        enabled = !s.busy,
                        modifier = Modifier.testTag("admin.import.check"),
                    ) { Text(L.CHECK) }
                } else {
                    LinearProgressIndicator(progress = { upload.fraction }, modifier = Modifier.fillMaxWidth().testTag("admin.import.upload"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Small(upload.text, "admin.import.upload.text")
                        Spacer(Modifier.size(8.dp))
                        TextButton(onClick = vm::cancelUpload, modifier = Modifier.testTag("admin.import.upload.cancel")) { Text(L.CANCEL) }
                    }
                }
            }
        }
        s.error?.let { ErrorLine(it, "admin.import.error") }
    }
    if (s.confirmCancelImport) {
        Confirm(L.CANCEL_IMPORT_QUESTION, ImportAction.CANCEL_IMPORT.label, "admin.import.cancelImport", cancel = L.KEEP_IMPORTING) { vm.confirmCancelImport(it) }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.size(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}
