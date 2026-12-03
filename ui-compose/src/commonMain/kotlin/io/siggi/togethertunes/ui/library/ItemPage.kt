package io.siggi.togethertunes.ui.library

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.DetailField
import io.siggi.togethertunes.shared.viewmodel.DetailsInput
import io.siggi.togethertunes.shared.viewmodel.ItemAction
import io.siggi.togethertunes.shared.viewmodel.ItemEditState
import io.siggi.togethertunes.shared.viewmodel.ItemLoad
import io.siggi.togethertunes.shared.viewmodel.ItemPageState
import io.siggi.togethertunes.shared.viewmodel.ItemPageViewModel
import io.siggi.togethertunes.shared.viewmodel.ItemPageViewModel.Companion as I
import io.siggi.togethertunes.shared.viewmodel.ItemProcessing
import io.siggi.togethertunes.shared.viewmodel.ItemQuestion
import io.siggi.togethertunes.shared.viewmodel.ItemTools
import io.siggi.togethertunes.shared.viewmodel.ItemToolsState
import io.siggi.togethertunes.shared.viewmodel.mediaTypeLabel
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.FrameIcons

// The item page in the middle (the web's `item.ts`; ui.md "Item page"): the cover beside the title (with its status
// badge), the artist and the details; the warnings and notes; Processing at the top while a job is queued or
// running (with its bar), else at the bottom; the action buttons the server allows (Add to / Remove from my
// library, Copy link, Retry, Pin / Unpin, Purge media), Add to playlist… and Open in browser; the user's playlists
// holding it; and Edit details (open by default). The item tools (ItemTools.kt): the player, the Linked media section,
// Look up details, Replace artwork and the linked media editor in Edit details, the Trim section, and Find a music
// video's dialog. What it shows is the shared ItemPageViewModel's; questions are AlertDialogs, the playlist picker a
// DropdownMenu, the media type a menu button.

/** The wide layout's item page: its own scrolling column. */
@Composable
fun ItemPageScreen(vm: ItemPageViewModel, navigate: (Route) -> Unit, cover: CoverImage, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("item.screen")) {
        ItemPageContent(vm, navigate, cover, wide = true, showTitle = true)
    }
}

/**
 * The page's content (the wide screen's column, an item of the narrow screen's list). [showTitle]: the title is
 * drawn here (narrow: the screen's large title is above it).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemPageContent(vm: ItemPageViewModel, navigate: (Route) -> Unit, cover: CoverImage, wide: Boolean, showTitle: Boolean) {
    val s by vm.state.collectAsState()
    val t by vm.tools.state.collectAsState()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = if (wide) 0.dp else 16.dp).testTag("item.page"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (s.load) {
            ItemLoad.LOADING -> Muted(I.LOADING, "item.loading")
            ItemLoad.NOT_FOUND -> {
                if (showTitle) Text(I.NOT_FOUND, style = MaterialTheme.typography.headlineMedium)
                Text(I.NOT_FOUND_TEXT, modifier = Modifier.testTag("item.notFound"))
            }
            ItemLoad.FAILED -> {
                s.failure?.let { ErrorLine(it, "item.failure") }
                OutlinedButton(onClick = vm::retryLoad, modifier = Modifier.testTag("item.tryAgain")) { Text(I.TRY_AGAIN) }
            }
            ItemLoad.READY -> ReadyPage(s, t, vm, navigate, cover, wide, showTitle)
        }
    }
    ItemDialogs(s.question, vm)
    // A store build has no Find a music video (StoreBuild; R8 drops the dialog there).
    if (!StoreBuild.enabled) t.videoSearch?.let { VideoSearchDialog(it, vm.tools) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReadyPage(
    s: ItemPageState,
    t: ItemToolsState,
    vm: ItemPageViewModel,
    navigate: (Route) -> Unit,
    cover: CoverImage,
    wide: Boolean,
    showTitle: Boolean,
) {
    if (s.deleted) {
        Text(I.RECORD_DELETED, modifier = Modifier.testTag("item.deleted"))
        s.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("item.notice")) }
        s.error?.let { ErrorLine(it, "item.error") }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.semantics { contentDescription = I.COVER }.testTag("item.cover")) { cover(s.coverUrl, if (wide) 160.dp else 96.dp, s.coverKind) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (showTitle) {
                Text(
                    s.title,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() }.testTag("item.title"),
                )
            }
            s.badge?.let { Badge(it) }
            if (s.artist.isNotEmpty()) Text(s.artist, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("item.artist"))
            Column(Modifier.padding(top = 4.dp).testTag("item.fields")) {
                for (f in s.fields) {
                    Row(Modifier.padding(vertical = 1.dp)) {
                        Text(
                            f.label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.widthIn(min = 104.dp).padding(end = 8.dp),
                        )
                        Text(f.value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("item.field." + f.label))
                    }
                }
            }
        }
    }
    for ((i, w) in s.warnings.withIndex()) ErrorLine(w, "item.warning.$i")
    for ((i, n) in s.notes.withIndex()) Muted(n, "item.note.$i")
    s.processing?.takeIf { it.first }?.let { Processing(it, vm) }
    // The player: in the Trim section when it shows, else here.
    if (!t.trimShown) t.player?.let { ItemPlayer(it, vm.tools, Modifier.widthIn(max = 640.dp)) }
    Actions(s, vm)
    s.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("item.notice")) }
    s.error?.let { ErrorLine(it, "item.error") }
    LinkedMediaSection(t.links, navigate)
    s.inPlaylists?.let { lists ->
        Column(Modifier.testTag("item.playlists")) {
            SectionHeading(I.IN_PLAYLISTS)
            if (lists.isEmpty()) Muted(I.IN_NO_PLAYLISTS, "item.playlists.none")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (p in lists) {
                    TextButton(onClick = { navigate(p.route) }, modifier = Modifier.testTag("item.playlist." + p.id)) { Text(p.name) }
                }
            }
        }
    }
    s.edit?.let { EditDetails(it, t, vm, navigate, cover) }
    if (t.trimShown) TrimSection(t, vm.tools, wide)
    s.processing?.takeIf { !it.first }?.let { Processing(it, vm) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(s: ItemPageState, vm: ItemPageViewModel) {
    @Suppress("DEPRECATION")
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val share = io.siggi.togethertunes.ui.rooms.rememberShareText()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.testTag("item.actions"),
    ) {
        for (a in s.actions) {
            val danger = a == ItemAction.PURGE || a == ItemAction.DELETE_RECORD
            OutlinedButton(
                onClick = {
                    val copy = vm.act(a)
                    if (copy != null && a == ItemAction.SHARE) {
                        share?.invoke(copy)
                    } else if (copy != null) {
                        vm.copied(
                            try {
                                clipboard.setText(AnnotatedString(copy))
                                true
                            } catch (_: Exception) {
                                false
                            },
                        )
                    }
                },
                enabled = !s.working,
                colors = if (danger) ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.testTag("item.action." + a.name),
            ) { Text(s.labelOf(a)) }
        }
        if (s.canAddToPlaylist) PlaylistPicker(s, vm)
        // A store build shows nothing of an item's origin (StoreBuild).
        if (!StoreBuild.enabled) s.sourceUrl?.let { url ->
            TextButton(
                onClick = {
                    try {
                        uri.openUri(url)
                    } catch (_: Exception) {
                        // No browser to open it with.
                    }
                },
                modifier = Modifier.testTag("item.openInBrowser"),
            ) { Text(I.OPEN_IN_BROWSER) }
        }
    }
}

/** "Add to playlist…": a menu of the user's playlists. */
@Composable
private fun PlaylistPicker(s: ItemPageState, vm: ItemPageViewModel) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = !s.working, modifier = Modifier.testTag("item.addToPlaylist")) {
            Text(I.ADD_TO_PLAYLIST)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.testTag("item.playlistMenu")) {
            if (s.addPlaylists.isEmpty()) DropdownMenuItem(text = { Text(I.NO_PLAYLISTS) }, onClick = {}, enabled = false)
            for (p in s.addPlaylists) {
                DropdownMenuItem(
                    text = { Text(p.name) },
                    onClick = {
                        open = false
                        vm.addToPlaylist(p)
                    },
                    modifier = Modifier.testTag("item.playlistMenu." + p.id),
                )
            }
        }
    }
}

@Composable
private fun Processing(p: ItemProcessing, vm: ItemPageViewModel) {
    Surface(
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().testTag(if (p.first) "item.processing.top" else "item.processing.bottom"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionHeading(I.PROCESSING)
            Text(p.summary, modifier = Modifier.testTag("item.processing.summary"))
            p.progress?.let { LinearProgressIndicator(progress = { it.toFloat() }, modifier = Modifier.fillMaxWidth().testTag("item.processing.bar")) }
            Muted(p.times, "item.processing.times")
            p.log?.let { log ->
                Row(
                    Modifier.clickable(role = Role.Button) { vm.setLogOpen(!p.logOpen) }
                        .semantics { stateDescription = if (p.logOpen) "Expanded" else "Collapsed" }
                        .testTag("item.processing.logToggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (p.logOpen) FrameIcons.ExpandLess else FrameIcons.ExpandMore, contentDescription = null)
                    Text(I.LOG)
                }
                if (p.logOpen) {
                    Text(log, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("item.processing.log"))
                }
            }
        }
    }
}

// ---- Edit details ----

@Composable
private fun EditDetails(e: ItemEditState, t: ItemToolsState, vm: ItemPageViewModel, navigate: (Route) -> Unit, cover: CoverImage) {
    Surface(tonalElevation = 1.dp, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().testTag("item.edit")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { vm.setEditOpen(!e.open) }
                    .semantics { stateDescription = if (e.open) "Expanded" else "Collapsed" }
                    .testTag("item.edit.toggle"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (e.open) FrameIcons.ExpandLess else FrameIcons.ExpandMore, contentDescription = null)
                Text(I.EDIT_DETAILS, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 4.dp))
            }
            if (e.open) {
                t.lookup?.let { LookupPanel(it, vm.tools, cover) }
                t.artwork?.let { ArtworkButton(it, vm.tools) }
                EditForm(e, t, vm, navigate)
            }
        }
    }
}

@Composable
private fun EditForm(e: ItemEditState, t: ItemToolsState, vm: ItemPageViewModel, navigate: (Route) -> Unit) {
    val enabled = !e.saving
    Field(I.TITLE, e.title, "title", enabled, onChange = vm::setTitle)
    Artists(e, vm, enabled)
    Field(I.ALBUM, e.album, "album", enabled, onChange = vm::setAlbum)
    Field(I.ALBUM_ARTIST, e.input.albumArtist, "albumArtist", enabled, e.fieldErrors[DetailField.ALBUM_ARTIST]) { v -> vm.setInput { it.copy(albumArtist = v) } }
    NumberPair(I.TRACK, e.input, DetailField.TRACK, DetailField.TRACK_TOTAL, e, vm, enabled)
    NumberPair(I.DISC, e.input, DetailField.DISC, DetailField.DISC_TOTAL, e, vm, enabled)
    Field(I.RELEASE_DATE, e.input.date, "date", enabled, e.fieldErrors[DetailField.DATE], placeholder = I.RELEASE_DATE_HINT) { v -> vm.setInput { it.copy(date = v) } }
    Field(I.GENRE, e.input.genre, "genre", enabled, e.fieldErrors[DetailField.GENRE]) { v -> vm.setInput { it.copy(genre = v) } }
    Field(I.LABEL, e.input.label, "label", enabled, e.fieldErrors[DetailField.LABEL]) { v -> vm.setInput { it.copy(label = v) } }
    Field(I.COPYRIGHT, e.input.copyright, "copyright", enabled, e.fieldErrors[DetailField.COPYRIGHT]) { v -> vm.setInput { it.copy(copyright = v) } }
    Field(I.ISRC, e.input.isrc, "isrc", enabled, e.fieldErrors[DetailField.ISRC], placeholder = I.ISRC_HINT) { v -> vm.setInput { it.copy(isrc = v) } }
    Field(I.BARCODE, e.input.barcode, "barcode", enabled, e.fieldErrors[DetailField.BARCODE], number = true) { v -> vm.setInput { it.copy(barcode = v) } }
    if (e.hasMediaType) {
        MediaTypePicker(e, vm, enabled)
        if (e.mediaType == MediaType.SHOW) {
            Field(I.SHOW_NAME, e.showName, "showName", enabled, onChange = vm::setShowName)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Field(I.SEASON, e.season, "season", enabled, number = true, onChange = vm::setSeason) }
                Box(Modifier.weight(1f)) { Field(I.EPISODE, e.episode, "episode", enabled, number = true, onChange = vm::setEpisode) }
            }
        }
    }
    t.linkEditor?.let { LinkEditor(it, vm.tools, enabled, navigate) }
    Button(onClick = vm::save, enabled = enabled, modifier = Modifier.testTag("item.edit.save")) { Text(I.SAVE) }
    e.error?.let { ErrorLine(it, "item.edit.error") }
}

@Composable
private fun Artists(e: ItemEditState, vm: ItemPageViewModel, enabled: Boolean) {
    Column(Modifier.testTag("item.edit.artists")) {
        Text(I.ARTISTS, style = MaterialTheme.typography.labelLarge)
        for ((i, name) in e.artists.withIndex()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { vm.setArtist(i, it.take(300)) },
                    singleLine = true,
                    enabled = enabled,
                    label = { Text(I.artistLabel(i)) },
                    modifier = Modifier.weight(1f).testTag("item.edit.artist.$i"),
                )
                IconButton(onClick = { vm.moveArtist(i, -1) }, enabled = enabled && i > 0, modifier = Modifier.testTag("item.edit.artist.$i.up")) {
                    Icon(FrameIcons.ArrowUpward, contentDescription = I.MOVE_UP)
                }
                IconButton(
                    onClick = { vm.moveArtist(i, 1) },
                    enabled = enabled && i < e.artists.size - 1,
                    modifier = Modifier.testTag("item.edit.artist.$i.down"),
                ) {
                    Icon(FrameIcons.ArrowDownward, contentDescription = I.MOVE_DOWN)
                }
                IconButton(onClick = { vm.removeArtist(i) }, enabled = enabled, modifier = Modifier.testTag("item.edit.artist.$i.remove")) {
                    Icon(FrameIcons.Close, contentDescription = I.REMOVE_ARTIST)
                }
            }
        }
        TextButton(onClick = vm::addArtist, enabled = enabled, modifier = Modifier.testTag("item.edit.addArtist")) { Text(I.ADD_ARTIST) }
        e.fieldErrors[DetailField.ARTISTS]?.let { ErrorLine(it, "item.edit.artists.error") }
    }
}

/** Track / Disc: the number "of" the total. */
@Composable
private fun NumberPair(
    label: String,
    input: DetailsInput,
    one: DetailField,
    total: DetailField,
    e: ItemEditState,
    vm: ItemPageViewModel,
    enabled: Boolean,
) {
    val disc = one == DetailField.DISC
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            Field(label, if (disc) input.disc else input.track, one.key, enabled, e.fieldErrors[one], number = true) { v ->
                vm.setInput { if (disc) it.copy(disc = v) else it.copy(track = v) }
            }
        }
        Text(I.OF)
        Box(Modifier.weight(1f)) {
            Field(I.OF, if (disc) input.discTotal else input.trackTotal, total.key, enabled, e.fieldErrors[total], number = true) { v ->
                vm.setInput { if (disc) it.copy(discTotal = v) else it.copy(trackTotal = v) }
            }
        }
    }
}

@Composable
private fun MediaTypePicker(e: ItemEditState, vm: ItemPageViewModel, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    Column {
        Text(I.MEDIA_TYPE, style = MaterialTheme.typography.labelLarge)
        Box {
            OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.testTag("item.edit.mediaType")) {
                Text(mediaTypeLabel(e.mediaType))
                Icon(FrameIcons.ExpandMore, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.testTag("item.edit.mediaTypeMenu")) {
                for (t in e.mediaTypes) {
                    DropdownMenuItem(
                        text = { Text(mediaTypeLabel(t)) },
                        onClick = {
                            open = false
                            vm.setMediaType(t)
                        },
                        modifier = Modifier.testTag("item.edit.mediaType.$t"),
                    )
                }
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    tag: String,
    enabled: Boolean,
    error: String? = null,
    placeholder: String? = null,
    number: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(300)) },
        label = { Text(label) },
        placeholder = placeholder?.let { p -> { Text(p) } },
        singleLine = true,
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { t -> { Text(t, modifier = Modifier.testTag("item.edit.$tag.error")) } },
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
        modifier = Modifier.fillMaxWidth().testTag("item.edit.$tag"),
    )
}

// ---- Questions ----

@Composable
private fun ItemDialogs(q: ItemQuestion?, vm: ItemPageViewModel) {
    when (q) {
        null -> Unit
        is ItemQuestion.Confirm -> AlertDialog(
            onDismissRequest = vm::cancelQuestion,
            text = { Text(q.text, modifier = Modifier.testTag("item.question.text")) },
            confirmButton = {
                TextButton(
                    onClick = vm::confirm,
                    colors = if (q.danger) ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error) else ButtonDefaults.textButtonColors(),
                    modifier = Modifier.testTag("item.question.ok"),
                ) { Text(q.okLabel) }
            },
            dismissButton = { TextButton(onClick = vm::cancelQuestion, modifier = Modifier.testTag("item.question.cancel")) { Text(I.CANCEL) } },
            modifier = Modifier.testTag("item.question"),
        )
        is ItemQuestion.Classify -> AlertDialog(
            onDismissRequest = vm::cancelQuestion,
            title = { Text(I.MEDIA_TYPE) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(q.text, modifier = Modifier.testTag("item.classify.question"))
                    Column(Modifier.selectableGroup()) {
                        for (t in q.types) {
                            val selected = q.fields.mediaType == t
                            Row(
                                Modifier.fillMaxWidth()
                                    .selectable(selected = selected, onClick = { vm.setClassifyType(t) }, role = Role.RadioButton)
                                    .padding(vertical = 2.dp)
                                    .testTag("item.classify.type.$t"),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected = selected, onClick = null)
                                Text(mediaTypeLabel(t), modifier = Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                    if (q.showFields) {
                        Field(I.SHOW_NAME, q.fields.showName, "classify.showName", true, onChange = vm::setClassifyShowName)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) { Field(I.SEASON, q.fields.season, "classify.season", true, number = true, onChange = vm::setClassifySeason) }
                            Box(Modifier.weight(1f)) { Field(I.EPISODE, q.fields.episode, "classify.episode", true, number = true, onChange = vm::setClassifyEpisode) }
                        }
                    }
                    q.error?.let { ErrorLine(it, "item.classify.error") }
                }
            },
            confirmButton = { TextButton(onClick = vm::submitClassify, modifier = Modifier.testTag("item.classify.ok")) { Text(I.ADD_TO_LIBRARY) } },
            dismissButton = { TextButton(onClick = vm::cancelQuestion, modifier = Modifier.testTag("item.classify.cancel")) { Text(I.CANCEL) } },
            modifier = Modifier.testTag("item.classify"),
        )
    }
}

// ---- Small parts ----

@Composable
private fun Badge(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.small) {
        Text(text, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp).testTag("item.badge"))
    }
}

@Composable
private fun SectionHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun Muted(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(tag))
}

@Composable
private fun ErrorLine(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(tag))
}
