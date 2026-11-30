package io.siggi.togethertunes.android.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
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

    private val interruptions = AudioInterruptions(
        context, handler,
        onInterrupt = { players.toList().forEach { it.interrupt() } },
        onRouteChange = { players.toList().forEach { it.routeChanged() } },
    )

    private val host = object : ExoPlatformPlayer.Host {
        override fun beforePlay(): Boolean {
            if (released) return false
            if (players.none { it.wantsToPlay }) onPlaybackStarting?.invoke()
            return interruptions.beforePlay()
        }

        override fun changed(player: ExoPlatformPlayer) = update()
    }

    /** True while an interruption lasts (a lost audio focus, headphones unplugged): no player plays. */
    val interrupted: Boolean get() = interruptions.interrupted

    override fun create(): PlatformPlayer {
        check(!released) { "released" } // not-ui
        val p = ExoPlatformPlayer(context, sources, handler, host)
        players += p
        return p
    }

    /** The user asks to play: a lasting interruption (another app took the focus, headphones unplugged) is over. */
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

/** What [pickVideo] and [pickMain] know about a player. */
data class PlayerCandidate(val loaded: Boolean, val hasVideo: Boolean, val playing: Boolean, val gain: Double)

/**
 * Which player's picture to show: the loaded video player that is playing loudest (a paused one counts below
 * every playing one, so a paused room still shows its picture), or null. Ties go to the first (the older).
 */
fun pickVideo(players: List<PlayerCandidate>): Int? = loudest(players) { it.loaded && it.hasVideo }

/** Which player is heard: the loaded player playing loudest (paused ones below), video or not, or null. */
fun pickMain(players: List<PlayerCandidate>): Int? = loudest(players) { it.loaded }

private inline fun loudest(players: List<PlayerCandidate>, eligible: (PlayerCandidate) -> Boolean): Int? {
    var best: Int? = null
    var bestScore = Double.NEGATIVE_INFINITY
    players.forEachIndexed { i, p ->
        if (!eligible(p)) return@forEachIndexed
        val score = if (p.playing) p.gain else -1.0
        if (score > bestScore) {
            best = i
            bestScore = score
        }
    }
    return best
}
