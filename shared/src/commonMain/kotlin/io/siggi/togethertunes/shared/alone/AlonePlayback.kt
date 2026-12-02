package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.sync.SourceChoice
import io.siggi.togethertunes.shared.sync.SourceResolver
import io.siggi.togethertunes.shared.time.Cancellable
import io.siggi.togethertunes.shared.time.Scheduler
import kotlin.math.abs
import kotlin.math.pow

/**
 * Plays local alone mode ([AloneSession]) on one [PlatformPlayer]. The room sync engine isn't involved:
 * there is nobody to stay in sync with, so nothing is corrected by rate or by seeking while it plays.
 *
 * - **The player follows the local timeline** on every change of it: a new current entry loads (at the
 *   timeline's position) and plays or pauses with it; a seek, play, pause or skip is done on the player.
 * - **While it plays, the timeline is held to the player** ([AloneSession.hold]): when the player
 *   buffers, is still loading or seeking, or its position has wandered more than [HOLD_DRIFT_MS] from the
 *   timeline's, the timeline is re-anchored where the player is. So a slow connection pauses the song
 *   instead of skipping parts of it, and the progress bar shows what is heard.
 * - **The end** ([PlayerEvent.Ended], or the player reporting `ended`) ends the entry
 *   ([AloneSession.ended]); a source that fails to load is skipped ([AloneSession.failed]), and so is an
 *   entry with no source at all.
 * - The position is saved every [CHECKPOINT_MS] while playing ([AloneSession.checkpoint]).
 *
 * Media come from [sources], the same [SourceResolver] a room uses: local copies when there are some,
 * otherwise streamed (bearer header or signed URLs; the listen controller supplies it, A3/A10).
 *
 * Runs on the player's thread: [start], [stop], [audioOnly] and [volume] are called from it, [scheduler]
 * runs its timers there, and the session is used from the same thread.
 */
class AlonePlayback(
    private val session: AloneSession,
    private val factory: PlatformPlayerFactory,
    private val sources: SourceResolver,
    private val scheduler: Scheduler,
    private val now: () -> Double,
    /**
     * Whether an entry whose source isn't there yet should wait for it rather than be skipped: signed URLs
     * still being fetched ([io.siggi.togethertunes.shared.listen.SignedMediaUrls]). Asked again every tick.
     */
    private val waitForSource: (entryId: String, item: io.siggi.togethertunes.shared.api.model.RoomItem) -> Boolean = { _, _ -> false },
    /**
     * Whether an item has to play as audio whatever [audioOnly] says: offline, a video whose video file isn't on the
     * device but whose audio is ([io.siggi.togethertunes.shared.offline.Availability.audioOnly]). Asked every tick, so
     * the connection going switches a streamed video to its local audio at the position it is at.
     */
    private val audioOnlyFor: (io.siggi.togethertunes.shared.api.model.RoomItem) -> Boolean = { false },
) {
    private var player: PlatformPlayer? = null
    private var loadedEntry: String? = null
    private var loadedSource: MediaSource? = null
    private var loadedGainDb = 0.0
    private var seenTimeline: Timeline? = null
    private var seekTarget: Double? = null

    /** After a load or a seek: re-anchor the timeline once the player runs, so it starts where the player did. */
    private var anchorWhenRunning = false
    private var tickTimer: Cancellable? = null
    private var soonTimer: Cancellable? = null
    private var lastCheckpoint = Double.NEGATIVE_INFINITY
    private var running = false

    /** The listener's audio-only choice: a change reloads the current entry at its position. */
    var audioOnly: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            soon()
        }

    /** The listener's volume, 0..1 (linear). */
    var volume: Double = 1.0
        set(value) {
            field = value.coerceIn(0.0, 1.0)
            applyGain()
        }

    /** The player in use, or null before [start] / after [stop]. */
    val activePlayer: PlatformPlayer? get() = player

    private val listener = PlayerListener { p, event ->
        if (p !== player) return@PlayerListener
        when (event) {
            is PlayerEvent.Ended -> loadedEntry?.let { entry -> session.ended(entry) }
            is PlayerEvent.Error -> loadedEntry?.let { entry -> session.failed(entry) }
            else -> soon()
        }
    }

    /** Starts following the session. */
    fun start() {
        if (running) return
        running = true
        session.onChange = { soon() }
        val p = factory.create()
        p.listener = listener
        player = p
        tick()
    }

    /** Stops: the player is released and the position saved. */
    fun stop() {
        if (!running) return
        running = false
        session.onChange = null
        tickTimer?.cancel()
        soonTimer?.cancel()
        tickTimer = null
        soonTimer = null
        session.checkpoint()
        player?.let {
            it.listener = null
            it.release()
        }
        player = null
        loadedEntry = null
        loadedSource = null
        seenTimeline = null
    }

    private fun soon() {
        if (!running || soonTimer != null) return
        soonTimer = scheduler.schedule(0.0) {
            soonTimer = null
            tick()
        }
    }

    private fun tick() {
        if (!running) return
        tickTimer?.cancel()
        tickTimer = scheduler.schedule(TICK_MS) {
            tickTimer = null
            tick()
        }
        val p = player ?: return
        val cur = session.currentEntry
        val t = session.currentTimeline
        if (cur == null || t.state == TimelineState.IDLE || t.entryId != cur.entryId) {
            if (loadedEntry != null) p.unload()
            loadedEntry = null
            loadedSource = null
            seenTimeline = t
            return
        }
        val target = positionAt(t, now())
        val source = sources.sourceFor(cur.entryId, cur.item, choiceFor(cur.item))
        if (source == null) {
            if (!waitForSource(cur.entryId, cur.item)) session.failed(cur.entryId)
            return
        }
        if (loadedEntry != cur.entryId || loadedSource != source.media) {
            // a new entry, or the other file of the same one (audio-only switch): from where the timeline is
            val sameEntry = loadedEntry == cur.entryId
            val from = if (sameEntry && p.readyState >= ReadyState.METADATA) p.positionMs else target
            loadedEntry = cur.entryId
            loadedSource = source.media
            loadedGainDb = source.gainDb
            p.load(source.media, from)
            applyGain()
            if (t.state == TimelineState.PLAYING) p.play()
            seekTarget = null
            anchorWhenRunning = true
            seenTimeline = t
            if (sameEntry) {
                session.hold(cur.entryId, from)
                seenTimeline = session.currentTimeline
            }
            return
        }
        if (t != seenTimeline) {
            // the user moved the timeline (seek, play, pause, previous to the start): the player follows
            seenTimeline = t
            if (abs(p.positionMs - target) > SEEK_THRESHOLD_MS) {
                seekTarget = target
                anchorWhenRunning = true
                p.seek(target)
            }
            if (t.state == TimelineState.PLAYING) p.play() else p.pause()
            return
        }
        if (p.ended) {
            session.ended(cur.entryId)
            return
        }
        if (p.error != null) {
            session.failed(cur.entryId)
            return
        }
        if (t.state == TimelineState.PLAYING) {
            if (p.paused) p.play()
            if (!p.seeking) seekTarget = null
            // where the player is: a seek still running reports the old position, so its target
            val at = if (p.seeking) seekTarget ?: p.positionMs else p.positionMs
            val stalled = p.readyState < ReadyState.READY || p.seeking
            val anchor = anchorWhenRunning && !stalled && !p.paused
            if (anchor) anchorWhenRunning = false
            if (stalled || anchor || abs(at - target) > HOLD_DRIFT_MS) {
                session.hold(cur.entryId, at)
                seenTimeline = session.currentTimeline
            }
            val n = now()
            if (n - lastCheckpoint >= CHECKPOINT_MS) {
                lastCheckpoint = n
                session.checkpoint()
            }
        } else if (!p.paused) {
            p.pause()
        }
    }

    /** The file choice for [item]: the listener's audio-only, or audio where only that is on the device offline. */
    fun choiceFor(item: io.siggi.togethertunes.shared.api.model.RoomItem): SourceChoice =
        SourceChoice(audioOnly = audioOnly || audioOnlyFor(item))

    private fun applyGain() {
        player?.gain = volume * 10.0.pow(loadedGainDb / 20.0)
    }

    companion object {
        /** How often the player is looked at. */
        const val TICK_MS = 250.0

        /** A timeline change farther than this from the player's position is a seek. */
        const val SEEK_THRESHOLD_MS = 250.0

        /** While playing, a player this far from the timeline re-anchors it (the timeline follows). */
        const val HOLD_DRIFT_MS = 500.0

        /** How often the position is saved while playing. */
        const val CHECKPOINT_MS = 5000.0
    }
}
