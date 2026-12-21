package io.siggi.togethertunes.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import android.graphics.Color
import io.siggi.togethertunes.ui.isDark
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets as ComposeInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import io.siggi.togethertunes.android.device.DeviceProfile
import io.siggi.togethertunes.android.login.CustomTabsLoginLauncher
import io.siggi.togethertunes.android.media.rememberAndroidImagePicker
import io.siggi.togethertunes.android.upload.UploadService
import io.siggi.togethertunes.android.upload.rememberAndroidFilePicker
import io.siggi.togethertunes.ui.library.LocalFilePicker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import io.siggi.togethertunes.android.player.AndroidPlayback
import io.siggi.togethertunes.android.player.NowPlaying
import io.siggi.togethertunes.android.player.PlaybackControls
import io.siggi.togethertunes.android.player.PlayerVideo
import io.siggi.togethertunes.shared.auth.AndroidTokenStore
import io.siggi.togethertunes.shared.player.PlatformPreviewPlayer
import io.siggi.togethertunes.ui.library.ItemToolsEnv
import io.siggi.togethertunes.shared.prefs.FileKeyValueStore
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.viewmodel.AppScreen
import io.siggi.togethertunes.shared.viewmodel.AppViewModel
import io.siggi.togethertunes.shared.viewmodel.DebugPlayback
import io.siggi.togethertunes.shared.viewmodel.DebugScreen
import io.siggi.togethertunes.shared.viewmodel.DebugViewModel
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionPlan
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.ui.AppRoot
import io.siggi.togethertunes.ui.AppTheme
import kotlinx.coroutines.MainScope
import java.io.File
import io.siggi.togethertunes.shared.offline.AndroidOfflineDriverFactory
import io.siggi.togethertunes.shared.offline.OfflineDatabases

/**
 * The app's window: the frame (A4: wide from 800 dp, narrow below, switched by the window's width), or signing
 * in, and the A3 debug screen from the account menu. The activity handles configuration changes itself
 * (manifest), so turning the device doesn't leave the room.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class MainActivity : ComponentActivity() {
    private var app: AppViewModel? = null
    private var networkChanges: io.siggi.togethertunes.android.device.NetworkChanges? = null
    private var networkMonitor: io.siggi.togethertunes.shared.offline.AndroidNetworkMonitor? = null
    private var fullscreen = false
    /** A test build's notice that a newer test build is uploaded (PLAN.md A12; nothing in any other build). */
    private var testBuildNotice: io.siggi.togethertunes.android.testbuild.TestBuildNotice? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val profile = DeviceProfile.current(this)
        val tokens = AndroidTokenStore.create(this)
        val serverList = ServerList(FileServerListStorage(File(filesDir, "servers.json").path), tokens) // not-ui
        val sessions = SessionManager(serverList, tokens)
        val players = AndroidPlayback.factory(this)
        val previews = AndroidPlayback.previewFactory(this)
        val playback = DebugPlayback(players = players, prefs = FileKeyValueStore(File(filesDir, "prefs").path)) // not-ui
        val scope = MainScope()
        val model = AppViewModel(
            serverList = serverList,
            tokens = tokens,
            sessions = sessions,
            playback = playback,
            scope = scope,
            newDebug = {
                DebugViewModel(serverList, tokens, sessions, playback, scope, profile.name, profile.signInChoices)
            },
            onFullscreen = { toggleFullscreen() },
            previewPlayers = { PlatformPreviewPlayer(previews) },
            deviceName = profile.name,
            // The devices list (play on several devices): the name the user gave the phone, else its model.
            deviceListName = runCatching { android.provider.Settings.Global.getString(contentResolver, android.provider.Settings.Global.DEVICE_NAME) }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: profile.name,
            signInChoices = profile.signInChoices,
            // The offline databases, one per server and account (PLAN.md A10), not backed up.
            offlineDatabases = OfflineDatabases(File(noBackupFilesDir, "offline").path, AndroidOfflineDriverFactory(this)), // not-ui
            // Their media: pinned in noBackupFilesDir/media, cached in cacheDir/media (PLAN.md A10).
            offlineMedia = io.siggi.togethertunes.shared.offline.MediaStores.forPlatform(io.siggi.togethertunes.shared.offline.MediaPlatform(this)),
            // Metered or not, for the downloads (offline playlists wait for an unmetered network unless allowed).
            networkMonitor = io.siggi.togethertunes.shared.offline.AndroidNetworkMonitor(this).also { networkMonitor = it },
        )
        app = model
        model.start()
        // The headphones went away (becoming noisy): the shared frame decides what stops (PLAN.md A12); the item
        // page's preview just pauses.
        players.onOutputChange = { change -> model.audioRouteChanged(change) }
        previews.onOutputChange = { previews.pauseAll() }
        // A link that started the app (waits for the server list; PLAN.md A9 "Links into the app").
        if (savedInstanceState == null) openLink(intent)
        // Wi-Fi ↔ mobile data: the room checks its socket at once and measures the clock again (PLAN.md A9 "Lifecycle").
        networkChanges = io.siggi.togethertunes.android.device.NetworkChanges(
            this, android.os.Handler(mainLooper), onChange = { model.onNetworkChanged() },
        )
        // The uploads keep the app in the foreground (UploadService) while they run, also with the app in the background:
        // followed here, not in the composition, which pauses then.
        scope.launch {
            model.screen
                .flatMapLatest { s -> (s as? AppScreen.Frame)?.frame?.uploads?.let { u -> u.state.map { u to it } } ?: flowOf(null) }
                .collect { p -> UploadService.update(applicationContext, p?.first, p?.second) }
        }
        // Offline downloads keep the app in the foreground (DownloadService) while there are some to do.
        scope.launch {
            model.downloads
                .flatMapLatest { d -> d?.backgroundCount ?: flowOf(0) }
                .distinctUntilChanged()
                .collect { n -> io.siggi.togethertunes.android.download.DownloadService.update(applicationContext, n) }
        }
        // The system media controls (notification, lock screen, headphones, cars) by `mediasession.ts`'s rules, also
        // followed here and not in the composition, so they keep up while the app is in the background.
        scope.launch {
            model.screen
                .map { (it as? AppScreen.Frame)?.frame }
                .distinctUntilChanged()
                .flatMapLatest { f -> f?.mediaSession?.map { f to it } ?: flowOf(null) }
                .collect { p -> showMediaSession(p?.first, p?.second ?: SessionPlan.EMPTY) }
        }
        val launcher = CustomTabsLoginLauncher(this)
        val notice = io.siggi.togethertunes.android.testbuild.TestBuildNotice(this).also { testBuildNotice = it }
        notice.onCreate(restored = savedInstanceState != null)
        setContent {
            AppTheme(model) {
                SystemBarIcons(model)
                val screen by model.screen.collectAsState()
                Back(model, screen)
                val picker = rememberAndroidImagePicker()
                val itemTools = remember(picker) { ItemToolsEnv(previewVideo = { m -> PlayerVideo(previews, m) }, imagePicker = picker) }
                val files = rememberAndroidFilePicker()
                val zips = io.siggi.togethertunes.android.upload.rememberAndroidZipPicker()
                val adminFiles = io.siggi.togethertunes.android.upload.rememberAndroidAdminFilePicker()
                AskForNotifications(screen)
                // The test tags as resource ids, so UiAutomator (the baseline profile generator, the scroll
                // benchmark, tools/android-scrollperf.py) finds the screens' parts by their tags.
                // Drag and drop with other apps (split screen, free-form windows): files and links in, songs out as links.
                val drops = remember { io.siggi.togethertunes.android.dnd.AndroidSystemDragDrop(this@MainActivity) }
                CompositionLocalProvider(
                    LocalFilePicker provides files,
                    io.siggi.togethertunes.ui.admin.LocalZipPicker provides zips,
                    io.siggi.togethertunes.ui.admin.LocalAdminFilePicker provides adminFiles,
                    io.siggi.togethertunes.ui.dnd.LocalSystemDragDrop provides drops,
                    // The devices list's "Play on a speaker or TV…": the system output switcher (Android 14+).
                    io.siggi.togethertunes.ui.frame.LocalPlaybackTarget provides systemOutputSwitcher(),
                    // The narrow layout's back gesture with its progress (predictive back: the screen below shows behind).
                    io.siggi.togethertunes.ui.frame.LocalBackGesture provides PredictiveBackGesture,
                ) {
                    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                        AppRoot(model, remember { launcher }, video = { m -> PlayerVideo(players, m) },
                            modifier = Modifier.semantics { testTagsAsResourceId = true }, itemTools = itemTools)
                        // A test build's notice (both layouts), over the top of the window.
                        notice.Banner(
                            Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                                .windowInsetsPadding(ComposeInsets.safeDrawing)
                                .padding(8.dp),
                        )
                    }
                }
            }
        }
    }

    /**
     * The system's output switcher (where the sound goes: the phone, headphones, a speaker or TV), opened from the
     * devices list; null before Android 14, which has no public way to open it.
     */
    private fun systemOutputSwitcher(): (() -> Unit)? {
        if (android.os.Build.VERSION.SDK_INT < 34) return null
        return {
            runCatching { android.media.MediaRouter2.getInstance(this).showSystemOutputSwitcher() }
            Unit
        }
    }

    /** A `togethertunes://` link opened in another app while the app runs. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openLink(intent)
    }

    private fun openLink(intent: android.content.Intent?) {
        if (intent?.action != android.content.Intent.ACTION_VIEW) return
        val link = intent.dataString ?: return
        app?.openExternalLink(link)
    }

    override fun onStart() {
        super.onStart()
        app?.onForeground()
    }

    override fun onDestroy() {
        networkChanges?.close()
        networkChanges = null
        if (isFinishing) {
            networkMonitor?.close()
            networkMonitor = null
        }
        if (isFinishing) {
            AndroidPlayback.factory(this).onOutputChange = null
            app?.close()
            showMediaSession(null, SessionPlan.EMPTY)
        }
        super.onDestroy()
    }

    /**
     * The system bars' icons (and the scrim behind three-button navigation) follow what is drawn behind them: the app's
     * scheme (its Appearance setting, which may differ from the system's dark mode), and black while the wide layout's
     * Now Playing View fills the window. The frames draw their backgrounds behind the bars (edge to edge).
     */
    @Composable
    private fun SystemBarIcons(model: AppViewModel) {
        val themeDark = androidx.compose.material3.MaterialTheme.colorScheme.isDark()
        val screen by model.screen.collectAsState()
        val frame = (screen as? AppScreen.Frame)?.frame
        val nowView = if (frame != null) nowViewShown(frame) else false
        val dark = themeDark || nowView
        LaunchedEffect(dark) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
            )
        }
    }

    /** Whether the wide layout's Now Playing View (black, the whole window) shows. */
    @Composable
    private fun nowViewShown(frame: FrameViewModel): Boolean {
        val nav by frame.nav.state.collectAsState()
        val state by frame.state.collectAsState()
        return !nav.narrow && state.nowView != null
    }

    /** Android 13+: asks once per run for notifications when the first upload starts (the upload's progress shows there). */
    @Composable
    private fun AskForNotifications(screen: AppScreen) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val uploads = (screen as? AppScreen.Frame)?.frame?.uploads ?: return
        val running = uploads.state.collectAsState().value.running
        val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        LaunchedEffect(running) {
            if (running && !askedNotifications &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                askedNotifications = true
                ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private var askedNotifications = false

    /** Back: the frame's previous screen (of the layout shown; the narrow one's in its frame), the debug screen's own steps, then out of the debug screen. */
    @Composable
    private fun Back(model: AppViewModel, screen: AppScreen) {
        when (screen) {
            is AppScreen.Frame -> {
                val nav by screen.frame.nav.state.collectAsState()
                // The wide layout's history; the narrow layout's tab stack goes back with the predictive back gesture
                // in its frame (PredictiveBackGesture).
                BackHandler(enabled = !nav.narrow && nav.canGoBack) { screen.frame.back() }
            }
            is AppScreen.SignIn -> {
                // Signing in to a server: back to the list.
                val state by screen.servers.state.collectAsState()
                BackHandler(enabled = state.signIn != null) { screen.servers.closeSignIn() }
            }
            is AppScreen.Debug -> {
                val state by screen.debug.state.collectAsState()
                BackHandler {
                    if (state is DebugScreen.Servers || state is DebugScreen.Loading) model.closeDebug() else screen.debug.back()
                }
            }
            AppScreen.Loading -> Unit
        }
    }

    /**
     * The media session (`mediasession.ts` rules, the frame's [FrameViewModel.mediaSession]): title, artist, album
     * (else the room's name) and artwork while this device's player is heard, shown as paused while the listener is
     * muted; Play / Pause unmute and mute, Next skips only for people who may skip; no previous or seeking. While
     * another device has the sound the session mirrors the room ([SessionPlan.soundElsewhere]): its state, Play / Pause
     * the room's for people who may pause it. Empty otherwise (requests-only mode, nothing plays).
     */
    private fun showMediaSession(frame: FrameViewModel?, plan: SessionPlan) {
        val m = plan.metadata
        if (frame == null || m == null) {
            AndroidPlayback.setNowPlaying(this, NowPlaying())
            AndroidPlayback.setControls(this, null)
            return
        }
        AndroidPlayback.setNowPlaying(
            this,
            NowPlaying(
                title = m.title,
                artist = m.artist.ifEmpty { null },
                album = m.album.ifEmpty { null },
                artworkUri = m.artworkUrl,
                playing = plan.playbackState == SessionPlaybackState.PLAYING,
                // The sound elsewhere: the session mirrors the room (its position from the plan, moving on from now).
                remote = plan.soundElsewhere,
                durationMs = plan.position?.durationMs?.toLong(),
                positionMs = plan.position?.positionMs?.toLong() ?: 0L,
                positionAtRealtimeMs = android.os.SystemClock.elapsedRealtime(),
            ),
        )
        AndroidPlayback.setControls(this, object : PlaybackControls {
            override val canPlayPause = plan.offers(SessionAction.PLAY) || plan.offers(SessionAction.PAUSE)
            override val canNext = plan.offers(SessionAction.NEXT)
            override fun play() = frame.sessionAction(SessionAction.PLAY)
            override fun pause() = frame.sessionAction(SessionAction.PAUSE)
            override fun next() = frame.sessionAction(SessionAction.NEXT)
        })
    }

    private companion object {
        /** The scrims behind three-button navigation, as `enableEdgeToEdge()`'s defaults. */
        val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }

    /** Fullscreen (the player bar's ⋯ menu): the system bars hide and come back. */
    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val c = window.insetsController ?: return
            if (fullscreen) {
                c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(WindowInsets.Type.systemBars())
            } else {
                c.show(WindowInsets.Type.systemBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (fullscreen) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else {
                0
            }
        }
    }
}
