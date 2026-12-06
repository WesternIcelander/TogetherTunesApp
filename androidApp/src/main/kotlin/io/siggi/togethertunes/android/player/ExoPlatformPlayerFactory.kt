package io.siggi.togethertunes.android.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerCandidate
import io.siggi.togethertunes.shared.player.pickMain
import io.siggi.togethertunes.shared.player.pickVideo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Makes [ExoPlatformPlayer]s for the sync engine (the playing one, a switch's other source, the preload: two
 * or three at a time, crossfading through their gain), and keeps what they share:
 *
 * - the OkHttp client ([ExoMediaSources]) and the audio interruptions ([AudioInterruptions]: focus, becoming
 *   noisy, route changes) for all of them;
 * - [videoPlayer], the player whose picture to show ([PlayerVideo]): the loaded video playing loudest, so
 *   during a crossfade the picture moves to the incoming player once it's the louder (as on Apple);
 * - [mainPlayer], the player the media session ([PlaybackService]) reports: the one playing loudest, video or not.
 *
 * Main thread only (the players' looper).
 */
class ExoPlatformPlayerFactory(
    context: Context,
    private val sources: ExoMediaSources = ExoMediaSources(),
) : PlatformPlayerFactory {
    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val players = mutableListOf<ExoPlatformPlayer>()
    private var released = false

    private val _videoPlayer = MutableStateFlow<Player?>(null)

    /** The ExoPlayer whose picture is shown, or null (nothing with video plays). */
    val videoPlayer: StateFlow<Player?> = _videoPlayer.asStateFlow()

    private val _mainPlayer = MutableStateFlow<ExoPlatformPlayer?>(null)

    /** The player that is heard (the loudest playing one, else the loudest loaded one), or null. */
    val mainPlayer: StateFlow<ExoPlatformPlayer?> = _mainPlayer.asStateFlow()

    /** Called on the main thread whenever one of the players changes (playing, gain, source, ready state). */
    var onChange: (() -> Unit)? = null

    /** Called when a player is about to play for the first time since none did (e.g. to start the media session service). */
    var onPlaybackStarting: (() -> Unit)? = null

    /**
     * Told when the sound's output changed in a way the shared frame decides about (becoming noisy: the headphones
     * went away; `AppViewModel.audioRouteChanged`). Main thread.
     */
    var onOutputChange: ((io.siggi.togethertunes.shared.viewmodel.AudioRouteChange) -> Unit)? = null

    private val interruptions = AudioInterruptions(
        context, handler,
        onInterrupt = { players.toList().forEach { it.interrupt() } },
        onRouteChange = { players.toList().forEach { it.routeChanged() } },
        onOutputChange = { change -> onOutputChange?.invoke(change) },
    )

    /** Pauses every player made here, as the system would (the item page's preview when the headphones go away). */
    fun pauseAll() = players.toList().forEach { it.interrupt() }

    /** Test hook (instrumented tests): as if the system had sent the broadcast [action]. */
    @androidx.annotation.VisibleForTesting
    fun simulateBroadcast(action: String) = interruptions.received(action)

    private val host = object : ExoPlatformPlayer.Host {
        override fun beforePlay(): Boolean {
            if (released) return false
            if (players.none { it.wantsToPlay }) onPlaybackStarting?.invoke()
            return interruptions.beforePlay()
        }

        override fun changed(player: ExoPlatformPlayer) = update()
    }

    /** True while an interruption lasts (a lost audio focus): no player plays. */
    val interrupted: Boolean get() = interruptions.interrupted

    override fun create(): PlatformPlayer {
        check(!released) { "released" } // not-ui
        val p = ExoPlatformPlayer(context, sources, handler, host)
        players += p
        return p
    }

    /** The user asks to play: a lasting interruption (another app took the focus) is over. */
    fun resumeAfterInterruption() {
        if (!interruptions.interrupted) return
        interruptions.resume()
        players.toList().forEach { it.routeChanged() } // the sync engine looks again and starts them
    }

    /** Releases every player made here and the shared parts. */
    fun release() {
        if (released) return
        players.toList().forEach { it.release() }
        released = true
        interruptions.release()
        update()
    }

    private fun update() {
        players.removeAll { it.released }
        if (players.none { it.wantsToPlay }) interruptions.nonePlaying()
        val candidates = players.map {
            PlayerCandidate(
                loaded = it.source != null && it.error == null,
                hasVideo = it.source?.hasVideo == true,
                playing = it.wantsToPlay,
                gain = it.gain,
            )
        }
        val video = pickVideo(candidates)?.let { players[it].exoPlayer }
        val main = pickMain(candidates)?.let { players[it] }
        if (_videoPlayer.value !== video) _videoPlayer.value = video
        if (_mainPlayer.value !== main) _mainPlayer.value = main
        onChange?.invoke()
    }
}
