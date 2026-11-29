package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.isBuffered
import io.siggi.togethertunes.shared.room.msUntilStart
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.time.Cancellable
import io.siggi.togethertunes.shared.time.Scheduler
import kotlin.math.abs

/** How often (ms) the sync loop runs on its own (it also runs on every state change and player event). */
const val SYNC_TICK_MS = 250.0

/** A paused player further than this (ms) from the timeline is moved there, so resuming starts in sync. */
const val PAUSED_SEEK_MS = 100.0

/**
 * A seek still pending after this long (ms) reloads the player (a fresh pipeline; the loop then starts
 * it again at the timeline's position), like the web's `SEEK_STUCK_MS`.
 */
const val SEEK_STUCK_MS = 5000.0

/**
 * What the engine plays for an entry: the file, the gain to apply ([gainDb], `originalGainDb` for an
 * original; the server's normalised files need none) and whether it is the item's original.
 */
data class PlaySource(val media: MediaSource, val gainDb: Double = 0.0, val original: Boolean = false) {
    /** Played with its picture (`mezz.mp4`). */
    val video: Boolean get() = media.hasVideo
}

/**
 * Which file to play for an entry's item, or null when there is none (not ready). The source-choice
 * step provides the real one (`chooseSource`: `mezz.mp4`, `audio.m4a`, the original, local copies).
 */
fun interface SourceResolver {
    fun sourceFor(entryId: String, item: RoomItem): PlaySource?
}

/**
 * The room's sync engine: plays the current entry on a [PlatformPlayer] in sync with the room timeline,
 * ported from the web's `ListenPlayer` sync loop (`listen.ts`) over the `listensync.ts` decisions, with
 * the same constants.
 *
 * - **The loop** runs every [SYNC_TICK_MS] once [start]ed, on every [update], and when a player says
 *   something changed (metadata or data ready, playing, a seek landed, a new output latency). The target
 *   is the timeline's position at the server clock ([serverNow]) plus the player's output latency (what
 *   is heard is the reported position minus that latency).
 * - **Corrections** ([DriftController]): a hard seek above [HARD_SEEK_MS]; in [SyncMode.RATE] a rate
 *   nudge of ±3 % (±5 % above 300 ms) above 40 ms of drift, held until within 10 ms; in [SyncMode.SEEK]
 *   (the flag) only seeks, with the web's band and cooldown.
 * - **Seeks** aim ahead by the player's learnt [SeekLead] (per player and per kind, audio or video, like
 *   the web's elements), measured with [SeekLanding]; no correction while a landing settles (except a
 *   hard seek); none within [END_GUARD_MS] of the end; a seek pending for [SEEK_STUCK_MS] reloads.
 * - **Paused** timelines keep the paused player at the timeline's position; a **delayed start** keeps it
 *   silent at 0 until the start (a timer ticks right on it).
 * - **Preloading:** the next ready entry is loaded on a second player, silent and paused,
 *   [PRELOAD_BEFORE_END_MS] before the current one ends, and plays from there when it becomes current.
 *
 * Not here yet (later steps): the audio-only crossfade and the original's fallback (source choice),
 * requests-only mode and one player with sound per person (whether media are loaded at all).
 *
 * Like [ClockSync] it isn't thread-safe: it, its [scheduler] and the players run on one thread (the
 * players' thread). It never throws from [tick]: an error is kept in [debug] and the next tick runs.
 */
class SyncEngine(
    private val players: PlatformPlayerFactory,
    private val sources: SourceResolver,
    /** The server's clock (epoch ms; [ClockSync.serverNow]). */
    private val serverNow: () -> Double,
    /** A monotonic clock in ms (the web's `performance.now()`), for seek timing and cooldowns. */
    private val now: () -> Double,
    private val scheduler: Scheduler,
    /** How small drift is corrected; [SyncMode.SEEK] stays available behind a flag. */
    val mode: SyncMode = SyncMode.RATE,
    /** How many players the engine may create (one plays, one preloads). */
    private val maxPlayers: Int = 2,
) {
    init {
        require(maxPlayers >= 2) { "the engine needs at least two players (playing and preloading)" }
    }

    private inner class Deck(val player: PlatformPlayer, val name: String) {
        val ctl = DriftController(mode)

        /** Seek leads by kind (true: video): the player's own latency, kept across loads. */
        private val leads = mutableMapOf<Boolean, SeekLead>()
        val lead: SeekLead get() = leads.getOrPut(src?.video ?: false) { SeekLead() }
        var landing: SeekLanding? = null
        var seekAt = 0.0
        var seeks = 0
        var lostSeeks = 0
        var reloads = 0

        /** The position at the last tick, to see whether the player advances. */
        var lastPosMs = -1.0
        var entryId: String? = null
        var src: PlaySource? = null

        /** Moved to the start position after loading. */
        var started = false

        /** The timeline anchor the controller's state belongs to. */
        var anchorKey = ""

        /** The gain last set (linear, before the listener's gain); NaN: never set. */
        var level = Double.NaN
        var lastAction = ""
    }

    private val decks = mutableListOf<Deck>()
    private var state: RoomState? = null
    private var active: Deck? = null
    private var tickTimer: Cancellable? = null
    private var startTimer: Cancellable? = null
    private var released = false
    private var lastError: String? = null

    private val listener = PlayerListener { _, event ->
        when (event) {
            is PlayerEvent.ReadyStateChanged -> if (event.state != ReadyState.NONE) tick()
            is PlayerEvent.PausedChanged -> if (!event.paused) tick()
            is PlayerEvent.OutputLatencyChanged -> tick()
            is PlayerEvent.Error -> lastError = "player: ${event.error.kind} ${event.error.httpStatus ?: ""}".trim()
            PlayerEvent.Ended -> Unit
        }
    }

    /**
     * The listener's own gain (0..1, volume and mute as a linear factor), applied on top of each entry's
     * gain. The listen controller owns what it means; the engine only multiplies it in.
     */
    var listenerGain: Double = 1.0
        set(value) {
            val v = if (value.isFinite()) value.coerceIn(0.0, 1.0) else 1.0
            if (v == field) return
            field = v
            for (d in decks) if (!d.level.isNaN()) d.player.gain = d.level * v
        }

    /** Starts the periodic loop (every [SYNC_TICK_MS]). */
    fun start() {
        if (released || tickTimer != null) return
        scheduleTick()
    }

    private fun scheduleTick() {
        tickTimer = scheduler.schedule(SYNC_TICK_MS) {
            tickTimer = null
            if (released) return@schedule
            scheduleTick()
            tick()
        }
    }

    /** A new room state (full, or with deltas applied); null: none (left, kicked). */
    fun update(state: RoomState?) {
        this.state = state
        tick()
    }

    /** Stops playing (leaving the room): every player stopped and emptied, the loop stopped. */
    fun stop() {
        state = null
        tickTimer?.cancel()
        tickTimer = null
        startTimer?.cancel()
        startTimer = null
        idle()
    }

    /** Stops for good and releases the players. */
    fun release() {
        if (released) return
        stop()
        released = true
        for (d in decks) {
            d.player.listener = null
            d.player.release()
        }
        decks.clear()
    }

    /** One pass of the sync loop. Never throws: an error is kept for [debug] and the next tick runs as usual. */
    fun tick() {
        if (released) return
        try {
            tickOnce()
        } catch (e: Exception) {
            lastError = "tick: $e"
        }
    }

    private fun tickOnce() {
        val s = state
        val cur = s?.current
        val src = if (s != null && cur != null && cur.status == EntryStatus.READY && s.timeline.entryId == cur.entryId) {
            sources.sourceFor(cur.entryId, cur.item)
        } else {
            null
        }
        if (s == null || cur == null || src == null) {
            idle()
            return
        }
        val prevActive = active
        var deck = decks.find { it.entryId == cur.entryId && it.src == src }
        if (deck == null) {
            val keep = listOfNotNull(prevActive?.takeIf { it.entryId == cur.entryId && it.src != null })
            deck = free(keep)
            loadInto(deck, cur.entryId, src)
        }
        active = deck

        val t = s.timeline
        val serverNow = serverNow()
        val target = positionAt(t, serverNow)
        val duration = cur.item.durationMs?.toDouble()
        // A delayed start (rooms.md#room-state): the entry is current but silent at 0 until it starts.
        val startsIn = msUntilStart(t, serverNow)
        if (startsIn > 0 && startsIn < SYNC_TICK_MS) {
            startTimer?.cancel()
            startTimer = scheduler.schedule(startsIn) {
                startTimer = null
                tick()
            }
        }
        val playing = t.state == TimelineState.PLAYING && startsIn == 0.0 && (duration == null || target < duration)
        sync(deck, t, target, playing, dbToGain(src.gainDb))

        // Preload the next entry about 10 s before the end; keep it while it is still the next one.
        val next = nextToPreload(s.queue, cur.entryId)
        val nextSrc = next?.let { sources.sourceFor(it.entryId, it.item) }
        var preload: Deck? = null
        if (next != null && nextSrc != null) {
            preload = decks.find { it !== deck && it.entryId == next.entryId && it.src == nextSrc }
            if (preload == null && playing && duration != null && shouldPreload(duration - target)) {
                preload = free(listOf(deck))
                loadInto(preload, next.entryId, nextSrc)
            }
        }
        for (d in decks.toList()) {
            if (d === deck) continue
            if (d === preload) {
                setGain(d, 0.0)
                if (!d.player.paused) d.player.pause()
            } else {
                clear(d)
            }
        }
    }

    /** Nothing to play: every player stopped and emptied. */
    private fun idle() {
        for (d in decks) clear(d)
        active = null
    }

    /** A player that isn't one of [keep], preferring an empty one, making one while below [maxPlayers]. */
    private fun free(keep: List<Deck>): Deck {
        val candidates = decks.filter { it !in keep }
        candidates.firstOrNull { it.src == null }?.let { return it }
        if (decks.size < maxPlayers) {
            val player = players.create()
            val deck = Deck(player, "p${decks.size}")
            player.listener = listener
            decks += deck
            return deck
        }
        return candidates.firstOrNull() ?: error("no free player")
    }

    private fun loadInto(deck: Deck, entryId: String, src: PlaySource) {
        clear(deck)
        deck.entryId = entryId
        deck.src = src
        deck.started = false
        deck.ctl.reset()
        deck.landing = null
        deck.lastPosMs = -1.0
        deck.player.load(src.media)
    }

    /** Loads the deck's file again (a seek never finished): the loop's start step then moves it to the timeline. */
    private fun reload(deck: Deck) {
        val src = deck.src ?: return
        deck.player.pause()
        deck.player.load(src.media)
        deck.started = false
        deck.landing = null
        deck.lastPosMs = -1.0
        deck.ctl.reset()
        deck.reloads++
    }

    private fun clear(deck: Deck) {
        if (deck.src == null) return
        setGain(deck, 0.0)
        deck.player.pause()
        deck.player.unload()
        deck.entryId = null
        deck.src = null
        deck.started = false
        deck.landing = null
        if (deck === active) active = null
    }

    private fun setGain(deck: Deck, linear: Double) {
        if (deck.level == linear) return
        deck.level = linear
        deck.player.gain = linear * listenerGain
    }

    /** Keeps the deck on the timeline: [timelineMs] is where the timeline is; [gain] (linear) is set. */
    private fun sync(deck: Deck, t: Timeline, timelineMs: Double, playing: Boolean, gain: Double) {
        if (deck.src == null) return
        setGain(deck, gain)
        val key = "${t.entryId ?: ""}|${t.state}|${t.anchorServerMs}|${t.anchorPositionMs}"
        if (key != deck.anchorKey) {
            deck.anchorKey = key
            deck.ctl.reset()
            deck.landing = null // the timeline moved: that drift isn't the seek's
        }
        val p = deck.player
        // What is heard is the position minus the output latency, so the player runs that much ahead.
        val latency = p.outputLatencyMs.takeIf { it.isFinite() && it > 0 } ?: 0.0
        val target = timelineMs + latency
        val pos = p.positionMs
        val advancing = !p.paused && pos != deck.lastPosMs
        deck.lastPosMs = pos
        deck.lastAction = correct(deck, target, pos - target, playing, advancing)
    }

    /** The decision part of [sync]; returns what it did (for [debug]). */
    private fun correct(deck: Deck, target: Double, drift: Double, playing: Boolean, advancing: Boolean): String {
        val p = deck.player
        if (deck.src == null) return "empty"
        val now = now()
        if (p.readyState < ReadyState.METADATA) return "loading"
        // The last second of the item: no seeks and no new start; whatever plays plays out.
        if (playing && inEndGuard(target, deck.lead.ms, p.durationMs)) {
            deck.landing = null
            return "ending"
        }
        if (!deck.started) {
            deck.started = true
            setRate(deck, 1.0)
            seekTo(deck, target + if (playing) deck.lead.ms else 0.0, playing, "start")
            if (playing) p.play()
            return "start"
        }
        if (!playing) {
            if (!p.paused) p.pause()
            setRate(deck, 1.0)
            deck.landing = null
            // Keep the paused player where the timeline is, so resuming starts in sync.
            if (!p.seeking && abs(drift) > PAUSED_SEEK_MS) {
                seekTo(deck, target, false, "paused")
                return "paused-seek"
            }
            return "paused"
        }
        if (p.paused) {
            // Not playing yet (or stopped by the system): its position says nothing about the file, so
            // move it to the timeline without counting that as a hard seek, then start it.
            if (!p.seeking && abs(drift) > PAUSED_SEEK_MS) seekTo(deck, target + deck.lead.ms, true, "resume")
            p.play()
            return "play"
        }
        if (p.seeking) {
            if (now - deck.seekAt > SEEK_STUCK_MS) {
                reload(deck)
                return "reload"
            }
            return "seeking"
        }
        // Buffering: the drift means nothing yet (a player that advances counts as playing).
        if (p.readyState < ReadyState.READY && !advancing) return "buffering"
        val landing = deck.landing
        if (landing != null) {
            val r = landing.sample(now, drift)
            if (r == LandingResult.Settling) return "settling"
            deck.landing = null
            when (r) {
                is LandingResult.Lost -> deck.lostSeeks++
                is LandingResult.Settled -> {
                    val used = landing.learn && deck.lead.landed(r.driftMs)
                    if (!landing.learn) deck.lead.guess(r.driftMs)
                    deck.ctl.landed(r.driftMs, LandingInfo(r.stable, if (used) landing.leadMs - r.driftMs else null))
                }
                else -> Unit
            }
        }
        when (val a = deck.ctl.decide(now, drift)) {
            SyncAction.Seek -> {
                setRate(deck, 1.0)
                seekTo(deck, target + deck.lead.ms, true, if (abs(drift) > HARD_SEEK_MS) "hard" else "correct")
                return "seek"
            }
            is SyncAction.Rate -> {
                if (p.rate != a.rate) {
                    setRate(deck, a.rate)
                    return "rate"
                }
                return if (a.rate == 1.0) "steady" else "nudge"
            }
        }
    }

    private fun setRate(deck: Deck, rate: Double) {
        if (deck.player.rate != rate) deck.player.rate = rate
    }

    /**
     * Moves the player to [posMs] (clamped to the file). [measure]: the following ticks check where it
     * settled ([SeekLanding]) and, for a seek within the buffered data, teach the deck's [SeekLead].
     */
    private fun seekTo(deck: Deck, posMs: Double, measure: Boolean, why: String) {
        val p = deck.player
        var pos = maxOf(0.0, posMs)
        val d = p.durationMs
        if (d.isFinite() && d > 0) pos = minOf(pos, d - 50)
        if (!pos.isFinite()) return
        val buffered = isBuffered(p.buffered, pos)
        p.seek(pos) { landed -> if (landed) tick() }
        deck.seekAt = now()
        deck.seeks++
        deck.landing = if (measure) SeekLanding(deck.seekAt, why, deck.lead.ms, buffered) else null
    }

    /** What the engine is doing, for the debug overlay and tests. */
    fun debug(): SyncDebug {
        val d = active
        val t = state?.timeline
        val p = d?.player
        val latency = p?.outputLatencyMs?.takeIf { it.isFinite() && it > 0 } ?: 0.0
        return SyncDebug(
            mode = mode,
            entryId = d?.entryId,
            source = d?.src,
            rate = p?.rate,
            positionMs = p?.positionMs,
            driftMs = if (p != null && t != null) p.positionMs - latency - positionAt(t, serverNow()) else null,
            outputLatencyMs = p?.outputLatencyMs,
            player = if (d == null || p == null) null else SyncDebug.Player(
                name = d.name,
                readyState = p.readyState,
                seeking = p.seeking,
                paused = p.paused,
                leadMs = d.lead.ms,
                leadSamples = d.lead.samples,
                seeks = d.seeks,
                lostSeeks = d.lostSeeks,
                reloads = d.reloads,
                seekCooldownMs = d.ctl.cooldownMs,
                seekBandMs = d.ctl.seekBandMs,
                settling = d.landing != null,
                lastAction = d.lastAction,
            ),
            preloaded = decks.filter { it !== d }.mapNotNull { it.src },
            lastError = lastError,
        )
    }
}

/**
 * A snapshot of the [SyncEngine] for the debug overlay (offset and RTT come from the clock sync).
 *
 * @property driftMs what is heard minus where the timeline is (position − output latency − timeline), ms
 * @property preloaded the sources loaded on the other players (the next entry)
 */
data class SyncDebug(
    val mode: SyncMode,
    val entryId: String?,
    val source: PlaySource?,
    val rate: Double?,
    val positionMs: Double?,
    val driftMs: Double?,
    val outputLatencyMs: Double?,
    val player: Player?,
    val preloaded: List<PlaySource>,
    val lastError: String?,
) {
    /** The playing player's sync state (the web's `debug().element`). */
    data class Player(
        val name: String,
        val readyState: ReadyState,
        val seeking: Boolean,
        val paused: Boolean,
        val leadMs: Double,
        val leadSamples: Int,
        val seeks: Int,
        val lostSeeks: Int,
        val reloads: Int,
        val seekCooldownMs: Double,
        val seekBandMs: Double,
        /** A seek's landing is still being measured (no corrections meanwhile). */
        val settling: Boolean,
        /** What the last tick did: start, steady, nudge, rate, seek, settling, seeking, paused, ending, reload, … */
        val lastAction: String,
    )
}
