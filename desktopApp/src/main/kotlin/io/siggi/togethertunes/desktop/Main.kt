package io.siggi.togethertunes.desktop

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.siggi.togethertunes.desktop.mpv.LibMpvLocator
import io.siggi.togethertunes.desktop.player.MpvPlatformPlayerFactory
import io.siggi.togethertunes.desktop.player.PlayerVideo
import io.siggi.togethertunes.shared.auth.DesktopTokenStore
import io.siggi.togethertunes.shared.auth.LoopbackLoginLauncher
import io.siggi.togethertunes.shared.prefs.FileKeyValueStore
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.viewmodel.DebugPlayback
import io.siggi.togethertunes.shared.viewmodel.DebugViewModel
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.debug.DebugScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import java.io.File
import java.net.InetAddress
import java.util.Locale
import kotlin.system.exitProcess

fun main() {
    val loaded = try {
        LibMpvLocator.load()
    } catch (e: UnsatisfiedLinkError) {
        System.err.println(e.message)
        exitProcess(3)
    }
    val dataDir = dataDir()
    val opened = runBlocking { DesktopTokenStore.open(dataDir.path) }
    // The fallback is noted to the user by the real settings screen (A8); the debug screen only logs it.
    opened.systemStoreProblem?.let { System.err.println("Token store: encrypted file ($it)") } // not-ui
    val tokens = opened.store
    val serverList = ServerList(FileServerListStorage(File(dataDir, "servers.json").path), tokens) // not-ui
    val players = MpvPlatformPlayerFactory(loaded.lib)
    val vm = DebugViewModel(
        serverList = serverList,
        tokens = tokens,
        sessions = SessionManager(serverList, tokens),
        playback = DebugPlayback(
            players = players,
            dispatcher = players.dispatcher,
            maxGain = 1000.0,
            prefs = FileKeyValueStore(File(dataDir, "prefs").path), // not-ui
        ),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Swing),
        deviceName = deviceName(),
    )
    debugApp(vm, players)
}

/** The A3 debug screen as the window's content (A4's frame replaces it and keeps it in a debug menu). */
private fun debugApp(vm: DebugViewModel, players: MpvPlatformPlayerFactory) = application {
    Window(
        onCloseRequest = {
            vm.close()
            players.execute { players.release() }
            exitApplication()
        },
        title = "TogetherTunes",
        state = rememberWindowState(width = 1000.dp, height = 760.dp),
    ) {
        TogetherTunesTheme {
            DebugScreen(vm, LoopbackLoginLauncher(), video = { m -> PlayerVideo(players, m) })
        }
    }
}

/**
 * The app's data folder: `-Dtogethertunes.dataDir` or `TOGETHERTUNES_APP_DATA` when set, else Application
 * Support on macOS, `%APPDATA%` on Windows, `$XDG_DATA_HOME` (`~/.local/share`) elsewhere.
 */
internal fun dataDir(): File {
    val explicit = System.getProperty("togethertunes.dataDir") ?: System.getenv("TOGETHERTUNES_APP_DATA") // not-ui
    if (!explicit.isNullOrEmpty()) return File(explicit)
    val home = System.getProperty("user.home") // not-ui
    val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT) // not-ui
    return when {
        os.startsWith("mac") -> File(home, "Library/Application Support/TogetherTunes") // not-ui
        os.startsWith("windows") -> File(System.getenv("APPDATA") ?: home, "TogetherTunes") // not-ui
        else -> File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotEmpty() } ?: "$home/.local/share", "togethertunes") // not-ui
    }
}

/** The name the server lists the sign-in under (Settings → Sessions): the computer's name. */
private fun deviceName(): String? = try {
    InetAddress.getLocalHost().hostName.removeSuffix(".local").takeIf { it.isNotEmpty() }
} catch (_: Exception) {
    null
}
