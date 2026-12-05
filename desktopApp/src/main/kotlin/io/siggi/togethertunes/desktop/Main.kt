package io.siggi.togethertunes.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import io.siggi.togethertunes.desktop.instance.SingleInstance
import io.siggi.togethertunes.desktop.instance.WindowsUrlScheme
import io.siggi.togethertunes.desktop.media.DesktopMediaControls
import io.siggi.togethertunes.desktop.mpv.LibMpvLocator
import io.siggi.togethertunes.desktop.presence.DiscordStatus
import io.siggi.togethertunes.desktop.presence.DiscordStatusPrompt
import io.siggi.togethertunes.shared.presence.PresenceController
import io.siggi.togethertunes.ui.settings.LocalDiscordStatus
import io.siggi.togethertunes.desktop.player.MpvPlatformPlayerFactory
import io.siggi.togethertunes.desktop.player.PlayerVideo
import io.siggi.togethertunes.shared.auth.DeferredTokenStore
import io.siggi.togethertunes.shared.auth.DesktopTokenStore
import io.siggi.togethertunes.shared.auth.LoopbackLoginLauncher
import io.siggi.togethertunes.shared.platform.DesktopFolders
import io.siggi.togethertunes.shared.player.PlatformPreviewPlayer
import io.siggi.togethertunes.shared.prefs.FileKeyValueStore
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.viewmodel.AppScreen
import io.siggi.togethertunes.shared.viewmodel.AppViewModel
import io.siggi.togethertunes.shared.viewmodel.DebugPlayback
import io.siggi.togethertunes.shared.viewmodel.DebugViewModel
import io.siggi.togethertunes.ui.AppRoot
import io.siggi.togethertunes.ui.AppTheme
import io.siggi.togethertunes.ui.library.ItemToolsEnv
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.swing.Swing
import io.siggi.togethertunes.shared.offline.JdbcOfflineDriverFactory
import io.siggi.togethertunes.shared.offline.OfflineDatabases
import java.io.File
import java.net.InetAddress
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // `--self-test`: checks the runtime and the bundled libraries of an installed copy, then quits (PLAN.md A11).
    if (SelfTest.ARG in args) exitProcess(SelfTest.run())
    // AWT first on the main thread: on X11 (and XWayland) the window's WM_CLASS is named after the class at the bottom
    // of the stack that first loads the toolkit, so it's `io-siggi-togethertunes-desktop-MainKt` (the .desktop file's
    // StartupWMClass, which docks match the window by) and not `java-lang-Thread` when another thread got there first.
    if (!java.awt.GraphicsEnvironment.isHeadless()) java.awt.Toolkit.getDefaultToolkit()
    val dataDir = dataDir()
    // One app per user: a later start (a `togethertunes:` link opened by the OS) hands its arguments to this one.
    val instance = SingleInstance.claim(SingleInstance.socketPath(dataDir.toPath()), args.toList()) ?: exitProcess(0)
    // Ended some other way than the window (logout, kill): the socket file goes too.
    Runtime.getRuntime().addShutdownHook(Thread { instance.close() })
    // Windows: the `togethertunes:` scheme, registered by the installed app itself (no installer option for it).
    WindowsUrlScheme.registerIfInstalled()
    val loaded = try {
        LibMpvLocator.load()
    } catch (e: UnsatisfiedLinkError) {
        System.err.println(e.message)
        exitProcess(3)
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing)
    // Opened in the background (the system store may take seconds to answer, or never): the window shows at once,
    // signing in shows as loading until the store is open.
    val opening = scope.async(Dispatchers.IO) {
        DesktopTokenStore.open(dataDir.path).also { opened ->
            // The fallback is noted to the user by the settings screen; here it is only logged.
            opened.systemStoreProblem?.let { System.err.println("Token store: encrypted file ($it)") } // not-ui
        }
    }
    val tokens = DeferredTokenStore(opening)
    val serverList = ServerList(FileServerListStorage(File(dataDir, "servers.json").path), tokens) // not-ui
    val players = MpvPlatformPlayerFactory(loaded.lib)
    // The item page's own player (the trim preview): its own factory, so its picture is apart from the room's.
    val previews = MpvPlatformPlayerFactory(loaded.lib)
    val sessions = SessionManager(serverList, tokens)
    val playback = DebugPlayback(
        players = players,
        dispatcher = players.dispatcher,
        maxGain = 1000.0,
        prefs = FileKeyValueStore(File(dataDir, "prefs").path), // not-ui
    )
    val fullscreen = MutableStateFlow(false)
    val app = AppViewModel(
        serverList = serverList,
        tokens = tokens,
        sessions = sessions,
        playback = playback,
        scope = scope,
        newDebug = { DebugViewModel(serverList, tokens, sessions, playback, scope, deviceName()) },
        onFullscreen = { fullscreen.value = !fullscreen.value },
        previewPlayers = { PlatformPreviewPlayer(previews, previews.dispatcher) },
        deviceName = deviceName(),
        // The offline databases, one per server and account (PLAN.md A10).
        offlineDatabases = OfflineDatabases(File(dataDir, "offline").path, JdbcOfflineDriverFactory()), // not-ui
        // Their media: pinned in the data folder, cached in the OS cache folder (PLAN.md A10).
        offlineMedia = io.siggi.togethertunes.shared.offline.MediaStores.forPlatform(mediaPlatform(dataDir)),
    )
    app.start()
    // A `togethertunes://` link the app was started with (the scheme is registered by the installers, A11): opened once
    // the server list is read (PLAN.md A9 "Links into the app"). A link opened while the app runs starts the launcher
    // again, which hands it over here (SingleInstance); on macOS it comes as an Apple event. Either brings the window up.
    val raise = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val openLink = { arguments: List<String> ->
        arguments.firstOrNull { it.startsWith(io.siggi.togethertunes.shared.nav.APP_LINK_SCHEME + ":", ignoreCase = true) }?.let { link ->
            scope.launch { app.openExternalLink(link) }
        }
        Unit
    }
    openLink(args.toList())
    instance.listen { arguments ->
        openLink(arguments)
        raise.tryEmit(Unit)
    }
    if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_OPEN_URI)) {
        java.awt.Desktop.getDesktop().setOpenURIHandler { e ->
            openLink(listOf(e.uri.toString()))
            raise.tryEmit(Unit)
        }
    }
    // The system media controls (MPRIS / the Windows controls) and the tray, followed outside the composition.
    val mediaControls = DesktopMediaControls.start()
    mediaControls.follow(scope, app)
    // The players' audio streams are named after the shown song in the OS's mixer (PipeWire / Pulse, the Volume Mixer).
    scope.launch {
        DesktopMediaControls.plans(app.screen.map { (it as? AppScreen.Frame)?.frame })
            .map { (_, plan) -> plan.metadata?.title }
            .distinctUntilChanged()
            .collect { players.setMediaTitle(it) }
    }
    // The Discord status (PLAN.md A9): what's playing, while the device setting is on.
    val discord = DiscordStatus.start(scope, playback.prefs ?: io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore())
    discord?.let { DiscordStatus.follow(scope, app, it) }
    // Sleep / wake and network changes: the room checks its socket and redoes the sync (PLAN.md A9 "Lifecycle").
    val lifecycle = io.siggi.togethertunes.desktop.lifecycle.DesktopLifecycle.start(scope, app)
    desktopApp(app, players, previews, fullscreen, mediaControls, discord, lifecycle, raise, instance)
}

/**
 * The app's window: the frame (A4; the debug screen stays in the account menu), or signing in. Fullscreen
 * (the player bar's ⋯ menu) puts the window in fullscreen and back.
 */
private fun desktopApp(
    app: AppViewModel,
    players: MpvPlatformPlayerFactory,
    previews: MpvPlatformPlayerFactory,
    fullscreen: MutableStateFlow<Boolean>,
    mediaControls: DesktopMediaControls,
    discord: PresenceController?,
    lifecycle: io.siggi.togethertunes.desktop.lifecycle.DesktopLifecycle,
    raise: MutableSharedFlow<Unit>,
    instance: SingleInstance,
) = application {
    // The first window: 1280×820, made to fit the screen's usable area (a 1024×768 screen, the taskbar) and centred in it.
    val windowState = remember {
        val fit = WindowFit.fit(WindowFit.DEFAULT_WIDTH, WindowFit.DEFAULT_HEIGHT, WindowFit.usableArea())
        androidx.compose.ui.window.WindowState(
            position = fit?.let { androidx.compose.ui.window.WindowPosition(it.x.dp, it.y.dp) }
                ?: androidx.compose.ui.window.WindowPosition.PlatformDefault,
            size = androidx.compose.ui.unit.DpSize((fit?.width ?: WindowFit.DEFAULT_WIDTH).dp, (fit?.height ?: WindowFit.DEFAULT_HEIGHT).dp),
        )
    }
    val full by fullscreen.collectAsState()
    LaunchedEffect(full) {
        windowState.placement = if (full) WindowPlacement.Fullscreen else WindowPlacement.Floating
    }
    Window(
        onCloseRequest = {
            lifecycle.close()
            mediaControls.close()
            discord?.close()
            app.close()
            players.execute { players.release() }
            previews.execute { previews.release() }
            instance.close()
            exitApplication()
        },
        title = io.siggi.togethertunes.shared.AppVersion.NAME,
        icon = remember { windowIcon() },
        state = windowState,
    ) {
        window.minimumSize = java.awt.Dimension(WindowFit.MIN_WIDTH, WindowFit.MIN_HEIGHT)
        // The Windows media controls belong to the window.
        LaunchedEffect(window) { mediaControls.attachWindow(window) }
        // A link (or a second start) while the app runs, or the browser back from signing in: the window comes to the front.
        LaunchedEffect(window) { raise.collect { bringToFront(window) } }
        // The OS's reduced motion: read at the start and whenever the window comes back (the settings may have changed).
        val reduceMotion = androidx.compose.runtime.remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
        val motionScope = androidx.compose.runtime.rememberCoroutineScope()
        val readMotion = {
            motionScope.launch(kotlinx.coroutines.Dispatchers.IO) { reduceMotion.value = ReducedMotion.read() }
            Unit
        }
        LaunchedEffect(Unit) { readMotion() }
        // Back in the window: the appearance may have changed elsewhere (the web, another device).
        androidx.compose.runtime.DisposableEffect(window) {
            val focus = object : java.awt.event.WindowAdapter() {
                override fun windowGainedFocus(e: java.awt.event.WindowEvent?) {
                    app.refreshAppearance()
                    readMotion()
                    // Play on several devices: this window is the one the desktop device plays in when activated.
                    app.windowFocused()
                }
            }
            window.addWindowFocusListener(focus)
            onDispose { window.removeWindowFocusListener(focus) }
        }
        AppTheme(app) {
            val itemTools = remember {
                ItemToolsEnv(previewVideo = { m -> PlayerVideo(previews, m) }, imagePicker = DesktopImagePicker(), avatarPicker = DesktopImagePicker(PROFILE_PICTURE))
            }
            val files = remember { DesktopFilePicker() }
            val zips = remember { DesktopZipPicker() }
            val adminFiles = remember { DesktopAdminFilePicker() }
            // Drag and drop with other apps: files and links dropped in, songs dragged out as links.
            val density = androidx.compose.ui.platform.LocalDensity.current
            val currentDensity = androidx.compose.runtime.rememberUpdatedState(density.density)
            val drops = remember { io.siggi.togethertunes.ui.dnd.DesktopSystemDragDrop { currentDensity.value } }
            androidx.compose.runtime.CompositionLocalProvider(
                io.siggi.togethertunes.ui.library.LocalFilePicker provides files,
                io.siggi.togethertunes.ui.admin.LocalZipPicker provides zips,
                io.siggi.togethertunes.ui.admin.LocalAdminFilePicker provides adminFiles,
                io.siggi.togethertunes.ui.dnd.LocalSystemDragDrop provides drops,
                LocalDiscordStatus provides discord,
                io.siggi.togethertunes.ui.frame.LocalReduceMotion provides reduceMotion.collectAsState().value,
            ) {
                // The browser sign-in: once the browser came back, the app comes to the front again (it stays on top otherwise).
                val login = remember {
                    val loopback = LoopbackLoginLauncher()
                    object : io.siggi.togethertunes.shared.auth.AppLoginLauncher {
                        override suspend fun authorize(start: (redirectUri: String) -> io.siggi.togethertunes.shared.auth.AppLoginRequest): String =
                            loopback.authorize(start).also { raise.tryEmit(Unit) }
                    }
                }
                AppRoot(app, login, video = { m -> PlayerVideo(players, m) }, itemTools = itemTools)
                discord?.let { DiscordStatusPrompt(it) }
            }
        }
    }
}

/**
 * Brings [window] to the front and gives it the focus, as far as the OS allows: de-iconified, then `toFront`;
 * on macOS the app is asked to come to the foreground too (a background app's `toFront` alone doesn't); on
 * Windows the window is briefly made topmost so it gets above the browser (the focus-stealing rules may still
 * only flash its taskbar button). A Wayland compositor may only mark the app as wanting attention.
 */
private fun bringToFront(window: java.awt.Frame) {
    if (window.extendedState and java.awt.Frame.ICONIFIED != 0) {
        window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
    }
    window.isVisible = true
    try {
        if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.APP_REQUEST_FOREGROUND)) {
            java.awt.Desktop.getDesktop().requestForeground(true)
        }
    } catch (_: Exception) {
        // Not on this platform.
    }
    val windows = System.getProperty("os.name").orEmpty().startsWith("Windows") // not-ui
    if (windows && !window.isAlwaysOnTop) {
        window.isAlwaysOnTop = true
        window.toFront()
        window.requestFocus()
        window.isAlwaysOnTop = false
    } else {
        window.toFront()
        window.requestFocus()
    }
}

/**
 * The app's data folder: `-Dtogethertunes.dataDir` or `TOGETHERTUNES_APP_DATA` when set, else the OS's
 * ([DesktopFolders.dataDir]: `~/Library/Application Support/io.siggi.togethertunes` on macOS,
 * `%LOCALAPPDATA%\io.siggi\TogetherTunes` on Windows, `$XDG_DATA_HOME/togethertunes` (`~/.local/share`) elsewhere;
 * never the 2016 TogetherTunes's folders).
 */
internal fun dataDir(): File {
    val explicit = System.getProperty("togethertunes.dataDir") ?: System.getenv("TOGETHERTUNES_APP_DATA") // not-ui
    if (!explicit.isNullOrEmpty()) return File(explicit)
    return File(DesktopFolders().dataDir)
}

/**
 * Where the media stores go: the cache in the OS cache folder, or next to the data when the data folder was given
 * (`togethertunes.dataDir`, tests), so a throwaway data folder keeps its cache with it.
 */
private fun mediaPlatform(dataDir: File): io.siggi.togethertunes.shared.offline.MediaPlatform {
    val explicit = System.getProperty("togethertunes.dataDir") ?: System.getenv("TOGETHERTUNES_APP_DATA") // not-ui
    val cache = if (explicit.isNullOrEmpty()) null else File(dataDir, "cache").path // not-ui
    return io.siggi.togethertunes.shared.offline.MediaPlatform(dataDir.path, cache)
}

/** The name the server lists the sign-in under (Settings → Sessions): the computer's name. */
private fun deviceName(): String? = try {
    InetAddress.getLocalHost().hostName.removeSuffix(".local").takeIf { it.isNotEmpty() }
} catch (_: Exception) {
    null
}

/** The profile picture picker's dialog title. */
private const val PROFILE_PICTURE = io.siggi.togethertunes.shared.viewmodel.SettingsRules.PROFILE_PICTURE

/** The window's icon (tools/app-icon.sh: the logo on transparent), or null when the resource is missing. */
private fun windowIcon(): androidx.compose.ui.graphics.painter.Painter? =
    object {}.javaClass.getResourceAsStream("/io/siggi/togethertunes/desktop/icon.png")?.use { input ->
        javax.imageio.ImageIO.read(input)?.let { androidx.compose.ui.graphics.painter.BitmapPainter(it.toComposeImageBitmap()) }
    }
