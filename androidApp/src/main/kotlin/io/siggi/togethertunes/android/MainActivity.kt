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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import io.siggi.togethertunes.android.device.DeviceProfile
import io.siggi.togethertunes.android.login.CustomTabsLoginLauncher
import io.siggi.togethertunes.android.media.rememberAndroidImagePicker
import io.siggi.togethertunes.android.upload.UploadService
import io.siggi.togethertunes.android.upload.rememberAndroidFilePicker
import io.siggi.togethertunes.ui.library.LocalFilePicker
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.ui.AppRoot
import io.siggi.togethertunes.ui.AppTheme
import kotlinx.coroutines.MainScope
import java.io.File

/**
 * The app's window: the frame (A4: wide from 800 dp, narrow below, switched by the window's width), or signing
 * in, and the A3 debug screen from the account menu. The activity handles configuration changes itself
 * (manifest), so turning the device doesn't leave the room.
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class MainActivity : ComponentActivity() {
    private var app: AppViewModel? = null
    private var fullscreen = false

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
            signInChoices = profile.signInChoices,
        )
        app = model
        model.start()
        // The uploads keep the app in the foreground (UploadService) while they run, also with the app in the background:
        // followed here, not in the composition, which pauses then.
        scope.launch {
            model.screen
                .flatMapLatest { s -> (s as? AppScreen.Frame)?.frame?.uploads?.let { u -> u.state.map { u to it } } ?: flowOf(null) }
                .collect { p -> UploadService.update(applicationContext, p?.first, p?.second) }
        }
        val launcher = CustomTabsLoginLauncher(this)
        setContent {
            AppTheme(model) {
                val screen by model.screen.collectAsState()
                Back(model, screen)
                MediaSession(screen)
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
                ) {
                    AppRoot(model, remember { launcher }, video = { m -> PlayerVideo(players, m) },
                        modifier = Modifier.semantics { testTagsAsResourceId = true }, itemTools = itemTools)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app?.onForeground()
    }

    override fun onDestroy() {
        if (isFinishing) {
            app?.close()
            AndroidPlayback.setControls(this, null)
        }
        super.onDestroy()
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

    /** Back: the frame's previous screen (of the layout shown), the debug screen's own steps, then out of the debug screen. */
    @Composable
    private fun Back(model: AppViewModel, screen: AppScreen) {
        when (screen) {
            is AppScreen.Frame -> {
                val nav by screen.frame.nav.state.collectAsState()
                // The layout shown: wide its history, narrow the shown tab's back stack.
                BackHandler(enabled = nav.canGoBackHere) { screen.frame.back() }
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

    /** The media notification and its buttons follow the frame's player bar (play/pause/next where allowed). */
    @Composable
    private fun MediaSession(screen: AppScreen) {
        val frame = (screen as? AppScreen.Frame)?.frame
        if (frame == null) {
            LaunchedEffect(Unit) {
                AndroidPlayback.setNowPlaying(this@MainActivity, NowPlaying())
                AndroidPlayback.setControls(this@MainActivity, null)
            }
            return
        }
        val state by frame.state.collectAsState()
        val player = state.player
        LaunchedEffect(player.title, player.artist) {
            AndroidPlayback.setNowPlaying(this@MainActivity, NowPlaying(title = player.title, artist = player.artist))
        }
        val control = player.controls == PlayerControls.CONTROLS
        LaunchedEffect(frame, player.hasRoom, control, player.playing) {
            AndroidPlayback.setControls(this@MainActivity, if (player.hasRoom) controls(frame, control) else null)
        }
    }

    private fun controls(frame: FrameViewModel, control: Boolean) = object : PlaybackControls {
        override val canPlayPause = control
        override val canNext = control
        override fun play() = frame.playPause()
        override fun pause() = frame.playPause()
        override fun next() = frame.next()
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
