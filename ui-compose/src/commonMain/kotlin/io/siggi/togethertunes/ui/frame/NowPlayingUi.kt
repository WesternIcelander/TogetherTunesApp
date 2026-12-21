package io.siggi.togethertunes.ui.frame

import io.siggi.togethertunes.ui.LocalTTColours
import io.siggi.togethertunes.ui.ForcedDarkTheme
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.ui.icons.playSize
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.heartIcon
import io.siggi.togethertunes.shared.viewmodel.playIcon
import io.siggi.togethertunes.shared.viewmodel.speakerIcon
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import io.siggi.togethertunes.shared.api.model.OverlayLayout
import io.siggi.togethertunes.shared.viewmodel.CssColor
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.LayoutRect
import io.siggi.togethertunes.shared.viewmodel.NOW_VIEW_HIDE_MS
import io.siggi.togethertunes.shared.viewmodel.NowViewState
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.frameRect
import io.siggi.togethertunes.shared.viewmodel.moduleRuns
import io.siggi.togethertunes.shared.viewmodel.nowPlayerMargin
import io.siggi.togethertunes.shared.viewmodel.nowPlayerSize
import io.siggi.togethertunes.shared.viewmodel.parseCssRgba
import kotlinx.coroutines.delay

// Now Playing (ui.md "Now Playing View", "Show QR code", the Now Playing tab): the wide Now Playing View filling
// the window (the video letterboxed in the output frame's shape, or a card like the stream's item card), with the
// player bar over it that hides itself 5 s after the last mouse move or tap, the Close button and Escape, and the
// QR overlay drawn natively from the room's overlay layout exactly where the stream shows it; and the narrow Now
// Playing tab's full-screen player (artwork or video above, the controls at the bottom, the ⋯ menu as a sheet).

/**
 * The wide Now Playing View for [now]: fills the window. [video] is the player's movable picture; the player bar
 * ([PlayerBar], on translucent black) and the Close button show while the pointer moved or the screen was tapped in
 * the last [NOW_VIEW_HIDE_MS], while the pointer is over the bar, or while one of its menus is open; otherwise they
 * fade out and the cursor hides over the view. Escape (or Close) leaves the view ([FrameActions.exitNowPlaying]).
 */
@Composable
internal fun NowPlayingView(
    state: FrameState,
    now: NowViewState,
    progress: ProgressReader,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
    modifier: Modifier = Modifier,
) {
    var activity by remember { mutableIntStateOf(0) }
    var hover by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(true) }
    // Entering the view counts as activity; the bar hides NOW_VIEW_HIDE_MS after the last one unless held.
    LaunchedEffect(activity, hover, menuOpen) {
        shown = true
        if (!hover && !menuOpen) {
            delay(NOW_VIEW_HIDE_MS)
            shown = false
        }
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val exit by rememberUpdatedState(actions::exitNowPlaying)
    Box(
        modifier
            .fillMaxSize()
            .background(Color.Black)
            // Black behind the system bars too; the picture and the controls inside them.
            .windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing)
            .testTag("now.view")
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        // A move (also into the window), a press or tap, a scroll.
                        if (e.type == PointerEventType.Move || e.type == PointerEventType.Enter || e.type == PointerEventType.Press ||
                            e.type == PointerEventType.Scroll
                        ) {
                            activity++
                        }
                    }
                }
            }
            .pointerHoverIcon(if (shown) PointerIcon.Default else hiddenPointerIcon())
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                activity++
                if (e.key == Key.Escape && !menuOpen) {
                    exit()
                    true
                } else {
                    false
                }
            },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = maxWidth.value.toDouble()
            val h = maxHeight.value.toDouble()
            val frame = now.qr?.frame ?: io.siggi.togethertunes.shared.api.model.OverlayFrame()
            // The output frame's rectangle in the view: the video is letterboxed in it as the stream fits it, and
            // the card fills it (ingest makes every video a 16:9 mezzanine, the frame's shape).
            val r = frameRect(LayoutRect(0.0, 0.0, w, h), frame)
            Box(Modifier.offset(r.x.dp, r.y.dp).size(r.width.dp, r.height.dp).testTag("now.frame")) {
                if (now.stage.video) {
                    Box(Modifier.fillMaxSize().testTag("now.video").semantics { contentDescription = T.VIDEO }) { video(Modifier.fillMaxSize()) }
                } else {
                    NowCard(now, cover, Modifier.fillMaxSize())
                    if (now.stage.moveHere) MovePlayerOverlay(now.stage.moveHereLabel, actions::moveSoundHere, "now.moveHere")
                }
                now.qr?.let { QrOverlay(it, Modifier.fillMaxSize().testTag("now.qr")) }
            }
        }
        AnimatedVisibility(shown, enter = fadeIn(motion(androidx.compose.animation.core.spring())), exit = fadeOut(motion(androidx.compose.animation.core.spring())), modifier = Modifier.align(Alignment.TopEnd)) {
            ForcedDarkTheme {
                Surface(color = Color.Black.copy(alpha = 0.6f), contentColor = Color.White, shape = CircleShape, modifier = Modifier.padding(16.dp)) {
                    IconButton(onClick = exit, modifier = Modifier.testTag("now.close")) {
                        Icon(FrameIcons.Close, contentDescription = now.closeLabel)
                    }
                }
            }
        }
        AnimatedVisibility(shown, enter = fadeIn(motion(androidx.compose.animation.core.spring())), exit = fadeOut(motion(androidx.compose.animation.core.spring())), modifier = Modifier.align(Alignment.BottomCenter)) {
            ForcedDarkTheme {
                Surface(
                    color = Color.Black.copy(alpha = 0.6f),
                    contentColor = Color.White,
                    modifier = Modifier.fillMaxWidth().testTag("now.bar").pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val e = awaitPointerEvent(PointerEventPass.Initial)
                                when (e.type) {
                                    PointerEventType.Enter -> hover = true
                                    PointerEventType.Exit -> hover = false
                                }
                            }
                        }
                    },
                ) {
                    Column {
                        state.error?.let { err ->
                            Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("now.error"))
                        }
                        PlayerBar(state.player, progress, actions, cover, onMenuOpen = { menuOpen = it })
                    }
                }
            }
        }
    }
}

/** The card for audio items and Audio Only, like the stream's item card: the cover, the title and the artist. */
@Composable
private fun NowCard(now: NowViewState, cover: CoverImage, modifier: Modifier) {
    val stage = now.stage
    ForcedDarkTheme {
        BoxWithConstraints(modifier.background(Color(0xFF121212)).testTag("now.card"), contentAlignment = Alignment.Center) {
            val side = min(maxHeight * 0.55f, maxWidth * 0.45f)
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.padding(24.dp)) {
                cover(stage.cardCoverUrl, side, stage.cardCoverKind)
                Spacer(Modifier.height(16.dp))
                Text(stage.cardTitle, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.testTag("now.card.title"))
                if (stage.cardArtist.isNotEmpty()) {
                    Text(stage.cardArtist, style = MaterialTheme.typography.titleMedium, color = Color(0xFFBDBDBD),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.testTag("now.card.artist"))
                }
            }
        }
    }
}

/**
 * The stream's QR overlay drawn natively from [layout] in output-frame coordinates, scaled to this element (the
 * output frame's rectangle): the QR square's rounded translucent backdrop, its white modules (one rectangle per run),
 * and the text on its own backdrop, stretched to the stream's advance width.
 */
@Composable
internal fun QrOverlay(layout: OverlayLayout, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val runs = remember(layout.qr.rows) { moduleRuns(layout.qr.rows) }
    val backdrop = remember(layout.colors.backdrop) { parseCssRgba(layout.colors.backdrop, CssColor(0, 0, 0, 0.6902)).toColor() }
    val modules = remember(layout.colors.modules) { parseCssRgba(layout.colors.modules, CssColor(255, 255, 255)).toColor() }
    val textColor = remember(layout.colors.text) { parseCssRgba(layout.colors.text, CssColor(255, 255, 255)).toColor() }
    Canvas(modifier.semantics { contentDescription = layout.text.value }) {
        if (layout.frame.width <= 0 || layout.frame.height <= 0) return@Canvas
        val s = size.width / layout.frame.width.toFloat()
        val q = layout.qr
        drawRoundRect(backdrop, Offset(q.x.toFloat() * s, q.y.toFloat() * s), Size(q.width.toFloat() * s, q.height.toFloat() * s),
            CornerRadius(q.radius.toFloat() * s))
        val m = q.modulePx.toFloat() * s
        for (run in runs) {
            drawRect(modules, Offset(q.x.toFloat() * s + run.x * m, q.y.toFloat() * s + run.y * m), Size(run.length * m, m))
        }
        val t = layout.text
        val b = t.backdrop
        drawRoundRect(backdrop, Offset(b.x.toFloat() * s, b.y.toFloat() * s), Size(b.width.toFloat() * s, b.height.toFloat() * s),
            CornerRadius(b.radius.toFloat() * s))
        if (t.value.isNotEmpty() && t.size > 0) {
            val measured = measurer.measure(
                t.value,
                TextStyle(fontSize = (t.size.toFloat() * s).toSp(), fontWeight = if (t.bold) FontWeight.Bold else FontWeight.Normal,
                    fontFamily = FontFamily.SansSerif, color = textColor),
                softWrap = false,
                maxLines = 1,
            )
            val width = measured.size.width.toFloat()
            val stretch = if (width > 0 && t.advance > 0) t.advance.toFloat() * s / width else 1f
            translate(t.x.toFloat() * s, t.baseline.toFloat() * s - measured.firstBaseline) {
                scale(stretch, 1f, pivot = Offset.Zero) { drawText(measured) }
            }
        }
    }
}

private fun CssColor.toColor(): Color = Color(red, green, blue, (alpha * 255 + 0.5).toInt().coerceIn(0, 255))

// ---- The narrow Now Playing tab ----

/**
 * The Now Playing tab as the full-screen player (ui.md, the Now Playing tab, drawings/mobile_now_playing.png): the
 * artwork (or the video, edge to edge) centred in the space above the controls, shrunk to fit ([nowPlayerSize]);
 * the controls at the bottom: title and artist with the heart and ⋯ (the player bar's menu and the mute choices as a
 * bottom sheet), the seek bar with the elapsed time under its left end and the length under its right end, then
 * previous / play-pause / next (play-pause in a circle). The buttons do what the player bar's do; without control
 * previous and next are greyed out and the middle button mutes, as on the web. Nothing else is on this pane (the
 * queue and the request parts are in the Room tab).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlayingScreen(
    state: FrameState,
    progress: ProgressReader,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
) {
    val player = state.player
    val isVideo = state.panel?.video == true
    var sheet by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().testTag("narrow.now")) {
        val margin = nowPlayerMargin(maxHeight.value.toDouble())
        Column(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                // The space above the controls (their height is already taken by the Column).
                val size = nowPlayerSize(maxWidth.value.toDouble(), maxHeight.value.toDouble(), 0.0, margin, isVideo)
                if (isVideo) {
                    Box(
                        Modifier.fillMaxWidth().height(size.height.dp).background(Color.Black).testTag("narrow.video")
                            .semantics { contentDescription = T.VIDEO },
                    ) { video(Modifier.fillMaxSize()) }
                } else {
                    Box(Modifier.testTag("narrow.np.artwork"), contentAlignment = Alignment.Center) {
                        cover(player.coverUrl, size.artwork.dp, player.coverKind)
                        if (player.moveHere) {
                            MovePlayerOverlay(player.moveHereLabel, actions::moveSoundHere, "narrow.np.moveHere", Modifier.matchParentSize())
                        }
                    }
                }
            }
            NowControls(state, player, progress, actions, onMore = { sheet = true }, Modifier.padding(horizontal = margin.dp).padding(bottom = 12.dp))
        }
    }
    if (sheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { sheet = false }, sheetState = sheetState, modifier = Modifier.testTag("narrow.np.sheet")) {
            PlayerSheet(player, actions) { sheet = false }
        }
    }
}

@Composable
private fun NowControls(
    state: FrameState,
    player: PlayerBarState,
    progress: ProgressReader,
    actions: FrameActions,
    onMore: () -> Unit,
    modifier: Modifier,
) {
    val controls = player.controls == PlayerControls.CONTROLS
    Column(modifier.fillMaxWidth().testTag("narrow.np.controls")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(player.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.clickable { actions.navigate(player.titleRoute) }.testTag("narrow.np.title"))
                Text(player.artist, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("narrow.np.artist"))
            }
            if (player.heart) {
                IconButton(onClick = actions::toggleLike, modifier = Modifier.testTag("narrow.np.heart")) {
                    TTIcon(
                        heartIcon(player.liked),
                        contentDescription = player.heartLabel,
                        tint = LocalTTColours.current.heart(player.liked),
                    )
                }
            }
            IconButton(onClick = onMore, modifier = Modifier.testTag("narrow.np.more")) {
                TTIcon(IconName.MORE, contentDescription = T.MORE)
            }
        }
        NowSeek(player, progress, actions)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = actions::previous, enabled = controls, modifier = Modifier.size(56.dp).testTag("narrow.np.prev")) {
                TTIcon(IconName.PREV, contentDescription = T.PREVIOUS, size = NP_ICON)
            }
            Spacer(Modifier.width(24.dp))
            if (controls) {
                // Siggi's play / pause is a circle: 2.56 times its neighbours (as on the web).
                IconButton(onClick = actions::playPause, modifier = Modifier.size(playSize(NP_ICON) + 4.dp).testTag("narrow.np.play")) {
                    TTIcon(playIcon(player.playing), contentDescription = player.playLabel, size = playSize(NP_ICON))
                }
            } else {
                FilledIconButton(onClick = actions::toggleMute, modifier = Modifier.size(64.dp).testTag("narrow.np.mute")) {
                    TTIcon(speakerIcon(player.muted), contentDescription = player.muteLabel, size = 32.dp)
                }
            }
            Spacer(Modifier.width(24.dp))
            IconButton(onClick = actions::next, enabled = controls, modifier = Modifier.size(56.dp).testTag("narrow.np.next")) {
                TTIcon(IconName.NEXT, contentDescription = T.NEXT, size = NP_ICON)
            }
            // Play on several devices: right of the controls, its list as a bottom sheet (as on the web's phone layout).
            if (player.devices != null) {
                Spacer(Modifier.width(12.dp))
                DevicesButton(player.devices, actions, sheet = true, tag = "narrow.np.devices", size = 24.dp)
            }
        }
        state.error?.let { e ->
            Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 4.dp).alpha(1f).testTag("narrow.error"))
        }
    }
}

/** The Now Playing screen's seek bar and times: the only part that reads the position. */
@Composable
private fun NowSeek(player: PlayerBarState, progressOf: ProgressReader, actions: FrameActions) {
    val progress = progressOf()
    var dragging by remember { mutableStateOf<Float?>(null) }
    Slider(
        value = dragging ?: progress.positionMs.toFloat().coerceIn(0f, progress.durationMs.toFloat()),
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            dragging?.let { actions.seek(it.toDouble()) }
            dragging = null
        },
        valueRange = 0f..progress.durationMs.toFloat().coerceAtLeast(1f),
        enabled = player.canSeek,
        modifier = Modifier.fillMaxWidth().testTag("narrow.np.seek").semantics { contentDescription = T.POSITION },
    )
    Row(Modifier.fillMaxWidth()) {
        Text(progress.position, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("narrow.np.pos"))
        Spacer(Modifier.weight(1f))
        Text(progress.duration, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("narrow.np.dur"))
    }
}

/** The narrow Now Playing screen's previous / next icons; play / pause is [playSize] of it. */
private val NP_ICON = 28.dp
