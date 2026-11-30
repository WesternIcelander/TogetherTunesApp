package io.siggi.togethertunes.shared.player

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/**
 * The item page's own player (the web's `<video>` / `<audio>` on the item page, ui.md "Item page"): plays the item's
 * current version for the trim preview, outside the room's sync. Used from the main thread; [positionMs],
 * [durationMs] and [playing] are what the player last reported ([refresh] asks again).
 */
interface PreviewPlayer {
    /** Loads [source] (paused, at the start). */
    fun load(source: MediaSource)

    fun play()

    fun pause()

    /** Moves to [positionMs] in the file. */
    fun seek(positionMs: Double)

    /** The linear gain (the listener's volume; 0 when muted). */
    fun setGain(gain: Double)

    /** Asks the player for its position and state again (the page's tick). */
    fun refresh()

    val positionMs: Double
    val durationMs: Double
    val playing: Boolean

    /** Why the source can't be played, or null. */
    val error: PlayerError?

    fun release()
}

/**
 * A [PreviewPlayer] on a [PlatformPlayer] from [factory], driven on [dispatcher] (the players' thread: mpv's on the
 * desktop; null: called directly, the main thread on Android and Apple). The picture shows through the factory's
 * video view while it is the loudest playing video (the room is ducked meanwhile).
 */
class PlatformPreviewPlayer(
    private val factory: PlatformPlayerFactory,
    dispatcher: CoroutineDispatcher? = null,
) : PreviewPlayer {
    private val scope: CoroutineScope? = dispatcher?.let { CoroutineScope(SupervisorJob() + it) }
    private var player: PlatformPlayer? = null
    private var released = false

    @Volatile private var position = 0.0

    @Volatile private var duration = Double.NaN

    @Volatile private var isPlaying = false

    @Volatile private var lastError: PlayerError? = null

    override val positionMs: Double get() = position
    override val durationMs: Double get() = duration
    override val playing: Boolean get() = isPlaying
    override val error: PlayerError? get() = lastError

    private fun onPlayer(block: (PlatformPlayer) -> Unit) {
        val run = {
            if (!released) {
                val p = player ?: factory.create().also { made ->
                    made.listener = PlayerListener { pl, event ->
                        if (event is PlayerEvent.Error) lastError = event.error
                        snapshot(pl)
                    }
                    player = made
                }
                block(p)
                snapshot(p)
            }
        }
        if (scope != null) scope.launch { run() } else run()
    }

    private fun snapshot(p: PlatformPlayer) {
        position = p.positionMs
        duration = p.durationMs
        isPlaying = !p.paused
        lastError = p.error
    }

    override fun load(source: MediaSource) {
        position = 0.0
        duration = Double.NaN
        isPlaying = false
        lastError = null
        onPlayer { it.load(source, 0.0) }
    }

    override fun play() {
        isPlaying = true
        onPlayer { it.play() }
    }

    override fun pause() {
        isPlaying = false
        onPlayer { it.pause() }
    }

    override fun seek(positionMs: Double) {
        position = positionMs
        onPlayer { it.seek(positionMs) }
    }

    override fun setGain(gain: Double) = onPlayer { it.gain = gain.coerceAtLeast(0.0) }

    override fun refresh() {
        val run = { if (!released) player?.let(::snapshot) }
        if (scope != null) scope.launch { run() } else run()
    }

    override fun release() {
        val run = {
            released = true
            player?.release()
            player = null
        }
        if (scope != null) {
            scope.launch { run() }.invokeOnCompletion { scope.cancel() }
        } else {
            run()
        }
        isPlaying = false
    }
}
