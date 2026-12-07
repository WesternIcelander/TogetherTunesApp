package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.PlannedNext
import io.siggi.togethertunes.shared.listen.describeSource
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerError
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
 * it again at the timeline's position), like the web's `SEEK_STUCK_MS`. The time counts from the seek or
 * from the last growth of the player's buffered data, whichever is later (a seek whose bytes are still
 * arriving isn't stuck), and doubles with each reload of the same entry up to [SEEK_STUCK_MAX_MS]: each
 * reload starts the file over, so reloading every 5 s while a slow download caught up kept a freshly
 * started item silent for minutes (PLAN.md A12).
 */
const val SEEK_STUCK_MS = 5000.0

/** The longest wait (ms) before a stuck seek reloads, after earlier reloads of the entry ([SEEK_STUCK_MS]). */
const val SEEK_STUCK_MAX_MS = 20000.0

/** How often (ms) a crossfade's gains are stepped (the web's `volume` ramp without Web Audio). */
const val GAIN_RAMP_STEP_MS = 15.0

/**
 * How far ahead (ms) a scheduled start ([PlatformPlayer.startAt], on players with
 * [PlatformPlayer.scheduledStart]) is placed: time for the player to seek and preroll before its clock
 * starts. A player that needs longer starts as if it had started then (its position jumps ahead).
 */
const val SCHEDULED_START_MS = 250.0

/**
 * A start that is due at a known moment (the planned next entry at `timeline.next.startsAtServerMs`, a
 * delayed start or a gap; rooms.md#planned-next) is handed to a player with
 * [PlatformPlayer.scheduledStart] this long (ms) ahead: it prerolls the (preloaded) file and starts its
 * clock exactly at that moment, without waiting for the server's message or for a tick.
 */
const val PLANNED_START_ARM_MS = 1000.0

/**
 * What the engine plays for an entry: the file, the gain to apply ([gainDb], `originalGainDb` for an
 * original; the server's normalised files need none), whether it is the item's original (which is given
 * up for `audio.m4a` when it fails to load or keeps needing hard seeks), and [originalSkippedGainDb]
 * when an original was passed over because the player can't apply its gain ([ChosenSource]).
 */
data class PlaySource(
    val media: MediaSource,
    val gainDb: Double = 0.0,
    val original: Boolean = false,
    val originalSkippedGainDb: Double? = null,
) {
    /** Played with its picture (`mezz.mp4`). */
    val video: Boolean get() = media.hasVideo
}

/**
 * Which file to play for an entry's item, or null when there is none (not ready). [choice] says whether
 * the listener is in audio-only mode and whether the item's original was given up this session; the
 * usual one is [ChosenSourceResolver] ([chooseSource]: `mezz.mp4`, `audio.m4a`, `audio-only.m4a`, the
 * original).
 */
fun interface SourceResolver {
    fun sourceFor(entryId: String, item: RoomItem, choice: SourceChoice): PlaySource?

    /**
     * A player couldn't play [source] (for [itemId], the entry [entryId]): e.g. a signed media URL that
     * the server refused (`403`), so the resolver fetches new ones. The next ticks ask [sourceFor] again.
     */
    fun failed(entryId: String, itemId: String, source: PlaySource, error: PlayerError) {}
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
 *   (the flag) only seeks, with the web's band and cooldown. A player whose position jumps on every rate
 *   change (AVPlayer: about 40 ms back) has that jump learnt ([RateStep]) and counted into the nudge.
 * - **Seeks** aim ahead by the player's learnt [SeekLead] (per player and per kind, audio or video, like
 *   the web's elements), measured with [SeekLanding]; no correction while a landing settles (except a
 *   hard seek); none within [END_GUARD_MS] of the end; a seek pending for [SEEK_STUCK_MS] reloads.
 * - **Scheduled starts:** a player with [PlatformPlayer.scheduledStart] (AVPlayer) is started and resumed
 *   with [PlatformPlayer.startAt], [SCHEDULED_START_MS] ahead at the timeline's position then, instead of
 *   a seek with the lead and `play`; corrections while it plays are as above.
 * - **A new source for the playing entry** (a refreshed signed URL, a new token) loads on another player
 *   and takes over like a video ↔ audio-only switch, so it plays on without a gap.
 * - **Paused** timelines keep the paused player at the timeline's position; a **delayed start** keeps it
 *   silent at 0 until the start (a timer ticks right on it).
 * - **Preloading:** the next entry (the server's planned next, `timeline.next`, or without one the
 *   first ready entry of the queue) is loaded on another player, silent and paused,
 *   [PRELOAD_BEFORE_END_MS] before the current one ends, and plays from there when it becomes current.
 * - **The planned next entry starts on time** (rooms.md#planned-next): the engine follows
 *   [effectiveState], so at `timeline.next.startsAtServerMs` (by the server clock; a timer ticks right on
 *   it) the planned entry is current without waiting for the server's message, which then normally
 *   confirms it (same entry and anchor: no seek, no reload); another entry or anchor is followed like a
 *   skip. A player with [PlatformPlayer.scheduledStart] gets the start [PLANNED_START_ARM_MS] ahead
 *   ([PlatformPlayer.startAt] at that moment), the same for a delayed start; others seek and play at the
 *   moment, like the web.
 * - **Video ↔ audio-only** ([audioOnly]; rooms.md#audio-only-switching): the entry's source for the new
 *   mode loads on another player and follows the timeline at gain 0 while the outgoing one stays
 *   audible; once [SwitchGate] says it is in sync (3 steady ticks, or 3 s while it plays) both gains ramp
 *   over [CROSSFADE_MS] (stepped every [GAIN_RAMP_STEP_MS]) and the outgoing player is emptied (which
 *   stops a video download). Paused or not started: it switches at once. Switching back mid-way swaps
 *   the roles.
 * - **Originals** ([PlaySource.original]) that fail to load, or need a third hard seek within
 *   [FALLBACK_WINDOW_MS] of two others ([SeekGuard]), are given up: the item plays `audio.m4a` for the
 *   rest of the engine's life ([SourceChoice.avoidOriginal]).
 *
 * - **Whether media load at all** ([loadsMedia]): false in requests-only mode and while another window
 *   of the person holds the sound (or the socket hasn't said yet); every player is then stopped and
 *   emptied (the downloads stop) and nothing is requested until it is true again, when the current entry
 *   loads and starts as on joining ([io.siggi.togethertunes.shared.room.loadsMedia]).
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
    /**
     * How many players the engine may create: one plays, one preloads, and during a video ↔ audio-only
     * switch the outgoing one keeps playing (with fewer, a switch near the end drops the preload).
     */
    private val maxPlayers: Int = 3,
) {
    init {
        require(maxPlayers >= 2) { "the engine needs at least two players (playing and preloading or switching)" }
    }

    private inner class Deck(val player: PlatformPlayer, val name: String) {
        val ctl = DriftController(mode)

        /** The jump each rate change makes in this player's position (kept across loads: it is the player's). */
        val rateStep = RateStep()

        /** Seek leads by kind (true: video): the player's own latency, kept across loads. */
        private val leads = mutableMapOf<Boolean, SeekLead>()
        val lead: SeekLead get() = leads.getOrPut(src?.video ?: false) { SeekLead() }
        var landing: SeekLanding? = null

        /** [landing] belongs to a scheduled start: it's measured (no corrections meanwhile) but teaches no lead. */
        var landingScheduled = false
        var seekAt = 0.0
        var seeks = 0
        var lostSeeks = 0
        var reloads = 0

        /** Reloads of this entry since it last landed (each one waits longer, [SEEK_STUCK_MS]). */
        var stuckReloads = 0

        /** The player's buffered data (ms in all) at the last tick, and when it last grew ([now]). */
        var bufferedMs = -1.0
        var bufferedGrewAt = 0.0

        /** The position at the last tick, to see whether the player advances. */
        var lastPosMs = -1.0
        var entryId: String? = null
        var itemId: String? = null
        var src: PlaySource? = null

        /** Counts an original's hard seeks (reset on every load and re-anchor). */
        var guard = SeekGuard()

        /** Moved to the start position after loading. */
        var started = false

        /**
         * The timeline anchor ([anchorKey]'s form) a start at a known moment was handed to the player for
         * ([PLANNED_START_ARM_MS]); null when none is pending. Another anchor cancels it.
         */
        var armedKey: String? = null

        /** The timeline anchor the controller's state belongs to. */
        var anchorKey = ""

        /** The gain last set or ramped to (linear, before the listener's gain); NaN: never set. */
        var level = Double.NaN

        /** The gain the player has now (linear, before the listener's gain; a ramp steps it); NaN: never set. */
        var applied = Double.NaN

        /** Steps the gain during a crossfade. */
        var ramp: Cancellable? = null
        var lastAction = ""
    }

    /** A video ↔ audio-only switch in progress: [from] stays audible until [to] is in sync, then they crossfade. */
    private class Switch(val from: Deck, val to: Deck, val gate: SwitchGate) {
        /** When the crossfade ends ([now]); null until it starts. */
        var fadeEndsAt: Double? = null
    }

    private val decks = mutableListOf<Deck>()
    private var state: RoomState? = null

    /** The deck for the current entry in the current mode (the incoming one during a switch). */
    private var active: Deck? = null
    private var switch: Switch? = null

    /** Items whose original was given up (they play `audio.m4a` for the rest of the engine's life). */
    private val fallback = linkedSetOf<String>()
    private var tickTimer: Cancellable? = null
    private var startTimer: Cancellable? = null
    private var nextTimer: Cancellable? = null
    private var fadeTimer: Cancellable? = null
    private var released = false
    private var lastError: String? = null

    /**
     * A player's event, matched to its [deck] by the listener the deck gave its player ([free]): one
     * listener per deck, never by comparing the reported player with the deck's (a player implemented on
     * another platform, e.g. a Swift player bridged into Kotlin, may pass a different reference to itself).
     */
    private fun onPlayerEvent(deck: Deck, event: PlayerEvent) {
        if (released || deck !in decks) return
        if (SyncLog.enabled) logEvent(deck, event)
        when (event) {
            is PlayerEvent.ReadyStateChanged -> if (event.state != ReadyState.NONE) tick()
            is PlayerEvent.PausedChanged -> if (!event.paused) tick()
            is PlayerEvent.OutputLatencyChanged -> tick()
            is PlayerEvent.Error -> {
                lastError = playerErrorText(event.error)
                val src = deck.src
                val entryId = deck.entryId
                val itemId = deck.itemId
                if (src != null && entryId != null && itemId != null) {
                    sources.failed(entryId, itemId, src, event.error)
                    // An original that can't be played: audio.m4a from now on. Not for a refused URL
                    // (401/403: the resolver fetches new ones), which says nothing about the file.
                    val refused = event.error.httpStatus == 401 || event.error.httpStatus == 403
                    // Nor for an audio output that couldn't start (no device), which says nothing about it either.
                    val noOutput = event.error.kind == PlayerError.Kind.AUDIO_OUTPUT
                    if (src.original && !refused && !noOutput) {
                        giveUpOriginal(deck)
                    } else {
                        // Look again soon: the resolver may have dropped the source.
                        scheduler.schedule(0.0) { tick() }
                    }
                }
            }
            PlayerEvent.Ended -> Unit
        }
    }

    /** When the last status line was logged ([now]). */
    private var lastStatusAt = Double.NEGATIVE_INFINITY

    private fun logEvent(deck: Deck, event: PlayerEvent) {
        val name = deck.name
        val player = deck.player
        SyncLog.log {
            when (event) {
                is PlayerEvent.ReadyStateChanged -> "$name ready=${event.state} pos=${f1(player.positionMs)}"
                is PlayerEvent.PausedChanged -> "$name paused=${event.paused} pos=${f1(player.positionMs)}"
                is PlayerEvent.OutputLatencyChanged -> "$name latency=${f1(event.latencyMs)}"
                is PlayerEvent.Error -> "$name error ${event.error.kind} ${event.error.httpStatus ?: ""}".trim()
                PlayerEvent.Ended -> "$name ended pos=${f1(player.positionMs)}"
            }
        }
    }

    private fun srcName(src: PlaySource?): String = src?.let { describeSource(it.media, it.original, it.gainDb) } ?: "-"

    /**
     * Whether video items play as audio only (`audio.m4a`; `mezz.mp4` is never requested). Changing it
     * while an entry plays crossfades to the other source (see the class comment). Entries of an
     * audio-only room play their audio-only file either way (the server's item has no video then).
     */
    var audioOnly: Boolean = false
        set(value) {
            if (value == field) return
            field = value
            tick()
        }

    /**
     * Whether this window loads media: false in requests-only mode, and unless this window holds the
     * person's sound ([io.siggi.togethertunes.shared.room.loadsMedia] of the mode and the sound holder).
     * Turning it off stops and empties every player at once; turning it on loads the current entry.
     */
    var loadsMedia: Boolean = true
        set(value) {
            if (value == field) return
            field = value
            SyncLog.log { "loadsMedia=$value" }
            tick()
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
            for (d in decks) if (!d.applied.isNaN()) d.player.gain = d.applied * v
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
        nextTimer?.cancel()
        nextTimer = null
        fadeTimer?.cancel()
        fadeTimer = null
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
            clearRecoveredPlayerError()
        } catch (e: Exception) {
            lastError = "tick: $e"
        }
    }

    /** Playback recovered (the current entry's player plays, ready): a player error's debug line is over. */
    private fun clearRecoveredPlayerError() {
        if (lastError?.startsWith(PLAYER_ERROR_PREFIX) != true) return
        val p = active?.player ?: return
        if (p.error == null && p.readyState == ReadyState.READY && !p.paused) lastError = null
    }

    private fun tickOnce() {
        val serverNow = serverNow()
        // The planned next entry is current once it is due, before the server's message says so.
        val s = state?.let { effectiveState(it, serverNow) }
        val cur = s?.current
        // Not loading media: not even a source is asked for (the resolver may fetch signed URLs).
        val src = if (loadsMedia && s != null && cur != null && cur.status == EntryStatus.READY && s.timeline.entryId == cur.entryId) {
            sourceFor(cur.entryId, cur.item)
        } else {
            null
        }
        if (!loadsMedia || s == null || cur == null || src == null) {
            idle {
                when {
                    !loadsMedia -> "not loading media"
                    s == null -> "no room state"
                    cur == null -> "no current entry"
                    cur.status != EntryStatus.READY -> "entry ${cur.status}"
                    s.timeline.entryId != cur.entryId -> "timeline on another entry"
                    else -> "no source"
                }
            }
            return
        }
        // Decks of this entry that are still loaded (the one playing, and during a switch the other).
        fun same(d: Deck?): Boolean = d != null && d.entryId == cur.entryId && d.src != null
        val prevActive = active
        val prevFrom = switch?.from
        var deck = decks.find { it.entryId == cur.entryId && it.src == src }
        if (deck == null) {
            deck = free(listOfNotNull(prevActive?.takeIf { same(it) }, prevFrom?.takeIf { same(it) }))
            loadInto(deck, cur.entryId, cur.item.id, src)
        }
        active = deck

        // A video ↔ audio-only switch: the player that was playing this entry in the other kind stays
        // audible until the new one is in sync (switching back mid-way swaps the roles). The same goes for
        // any other new source of the entry, e.g. a signed media URL refreshed before it expires: the new
        // URL loads at the timeline's position on another player and takes over without a gap.
        val from = when {
            prevActive != null && same(prevActive) && prevActive !== deck && prevActive.src != src -> prevActive
            prevFrom != null && same(prevFrom) && prevFrom !== deck && prevFrom.src != src -> prevFrom
            else -> null
        }
        var sw = switch
        if (from == null) {
            sw = null
        } else if (sw == null || sw.from !== from || sw.to !== deck) {
            sw = Switch(from, deck, SwitchGate(now(), if (mode == SyncMode.SEEK) SEEK_MODE_MS else STEADY_MS))
        }
        switch = sw

        val t = s.timeline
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
        // The planned next entry starts by itself at its time (rooms.md#planned-next): tick right then.
        val nextIn = msUntilPlannedNext(t, cur.entryId, serverNow)
        if (nextIn != null && nextIn < SYNC_TICK_MS) {
            nextTimer?.cancel()
            nextTimer = scheduler.schedule(nextIn) {
                nextTimer = null
                tick()
            }
        }
        val playing = t.state == TimelineState.PLAYING && startsIn == 0.0 && (duration == null || target < duration)
        if (sw != null && (!playing || sw.from.player.paused)) {
            // Nothing is heard (paused, not started): switch at once.
            clear(sw.from)
            sw = null
            switch = null
        }
        if (sw == null) {
            sync(deck, t, target, playing, dbToGain(src.gainDb), startsIn)
        } else {
            crossfade(sw, t, target)
            sw = switch // null once the crossfade has ended
        }

        // Preload the next entry about 10 s before the end; keep it while it is still the next one.
        val planned = t.next?.takeIf { t.state == TimelineState.PLAYING }
        val next = nextToPreload(s.queue, cur.entryId, planned)
        val nextSrc = next?.let { sourceFor(it.entryId, it.item) }
        var preload: Deck? = null
        if (next != null && nextSrc != null) {
            preload = decks.find { it !== deck && it.entryId == next.entryId && it.src == nextSrc }
            if (preload == null && playing && duration != null && shouldPreload(duration - target)) {
                preload = free(if (sw != null) listOf(deck, sw.from) else listOf(deck))
                loadInto(preload, next.entryId, next.item.id, nextSrc)
            }
        }
        for (d in decks.toList()) {
            if (d === deck || d === sw?.from) continue
            if (d === preload && nextSrc != null) {
                if (!armPlanned(d, planned, nextSrc, serverNow)) {
                    setGain(d, 0.0)
                    if (!d.player.paused) d.player.pause()
                }
            } else {
                clear(d)
            }
        }
    }

    /** The anchor key ([Deck.anchorKey]) of a playing timeline on [entryId] at [anchorServerMs], [anchorPositionMs]. */
    private fun anchorKey(entryId: String?, state: String, anchorServerMs: Long, anchorPositionMs: Long): String =
        "${entryId ?: ""}|$state|$anchorServerMs|$anchorPositionMs"

    private fun anchorKey(t: Timeline): String = anchorKey(t.entryId, t.state, t.anchorServerMs, t.anchorPositionMs)

    /**
     * Keeps the preloaded [deck] of the planned next entry ([planned]) started at its planned time when its
     * player can start exactly ([PlatformPlayer.scheduledStart]): within [PLANNED_START_ARM_MS] of it the
     * player gets a [PlatformPlayer.startAt] for that moment (once; a changed plan cancels it), so it starts
     * on time even if no tick ran then. The deck then carries the anchor the planned start makes current
     * ([effectiveState]), so taking over at that moment changes nothing. Returns whether the deck is armed
     * (else the caller keeps it silent and paused).
     */
    private fun armPlanned(deck: Deck, planned: PlannedNext?, src: PlaySource, serverNow: Double): Boolean {
        val p = deck.player
        val key = planned?.takeIf { it.entryId == deck.entryId }
            ?.let { anchorKey(it.entryId, TimelineState.PLAYING, it.startsAtServerMs, 0) }
        if (key != null && deck.armedKey == key) return true
        if (deck.armedKey != null) disarm(deck)
        if (key == null || planned == null || !p.scheduledStart) return false
        val startsIn = planned.startsAtServerMs - serverNow
        if (startsIn <= 0 || startsIn > PLANNED_START_ARM_MS) return false
        if (p.readyState < ReadyState.METADATA || p.seeking) return false
        deck.anchorKey = key
        deck.guard.reset()
        deck.ctl.reset()
        setGain(deck, dbToGain(src.gainDb))
        arm(deck, key, startsIn, "planned")
        return true
    }

    /**
     * Hands a start [startsIn] ms from now, at the start of the media (the timeline's 0:00, plus the output
     * latency the player runs ahead by), to the player ([PlatformPlayer.startAt]); [key] is the anchor it
     * belongs to.
     */
    private fun arm(deck: Deck, key: String, startsIn: Double, why: String) {
        val latency = deck.player.outputLatencyMs.takeIf { it.isFinite() && it > 0 } ?: 0.0
        deck.started = true
        setRate(deck, 1.0)
        startAt(deck, latency, startsIn, why)
        deck.armedKey = key
    }

    /** Cancels a start handed to the player ([arm]): paused again, and the loop starts it anew. */
    private fun disarm(deck: Deck) {
        if (deck.armedKey == null) return
        SyncLog.log { "${deck.name} disarm ${deck.armedKey}" }
        deck.armedKey = null
        deck.started = false
        deck.landing = null
        deck.landingScheduled = false
        deck.player.pause()
    }

    private fun sourceFor(entryId: String, item: RoomItem): PlaySource? = sources.sourceFor(entryId, item, choiceFor(item))

    /** How [item]'s file is chosen now: the listener's audio-only mode, and whether its original was given up. */
    fun choiceFor(item: RoomItem): SourceChoice = SourceChoice(audioOnly = audioOnly, avoidOriginal = item.id in fallback)

    /** One tick of a switch: both players follow the timeline; the gains move once `to` is in sync. */
    private fun crossfade(sw: Switch, t: Timeline, target: Double) {
        val now = now()
        val fromSrc = sw.from.src ?: return
        val toSrc = sw.to.src ?: return
        val fadeEndsAt = sw.fadeEndsAt
        if (fadeEndsAt == null) {
            sync(sw.from, t, target, true, dbToGain(fromSrc.gainDb))
            sync(sw.to, t, target, true, 0.0)
            val p = sw.to.player
            val settled = !p.paused && !p.seeking && p.readyState >= ReadyState.READY
            if (sw.gate.sample(now, if (settled) heardDrift(p, target) else null)) {
                sw.fadeEndsAt = now + CROSSFADE_MS
                ramp(sw.from, 0.0, CROSSFADE_MS)
                ramp(sw.to, dbToGain(toSrc.gainDb), CROSSFADE_MS)
                // Empty the outgoing player right after the ramp instead of at the next 250 ms tick.
                fadeTimer?.cancel()
                fadeTimer = scheduler.schedule(CROSSFADE_MS + 10) {
                    fadeTimer = null
                    tick()
                }
            }
            return
        }
        sync(sw.from, t, target, true, null)
        sync(sw.to, t, target, true, null)
        if (now >= fadeEndsAt) {
            // Done: empty the outgoing player (stops a video download).
            clear(sw.from)
            switch = null
        }
    }

    /** What is heard minus the timeline ([target]), for a player. */
    private fun heardDrift(p: PlatformPlayer, target: Double): Double {
        val latency = p.outputLatencyMs.takeIf { it.isFinite() && it > 0 } ?: 0.0
        return p.positionMs - latency - target
    }

    /** Plays this item from `audio.m4a` from now on (the next tick, right after this, loads it). */
    private fun giveUpOriginal(deck: Deck) {
        deck.itemId?.let { fallback += it }
        clear(deck)
        scheduler.schedule(0.0) { tick() }
    }

    /** Nothing to play: every player stopped and emptied ([why] for the sync log, asked only when one is loaded). */
    private fun idle(why: () -> String = { "stopped" }) {
        if (SyncLog.enabled && decks.any { it.src != null }) {
            val reason = why()
            SyncLog.log { "idle: $reason" }
        }
        for (d in decks) clear(d)
        active = null
        switch = null
    }

    /** A player that isn't one of [keep], preferring an empty one, making one while below [maxPlayers]. */
    private fun free(keep: List<Deck>): Deck {
        val candidates = decks.filter { it !in keep }
        candidates.firstOrNull { it.src == null }?.let { return it }
        if (decks.size < maxPlayers) {
            val player = players.create()
            val deck = Deck(player, "p${decks.size}")
            player.listener = PlayerListener { _, event -> onPlayerEvent(deck, event) }
            decks += deck
            return deck
        }
        return candidates.firstOrNull() ?: error("no free player")
    }

    private fun loadInto(deck: Deck, entryId: String, itemId: String, src: PlaySource) {
        clear(deck)
        deck.entryId = entryId
        deck.itemId = itemId
        deck.src = src
        deck.started = false
        deck.armedKey = null
        deck.anchorKey = ""
        deck.guard.reset()
        deck.ctl.reset()
        deck.landing = null
        deck.landingScheduled = false
        deck.lastPosMs = -1.0
        deck.stuckReloads = 0
        deck.bufferedMs = -1.0
        SyncLog.log { "${deck.name} load entry=$entryId ${srcName(src)}" }
        deck.player.load(src.media)
    }

    /** Loads the deck's file again (a seek never finished): the loop's start step then moves it to the timeline. */
    private fun reload(deck: Deck) {
        val src = deck.src ?: return
        SyncLog.log { "${deck.name} reload (seek stuck) pos=${f1(deck.player.positionMs)} after=${f1(now() - deck.seekAt)} n=${deck.stuckReloads + 1}" }
        deck.player.pause()
        deck.player.load(src.media)
        deck.started = false
        deck.armedKey = null
        deck.landing = null
        deck.lastPosMs = -1.0
        deck.guard.reset()
        deck.ctl.reset()
        deck.reloads++
        deck.stuckReloads++
        deck.bufferedMs = -1.0
    }

    private fun clear(deck: Deck) {
        if (deck.src == null) return
        // Silent, also when a ramp was still running (the web lets it run on; here the player must
        // be at 0 when it is loaded again, as the next load only writes a gain that differs from 0).
        stopRamp(deck)
        deck.level = 0.0
        if (deck.applied != 0.0) applyGain(deck, 0.0)
        SyncLog.log { "${deck.name} unload entry=${deck.entryId}" }
        deck.player.pause()
        deck.player.unload()
        deck.entryId = null
        deck.itemId = null
        deck.src = null
        deck.started = false
        deck.armedKey = null
        deck.landing = null
        if (deck === active) active = null
        val sw = switch
        if (sw != null && (deck === sw.from || deck === sw.to)) switch = null
    }

    /** Sets the deck's gain at once (cancelling a ramp). */
    private fun setGain(deck: Deck, linear: Double) {
        if (deck.level == linear) return
        deck.level = linear
        stopRamp(deck)
        applyGain(deck, linear)
    }

    private fun applyGain(deck: Deck, linear: Double) {
        deck.applied = linear
        deck.player.gain = linear * listenerGain
    }

    /** Moves the deck's gain linearly to [linear] over [ms], in steps of [GAIN_RAMP_STEP_MS]. */
    private fun ramp(deck: Deck, linear: Double, ms: Double) {
        deck.level = linear
        stopRamp(deck)
        val from = if (deck.applied.isNaN()) deck.player.gain else deck.applied
        val start = now()
        lateinit var step: () -> Unit
        step = {
            // Re-armed first, like an interval: a step that ends the ramp cancels the next one.
            deck.ramp = scheduler.schedule(GAIN_RAMP_STEP_MS, step)
            val k = minOf(1.0, (now() - start) / ms)
            applyGain(deck, from + (linear - from) * k)
            if (k >= 1) stopRamp(deck)
        }
        deck.ramp = scheduler.schedule(GAIN_RAMP_STEP_MS, step)
    }

    private fun stopRamp(deck: Deck) {
        deck.ramp?.cancel()
        deck.ramp = null
    }

    /**
     * Keeps the deck on the timeline: [timelineMs] is where the timeline is; [gain] (linear) is set
     * unless null (a crossfade's ramp owns it then).
     */
    private fun sync(deck: Deck, t: Timeline, timelineMs: Double, playing: Boolean, gain: Double?, startsIn: Double = 0.0) {
        if (deck.src == null) return
        if (gain != null) setGain(deck, gain)
        val key = anchorKey(t)
        if (key != deck.anchorKey) {
            // A start handed to the player for another anchor (the plan changed, or the server named
            // another anchor): cancelled, and started anew below, like a skip.
            if (deck.armedKey != null && deck.armedKey != key) disarm(deck)
            deck.anchorKey = key
            deck.guard.reset()
            deck.ctl.reset()
            deck.landing = null // the timeline moved: that drift isn't the seek's
        }
        val p = deck.player
        // What is heard is the position minus the output latency, so the player runs that much ahead.
        val latency = p.outputLatencyMs.takeIf { it.isFinite() && it > 0 } ?: 0.0
        val target = timelineMs + latency
        val pos = p.positionMs
        val advancing = !p.paused && pos != deck.lastPosMs
        val lastPos = deck.lastPosMs
        deck.lastPosMs = pos
        val before = deck.lastAction
        val action = correct(deck, target, pos - target, playing, advancing, startsIn)
        deck.lastAction = action
        if (SyncLog.enabled) {
            val drift = pos - target
            SyncLog.tick { "${deck.name} tick $action pos=${f1(pos)} target=${f1(target)} drift=${f1(drift)} rate=${p.rate}" }
            if (action != before && action !in QUIET_ACTIONS) {
                SyncLog.log {
                    "${deck.name} $before->$action pos=${f1(pos)} target=${f1(target)} drift=${f1(drift)} rate=${p.rate} " +
                        "ready=${p.readyState} paused=${p.paused} seeking=${p.seeking} advancing=$advancing"
                }
            }
            // The position stood still while it should play: what a gap in the sound looks like from here.
            if (playing && !p.paused && !p.seeking && lastPos >= 0 && pos == lastPos && action != "loading") {
                SyncLog.log { "${deck.name} stuck pos=${f1(pos)} drift=${f1(drift)} ready=${p.readyState} action=$action" }
            }
            val n = now()
            if (deck === active && n - lastStatusAt >= SyncLog.STATUS_EVERY_MS) {
                lastStatusAt = n
                SyncLog.log {
                    "${deck.name} status entry=${deck.entryId} ${srcName(deck.src)} pos=${f1(pos)} timeline=${f1(timelineMs)} " +
                        "drift=${f1(drift)} latency=${f1(latency)} rate=${p.rate} ready=${p.readyState} " +
                        "seeks=${deck.seeks} lost=${deck.lostSeeks} reloads=${deck.reloads} lead=${f1(deck.lead.ms)} buffered=" +
                        p.buffered.joinToString(",") { "${f1(it.startMs)}-${f1(it.endMs)}" }
                }
            }
        }
    }

    /** The decision part of [sync]; returns what it did (for [debug]). */
    private fun correct(deck: Deck, target: Double, drift: Double, playing: Boolean, advancing: Boolean, startsIn: Double): String {
        val p = deck.player
        val src = deck.src ?: return "empty"
        val now = now()
        if (p.readyState < ReadyState.METADATA) return "loading"
        if (!playing && startsIn > 0 && p.scheduledStart) {
            // A start at a known moment (a delayed start, a gap, the planned next entry): the player gets
            // it ahead and starts exactly then, without waiting for a tick.
            if (deck.armedKey == deck.anchorKey) return "armed"
            if (startsIn <= PLANNED_START_ARM_MS && !p.seeking) {
                arm(deck, deck.anchorKey, startsIn, "delayed")
                return "armed"
            }
        }
        if (playing) deck.armedKey = null // started: from here on it's corrected like any start
        // The last second of the item: no seeks and no new start; whatever plays plays out.
        if (playing && inEndGuard(target, deck.lead.ms, p.durationMs)) {
            deck.landing = null
            return "ending"
        }
        if (!deck.started) {
            deck.started = true
            setRate(deck, 1.0)
            if (playing && p.scheduledStart) {
                startAt(deck, target, "start")
                return "start"
            }
            seekTo(deck, target + if (playing) deck.lead.ms else 0.0, playing, "start")
            if (playing) p.play()
            return "start"
        }
        if (!playing) {
            if (!p.paused) p.pause()
            setRate(deck, 1.0)
            deck.landing = null
            // Keep the paused player where the timeline is, so resuming starts in sync. Not when it is already
            // as close as it can get (a timeline past the end is clamped to the file): a seek to where it is
            // completes at once and ran the loop again, thousands of seeks a second at each track's end.
            if (!p.seeking && abs(drift) > PAUSED_SEEK_MS && abs(clampToFile(p, target) - p.positionMs) > PAUSED_SEEK_MS) {
                seekTo(deck, target, false, "paused")
                return "paused-seek"
            }
            return "paused"
        }
        if (p.paused) {
            // Not playing yet (or stopped by the system): its position says nothing about the file, so
            // move it to the timeline without counting that as a hard seek, then start it.
            if (p.scheduledStart) {
                startAt(deck, target, "resume")
                return "play"
            }
            if (!p.seeking && abs(drift) > PAUSED_SEEK_MS && abs(clampToFile(p, target + deck.lead.ms) - p.positionMs) > PAUSED_SEEK_MS) {
                seekTo(deck, target + deck.lead.ms, true, "resume")
            }
            p.play()
            return "play"
        }
        if (p.seeking) {
            val buffered = p.buffered.sumOf { maxOf(0.0, it.endMs - it.startMs) }
            if (buffered > deck.bufferedMs) {
                if (deck.bufferedMs >= 0) deck.bufferedGrewAt = now
                deck.bufferedMs = buffered
            } else if (buffered < deck.bufferedMs) {
                deck.bufferedMs = buffered // the player let some go: not progress, but the new baseline
            }
            if (now - maxOf(deck.seekAt, deck.bufferedGrewAt) > stuckAfterMs(deck)) {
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
            val scheduled = deck.landingScheduled
            deck.landingScheduled = false
            SyncLog.log { "${deck.name} landed ${landing.why}${if (scheduled) " (scheduled)" else ""}: $r" }
            deck.stuckReloads = 0
            when (r) {
                is LandingResult.Lost -> deck.lostSeeks++
                is LandingResult.Settled -> if (scheduled) {
                    // A scheduled start needs no lead; its landing only says how exact it was. One that
                    // missed is corrected by a rate nudge, not by starting again (another gap).
                    deck.ctl.landed(r.driftMs, LandingInfo(r.stable, null, reseek = false))
                } else {
                    val used = landing.learn && deck.lead.landed(r.driftMs)
                    if (!landing.learn) deck.lead.guess(r.driftMs)
                    deck.ctl.landed(r.driftMs, LandingInfo(r.stable, if (used) landing.leadMs - r.driftMs else null))
                }
                else -> Unit
            }
        }
        if (deck.rateStep.observe(now, p.positionMs, p.rate)) {
            SyncLog.log { "${deck.name} rate step ${f1(deck.rateStep.ms)} (n=${deck.rateStep.count})" }
        }
        when (val a = deck.ctl.decide(now, drift, deck.rateStep.ms)) {
            SyncAction.Seek -> {
                val hard = abs(drift) > HARD_SEEK_MS
                if (hard && src.original && !deck.guard.hardSeek(now)) {
                    giveUpOriginal(deck)
                    return "give-up"
                }
                setRate(deck, 1.0)
                val why = if (hard) "hard" else "correct"
                if (p.scheduledStart) {
                    // A player that can start exactly moves by a scheduled start: it lands on the timeline
                    // whatever the seek takes, where a seek with an unlearnt lead (scheduled starts teach
                    // none) landed hundreds of ms off and needed further corrections (PLAN.md A12).
                    startAt(deck, target, why)
                } else {
                    seekTo(deck, target + deck.lead.ms, true, why)
                }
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

    /** How long a seek of [deck] may stay pending: [SEEK_STUCK_MS], doubled per reload since it last landed. */
    private fun stuckAfterMs(deck: Deck): Double {
        var ms = SEEK_STUCK_MS
        repeat(deck.stuckReloads) { ms *= 2 }
        return minOf(ms, SEEK_STUCK_MAX_MS)
    }

    /** Where a seek to [posMs] ends up ([seekTo] and [startAt] keep it inside the file). */
    private fun clampToFile(p: PlatformPlayer, posMs: Double): Double {
        var pos = maxOf(0.0, posMs)
        val d = p.durationMs
        if (d.isFinite() && d > 0) pos = minOf(pos, d - 50)
        return pos
    }

    private fun setRate(deck: Deck, rate: Double) {
        val p = deck.player
        if (p.rate != rate) {
            SyncLog.log { "${deck.name} rate ${p.rate} -> $rate pos=${f1(p.positionMs)} step=${f1(deck.rateStep.ms)}" }
            // Measured on a later tick: how far the position jumped besides the new rate.
            if (!p.paused && !p.seeking) deck.rateStep.changed(now(), p.positionMs, rate) else deck.rateStep.cancel()
            p.rate = rate
        }
    }

    /**
     * Starts the player exactly on the timeline ([PlatformPlayer.startAt]): [target] is where the player
     * should be now (the timeline plus the output latency), so it starts at [SCHEDULED_START_MS] later
     * from where the timeline will be then. The landing is measured like a seek's (no corrections while
     * it settles) but teaches no lead.
     */
    private fun startAt(deck: Deck, target: Double, why: String) = startAt(deck, target + SCHEDULED_START_MS, SCHEDULED_START_MS, why)

    /** Starts the player so that it is at [posMs] (clamped to the file) [inMs] from now ([PlatformPlayer.startAt]). */
    private fun startAt(deck: Deck, posMs: Double, inMs: Double, why: String) {
        val p = deck.player
        var pos = maxOf(0.0, posMs)
        val d = p.durationMs
        if (d.isFinite() && d > 0) pos = minOf(pos, d - 50)
        if (!pos.isFinite()) return
        SyncLog.log { "${deck.name} startAt $why from=${f1(p.positionMs)} to=${f1(pos)} in=${f1(inMs)}" }
        deck.rateStep.cancel()
        p.startAt(pos, inMs) { landed ->
            SyncLog.log { "${deck.name} startAt $why landed=$landed pos=${f1(p.positionMs)}" }
            if (landed) tick()
        }
        deck.seekAt = now()
        deck.seeks++
        deck.landing = SeekLanding(deck.seekAt, why, 0.0, false)
        deck.landingScheduled = true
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
        SyncLog.log { "${deck.name} seek $why from=${f1(p.positionMs)} to=${f1(pos)} lead=${f1(deck.lead.ms)} buffered=$buffered" }
        deck.rateStep.cancel()
        p.seek(pos) { landed ->
            SyncLog.log { "${deck.name} seek $why landed=$landed pos=${f1(p.positionMs)}" }
            if (landed) tick()
        }
        deck.seekAt = now()
        deck.seeks++
        deck.landing = if (measure) SeekLanding(deck.seekAt, why, deck.lead.ms, buffered) else null
        deck.landingScheduled = false
    }

    /** What the engine is doing, for the debug overlay and tests. */
    fun debug(): SyncDebug {
        val d = active
        val t = state?.let { effectiveState(it, serverNow()) }?.timeline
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
            preloaded = decks.filter { it !== d && it !== switch?.from }.mapNotNull { it.src },
            lastError = lastError,
            audioOnly = audioOnly,
            switching = switch?.let { sw ->
                SyncDebug.Switching(
                    from = sw.from.src,
                    to = sw.to.src,
                    fading = sw.fadeEndsAt != null,
                    toDriftMs = if (t != null) heardDrift(sw.to.player, positionAt(t, serverNow())) else null,
                )
            },
            fallback = fallback.toSet(),
        )
    }
}

/**
 * A snapshot of the [SyncEngine] for the debug overlay (offset and RTT come from the clock sync).
 *
 * @property driftMs what is heard minus where the timeline is (position − output latency − timeline), ms
 * @property preloaded the sources loaded on the other players (the next entry; not a switch's outgoing one)
 * @property audioOnly the listener's audio-only mode ([SyncEngine.audioOnly])
 * @property switching the video ↔ audio-only switch in progress, if any
 * @property fallback the items whose original was given up (they play `audio.m4a`)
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
    val audioOnly: Boolean = false,
    val switching: Switching? = null,
    val fallback: Set<String> = emptySet(),
) {
    /** A switch in progress: [from] audible until the crossfade, [to] following the timeline at gain 0 until then. */
    data class Switching(val from: PlaySource?, val to: PlaySource?, val fading: Boolean, val toDriftMs: Double?)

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

private const val PLAYER_ERROR_PREFIX = "player: "

/** Sync actions that repeat while all is well (not logged on change; the status line covers them). */
private val QUIET_ACTIONS = setOf("steady", "nudge", "settling")

/**
 * A player error's line on the debug screen: `player: NETWORK`, `player: HTTP 403`, and for an output that couldn't
 * start `player: No audio output device`. Never the error's message (only the platform's log gets that).
 */
internal fun playerErrorText(e: PlayerError): String = when (e.kind) {
    PlayerError.Kind.AUDIO_OUTPUT -> PLAYER_ERROR_PREFIX + "No audio output device"
    else -> "$PLAYER_ERROR_PREFIX${e.kind} ${e.httpStatus ?: ""}".trim()
}
