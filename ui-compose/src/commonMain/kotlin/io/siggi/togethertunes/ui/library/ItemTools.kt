package io.siggi.togethertunes.ui.library

import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import io.siggi.togethertunes.shared.viewmodel.playIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.ArtworkState
import io.siggi.togethertunes.shared.viewmodel.ItemPlayerState
import io.siggi.togethertunes.shared.viewmodel.ItemTools
import io.siggi.togethertunes.shared.viewmodel.ItemTools.Companion as T
import io.siggi.togethertunes.shared.viewmodel.ItemToolsState
import io.siggi.togethertunes.shared.viewmodel.LINK_TYPES
import io.siggi.togethertunes.shared.viewmodel.LinkEditorState
import io.siggi.togethertunes.shared.viewmodel.LinkRow
import io.siggi.togethertunes.shared.viewmodel.LookupState
import io.siggi.togethertunes.shared.viewmodel.TrimPartState
import io.siggi.togethertunes.shared.viewmodel.TrimPreview
import io.siggi.togethertunes.shared.viewmodel.VIDEO_PREVIEW_LABEL
import io.siggi.togethertunes.shared.viewmodel.VIDEO_USE_LABEL
import io.siggi.togethertunes.shared.viewmodel.VideoSearchState
import io.siggi.togethertunes.shared.viewmodel.linkTypeLabel
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.FrameIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The item tools on the item page (the web's `item.ts` Trim section, Linked media, Look up details, Replace artwork
// and Find a music video's dialog; ui.md "Item page"): drawn from the shared ItemTools' state. The player's picture,
// the candidates' stills and the image picker come from the platform ([ItemToolsEnv]).

/** An image the user picked for Replace artwork: its name, MIME type ("" when unknown), size, and its bytes. */
class PickedImage(val name: String, val type: String, val size: Long, val read: suspend () -> ByteArray)

/** The platform's image picker (a file dialog on the desktop, the photo picker on Android); null: nothing picked. */
fun interface ImagePicker {
    fun pick(onPicked: (PickedImage?) -> Unit)
}

/** What the item tools need from the platform. */
class ItemToolsEnv(
    /** The item page's player's picture (its own player, not the room's). */
    val previewVideo: @Composable (Modifier) -> Unit = {},
    /** A video still from another host, loaded without the account's headers. */
    val thumbnail: @Composable (url: String, modifier: Modifier) -> Unit = { url, m -> Thumbnail(url, m) },
    /** Replace artwork's picker; null: the button isn't shown. */
    val imagePicker: ImagePicker? = null,
    /** The profile picture's picker (Settings → Account's Change picture…); null: [imagePicker]. */
    val avatarPicker: ImagePicker? = null,
)

/** The platform's parts of the item tools (provided by the app's root). */
val LocalItemToolsEnv = staticCompositionLocalOf { ItemToolsEnv() }

/** Provides [env] to the item pages inside [content]. */
@Composable
fun ProvideItemToolsEnv(env: ItemToolsEnv, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalItemToolsEnv provides env, content = content)

/** A still through Coil, with no headers (it isn't the server's), in a grey box that stays when it fails. */
@Composable
private fun Thumbnail(url: String, modifier: Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

// ---- The player and Trim ----

/** The page's player: the picture (videos), Play / Pause, the seek bar and the times. */
@Composable
fun ItemPlayer(p: ItemPlayerState, tools: ItemTools, modifier: Modifier = Modifier) {
    val env = LocalItemToolsEnv.current
    Column(modifier.testTag("item.player"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (p.video) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).background(Color.Black).testTag("item.player.video")) {
                env.previewVideo(Modifier.fillMaxSize())
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = tools::playPause, modifier = Modifier.testTag("item.player.play")) {
                TTIcon(playIcon(p.playing), contentDescription = if (p.playing) T.PAUSE else T.PLAY, size = 36.dp)
            }
            var dragging by remember { mutableStateOf<Float?>(null) }
            Slider(
                value = dragging ?: p.fraction.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { tools.seekTo(it.toDouble()) }
                    dragging = null
                },
                modifier = Modifier.weight(1f).testTag("item.player.seek"),
            )
            Text(
                p.positionText + if (p.durationText.isEmpty()) "" else " / " + p.durationText,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(start = 8.dp).testTag("item.player.time"),
            )
        }
        p.error?.let { ToolError(it, "item.player.error") }
    }
}

/** The Trim section: the player (a video's on the left half when wide) and the trim parts. */
@Composable
fun TrimSection(t: ItemToolsState, tools: ItemTools, wide: Boolean) {
    ToolSurface("item.trim") {
        ToolHeading(T.TRIM)
        val p = t.player
        if (p != null && p.video && wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                ItemPlayer(p, tools, Modifier.weight(1f))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (part in t.trim) TrimPartView(part, tools)
                }
            }
        } else {
            p?.let { ItemPlayer(it, tools) }
            for (part in t.trim) TrimPartView(part, tools)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrimPartView(s: TrimPartState, tools: ItemTools) {
    val tag = "item.trim." + s.part.name.lowercase()
    Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(s.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Text(s.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("$tag.note"))
        Timeline(s, tools, tag)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            TimeField(T.START, s.startText, "$tag.start", { tools.setStartText(s.part, it) }) { tools.commitStart(s.part) }
            OutlinedButton(onClick = { tools.setAtPlayhead(s.part, true) }, modifier = Modifier.testTag("$tag.setStart")) { Text(T.SET_START) }
            TimeField(T.END, s.endText, "$tag.end", { tools.setEndText(s.part, it) }) { tools.commitEnd(s.part) }
            OutlinedButton(onClick = { tools.setAtPlayhead(s.part, false) }, modifier = Modifier.testTag("$tag.setEnd")) { Text(T.SET_END) }
        }
        Text(s.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("$tag.hint"))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onClick = { tools.preview(s.part, TrimPreview.WHOLE) }, modifier = Modifier.testTag("$tag.preview")) {
                Text(if (s.previewing == TrimPreview.WHOLE) T.STOP else T.PREVIEW)
            }
            OutlinedButton(onClick = { tools.preview(s.part, TrimPreview.END) }, modifier = Modifier.testTag("$tag.previewEnd")) {
                Text(if (s.previewing == TrimPreview.END) T.STOP else T.PREVIEW_END)
            }
            Button(onClick = { tools.saveTrim(s.part) }, enabled = s.canSave, modifier = Modifier.testTag("$tag.save")) { Text(T.SAVE) }
            s.extraLabel?.let { label ->
                OutlinedButton(onClick = tools::removeAudioTrim, enabled = !s.saving, modifier = Modifier.testTag("$tag.extra")) { Text(label) }
            }
        }
        s.error?.let { ToolError(it, "$tag.error") }
    }
}

/** A typed time: applied on Done / Enter and when the field is left. */
@Composable
private fun TimeField(label: String, value: String, tag: String, onChange: (String) -> Unit, onCommit: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onCommit() }),
        modifier = Modifier.width(150.dp).onFocusChanged {
            if (focused && !it.isFocused) onCommit()
            focused = it.isFocused
        }.testTag(tag),
    )
}

/** The timeline: the selection between the start and end handles, and the playhead. The handles drag. */
@Composable
private fun Timeline(s: TrimPartState, tools: ItemTools, tag: String) {
    val handle = 14.dp
    BoxWithConstraints(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = handle / 2).testTag("$tag.timeline")) {
        val width = maxWidth
        val widthPx = with(LocalDensity.current) { width.toPx() }
        val track = MaterialTheme.colorScheme.surfaceVariant
        val accent = MaterialTheme.colorScheme.primary
        Box(Modifier.align(Alignment.CenterStart).fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)).background(track))
        val a = s.startFraction.toFloat()
        val b = s.endFraction.toFloat()
        Box(
            Modifier.align(Alignment.CenterStart).offset(x = width * a).width(width * (b - a).coerceAtLeast(0f)).height(10.dp)
                .background(accent.copy(alpha = 0.45f)),
        )
        Box(Modifier.align(Alignment.CenterStart).offset(x = width * s.playheadFraction.toFloat() - 1.dp).width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.error))
        for (start in listOf(true, false)) {
            val f = if (start) s.startFraction else s.endFraction
            var at by remember { mutableStateOf(0f) }
            Box(
                Modifier.align(Alignment.CenterStart).offset(x = width * f.toFloat() - handle / 2).size(handle, 32.dp)
                    .clip(RoundedCornerShape(3.dp)).background(accent)
                    .pointerInput(s.part, start, widthPx) {
                        detectDragGestures(
                            onDragStart = { at = f.toFloat() * widthPx },
                            onDrag = { change, drag ->
                                change.consume()
                                at += drag.x
                                val frac = if (widthPx > 0) (at / widthPx).toDouble() else 0.0
                                if (start) tools.dragStart(s.part, frac) else tools.dragEnd(s.part, frac)
                            },
                        )
                    }
                    .semantics {
                        contentDescription = if (start) T.START else T.END
                        progressBarRangeInfo = ProgressBarRangeInfo(f.toFloat(), 0f..1f)
                        setProgress { v ->
                            if (start) tools.dragStart(s.part, v.toDouble()) else tools.dragEnd(s.part, v.toDouble())
                            true
                        }
                    }
                    .testTag(if (start) "$tag.startHandle" else "$tag.endHandle"),
            )
        }
    }
}

// ---- Linked media ----

/** The Linked media section: one line per link (a video opens its item page, an external link the browser). */
@Composable
fun LinkedMediaSection(rows: List<LinkRow>, navigate: (Route) -> Unit) {
    if (rows.isEmpty()) return
    val uri = LocalUriHandler.current
    Column(Modifier.testTag("item.links")) {
        ToolHeading(T.LINKED_MEDIA)
        for ((i, r) in rows.withIndex()) LinkLine(r, i, "item.links", navigate) { url -> openUrl(uri, url) }
    }
}

@Composable
private fun LinkLine(r: LinkRow, i: Int, tag: String, navigate: (Route) -> Unit, open: (String) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("$tag.$i")) {
        Text(r.name + ": ", color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(
            onClick = { r.route?.let(navigate) ?: r.url?.let(open) },
            modifier = Modifier.testTag("$tag.$i.open"),
        ) { Text(r.text) }
        r.artist?.let { Text("· $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (r.expired) Text(" " + T.MEDIA_EXPIRED, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Edit details → Linked media: the list (↑ / ↓ / ✕), then Add: a library search or an external link. */
@Composable
fun LinkEditor(e: LinkEditorState, tools: ItemTools, enabled: Boolean, navigate: (Route) -> Unit) {
    val uri = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().testTag("item.edit.links"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(T.LINKED_MEDIA, style = MaterialTheme.typography.labelLarge)
        if (e.links.isEmpty()) Text(T.NONE_YET, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("item.edit.links.none"))
        for ((i, r) in e.links.withIndex()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { LinkLine(r, i, "item.edit.link", navigate) { url -> openUrl(uri, url) } }
                IconButton(onClick = { tools.moveLinkAt(i, -1) }, enabled = enabled && i > 0, modifier = Modifier.testTag("item.edit.link.$i.up")) {
                    Icon(FrameIcons.ArrowUpward, contentDescription = T.MOVE_UP)
                }
                IconButton(onClick = { tools.moveLinkAt(i, 1) }, enabled = enabled && i < e.links.size - 1, modifier = Modifier.testTag("item.edit.link.$i.down")) {
                    Icon(FrameIcons.ArrowDownward, contentDescription = T.MOVE_DOWN)
                }
                IconButton(onClick = { tools.removeLinkAt(i) }, enabled = enabled, modifier = Modifier.testTag("item.edit.link.$i.remove")) {
                    Icon(FrameIcons.Close, contentDescription = T.REMOVE)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(T.ADD + " ", style = MaterialTheme.typography.bodyMedium)
            LinkTypePicker(e.type, enabled) { tools.setLinkType(it) }
        }
        if (e.external) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = e.url,
                    onValueChange = tools::setLinkUrl,
                    label = { Text(T.LINK) },
                    placeholder = { Text(T.LINK_HINT) },
                    singleLine = true,
                    enabled = enabled,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { tools.addExternalLink() }),
                    modifier = Modifier.weight(2f).testTag("item.edit.links.url"),
                )
                OutlinedTextField(
                    value = e.label,
                    onValueChange = { tools.setLinkLabel(it.take(200)) },
                    label = { Text(T.LABEL_OPTIONAL) },
                    singleLine = true,
                    enabled = enabled,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { tools.addExternalLink() }),
                    modifier = Modifier.weight(1f).testTag("item.edit.links.label"),
                )
                OutlinedButton(onClick = tools::addExternalLink, enabled = enabled, modifier = Modifier.testTag("item.edit.links.add")) { Text(T.ADD) }
            }
        } else {
            OutlinedTextField(
                value = e.query,
                onValueChange = tools::setLinkQuery,
                label = { Text(T.SEARCH_LIBRARY) },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { tools.searchLinksNow() }),
                modifier = Modifier.fillMaxWidth().testTag("item.edit.links.search"),
            )
            e.results?.let { results ->
                if (results.isEmpty()) Text(T.NOTHING_FOUND_LIBRARY, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("item.edit.links.nothing"))
                for (r in results) {
                    TextButton(onClick = { tools.addLinkItem(r) }, enabled = enabled, modifier = Modifier.testTag("item.edit.links.result." + r.id)) {
                        Text(r.title, fontWeight = FontWeight.SemiBold)
                        r.artist?.let { Text(" · $it", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
        e.error?.let { ToolError(it, "item.edit.links.error") }
    }
}

@Composable
private fun LinkTypePicker(type: String, enabled: Boolean, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.semantics { contentDescription = T.TYPE }.testTag("item.edit.links.type")) {
            Text(linkTypeLabel(type))
            Icon(FrameIcons.ExpandMore, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (t in LINK_TYPES) {
                DropdownMenuItem(
                    text = { Text(linkTypeLabel(t)) },
                    onClick = {
                        open = false
                        onPick(t)
                    },
                    modifier = Modifier.testTag("item.edit.links.type.$t"),
                )
            }
        }
    }
}

// ---- Look up details and Replace artwork ----

/** Look up details: the button, then the album picker or the review with the found cover, Apply and Cancel. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LookupPanel(l: LookupState, tools: ItemTools, cover: CoverImage) {
    Column(Modifier.fillMaxWidth().testTag("item.lookup"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedButton(onClick = tools::lookUp, enabled = !l.running && !l.applying, modifier = Modifier.testTag("item.lookup.run")) { Text(T.LOOK_UP) }
        l.error?.let { ToolError(it, "item.lookup.error") }
        if (l.namesOnly) Muted(T.NAMES_ONLY, "item.lookup.namesOnly")
        l.status?.let { Text(it, modifier = Modifier.testTag("item.lookup.status")) }
        l.albums?.let { albums ->
            for ((i, a) in albums.withIndex()) {
                TextButton(onClick = { tools.pickAlbum(i) }, enabled = !l.running, modifier = Modifier.testTag("item.lookup.album.$i")) {
                    Text(a.name, fontWeight = FontWeight.SemiBold)
                    if (a.detail.isNotEmpty()) Text(" " + a.detail, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        l.notice?.let { Muted(it, "item.lookup.notice") }
        val review = l.review
        if (review != null) {
            if (review.isNotEmpty()) {
                Row(Modifier.fillMaxWidth()) {
                    Box(Modifier.width(48.dp))
                    Header(T.FIELD, 1f)
                    Header(T.NOW, 2f)
                    Header(T.FOUND, 2f)
                }
            }
            for (r in review) {
                Row(Modifier.fillMaxWidth().testTag("item.lookup.row." + r.field.key), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) {
                        if (r.same) {
                            Text(T.SAME, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Checkbox(
                                checked = r.field in l.checked,
                                onCheckedChange = { tools.setReviewChecked(r.field, it) },
                                enabled = !l.applying,
                                modifier = Modifier.semantics { contentDescription = T.useFound(r.label) }.testTag("item.lookup.check." + r.field.key),
                            )
                        }
                    }
                    Text(r.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(r.current.ifEmpty { "—" }, modifier = Modifier.weight(2f))
                    Text(r.found, modifier = Modifier.weight(2f))
                }
            }
            l.cover?.let { c ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("item.lookup.cover")) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (c.currentUrl != null) cover(c.currentUrl, 120.dp, CoverKind.MUSIC) else Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) { Muted(T.NO_COVER_NOW, "item.lookup.noCover") }
                        Text(T.NOW, style = MaterialTheme.typography.bodySmall)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        cover(c.foundUrl, 120.dp, CoverKind.MUSIC)
                        Text(c.caption, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("item.lookup.cover.caption"))
                    }
                    Row(
                        Modifier.toggleable(value = c.checked, onValueChange = tools::setCoverChecked, role = Role.Checkbox).testTag("item.lookup.cover.use"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = c.checked, onCheckedChange = null)
                        Text(T.USE_FOUND_COVER)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = tools::applyLookup, enabled = !l.applying, modifier = Modifier.testTag("item.lookup.apply")) { Text(T.APPLY) }
                TextButton(onClick = tools::cancelLookup, modifier = Modifier.testTag("item.lookup.cancel")) { Text(T.CANCEL) }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Header(text: String, weight: Float) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(weight))
}

/** Replace artwork: the platform's picker, the checks, then the upload. */
@Composable
fun ArtworkButton(a: ArtworkState, tools: ItemTools) {
    val picker = LocalItemToolsEnv.current.imagePicker ?: return
    val scope = rememberCoroutineScope()
    Column(Modifier.testTag("item.artwork")) {
        OutlinedButton(
            onClick = {
                picker.pick { picked ->
                    if (picked == null || !tools.checkArtwork(picked.type, picked.size)) return@pick
                    scope.launch {
                        try {
                            val bytes = withContext(Dispatchers.Default) { picked.read() }
                            tools.replaceArtwork(bytes, picked.type)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            tools.artworkFailed(T.ARTWORK_UNREADABLE)
                        }
                    }
                }
            },
            enabled = !a.busy,
            modifier = Modifier.testTag("item.artwork.pick"),
        ) { Text(T.REPLACE_ARTWORK) }
        a.error?.let { ToolError(it, "item.artwork.error") }
    }
}

// ---- Find a music video ----

/** Find a music video's dialog: "Searching…", then a row per candidate with its still, Open in browser and Use this video. */
@Composable
fun VideoSearchDialog(d: VideoSearchState, tools: ItemTools) {
    val env = LocalItemToolsEnv.current
    val uri = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = tools::closeVideoSearch,
        title = { Text(T.FIND_VIDEO_TITLE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted(d.songTitle, "item.videoSearch.song")
                d.status?.let { Text(it, modifier = Modifier.testTag("item.videoSearch.status")) }
                for (c in d.candidates) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.testTag("item.videoSearch.row." + c.videoId)) {
                        env.thumbnail(c.thumbnailUrl, Modifier.width(128.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).testTag("item.videoSearch.thumb." + c.videoId))
                        Column(Modifier.weight(1f)) {
                            Text(c.title, fontWeight = FontWeight.SemiBold)
                            if (c.detail.isNotEmpty()) Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { openUrl(uri, c.watchUrl) }, modifier = Modifier.testTag("item.videoSearch.open." + c.videoId)) { Text(VIDEO_PREVIEW_LABEL) }
                                OutlinedButton(onClick = { tools.pickVideo(c.videoId) }, enabled = !d.picking, modifier = Modifier.testTag("item.videoSearch.use." + c.videoId)) {
                                    Text(VIDEO_USE_LABEL)
                                }
                            }
                        }
                    }
                }
                d.error?.let { ToolError(it, "item.videoSearch.error") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = tools::closeVideoSearch, modifier = Modifier.testTag("item.videoSearch.cancel")) { Text(T.CANCEL) } },
        modifier = Modifier.widthIn(max = 640.dp).testTag("item.videoSearch"),
    )
}

// ---- Small parts ----

private fun openUrl(uri: androidx.compose.ui.platform.UriHandler, url: String) {
    try {
        uri.openUri(url)
    } catch (_: Exception) {
        // No browser to open it with.
    }
}

@Composable
private fun ToolSurface(tag: String, content: @Composable () -> Unit) {
    Surface(tonalElevation = 1.dp, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

@Composable
private fun ToolHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun Muted(text: String, tag: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(tag))
}

@Composable
private fun ToolError(text: String, tag: String) {
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(tag))
}
