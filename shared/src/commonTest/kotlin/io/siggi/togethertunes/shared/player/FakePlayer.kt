package io.siggi.togethertunes.shared.player

import io.siggi.togethertunes.shared.time.Cancellable
import io.siggi.togethertunes.shared.time.Scheduler
import io.siggi.togethertunes.shared.time.VirtualClock

/**
 * How a [FakePlayer] behaves. The first four are the web trace recorder's fake media element
 * (tools/webtraces/modules/listenplayer.mjs, same defaults), so a sync engine test can replay the
 * `listenplayer` trace on it; the rest model what the sync spike measured on the native players.
 */
data class FakePlayerModel(
    /** From [PlatformPlayer.load] until the metadata are known and it's [ReadyState.READY]. */
    val loadMs: Double = 100.0,
    /** How long a seek runs ([Double.POSITIVE_INFINITY]: it never finishes, a stuck seek). */
    val seekMs: Double = 40.0,
    /** After a seek lands, the position stands still this long more (the player starts late). */
    val freezeMs: Double = 0.0,
    /** The player's clock runs this many parts per million fast (negative: slow). */
    val skewPpm: Double = 0.0,
    /** A [PlatformPlayer.play] that wasn't [PlatformPlayer.preroll]ed starts advancing this much later. */
    val startLatencyMs: Double = 0.0,
    /** Every rate change while playing loses this much position (AVPlayer: ~30 ms). */
    val rateChangeLossMs: Double = 0.0,
    /** The initial [PlatformPlayer.outputLatencyMs]. */
    val outputLatencyMs: Double = 0.0,
    /** [PlatformPlayer.maxGain]. */
    val maxGain: Double = 1.0,
    /** Added to the reported [PlatformPlayer.positionMs] (not to the real one), given the clock's now: a noisy position. */
    val positionNoise: ((nowMs: Double) -> Double)? = null,
    /** [PlatformPlayer.scheduledStart]: [PlatformPlayer.startAt] starts exactly (AVPlayer), not a seek and play. */
    val scheduledStart: Boolean = false,
)

/** The files the fake players know: durations and scripted load failures, by URL or path. */
class FakeMediaLibrary(var defaultDurationMs: Double = 60_000.0) {
    val durations: MutableMap<String, Double> = mutableMapOf()
    val failures: MutableMap<String, PlayerError> = mutableMapOf()

    fun durationOf(source: MediaSource): Double = durations[source.key] ?: defaultDurationMs
}

/** The URL or path of a source, as the fake's library and ops name it. */
val MediaSource.key: String
    get() = when (this) {
        is MediaSource.Url -> url
        is MediaSource.File -> path
        is MediaSource.Cached -> "cache:" + ref.key
    }

/** What a test did to a [FakePlayer] (rate, gain and muted only when they changed), in order. */
sealed class FakePlayerOp {
    data class Load(val source: String, val startMs: Double) : FakePlayerOp()
    data object Unload : FakePlayerOp()
    data object Preroll : FakePlayerOp()
    data class Seek(val toMs: Double) : FakePlayerOp()
    data class StartAt(val toMs: Double, val inMs: Double) : FakePlayerOp()
    data object Play : FakePlayerOp()
    data object Pause : FakePlayerOp()
    data class Rate(val rate: Double) : FakePlayerOp()
    data class Gain(val gain: Double) : FakePlayerOp()
    data class Muted(val muted: Boolean) : FakePlayerOp()
    data object Release : FakePlayerOp()
}

/**
 * A [PlatformPlayer] on a controllable clock, for the sync engine's and the listen controller's tests.
 *
 * Its position is computed from [now] whenever it's read, so it's exact at any virtual time; loads,
 * seeks, the end, events and callbacks are timers on [scheduler] (events at 0 ms, like the recorder's
 * element events, and never from inside the call). Usually both are one [VirtualClock]
 * ([FakePlayerFactory]). Besides the interface, a test can read the real position ([truePositionMs],
 * [heardPositionMs]), the [ops] done to it, and drive it: [setBuffering], [fail], [outputLatencyMs],
 * [bufferedRanges], [model].
 */
class FakePlayer(
    val name: String,
    private val now: () -> Double,
    private val scheduler: Scheduler,
    var model: FakePlayerModel = FakePlayerModel(),
    private val library: FakeMediaLibrary = FakeMediaLibrary(),
    private val opLog: MutableList<Pair<String, FakePlayerOp>>? = null,
) : PlatformPlayer {
    override var listener: PlayerListener? = null

    /** Everything done to this player, in order. */
    val ops: MutableList<FakePlayerOp> = mutableListOf()

    var released: Boolean = false
        private set

    override var source: MediaSource? = null
        private set
    override var readyState: ReadyState = ReadyState.NONE
        private set
    override var durationMs: Double = Double.NaN
        private set
    override var paused: Boolean = true
        private set
    override var seeking: Boolean = false
        private set
    override var ended: Boolean = false
        private set
    override var error: PlayerError? = null
        private set
    override val maxGain: Double get() = model.maxGain
    override val scheduledStart: Boolean get() = model.scheduledStart

    /** True when the last preroll completed and nothing has moved the player since. */
    var prerolled: Boolean = false
        private set

    /** While true (and loaded) the player is [ReadyState.METADATA]: buffering, not advancing. */
    var buffering: Boolean = false
        private set

    /** Replaces the default [buffered] (the whole file once loaded); null: the default. */
    var bufferedRanges: List<TimeRange>? = null

    // The position is `pos` at time `posAt`, advancing from max(posAt, frozenUntil) while [advancing].
    private var pos = 0.0
    private var posAt = 0.0
    private var frozenUntil = Double.NEGATIVE_INFINITY

    private var loadTimer: Cancellable? = null
    private var seekTimer: Cancellable? = null
    private var endTimer: Cancellable? = null
    private var seekCallback: ((Boolean) -> Unit)? = null
    private val prerollCallbacks = mutableListOf<(Boolean) -> Unit>()

    override var rate: Double = 1.0
        set(value) {
            ensureAlive()
            require(value.isFinite() && value > 0) { "rate must be positive and finite: $value" }
            if (value == field) return
            record(FakePlayerOp.Rate(value))
            rebase()
            if (advancing && model.rateChangeLossMs > 0) pos = maxOf(0.0, pos - model.rateChangeLossMs)
            field = value
            scheduleEnd()
        }

    override var gain: Double = 1.0
        set(value) {
            ensureAlive()
            require(value.isFinite() && value >= 0) { "gain must be ≥ 0 and finite: $value" }
            val g = minOf(value, maxGain)
            if (g == field) return
            record(FakePlayerOp.Gain(g))
            field = g
        }

    override var muted: Boolean = false
        set(value) {
            ensureAlive()
            if (value == field) return
            record(FakePlayerOp.Muted(value))
            field = value
        }

    override var outputLatencyMs: Double = model.outputLatencyMs
        set(value) {
            require(value.isFinite() && value >= 0) { "latency must be ≥ 0 and finite: $value" }
            if (value == field) return
            field = value
            emit(PlayerEvent.OutputLatencyChanged(value))
        }

    /** Whether the position moves right now (ignoring a freeze). */
    private val advancing: Boolean
        get() = !paused && !seeking && readyState == ReadyState.READY && !ended && error == null

    private val speed: Double get() = rate * (1 + model.skewPpm / 1e6)

    /** The real position, without [FakePlayerModel.positionNoise]. */
    val truePositionMs: Double get() = positionAt(now())

    /** What the listener hears now: the real position minus the output latency. */
    val heardPositionMs: Double get() = truePositionMs - outputLatencyMs

    override val positionMs: Double
        get() {
            val t = now()
            return positionAt(t) + (model.positionNoise?.invoke(t) ?: 0.0)
        }

    override val buffered: List<TimeRange>
        get() = bufferedRanges ?: if (readyState >= ReadyState.METADATA && durationMs.isFinite()) {
            listOf(TimeRange(0.0, durationMs))
        } else {
            emptyList()
        }

    private fun positionAt(t: Double): Double {
        if (!advancing) return pos
        val start = maxOf(posAt, frozenUntil)
        val run = t - start
        if (run <= 0) return pos
        val p = pos + run * speed
        return if (durationMs.isFinite()) minOf(p, durationMs) else p
    }

    /** Folds the time since [posAt] into [pos]; call before any change to what the position depends on. */
    private fun rebase() {
        val t = now()
        if (t < posAt) return // a scheduled start still ahead: it stays where it is
        pos = positionAt(t)
        posAt = t
    }

    override fun load(source: MediaSource, startMs: Double) {
        ensureAlive()
        record(FakePlayerOp.Load(source.key, startMs))
        reset()
        this.source = source
        pos = maxOf(0.0, startMs)
        posAt = now()
        loadTimer = scheduler.schedule(model.loadMs) {
            loadTimer = null
            val failure = library.failures[source.key]
            if (failure != null) {
                fail(failure)
                return@schedule
            }
            durationMs = library.durationOf(source)
            pos = pos.coerceIn(0.0, durationMs)
            posAt = now()
            setReadyState(ReadyState.METADATA)
            if (!buffering) setReadyState(ReadyState.READY)
            scheduleEnd()
        }
    }

    override fun unload() {
        ensureAlive()
        record(FakePlayerOp.Unload)
        reset()
    }

    /** Back to empty: pending seek and prerolls fail, paused, nothing loaded. */
    private fun reset() {
        loadTimer?.cancel()
        loadTimer = null
        endTimer?.cancel()
        endTimer = null
        cancelSeek()
        cancelPrerolls()
        if (!paused) {
            paused = true
            emit(PlayerEvent.PausedChanged(true))
        }
        source = null
        setReadyState(ReadyState.NONE)
        durationMs = Double.NaN
        pos = 0.0
        posAt = now()
        frozenUntil = Double.NEGATIVE_INFINITY
        ended = false
        error = null
        prerolled = false
    }

    override fun preroll(onComplete: (Boolean) -> Unit) {
        ensureAlive()
        record(FakePlayerOp.Preroll)
        when {
            source == null || error != null -> deliver { onComplete(false) }
            readyState == ReadyState.READY && !seeking -> {
                prerolled = true
                deliver { onComplete(true) }
            }
            else -> prerollCallbacks += onComplete
        }
    }

    override fun seek(positionMs: Double, onComplete: ((Boolean) -> Unit)?) {
        ensureAlive()
        require(!positionMs.isNaN()) { "seek to NaN" }
        record(FakePlayerOp.Seek(positionMs))
        cancelSeek()
        cancelPrerolls()
        prerolled = false
        if (source == null || error != null) {
            if (onComplete != null) deliver { onComplete(false) }
            return
        }
        ended = false
        if (readyState == ReadyState.NONE) {
            // Before the metadata: only where playback will start.
            pos = maxOf(0.0, positionMs)
            posAt = now()
            if (onComplete != null) deliver { onComplete(true) }
            return
        }
        rebase()
        endTimer?.cancel()
        endTimer = null
        seeking = true
        seekCallback = onComplete
        if (model.seekMs.isInfinite()) return // stuck: never lands
        seekTimer = scheduler.schedule(model.seekMs) {
            seekTimer = null
            pos = positionMs.coerceIn(0.0, durationMs)
            posAt = now()
            seeking = false
            frozenUntil = now() + model.freezeMs
            val cb = seekCallback
            seekCallback = null
            if (cb != null) deliver { cb(true) }
            if (readyState == ReadyState.READY) resolvePrerolls()
            scheduleEnd()
        }
    }

    override fun startAt(positionMs: Double, inMs: Double, onComplete: ((Boolean) -> Unit)?) {
        if (!model.scheduledStart) {
            super.startAt(positionMs, inMs, onComplete)
            return
        }
        ensureAlive()
        require(!positionMs.isNaN() && inMs.isFinite()) { "startAt($positionMs, $inMs)" }
        record(FakePlayerOp.StartAt(positionMs, inMs))
        cancelSeek()
        cancelPrerolls()
        prerolled = false
        if (source == null || error != null) {
            if (onComplete != null) deliver { onComplete(false) }
            return
        }
        // Exact: at now + inMs the position is positionMs and it runs from there (from the seek's end
        // on, if the seek takes longer: as if it had started on time).
        endTimer?.cancel()
        endTimer = null
        ended = false
        val startAt = now() + maxOf(0.0, inMs)
        val wasPaused = paused
        paused = false
        val land = {
            pos = if (durationMs.isFinite()) positionMs.coerceIn(0.0, durationMs) else maxOf(0.0, positionMs)
            posAt = startAt
            seeking = false
            frozenUntil = Double.NEGATIVE_INFINITY
            scheduleEnd()
        }
        if (readyState == ReadyState.NONE || model.seekMs == 0.0) {
            land()
            if (onComplete != null) deliver { onComplete(true) }
        } else {
            seeking = true
            seekCallback = onComplete
            if (!model.seekMs.isInfinite()) {
                seekTimer = scheduler.schedule(model.seekMs) {
                    seekTimer = null
                    land()
                    val cb = seekCallback
                    seekCallback = null
                    if (cb != null) deliver { cb(true) }
                }
            }
        }
        if (wasPaused) emit(PlayerEvent.PausedChanged(false))
    }

    override fun play() {
        ensureAlive()
        record(FakePlayerOp.Play)
        if (!paused || error != null) return
        rebase()
        paused = false
        ended = false
        if (!prerolled && model.startLatencyMs > 0) frozenUntil = maxOf(frozenUntil, now() + model.startLatencyMs)
        prerolled = false
        emit(PlayerEvent.PausedChanged(false))
        scheduleEnd()
    }

    override fun pause() {
        ensureAlive()
        record(FakePlayerOp.Pause)
        if (paused) return
        rebase()
        if (posAt > now()) posAt = now() // a scheduled start that hadn't begun stays at its position
        paused = true
        endTimer?.cancel()
        endTimer = null
        emit(PlayerEvent.PausedChanged(true))
    }

    override fun release() {
        if (released) return
        record(FakePlayerOp.Release)
        reset()
        released = true
    }

    // ---- Test controls ----------------------------------------------------------------------------

    /** Starts or ends buffering: a loaded player drops to [ReadyState.METADATA] and stops advancing. */
    fun setBuffering(on: Boolean) {
        ensureAlive()
        if (on == buffering) return
        rebase()
        buffering = on
        if (readyState != ReadyState.NONE && loadTimer == null) {
            setReadyState(if (on) ReadyState.METADATA else ReadyState.READY)
            if (!on && !seeking) resolvePrerolls()
        }
        scheduleEnd()
    }

    /** Fails the source now: [error] set, paused, pending seek and prerolls fail, [PlayerEvent.Error]. */
    fun fail(error: PlayerError) {
        ensureAlive()
        rebase()
        loadTimer?.cancel()
        loadTimer = null
        endTimer?.cancel()
        endTimer = null
        cancelSeek()
        cancelPrerolls()
        if (!paused) {
            paused = true
            emit(PlayerEvent.PausedChanged(true))
        }
        this.error = error
        emit(PlayerEvent.Error(error))
    }

    // ---- Internals --------------------------------------------------------------------------------

    private fun setReadyState(state: ReadyState) {
        if (state == readyState) return
        readyState = state
        emit(PlayerEvent.ReadyStateChanged(state))
        if (state == ReadyState.READY && !seeking) resolvePrerolls()
    }

    private fun resolvePrerolls() {
        if (prerollCallbacks.isEmpty()) return
        val cbs = prerollCallbacks.toList()
        prerollCallbacks.clear()
        prerolled = true
        for (cb in cbs) deliver { cb(true) }
    }

    private fun cancelPrerolls() {
        val cbs = prerollCallbacks.toList()
        prerollCallbacks.clear()
        for (cb in cbs) deliver { cb(false) }
    }

    private fun cancelSeek() {
        seekTimer?.cancel()
        seekTimer = null
        seeking = false
        val cb = seekCallback
        seekCallback = null
        if (cb != null) deliver { cb(false) }
    }

    /** (Re)schedules reaching the end while advancing. */
    private fun scheduleEnd() {
        endTimer?.cancel()
        endTimer = null
        if (!advancing || !durationMs.isFinite()) return
        val t = now()
        val start = maxOf(t, frozenUntil, posAt)
        val at = start + maxOf(0.0, durationMs - positionAt(start)) / speed
        endTimer = scheduler.schedule(at - t) {
            endTimer = null
            rebase()
            pos = durationMs
            paused = true
            ended = true
            emit(PlayerEvent.PausedChanged(true))
            emit(PlayerEvent.Ended)
        }
    }

    private fun emit(event: PlayerEvent) {
        scheduler.schedule(0.0) { if (!released) listener?.onEvent(this, event) }
    }

    private fun deliver(action: () -> Unit) {
        scheduler.schedule(0.0) { action() }
    }

    private fun record(op: FakePlayerOp) {
        ops += op
        opLog?.add(name to op)
    }

    private fun ensureAlive() {
        check(!released) { "$name was released" }
    }
}

/**
 * Makes [FakePlayer]s on one [clock] (named `player1`, `player2`, … in creation order, like the
 * recorder's elements), sharing a [library] and an [opLog] of everything done to any of them.
 */
class FakePlayerFactory(
    val clock: VirtualClock,
    var model: FakePlayerModel = FakePlayerModel(),
    val library: FakeMediaLibrary = FakeMediaLibrary(),
) : PlatformPlayerFactory {
    val players: MutableList<FakePlayer> = mutableListOf()
    val opLog: MutableList<Pair<String, FakePlayerOp>> = mutableListOf()

    override fun create(): FakePlayer {
        val p = FakePlayer("player${players.size + 1}", { clock.now }, clock, model, library, opLog)
        players += p
        return p
    }
}
