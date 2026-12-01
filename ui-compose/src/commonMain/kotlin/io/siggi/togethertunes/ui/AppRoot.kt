package io.siggi.togethertunes.ui

import io.siggi.togethertunes.shared.viewmodel.CoverKind
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.viewmodel.AppScreen
import io.siggi.togethertunes.shared.viewmodel.AppViewModel
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.siggi.togethertunes.ui.debug.DebugScreen
import io.siggi.togethertunes.ui.servers.ServersScreen
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import io.siggi.togethertunes.ui.frame.Frame
import io.siggi.togethertunes.ui.frame.ProgressReader
import io.siggi.togethertunes.ui.frame.frameActions
import io.siggi.togethertunes.ui.library.ItemToolsEnv
import io.siggi.togethertunes.ui.library.ProvideItemToolsEnv

/**
 * The app's window on [app]: signing in (the servers and accounts screen), the frame
 * of the signed-in account, or the debug screen from the account menu. [video] draws the platform's player
 * picture; [itemTools] are the platform's parts of the item page's tools (its player's picture, the image picker).
 */
@Composable
fun AppRoot(
    app: AppViewModel,
    launcher: AppLoginLauncher,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    itemTools: ItemToolsEnv = ItemToolsEnv(),
) {
    val screen by app.screen.collectAsState()
    when (val s = screen) {
        AppScreen.Loading -> Surface(modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        is AppScreen.SignIn -> ServersScreen(s.servers, launcher, onClose = null, modifier = modifier)
        is AppScreen.Debug -> Surface(modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TextButton(onClick = app::closeDebug, modifier = Modifier.padding(horizontal = 8.dp).testTag("app.closeDebug")) {
                    Text(AppViewModel.CLOSE_DEBUG)
                }
                DebugScreen(s.debug, launcher, video, Modifier.weight(1f))
            }
        }
        is AppScreen.Frame -> {
            ProvideItemToolsEnv(itemTools) { FrameScreen(s.frame, video, modifier.safeDrawingPadding()) }
            val serversOpen by app.serversOpen.collectAsState()
            if (serversOpen) {
                // Over the frame (its room keeps playing until another account is chosen).
                // Back (Android) leaves signing in first, then the screen.
                val dismiss = { if (app.servers.state.value.signIn != null) app.servers.closeSignIn() else app.closeServers() }
                Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                    ServersScreen(app.servers, launcher, onClose = app::closeServers, modifier = Modifier.testTag("app.servers"))
                }
            }
        }
    }
    // A link the system handed over that couldn't be opened (PLAN.md A9 "Links into the app").
    val linkMessage by app.linkMessage.collectAsState()
    linkMessage?.let { m ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = app::dismissLinkMessage,
            title = { Text(AppViewModel.LINK_TITLE) },
            text = { Text(m, modifier = Modifier.testTag("app.linkMessage")) },
            confirmButton = { TextButton(onClick = app::dismissLinkMessage, modifier = Modifier.testTag("app.linkMessage.ok")) { Text(AppViewModel.OK) } },
        )
    }
}

/**
 * [TogetherTunesTheme] with [app]'s appearance (the account's Appearance, accent colour, heart colours and logo), applied
 * at once whenever it changes.
 */
@Composable
fun AppTheme(app: AppViewModel, systemDark: Boolean = androidx.compose.foundation.isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val appearance by app.appearance.collectAsState()
    // The Appearance setting: Match System, or always light or dark.
    TogetherTunesTheme(darkTheme = appearance.theme.dark(systemDark), appearance = appearance, content = content)
}

/** The frame of [frame], wide or narrow by the window's width; switching keeps the room playing. */
@Composable
fun FrameScreen(frame: FrameViewModel, video: @Composable (Modifier) -> Unit, modifier: Modifier = Modifier) {
    val state by frame.state.collectAsState()
    val progress = frame.progressReader()
    val nav by frame.nav.state.collectAsState()
    val actions = remember(frame) { frameActions(frame) }
    var headers by remember(frame) { mutableStateOf<Map<String, String>?>(null) }
    LaunchedEffect(frame) { headers = frame.imageHeaders() }
    val cover = remember(headers) { coverImage(headers.orEmpty()) }
    androidx.compose.runtime.CompositionLocalProvider(LocalImageHeaders provides headers.orEmpty()) {
        Frame(state, progress, nav, actions, video, onNarrow = frame::setNarrow, modifier = modifier, cover = cover, lists = frame.library, items = frame.items, manage = frame.manage)
    }
}

/** The account's headers for pictures from its server that need credentials (Administration's card images). */
val LocalImageHeaders = androidx.compose.runtime.staticCompositionLocalOf<Map<String, String>> { emptyMap() }

/** A picture from the account's server at [url] (with [LocalImageHeaders]), fitted into [modifier]'s box. */
@Composable
fun ServerImage(url: String, description: String?, modifier: Modifier = Modifier) {
    val context = LocalPlatformContext.current
    val headers = LocalImageHeaders.current
    val request = remember(url, headers) {
        val h = NetworkHeaders.Builder().apply { for ((k, v) in headers) set(k, v) }.build()
        ImageRequest.Builder(context).data(url).httpHeaders(h).build()
    }
    AsyncImage(model = request, contentDescription = description, contentScale = ContentScale.Fit, modifier = modifier)
}

/**
 * [FrameViewModel.progress] as a [ProgressReader]: collected here, read only where the seek bar calls it, so its
 * moving (every [FrameViewModel.TICK_MS] while playing) recomposes only the seek bar.
 */
@Composable
fun FrameViewModel.progressReader(): ProgressReader {
    val p = progress.collectAsState()
    return remember(p) { { p.value } }
}

/** Covers through Coil with [headers] (the account's bearer header); the placeholder without a picture. */
fun coverImage(headers: Map<String, String>): CoverImage = { url, size, kind -> Cover(url, size, kind, headers) }

@Composable
private fun Cover(url: String?, size: Dp, kind: CoverKind, headers: Map<String, String>) {
    if (url == null) {
        CoverPlaceholder(size, kind)
        return
    }
    val context = LocalPlatformContext.current
    // Decoded at the size drawn (not the picture's own), known up front so Coil needn't wait for the layout.
    val px = with(LocalDensity.current) { size.roundToPx() }
    val request = remember(url, headers, px) {
        val h = NetworkHeaders.Builder().apply { for ((k, v) in headers) set(k, v) }.build()
        ImageRequest.Builder(context).data(url).httpHeaders(h).size(px, px).build()
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(4.dp))) {
        CoverPlaceholder(size, kind)
        AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(size))
    }
}
