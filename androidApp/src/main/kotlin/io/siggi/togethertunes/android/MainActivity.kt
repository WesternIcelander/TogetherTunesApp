package io.siggi.togethertunes.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import io.siggi.togethertunes.android.device.DeviceProfile
import io.siggi.togethertunes.android.login.CustomTabsLoginLauncher
import io.siggi.togethertunes.android.player.AndroidPlayback
import io.siggi.togethertunes.android.player.NowPlaying
import io.siggi.togethertunes.android.player.PlaybackControls
import io.siggi.togethertunes.android.player.PlayerVideo
import io.siggi.togethertunes.shared.auth.AndroidTokenStore
import io.siggi.togethertunes.shared.prefs.FileKeyValueStore
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.viewmodel.DebugPlayback
import io.siggi.togethertunes.shared.viewmodel.DebugScreen
import io.siggi.togethertunes.shared.viewmodel.DebugViewModel
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.debug.DebugScreen
import kotlinx.coroutines.MainScope
import java.io.File

/**
 * The app's window. Until A4's frame it shows the A3 debug screen (add a server, sign in, pick a room,
 * listen with the debug overlay); A4 keeps that screen in a debug menu. The activity handles
 * configuration changes itself (manifest), so turning the phone doesn't leave the room.
 */
class MainActivity : ComponentActivity() {
    private var vm: DebugViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val profile = DeviceProfile.current(this)
        val tokens = AndroidTokenStore.create(this)
        val serverList = ServerList(FileServerListStorage(File(filesDir, "servers.json").path), tokens) // not-ui
        val players = AndroidPlayback.factory(this)
        val model = DebugViewModel(
            serverList = serverList,
            tokens = tokens,
            sessions = SessionManager(serverList, tokens),
            playback = DebugPlayback(players = players, prefs = FileKeyValueStore(File(filesDir, "prefs").path)), // not-ui
            scope = MainScope(),
            deviceName = profile.name,
            choices = profile.signInChoices,
        )
        vm = model
        val launcher = CustomTabsLoginLauncher(this)
        setContent {
            TogetherTunesTheme {
                val state by model.state.collectAsState()
                BackHandler(enabled = state !is DebugScreen.Servers && state !is DebugScreen.Loading) { model.back() }
                MediaSession(model, state)
                DebugScreen(model, remember { launcher }, video = { m -> PlayerVideo(players, m) })
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm?.onForeground()
    }

    override fun onDestroy() {
        if (isFinishing) AndroidPlayback.setControls(this, null)
        super.onDestroy()
    }

    /** The media notification and its buttons follow the room (play/pause/next where allowed). */
    @androidx.compose.runtime.Composable
    private fun MediaSession(model: DebugViewModel, state: DebugScreen) {
        val listening = state as? DebugScreen.Listening
        LaunchedEffect(listening?.title, listening?.roomName) {
            AndroidPlayback.setNowPlaying(this@MainActivity, NowPlaying(title = listening?.title ?: listening?.roomName.orEmpty(), artist = listening?.roomName))
        }
        LaunchedEffect(listening?.canControl, listening?.playing) {
            AndroidPlayback.setControls(
                this@MainActivity,
                if (listening == null) {
                    null
                } else {
                    object : PlaybackControls {
                        override val canPlayPause = listening.canControl
                        override val canNext = listening.canControl
                        override fun play() = model.play()
                        override fun pause() = model.pause()
                        override fun next() = model.next()
                    }
                },
            )
        }
    }
}
