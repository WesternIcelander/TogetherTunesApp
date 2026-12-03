package io.siggi.togethertunes.desktop.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.siggi.togethertunes.desktop.mpv.LibMpv
import io.siggi.togethertunes.desktop.mpv.LibMpvLocator
import io.siggi.togethertunes.desktop.mpv.MpvVideo
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerCandidate
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.pickMain
import io.siggi.togethertunes.shared.player.pickVideo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Makes [MpvPlatformPlayer]s for the sync engine (the playing one, a switch's other source, the preload: two or three
 * at a time, each its own mpv instance, crossfading through their `volume`), and keeps what they share:
 *
 * - the player thread ([dispatcher]): every player made here, and whatever drives them (the listen controller, the
 *   sync engine), runs on it; mpv's events are handed to it;
 * - [videoPlayer], the player whose picture to show ([PlayerVideo]): the loaded video playing loudest, so during a
 *   crossfade the picture moves to the incoming player once it's the louder (as on Apple and Android);
 * - [mainPlayer], the one that is heard (for the system media controls, A9).
 *
 * @param lib libmpv, found by [LibMpvLocator] (Homebrew on the macOS dev machine, bundled on Windows and Linux).
 */
class MpvPlatformPlayerFactory(
    private val lib: LibMpv = LibMpvLocator.load().lib,
    private val options: MpvPlayerOptions = MpvPlayerOptions(),
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tt-player").apply { isDaemon = true }
    },
) : PlatformPlayerFactory {
    /** The players' thread as a coroutine dispatcher, for the listen controller's scope. */
    val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()

    private val players = mutableListOf<MpvPlatformPlayer>()
    private var released = false

    private val _videoPlayer = MutableStateFlow<MpvPlatformPlayer?>(null)

    /** The player whose picture is shown, or null (nothing with video is loaded). */
    val videoPlayer: StateFlow<MpvPlatformPlayer?> = _videoPlayer.asStateFlow()

    private val _mainPlayer = MutableStateFlow<MpvPlatformPlayer?>(null)

    /** The player that is heard (the loudest playing one, else the loudest loaded one), or null. */
    val mainPlayer: StateFlow<MpvPlatformPlayer?> = _mainPlayer.asStateFlow()

    /** Called on the player thread whenever one of the players changes (playing, gain, source, ready state). */
    var onChange: (() -> Unit)? = null

    private val host = object : MpvPlatformPlayer.Host {
        override fun changed(player: MpvPlatformPlayer) = update()

        override var unpauseLeadMs = options.initialUnpauseLeadMs
    }

    /** Player thread only. */
    override fun create(): PlatformPlayer {
        check(!released) { "released" } // not-ui
        val p = try {
            MpvPlatformPlayer(lib, executor, host, options)
        } catch (e: Exception) {
            // mpv didn't start: a player whose loads fail, so it shows as a player error (never an uncaught one).
            System.err.println("Player: mpv didn't start: ${e.message}") // not-ui (log)
            return FailedPlatformPlayer(PlayerError(PlayerError.Kind.OTHER, message = "mpv: ${e.message}"), executor) // not-ui
        }
        p.mediaTitle = mediaTitleValue
        players += p
        return p
    }

    private var mediaTitleValue: String? = null

    /**
     * The shown entry's title (the system media controls' metadata), given to every player as the name of its audio
     * stream in the OS's mixer, so it's named after the song rather than the file. Any thread.
     */
    fun setMediaTitle(title: String?) = execute {
        if (released || title == mediaTitleValue) return@execute
        mediaTitleValue = title
        players.forEach { it.mediaTitle = title }
    }

    /** Runs [action] on the player thread. */
    fun execute(action: () -> Unit) = executor.execute(action)

    /** Releases every player made here (player thread) and then stops the thread. */
    fun release() {
        if (released) return
        players.toList().forEach { it.release() }
        released = true
        update()
        executor.shutdown()
    }

    private fun update() {
        players.removeAll { it.released }
        val candidates = players.map {
            PlayerCandidate(
                loaded = it.source != null && it.error == null,
                hasVideo = it.source?.hasVideo == true,
                playing = it.wantsToPlay,
                gain = it.gain,
            )
        }
        val video = pickVideo(candidates)?.let { players[it] }
        val main = pickMain(candidates)?.let { players[it] }
        if (_videoPlayer.value !== video) _videoPlayer.value = video
        if (_mainPlayer.value !== main) _mainPlayer.value = main
        onChange?.invoke()
    }
}

/** The picture of [factory]'s [MpvPlatformPlayerFactory.videoPlayer], fitted with black bars; black when there's none. */
@Composable
fun PlayerVideo(factory: MpvPlatformPlayerFactory, modifier: Modifier = Modifier) {
    val player by factory.videoPlayer.collectAsState()
    val p = player
    if (p == null) {
        Box(modifier.background(Color.Black))
    } else {
        MpvVideo(p.frames, modifier)
    }
}
