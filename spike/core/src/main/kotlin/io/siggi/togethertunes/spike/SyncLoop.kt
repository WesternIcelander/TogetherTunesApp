package io.siggi.togethertunes.spike

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** What the sync loop needs from a native player. Every call is made on the player's dispatcher. */
interface SpikePlayer {
    val name: String
    /** Loads [url] and starts playing it from [startMs]. */
    fun load(url: String, video: Boolean, startMs: Double)
    /** The media position now, or null while it isn't playing with data (loading, seeking, stalled). */
    fun positionMs(): Double?
    fun seek(ms: Double)
    fun setRate(rate: Double)
    fun setPaused(paused: Boolean)
    fun stop()
}

/** The web's rate-mode drift controller (listensync.ts `DriftController`, rate mode only). */
class DriftController {
    var rate = 1.0; private set
    /**
     * The position step a rate change costs (ms, learnt by the loop; AVPlayer loses ~30 ms per change): a nudge
     * stops that much earlier so it ends on the timeline instead of that far off.
     */
    var changeCostMs = 0.0

    fun reset() { rate = 1.0 }

    /** null: no seek, play at [rate]; "seek": move to the timeline. */
    fun decide(driftMs: Double): Boolean {
        val a = abs(driftMs)
        if (a > HARD_SEEK_MS) { rate = 1.0; return true }
        if (rate == 1.0) {
            if (a > STEADY_MS) {
                val step = if (a > RATE_FAST_ABOVE_MS) RATE_STEP_FAST else RATE_STEP
                rate = if (driftMs > 0) 1 - step else 1 + step
            }
        } else if (if (rate < 1) driftMs <= RATE_STOP_MS - changeCostMs else driftMs >= -RATE_STOP_MS - changeCostMs) {
            rate = 1.0
        }
        return false
    }

    companion object {
        const val HARD_SEEK_MS = 750.0
        const val STEADY_MS = 40.0
        const val RATE_STEP = 0.03
        const val RATE_STEP_FAST = 0.05
        const val RATE_FAST_ABOVE_MS = 300.0
        const val RATE_STOP_MS = 10.0
        const val RESEEK_MS = 150.0
        const val MAX_RESEEKS = 2
        const val SETTLE_FROM_MS = 800.0
        const val SETTLE_SPREAD_MS = 20.0
        const val SETTLE_MAX_MS = 3000.0
    }
}

data class SpikeDebug(
    val title: String = "",
    val state: String = "",
    val driftMs: Double? = null,
    val rate: Double = 1.0,
    val leadMs: Double = 0.0,
    val offsetMs: Double? = null,
    val rttMs: Double? = null,
    /** Median and largest |drift| over the last 10 s of steady ticks (no seek settling). */
    val medianAbs10s: Double? = null,
    val maxAbs10s: Double? = null,
    val note: String = "",
)

/**
 * Follows the room's timeline with one player: loads the current entry at the timeline position, measures where a
 * load or seek settled and learns a seek lead from it (re-seeking once or twice when it landed more than 150 ms
 * off, like the web), then holds the drift with the web's rate nudges. Logs a `DRIFT` line per tick.
 */
class SyncLoop(
    private val follower: RoomFollower,
    private val player: SpikePlayer,
    private val playerDispatcher: CoroutineDispatcher,
    private val log: (String) -> Unit,
    private val tickMs: Long = 250,
    /** False: only measure (no re-seeks or rate nudges after the load), to see the player's own position behaviour. */
    private val correct: Boolean = true,
    /**
     * > 0: decide on the mean drift over this many ms instead of each tick's drift (for players whose reported
     * position is noisy, like ExoPlayer on the Android emulator, whose audio HAL makes it a ±120 ms sawtooth).
     */
    private val smoothMs: Double = 0.0,
) {
    private val recent = ArrayDeque<Pair<Double, Double>>() // (time, drift) since the last correction

    private val _debug = MutableStateFlow(SpikeDebug())
    val debug: StateFlow<SpikeDebug> = _debug

    private val controller = DriftController()
    private var loadedEntry: String? = null
    private var leadMs = 0.0
    private var leadSamples = 0
    /** Lead for loads (start of an entry), learnt from where loads settled: separate from the seek lead. */
    private var loadLeadMs = 0.0
    private var loadLeadSamples = 0
    /** The last rate change, to measure the position step it caused on the next tick: (drift, new rate, time). */
    private var rateChange: Triple<Double, Double, Double>? = null
    private var costSamples = 0
    private var landingAt: Double? = null
    /** Whether the landing being measured teaches the lead: seeks do, loads don't (they include the download). */
    private var landingLearns = false
    private var landingFirstSample: Double? = null
    private val landingSamples = ArrayList<Double>()
    private var reseeks = 0
    private var paused = false
    private val window = ArrayDeque<Pair<Double, Double>>() // (time, |drift|) of steady ticks
    private val started = MonoClock.now()

    suspend fun run() {
        while (true) {
            try {
                tick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("EVENT tick-error ${e.javaClass.simpleName}: ${e.message}")
            }
            delay(tickMs)
        }
    }

    private suspend fun onPlayer(block: SpikePlayer.() -> Unit) = withContext(playerDispatcher) { player.block() }

    private fun beginLanding(now: Double, learns: Boolean) {
        landingAt = now
        landingLearns = learns
        landingFirstSample = null
        landingSamples.clear()
        recent.clear()
        controller.reset()
    }

    private suspend fun tick() {
        val tl = follower.timeline.value
        val item = tl?.item
        if (tl == null || tl.state == "idle" || tl.entryId == null || item == null) {
            if (loadedEntry != null) {
                onPlayer { stop() }
                loadedEntry = null
                log("EVENT stopped (idle)")
            }
            _debug.value = SpikeDebug(state = tl?.state ?: "connecting", offsetMs = follower.offsetMs, rttMs = follower.rttMs)
            return
        }
        if (follower.offsetMs == null) return // wait for the first clock round
        if (tl.entryId != loadedEntry) {
            val url = follower.signedUrl(item)
            val target = tl.positionAt(follower.serverNow()) + loadLeadMs
            onPlayer { load(url, item.video, target) }
            loadedEntry = tl.entryId
            reseeks = 0
            paused = false
            window.clear()
            beginLanding(MonoClock.now(), learns = false)
            log("EVENT load entry=${tl.entryId.takeLast(8)} title=${item.title} video=${item.video} t=%.2f at=%.0f lead=%.0f".format((MonoClock.now() - started) / 1000, target, loadLeadMs))
            return
        }
        val wantPaused = tl.state != "playing"
        if (wantPaused != paused) {
            onPlayer { setPaused(wantPaused) }
            paused = wantPaused
            log("EVENT paused=$wantPaused")
        }
        if (paused) return

        // Read the player position and the timeline at the same instant (on the player's thread).
        var pos: Double? = null
        var tlPos = 0.0
        var now = 0.0
        onPlayer {
            pos = positionMs()
            now = MonoClock.now()
            tlPos = tl.positionAt(now + (follower.offsetMs ?: 0.0))
        }
        val p = pos ?: run {
            publish(item, null, "waiting for the player")
            return
        }
        val drift = p - tlPos
        var act = ""
        if (smoothMs > 0) rateChange = null // too noisy to measure a step
        rateChange?.let { (before, r, at) ->
            rateChange = null
            val cost = drift - before - (r - 1) * (now - at)
            if (abs(cost) < 200) {
                controller.changeCostMs = if (costSamples == 0) cost else (controller.changeCostMs + cost) / 2
                costSamples++
            }
        }
        val la = landingAt
        if (la != null) {
            // Measure where the load / seek settled: samples from SETTLE_FROM_MS after the player plays again.
            val first = landingFirstSample ?: now.also { landingFirstSample = it }
            if (now - first >= DriftController.SETTLE_FROM_MS) {
                landingSamples.add(drift)
                val recent = landingSamples.takeLast(3)
                val rest = smoothMs <= 0 && recent.size == 3 && recent.max() - recent.min() <= DriftController.SETTLE_SPREAD_MS
                val done = if (smoothMs > 0) now - first >= DriftController.SETTLE_FROM_MS + smoothMs
                    else rest || now - first >= DriftController.SETTLE_MAX_MS
                if (done) {
                    val settled = if (smoothMs > 0) landingSamples.average() else recent.sorted()[recent.size / 2]
                    if (abs(settled) <= 1500) {
                        if (landingLearns) {
                            leadMs = (leadMs - (if (leadSamples == 0) 1.0 else 0.5) * settled).coerceIn(-200.0, 2000.0)
                            leadSamples++
                        } else {
                            loadLeadMs = (loadLeadMs - (if (loadLeadSamples == 0) 1.0 else 0.5) * settled).coerceIn(-200.0, 2000.0)
                            loadLeadSamples++
                        }
                    }
                    landingAt = null
                    act = "landed=%.0f lead=%.0f".format(settled, leadMs)
                    if (correct && abs(settled) > DriftController.RESEEK_MS && reseeks < DriftController.MAX_RESEEKS) {
                        reseeks++
                        val target = tl.positionAt(follower.serverNow()) + leadMs
                        onPlayer { seek(target) }
                        beginLanding(MonoClock.now(), learns = true)
                        act += " reseek"
                    } else {
                        reseeks = 0
                    }
                } else act = "settling"
            } else act = "settling"
        } else if (correct && smoothMs > 0 && run {
                this.recent.addLast(now to drift)
                while (now - this.recent.first().first > smoothMs) this.recent.removeFirst()
                now - this.recent.first().first < smoothMs * 0.9
            }) {
            act = "averaging"
            window.addLast(now to abs(drift))
        } else if (correct) {
            val prevRate = controller.rate
            val decideOn = if (smoothMs > 0) this.recent.map { it.second }.average() else drift
            if (controller.decide(decideOn)) {
                val target = tl.positionAt(follower.serverNow()) + leadMs
                onPlayer { setRate(1.0); seek(target) }
                rateChange = null
                beginLanding(MonoClock.now(), learns = true)
                act = "hard-seek"
            } else {
                if (controller.rate != prevRate) {
                    val r = controller.rate
                    onPlayer { setRate(r) }
                    rateChange = Triple(drift, r, now)
                    act = "rate=%.2f cost=%.1f".format(r, controller.changeCostMs)
                    this.recent.clear()
                }
                if (smoothMs > 0) act = ("avg=%.1f " + act).format(decideOn)
                window.addLast(now to abs(drift))
            }
        } else {
            window.addLast(now to abs(drift))
        }
        while (window.isNotEmpty() && now - window.first().first > 10000) window.removeFirst()
        log("DRIFT t=%.2f e=%s tl=%.0f pos=%.0f drift=%.1f rate=%.2f lead=%.0f off=%.1f rtt=%.1f %s".format(
            (now - started) / 1000, tl.entryId.takeLast(8), tlPos, p, drift, controller.rate, leadMs,
            follower.offsetMs ?: 0.0, follower.rttMs ?: 0.0, act).trimEnd())
        publish(item, drift, act)
    }

    private fun publish(item: SpikeItem, drift: Double?, note: String) {
        val sorted = window.map { it.second }.sorted()
        _debug.value = SpikeDebug(
            title = item.title,
            state = follower.timeline.value?.state ?: "",
            driftMs = drift,
            rate = controller.rate,
            leadMs = leadMs,
            offsetMs = follower.offsetMs,
            rttMs = follower.rttMs,
            medianAbs10s = sorted.getOrNull(sorted.size / 2),
            maxAbs10s = sorted.lastOrNull(),
            note = note,
        )
    }
}
