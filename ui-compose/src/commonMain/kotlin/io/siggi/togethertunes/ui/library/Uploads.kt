package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.viewmodel.AddFromLinkViewModel
import io.siggi.togethertunes.shared.viewmodel.EpisodesQuestion
import io.siggi.togethertunes.shared.viewmodel.UploadBatchState
import io.siggi.togethertunes.shared.viewmodel.UploadTypeQuestion
import io.siggi.togethertunes.shared.viewmodel.UploadsViewModel
import io.siggi.togethertunes.shared.viewmodel.UploadsViewModel.Companion as U

// Uploading picked files (the web's `filedrop.ts` box and questions): the box at the bottom right (wide) or above the
// mini player (narrow) with each file's line and bar, Cancel while a batch runs and Close once it is through; the
// "Media type" question for videos (asked at once, the files uploading meanwhile; Leave uncategorized), the server's
// classify question, and the Show episodes dialog. The platform picks the files ([FilePicker]: the Storage Access
// Framework on Android, the native file dialog on desktop). What they show is the shared UploadsViewModel's.

/** Picks files to upload (several at once), then calls back with them; nothing when the picker is dismissed. */
fun interface FilePicker {
    fun pick(onPicked: (List<UploadSource>) -> Unit)
}

/** The platform's file picker (null: no "+ Upload files" buttons). */
val LocalFilePicker = staticCompositionLocalOf<FilePicker?> { null }

/** The uploads box: one card per batch, newest last. Nothing while there is nothing to show. */
@Composable
fun UploadsBox(vm: UploadsViewModel?, modifier: Modifier = Modifier) {
    if (vm == null) return
    val state by vm.state.collectAsState()
    if (state.batches.isEmpty()) return
    Surface(
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.widthIn(max = 380.dp).heightIn(max = 320.dp).testTag("uploads.box")
            .semantics { contentDescription = U.UPLOADS; liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            for ((i, b) in state.batches.withIndex()) {
                if (i > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Batch(b, vm)
            }
        }
    }
}

@Composable
private fun Batch(b: UploadBatchState, vm: UploadsViewModel) {
    Column(Modifier.padding(horizontal = 12.dp).testTag("uploads.batch." + b.id)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(b.title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("uploads.title"))
            if (b.running) {
                TextButton(onClick = { vm.cancel(b.id) }, modifier = Modifier.testTag("uploads.cancel")) { Text(U.CANCEL) }
            } else {
                TextButton(onClick = { vm.close(b.id) }, modifier = Modifier.testTag("uploads.close")) { Text(U.CLOSE) }
            }
        }
        for ((i, line) in b.lines.withIndex()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 2.dp).testTag("uploads.line.$i")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(line.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Text(
                        "  " + line.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (line.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        modifier = Modifier.testTag("uploads.line.$i.text"),
                    )
                }
                line.fraction?.let { f ->
                    LinearProgressIndicator(progress = { f.toFloat().coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 2.dp).testTag("uploads.line.$i.bar"))
                }
            }
        }
        b.summary?.let { s ->
            Text(
                s,
                style = MaterialTheme.typography.bodySmall,
                color = if (b.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp).testTag("uploads.summary"),
            )
        }
    }
}

/** The type question and the Show episodes dialog, while one waits for an answer. */
@Composable
fun UploadDialogs(vm: UploadsViewModel?) {
    if (vm == null) return
    val state by vm.state.collectAsState()
    state.question?.let { TypeDialog(it, vm) }
    state.episodes?.let { EpisodesDialog(it, vm) }
}

@Composable
private fun TypeDialog(q: UploadTypeQuestion, vm: UploadsViewModel) {
    AlertDialog(
        onDismissRequest = vm::cancelType,
        title = { Text(q.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(q.question, modifier = Modifier.testTag("uploadType.question"))
                Column(Modifier.selectableGroup().testTag("uploadType.types")) {
                    for (t in q.types) {
                        val selected = q.fields.mediaType == t.type
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(selected = selected, onClick = { vm.setType(t.type) }, role = Role.RadioButton)
                                .padding(vertical = 2.dp)
                                .testTag("uploadType.type." + t.type),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(t.label, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
                if (q.showFieldsShown) ShowFields(q.fields, "uploadType", enabled = true, vm::setShowName, vm::setSeason, vm::setEpisode)
                q.error?.let { UploadError(it, "uploadType.error") }
            }
        },
        confirmButton = {
            TextButton(onClick = vm::submitType, modifier = Modifier.testTag("uploadType.ok")) { Text(q.submitLabel) }
        },
        dismissButton = {
            Row {
                if (q.allowLeave) {
                    TextButton(onClick = vm::leaveUncategorized, modifier = Modifier.testTag("uploadType.leave")) {
                        Text(AddFromLinkViewModel.LEAVE_UNCATEGORIZED)
                    }
                }
                TextButton(onClick = vm::cancelType, modifier = Modifier.testTag("uploadType.cancel")) { Text(U.CANCEL) }
            }
        },
        modifier = Modifier.testTag("uploadType.dialog"),
    )
}

@Composable
private fun EpisodesDialog(e: EpisodesQuestion, vm: UploadsViewModel) {
    AlertDialog(
        onDismissRequest = vm::cancelEpisodes,
        title = { Text(e.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(e.intro, modifier = Modifier.testTag("episodes.intro"))
                if (e.showAll) {
                    OutlinedTextField(
                        value = e.allName,
                        onValueChange = { vm.setAllShowName(it.take(300)) },
                        label = { Text(U.SHOW_NAME_FOR_ALL) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("episodes.all"),
                    )
                }
                for ((i, r) in e.rows.withIndex()) {
                    Column(Modifier.testTag("episodes.row.$i"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        HorizontalDivider()
                        Text(r.fileName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedTextField(
                            value = r.showName,
                            onValueChange = { vm.setEpisodeShowName(i, it.take(300)) },
                            label = { Text(AddFromLinkViewModel.SHOW_NAME) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("episodes.row.$i.showName"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = r.season,
                                onValueChange = { vm.setEpisodeSeason(i, it) },
                                label = { Text(AddFromLinkViewModel.SEASON) },
                                placeholder = { Text(AddFromLinkViewModel.SEASON_PLACEHOLDER) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f).testTag("episodes.row.$i.season"),
                            )
                            OutlinedTextField(
                                value = r.episode,
                                onValueChange = { vm.setEpisodeNumber(i, it) },
                                label = { Text(AddFromLinkViewModel.EPISODE) },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f).testTag("episodes.row.$i.episode"),
                            )
                        }
                    }
                }
                e.error?.let { UploadError(it, "episodes.error") }
            }
        },
        confirmButton = {
            TextButton(onClick = vm::submitEpisodes, modifier = Modifier.testTag("episodes.ok")) { Text(U.ADD) }
        },
        dismissButton = {
            TextButton(onClick = vm::cancelEpisodes, modifier = Modifier.testTag("episodes.cancel")) { Text(U.CANCEL) }
        },
        modifier = Modifier.testTag("episodes.dialog"),
    )
}

@Composable
private fun UploadError(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(tag))
}
