package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.QuickOutputAction
import io.siggi.togethertunes.shared.viewmodel.RequestLinkState
import io.siggi.togethertunes.shared.viewmodel.RoomViewModel
import io.siggi.togethertunes.shared.viewmodel.RoomViewState
import io.siggi.togethertunes.shared.viewmodel.roomViewColumns
import io.siggi.togethertunes.shared.viewmodel.roomViewVideoFixed
import io.siggi.togethertunes.shared.viewmodel.roomViewVideoMaxHeight

// The room view (ui.md "Room view (desktop)"; the web's room view): the video area (the video, or a card like the
// stream's item card for audio items; the title line and vote to skip under it), the request parts (quick output
// buttons, Request Link, the RTMP viewer URL), Now Playing / Requests / From Playlist, the people with Manage Room,
// and Earlier. One, two or three columns by the view's width; on tall windows the video area stays in place and the
// rest scrolls beside or under it, shorter windows scroll as one page. The narrow layout keeps the video at the top
// and scrolls everything under it (NarrowFrame). What it shows is the shared RoomViewModel's and RoomPanel's.

private val GAP = 24.dp
private val PAD = 16.dp

/** The people / Earlier column's width (the web's 16rem). */
private val SIDE_WIDTH = 256.dp

/** The request column beside the queue in two columns (the web's 12–18rem). */
private val REQUEST_WIDTH = 260.dp

/**
 * The room view in the wide layout's middle for the room open here: [rv] (its own parts) and [panel] (the queue,
 * people and Earlier). [video] draws the player's picture; [windowHeight] decides whether the video stays in place.
 */
@Composable
fun RoomViewScreen(
    state: FrameState,
    rv: RoomViewState,
    panel: PanelState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
    windowHeight: Dp,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxSize().testTag("rv")) {
        val width = maxWidth
        val columns = roomViewColumns(width.value)
        val fixed = roomViewVideoFixed(windowHeight.value)
        val maxVideo = roomViewVideoMaxHeight(windowHeight.value, columns).dp
        val drag = rememberPanelDrag(panel, actions.panel, null)
        val head: @Composable () -> Unit = { RoomHead(state, rv, panel, actions, Modifier.padding(horizontal = PAD, vertical = 8.dp)) }
        val stage: @Composable () -> Unit = { RoomStageView(rv, panel, actions, video, cover, maxVideo) }
        val request: @Composable () -> Unit = { RequestParts(rv, actions) }
        val queue: @Composable () -> Unit = { QueueColumn(panel, cover, actions, drag) }
        val side: @Composable () -> Unit = {
            PeopleColumn(panel, cover, actions)
            EarlierColumn(panel, cover, actions)
        }
        // Three columns: the video | the request parts above the queue | the people and Earlier.
        val avail = width - PAD * 2 - GAP * 2 - SIDE_WIDTH
        val stageWidth = avail * 2 / 3
        val queueWidth = avail - stageWidth
        Box(Modifier.fillMaxSize().panelDragContainer(drag).testTag("rv.columns.$columns" + if (fixed) ".fixed" else "")) {
            if (fixed) {
                Column(Modifier.fillMaxSize()) {
                    head()
                    when (columns) {
                        3 -> Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal = PAD), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                            Column(Modifier.width(stageWidth)) { stage() }
                            Row(Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).testTag("rv.scroll"), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                                Column(Modifier.width(queueWidth)) {
                                    request()
                                    queue()
                                }
                                Column(Modifier.width(SIDE_WIDTH)) { side() }
                            }
                        }
                        2 -> Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal = PAD), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                            Column(Modifier.weight(1f).fillMaxHeight()) {
                                stage()
                                Row(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("rv.scroll"), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                                    Column(Modifier.weight(1f)) { queue() }
                                    Column(Modifier.width(REQUEST_WIDTH)) { request() }
                                }
                            }
                            Column(Modifier.width(SIDE_WIDTH).fillMaxHeight().verticalScroll(rememberScrollState())) { side() }
                        }
                        else -> Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = PAD)) {
                            stage()
                            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("rv.scroll")) {
                                queue()
                                request()
                                side()
                            }
                        }
                    }
                }
            } else {
                // Shorter windows: the room view scrolls as one page (the video scrolls away), in the same columns.
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("rv.scroll")) {
                    head()
                    when (columns) {
                        3 -> Row(Modifier.fillMaxWidth().padding(horizontal = PAD), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                            Column(Modifier.width(stageWidth)) { stage() }
                            Column(Modifier.width(queueWidth)) {
                                request()
                                queue()
                            }
                            Column(Modifier.width(SIDE_WIDTH)) { side() }
                        }
                        2 -> Row(Modifier.fillMaxWidth().padding(horizontal = PAD), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                            Column(Modifier.weight(1f)) {
                                stage()
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                                    Column(Modifier.weight(1f)) { queue() }
                                    Column(Modifier.width(REQUEST_WIDTH)) { request() }
                                }
                            }
                            Column(Modifier.width(SIDE_WIDTH)) { side() }
                        }
                        else -> Column(Modifier.fillMaxWidth().padding(horizontal = PAD)) {
                            stage()
                            queue()
                            request()
                            side()
                        }
                    }
                    Spacer(Modifier.height(PAD))
                }
            }
        }
    }
}

/** The room's name with Leave, the status, the read-only notice and the error line. */
@Composable
internal fun RoomHead(state: FrameState, rv: RoomViewState, panel: PanelState, actions: FrameActions, modifier: Modifier = Modifier, title: Boolean = true) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (title) {
                Text(rv.title, style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("middle.title"))
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (panel.canLeave) {
                TextButton(onClick = actions::leave, modifier = Modifier.testTag("rv.leave")) { Text(T.LEAVE) }
            }
        }
        panel.status?.let { Muted(it) }
        panel.readOnly?.let { r ->
            Text(r, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 4.dp).testTag("rv.readOnly"))
        }
        state.error?.let { e ->
            Text(e, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 4.dp).testTag("rv.error"))
        }
    }
}

/**
 * The video area: the video (16:9, no taller than [maxHeight]), or the card (cover, title, artist) where no video
 * shows; under it the title line (only with a video) and vote to skip / Next episode.
 */
@Composable
internal fun RoomStageView(
    rv: RoomViewState,
    panel: PanelState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val stage = rv.stage
    Column(modifier.fillMaxWidth().testTag("rv.stage")) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            val h = min(maxWidth * 9 / 16, maxHeight)
            val w = h * 16 / 9
            Box(
                Modifier.size(w, h).clip(RoundedCornerShape(8.dp))
                    .background(if (stage.video) Color.Black else MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (stage.video) {
                    Box(Modifier.fillMaxSize().testTag("rv.video").semantics { contentDescription = T.VIDEO }) { video(Modifier.fillMaxSize()) }
                } else {
                    // The card, like the stream's item card.
                    Column(
                        Modifier.fillMaxSize().padding(12.dp).testTag("rv.card"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        cover(stage.cardCoverUrl, min(h * 0.55f, 280.dp), stage.cardCoverKind)
                        Spacer(Modifier.height(10.dp))
                        Text(stage.cardTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.testTag("rv.card.title"))
                        if (stage.cardArtist.isNotEmpty()) {
                            Text(stage.cardArtist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.testTag("rv.card.artist"))
                        }
                    }
                    if (stage.moveHere) MovePlayerOverlay(stage.moveHereLabel, actions::moveSoundHere, "rv.moveHere")
                }
            }
        }
        stage.titleLine?.let { t ->
            Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("rv.titleLine")) {
                Text(t.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable { actions.navigate(Route.Item(t.itemId)) })
                if (t.artist.isNotEmpty()) {
                    Text(t.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        NowButtons(panel, actions, Modifier.padding(top = 8.dp).testTag("rv.underVideo"))
        Spacer(Modifier.height(8.dp))
    }
}

/**
 * **Move player here** over the card (ui.md "One window with sound per person"; the web's `.listen-overlay`): the area
 * dimmed with the button in the middle; a click anywhere on it takes the sound for this window. [tag] is the button's.
 */
@Composable
internal fun MovePlayerOverlay(label: String, onClick: () -> Unit, tag: String, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Button(onClick = onClick, modifier = Modifier.testTag(tag)) { Text(label, style = MaterialTheme.typography.titleMedium) }
    }
}

/** The request parts: the quick output buttons, the Request Link box and the RTMP viewer URL. */
@Composable
internal fun RequestParts(rv: RoomViewState, actions: FrameActions, modifier: Modifier = Modifier) {
    val vm = actions.roomView
    val clipboard = LocalClipboardManager.current
    val share = io.siggi.togethertunes.ui.rooms.rememberShareText()
    Column(modifier.fillMaxWidth().testTag("rv.request"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rv.quickOutputs.isNotEmpty() || rv.outputsStatus != null) {
            FlowRow(
                Modifier.padding(top = 8.dp).testTag("rv.outputs"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (q in rv.quickOutputs) {
                    OutlinedButton(
                        onClick = {
                            if (q.action == QuickOutputAction.COPY) {
                                clipboard.setText(AnnotatedString(q.url.orEmpty()))
                                vm?.copied()
                            } else {
                                vm?.quickOutput(q)
                            }
                        },
                        modifier = Modifier.testTag("rv.output." + q.kind),
                    ) { Text(q.label) }
                    // The app's addition: Share beside Copy link where the system has a share sheet.
                    val shareLabel = q.shareLabel
                    if (share != null && q.action == QuickOutputAction.COPY && shareLabel != null) {
                        OutlinedButton(
                            onClick = { share(q.url.orEmpty()) },
                            modifier = Modifier.testTag("rv.output." + q.kind + ".share"),
                        ) { Text(shareLabel) }
                    }
                }
            }
            rv.outputsStatus?.let { s ->
                Text(s, style = MaterialTheme.typography.bodySmall,
                    color = if (rv.outputsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("rv.outputs.status"))
            }
        }
        // A store build has no Request Link (StoreBuild; R8 drops the box there).
        if (!StoreBuild.enabled) rv.requestLink?.let { RequestLinkBox(it, vm) }
        val picker = io.siggi.togethertunes.ui.library.LocalFilePicker.current
        if (rv.uploadRequests && picker != null) {
            OutlinedButton(
                onClick = { picker.pick { files -> vm?.uploadFiles(files) } },
                modifier = Modifier.padding(top = 8.dp).testTag("rv.upload"),
            ) { Text(rv.uploadLabel) }
        }
        rv.viewerUrl?.let { url ->
            Column(Modifier.testTag("rv.viewer")) {
                Text(rv.viewerHeading, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                Text(rv.viewerHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SelectionContainer(Modifier.weight(1f)) {
                        Text(url, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { contentDescription = RoomViewModel.STREAM_URL })
                    }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(url))
                        vm?.copied()
                    }, modifier = Modifier.testTag("rv.viewer.copy")) { Text(RoomViewModel.COPY) }
                }
            }
        }
    }
}

/** The Request Link box: the field, Request (or Suggest), the hint, and what happened. */
@Composable
private fun RequestLinkBox(link: RequestLinkState, vm: RoomViewModel?) {
    var text by remember { mutableStateOf("") }
    // A link taken empties the field (a refused one stays for another try).
    var seen by remember { mutableStateOf(link.sent) }
    if (link.sent != seen) {
        seen = link.sent
        text = ""
    }
    val send = { if (!link.busy) vm?.requestLink(text) }
    Column(Modifier.fillMaxWidth().testTag("rv.requestLink")) {
        Text(link.heading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(2048) },
            singleLine = true,
            placeholder = { Text(link.placeholder) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = link.fieldLabel }.testTag("rv.requestLink.field")
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                        send()
                        true
                    } else {
                        false
                    }
                },
        )
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(link.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).testTag("rv.requestLink.hint"))
            Button(onClick = { send() }, enabled = !link.busy && text.isNotBlank(), modifier = Modifier.testTag("rv.requestLink.send")) {
                Text(link.buttonLabel)
            }
        }
        link.status?.let { s ->
            Text(s, style = MaterialTheme.typography.bodySmall,
                color = if (link.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp).testTag("rv.requestLink.status"))
        }
    }
}
