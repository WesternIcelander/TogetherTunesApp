package io.siggi.togethertunes.android.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.TimeRange

/**
 * The shared [PlatformPlayer] on one Media3 [ExoPlayer], for the shared sync engine.
 *
 * - **Exact seeks**: [SeekParameters.EXACT] (never to the nearest keyframe). ExoPlayer has no scheduled start,
 *   so [scheduledStart] is false and the engine seeks with its learnt lead and plays.
 * - **Rate** through [PlaybackParameters] with pitch 1 (Sonic's time stretch keeps the pitch).
 * - **Output latency**: ExoPlayer's position is the audio clock of its `AudioTrack`, taken from the track's
 *   `AudioTimestamp` (the frame being presented at the output; before the first timestamp, the playback head
 *   minus the track's latency), so it already is what is heard and [outputLatencyMs] is 0: adding a latency
 *   here would count it twice. Route changes (Bluetooth headphones) still send
 *   [PlayerEvent.OutputLatencyChanged], so the engine looks again once the new route's timestamps arrive.
 * - **HTTP** through OkHttp with the source's headers (the bearer header), see [ExoMediaSources].
 * - **Interruptions** (audio focus; becoming noisy is only reported) are handled for all players by
 *   [ExoPlatformPlayerFactory] ([AudioInterruptions]): they pause the player ([PlayerEvent.PausedChanged]),
 *   and [play] does nothing while one lasts.
 *
 * The [PlatformPlayer] contract: main thread only; nothing blocks; events and callbacks are posted, never
 * delivered from inside the call that caused them. Errors and logs carry no URL.
 */
@OptIn(UnstableApi::class)
class ExoPlatformPlayer internal constructor(
    context: Context,
    private val sources: ExoMediaSources,
    private val handler: Handler,
    private val host: Host,
) : PlatformPlayer {
    /** What the factory gives a player: the shared interruptions, and a place to say that something changed. */
    internal interface Host {
        /** False while interrupted: the player must not play. Else the audio focus is held. */
        fun beforePlay(): Boolean

        /** Playing, gain, the loaded source or the ready state changed (for the video view and the media session). */
        fun changed(player: ExoPlatformPlayer)
    }

    /** The ExoPlayer, for the video surface ([PlayerVideo]) and the media session. */
    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
        .setLooper(handler.looper)
        .setSeekParameters(SeekParameters.EXACT)
        // Focus and "becoming noisy" are handled for all players together (AudioInterruptions).
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
            false,
        )
        .setHandleAudioBecomingNoisy(false)
        // Streams keep the CPU and Wi-Fi awake while playing (background playback).
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    override var listener: PlayerListener? = null

    override var source: MediaSource? = null
        private set
    override var readyState: ReadyState = ReadyState.NONE
        private set
    override var ended = false
        private set
    override var error: PlayerError? = null
        private set
    override val outputLatencyMs: Double = 0.0
    override val maxGain: Double = 1.0
    override val scheduledStart: Boolean = false

    /** Asked to play and not paused since (by a call, the end, an error or an interruption). */
    private var wantsPlay = false

    /** Counts seeks, loads and unloads: a completion of an older one is reported `false` (or ignored). */
    private var generation = 0
    private var seekCallback: ((Boolean) -> Unit)? = null
    private var prerollCallbacks = mutableListOf<(Boolean) -> Unit>()

    override var seeking = false
        private set

    /** Released: unusable, and no longer one of the factory's players. */
    var released = false
        private set

    private var rateValue = 1.0
    private var gainValue = 1.0
    private var mutedValue = false

    init {
        exoPlayer.playWhenReady = false
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) = stateChanged(playbackState)

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Our own calls are USER_REQUEST; anything else is the player stopping by itself.
                if (!playWhenReady && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) setWantsPlay(false)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) = host.changed(this@ExoPlatformPlayer)

            override fun onPlayerError(e: PlaybackException) {
                fail(ExoMediaSources.playerError(e, source is MediaSource.File))
            }
        })
    }

    // ---- Loading ------------------------------------------------------------------------------

    override fun load(source: MediaSource, startMs: Double) {
        if (released) return
        cancelPending()
        this.source = source
        ended = false
        error = null
        setWantsPlay(false)
        exoPlayer.playWhenReady = false
        exoPlayer.setMediaSource(sources.create(source), maxOf(0.0, startMs.finiteOr(0.0)).toLong())
        exoPlayer.prepare()
        updateReadyState()
        host.changed(this)
    }

    override fun unload() {
        if (released) return
        cancelPending()
        exoPlayer.playWhenReady = false
        exoPlayer.stop() // stops every download
        exoPlayer.clearMediaItems()
        source = null
        ended = false
        error = null
        setWantsPlay(false)
        updateReadyState()
        host.changed(this)
    }

    override fun preroll(onComplete: (Boolean) -> Unit) {
        if (released || source == null || error != null) {
            post { onComplete(false) }
            return
        }
        // ExoPlayer buffers while paused: prerolled once it's ready at the current position.
        if (readyState == ReadyState.READY && !seeking) post { onComplete(true) } else prerollCallbacks += onComplete
    }

    // ---- Transport ----------------------------------------------------------------------------

    override fun seek(positionMs: Double, onComplete: ((Boolean) -> Unit)?) {
        if (released) return
        cancelPending()
        if (source == null || error != null) {
            onComplete?.let { cb -> post { cb(false) } }
            return
        }
        ended = false
        val ms = clamp(positionMs)
        if (!durationKnown) {
            // Before the metadata: only where playback will start.
            exoPlayer.seekTo(ms.toLong())
            onComplete?.let { cb -> post { cb(true) } }
            return
        }
        generation++
        seeking = true
        seekCallback = onComplete
        exoPlayer.seekTo(ms.toLong())
        // The state is masked to BUFFERING by the seek; it lands at READY (or ENDED) in stateChanged.
        if (exoPlayer.playbackState != Player.STATE_BUFFERING) {
            val gen = generation
            post { if (gen == generation && seeking) landed() }
        }
        updateReadyState()
    }

    override fun play() {
        if (released || source == null || error != null) return
        if (!host.beforePlay()) return
        ended = false
        if (exoPlayer.playbackState == Player.STATE_ENDED) exoPlayer.seekTo(exoPlayer.currentPosition)
        setWantsPlay(true)
        exoPlayer.playWhenReady = true
    }

    override fun pause() {
        if (released) return
        exoPlayer.playWhenReady = false
        setWantsPlay(false)
    }

    override val paused: Boolean get() = !wantsPlay

    override var rate: Double
        get() = rateValue
        set(value) {
            if (!value.isFinite() || value <= 0 || value == rateValue) return
            rateValue = value
            exoPlayer.playbackParameters = PlaybackParameters(value.toFloat(), 1f)
        }

    // ---- Volume -------------------------------------------------------------------------------

    override var gain: Double
        get() = gainValue
        set(value) {
            val g = if (value.isFinite()) value.coerceIn(0.0, maxGain) else 1.0
            if (g == gainValue) return
            gainValue = g
            applyVolume()
            host.changed(this)
        }

    override var muted: Boolean
        get() = mutedValue
        set(value) {
            if (value == mutedValue) return
            mutedValue = value
            applyVolume()
        }

    // ---- State --------------------------------------------------------------------------------

    override val positionMs: Double
        get() = if (source == null) 0.0 else maxOf(0L, exoPlayer.currentPosition).toDouble()

    override val durationMs: Double
        get() = if (source != null && durationKnown) exoPlayer.duration.toDouble() else Double.NaN

    override val buffered: List<TimeRange>
        get() {
            if (source == null || error != null || !durationKnown) return emptyList()
            // ExoPlayer keeps one range: from the position to what's loaded ahead of it.
            val from = exoPlayer.currentPosition.toDouble()
            val to = exoPlayer.contentBufferedPosition.toDouble()
            return if (to > from) listOf(TimeRange(from, to)) else emptyList()
        }

    override fun release() {
        if (released) return
        unload()
        released = true
        listener = null
        exoPlayer.release()
        host.changed(this)
    }

    // ---- Called by the factory ----------------------------------------------------------------

    /** Playing (asked to and not interrupted), for the factory's choice of what to show. */
    val wantsToPlay: Boolean get() = wantsPlay

    /** An interruption began: paused, like a stop by the system. */
    internal fun interrupt() {
        if (released || !wantsPlay) return
        exoPlayer.playWhenReady = false
        setWantsPlay(false)
    }

    /** Another output route: the engine should look again. */
    internal fun routeChanged() {
        if (!released) emit(PlayerEvent.OutputLatencyChanged(outputLatencyMs))
    }

    // ---- Internals ----------------------------------------------------------------------------

    private val durationKnown: Boolean
        get() = exoPlayer.duration != C.TIME_UNSET && !exoPlayer.currentTimeline.isEmpty

    private fun stateChanged(state: Int) {
        if (released) return
        when (state) {
            Player.STATE_READY -> if (seeking) landed()
            Player.STATE_ENDED -> {
                if (seeking) landed()
                if (!ended && source != null && error == null) {
                    ended = true
                    exoPlayer.playWhenReady = false
                    setWantsPlay(false)
                    emit(PlayerEvent.Ended)
                }
            }
        }
        updateReadyState()
        host.changed(this)
    }

    /** The running seek landed. */
    private fun landed() {
        seeking = false
        val cb = seekCallback
        seekCallback = null
        cb?.let { post { it(true) } }
        updateReadyState()
    }

    private fun updateReadyState() {
        val state = when {
            source == null || error != null -> ReadyState.NONE
            else -> when (exoPlayer.playbackState) {
                Player.STATE_READY, Player.STATE_ENDED -> if (seeking) ReadyState.METADATA else ReadyState.READY
                Player.STATE_BUFFERING -> if (durationKnown) ReadyState.METADATA else ReadyState.NONE
                else -> ReadyState.NONE
            }
        }
        if (state == readyState) return
        readyState = state
        emit(PlayerEvent.ReadyStateChanged(state))
        if (state == ReadyState.READY && !seeking) resolvePrerolls(true)
    }

    private fun fail(e: PlayerError) {
        if (released || error != null) return
        cancelPending()
        exoPlayer.playWhenReady = false
        setWantsPlay(false)
        error = e
        updateReadyState()
        emit(PlayerEvent.Error(e))
        host.changed(this)
    }

    private fun setWantsPlay(on: Boolean) {
        if (on == wantsPlay) return
        wantsPlay = on
        emit(PlayerEvent.PausedChanged(!on))
        host.changed(this)
    }

    private fun applyVolume() {
        exoPlayer.volume = if (mutedValue) 0f else gainValue.toFloat()
    }

    /** Ends a running seek (`false`) and the prerolls before something replaces them. */
    private fun cancelPending() {
        generation++
        if (seeking || seekCallback != null) {
            seeking = false
            seekCallback?.let { cb -> post { cb(false) } }
            seekCallback = null
        }
        resolvePrerolls(false)
    }

    private fun resolvePrerolls(result: Boolean) {
        if (prerollCallbacks.isEmpty()) return
        val cbs = prerollCallbacks
        prerollCallbacks = mutableListOf()
        for (cb in cbs) post { cb(result) }
    }

    private fun clamp(ms: Double): Double {
        var v = maxOf(0.0, ms.finiteOr(0.0))
        val d = durationMs
        if (d.isFinite() && d > 0) v = minOf(v, d)
        return v
    }

    private fun emit(event: PlayerEvent) {
        post { if (!released) listener?.onEvent(this, event) }
    }

    private fun post(action: () -> Unit) {
        handler.post(action)
    }
}

private fun Double.finiteOr(fallback: Double): Double = if (isFinite()) this else fallback
