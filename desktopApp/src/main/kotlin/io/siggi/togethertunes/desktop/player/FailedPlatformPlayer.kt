package io.siggi.togethertunes.desktop.player

import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.TimeRange
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * What [MpvPlatformPlayerFactory.create] gives when mpv itself can't start (`mpv_create` or `mpv_initialize` failed,
 * e.g. a locale or library problem): a player whose every [load] fails with [failure], so the sync engine and the UI
 * see a player error like any other ([PlayerEvent.Error], `paused`), instead of the player thread dying with an
 * uncaught exception while the app shows "Playing".
 */
internal class FailedPlatformPlayer(
    private val failure: PlayerError,
    private val thread: Executor,
) : PlatformPlayer {
    override var listener: PlayerListener? = null
    override var source: MediaSource? = null
        private set
    override var error: PlayerError? = null
        private set
    private var released = false
    private var generation = 0

    override fun load(source: MediaSource, startMs: Double) {
        if (released) return
        this.source = source
        error = null
        val gen = ++generation
        // Events come later on the player's thread, never from inside the call.
        post {
            if (released || gen != generation || this.source == null) return@post
            error = failure
            listener?.onEvent(this, PlayerEvent.Error(failure))
        }
    }

    override fun unload() {
        generation++
        source = null
        error = null
    }

    override fun preroll(onComplete: (Boolean) -> Unit) = post { onComplete(false) }

    override fun seek(positionMs: Double, onComplete: ((Boolean) -> Unit)?) {
        onComplete?.let { post { it(false) } }
    }

    override fun play() {}

    override fun pause() {}

    override val paused: Boolean get() = true
    override var rate: Double = 1.0
    override var gain: Double = 1.0
    override val maxGain: Double = 1.0
    override var muted: Boolean = false
    override val positionMs: Double get() = 0.0
    override val durationMs: Double get() = Double.NaN
    override val readyState: ReadyState get() = ReadyState.NONE
    override val seeking: Boolean get() = false
    override val ended: Boolean get() = false
    override val buffered: List<TimeRange> get() = emptyList()
    override val outputLatencyMs: Double get() = 0.0

    override fun release() {
        released = true
        listener = null
        unload()
    }

    private fun post(action: () -> Unit) {
        try {
            thread.execute(action)
        } catch (_: RejectedExecutionException) {
            // The factory is shutting down.
        }
    }
}
