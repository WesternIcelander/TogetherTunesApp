package io.siggi.togethertunes.android

import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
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
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.MainScope
import java.io.File

/**
 * The app's window: the frame (A4: wide from 800 dp, narrow below, switched by the window's width), or signing
 * in, and the A3 debug screen from the account menu. The activity handles configuration changes itself
 * (manifest), so turning the device doesn't leave the room.
 */
@OptIn(ExperimentalComposeUiApi::class)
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
        )
        app = model
        model.start()
        val launcher = CustomTabsLoginLauncher(this)
        setContent {
            TogetherTunesTheme {
                val screen by model.screen.collectAsState()
                Back(model, screen)
                MediaSession(screen)
                val picker = rememberAndroidImagePicker()
                val itemTools = remember(picker) { ItemToolsEnv(previewVideo = { m -> PlayerVideo(previews, m) }, imagePicker = picker) }
                // The test tags as resource ids, so UiAutomator (the baseline profile generator, the scroll
                // benchmark, tools/android-scrollperf.py) finds the screens' parts by their tags.
                AppRoot(model, remember { launcher }, video = { m -> PlayerVideo(players, m) },
                    modifier = Modifier.semantics { testTagsAsResourceId = true }, itemTools = itemTools)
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
                val state by screen.debug.state.collectAsState()
                BackHandler(enabled = state !is DebugScreen.Servers && state !is DebugScreen.Loading) { screen.debug.back() }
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
