package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.AutoplayStopped
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.Presence
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.SkipVotes
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlin.math.ceil

/**
 * The Queue tab's two lists (`panels.ts` `queueSections`): Requests (manually added) and From Playlist
 * (autoplay), each in play order. [all] is the whole queue in play order.
 */
data class QueueSections(
    val requests: List<WaitingEntry> = emptyList(),
    val fromPlaylist: List<WaitingEntry> = emptyList(),
    val all: List<WaitingEntry> = emptyList(),
) {
    val isEmpty: Boolean get() = all.isEmpty()

    companion object {
        val EMPTY = QueueSections()

        /** Splits [queue] by section; an entry without a known `autoplay` section is a request. */
        fun of(queue: List<WaitingEntry>): QueueSections {
            val requests = ArrayList<WaitingEntry>()
            val fromPlaylist = ArrayList<WaitingEntry>()
            for (e in queue) (if (e.section == QueueSection.AUTOPLAY) fromPlaylist else requests).add(e)
            return QueueSections(requests, fromPlaylist, queue)
        }
    }
}

/**
 * Where the room's timeline is at one moment ([RoomView.position]).
 *
 * - [positionMs] is [positionAt] exactly (what the sync engine aims for).
 * - [msUntilStart] is positive during a delayed start or a gap between entries (rooms.md#transitions):
 *   the entry is current but silent at 0 until then ([starting]).
 * - [shownMs] is what a progress bar shows: the position clamped to 0 and to the duration.
 */
data class RoomPosition(
    /** The timeline's entry (the current entry); null while idle. */
    val entryId: String?,
    /** [TimelineState]; unknown states count as paused. */
    val state: String,
    val positionMs: Double,
    val msUntilStart: Double,
    /** The current entry's length, when known. */
    val durationMs: Long?,
) {
    val playing: Boolean get() = state == TimelineState.PLAYING
    val idle: Boolean get() = state == TimelineState.IDLE || entryId == null

    /** Playing, but the entry's start is still ahead (silent at 0 until then). */
    val starting: Boolean get() = playing && msUntilStart > 0.0

    val shownMs: Double
        get() {
            val d = durationMs
            val p = maxOf(0.0, positionMs)
            return if (d != null && d > 0) minOf(p, d.toDouble()) else p
        }
}

/**
 * The room as the view models see it: the socket's [RoomState] (full state with the deltas applied)
 * with the queue split into its sections. Everything is the server's word; the rights in [you] only
 * decide what to offer, the server enforces them.
 */
data class RoomView(
    val version: Long,
    val room: RoomInfo,
    val timeline: Timeline,
    /** The entry playing, paused or about to start; null while idle. */
    val current: CurrentEntry?,
    val queue: QueueSections,
    /** Pending suggestions, oldest first. */
    val suggestions: List<WaitingEntry>,
    /** The last plays, latest first. */
    val history: List<RoomHistoryEntry>,
    /** Vote mode with vote-skip on. */
    val skipVotes: SkipVotes?,
    val presence: Presence,
    /** The active program outputs with their status and estimated delays. */
    val outputs: List<OutputView>,
) {
    /** What this socket may do here (`room.you`). */
    val you: RoomStateYou get() = room.you
    val settings: RoomSettings get() = room.settings

    /** Set while autoplay has stopped topping up the queue. */
    val autoplayStopped: AutoplayStopped? get() = room.autoplayStopped

    /** Where the timeline is at [serverNowMs] (server clock). */
    fun position(serverNowMs: Double): RoomPosition = RoomPosition(
        entryId = timeline.entryId ?: current?.entryId,
        state = timeline.state,
        positionMs = positionAt(timeline, serverNowMs),
        msUntilStart = msUntilStart(timeline, serverNowMs),
        durationMs = current?.item?.durationMs,
    )

    companion object {
        fun of(state: RoomState): RoomView = RoomView(
            version = state.version,
            room = state.room,
            timeline = state.timeline,
            current = state.current,
            queue = QueueSections.of(state.queue),
            suggestions = state.suggestions,
            history = state.history,
            skipVotes = state.skipVotes,
            presence = state.presence,
            outputs = state.outputs,
        )
    }
}

/**
 * The room state store: the latest [RoomView] and each of its parts as a [StateFlow], so a view model
 * only hears about the part it shows (each flow changes only when its part does). [view] is the
 * consistent snapshot; the part flows are set one after another right after it.
 *
 * [update] is called by one thread at a time (the room connection's dispatcher, [RoomClient]); the flows
 * and [position] may be read from anywhere. [serverNow] is the server's clock as clock sync estimates it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomStore(private val serverNow: () -> Double) {
    private val mutableView = MutableStateFlow<RoomView?>(null)
    private val mutableRoom = MutableStateFlow<RoomInfo?>(null)
    private val mutableYou = MutableStateFlow<RoomStateYou?>(null)
    private val mutableTimeline = MutableStateFlow<Timeline?>(null)
    private val mutableCurrent = MutableStateFlow<CurrentEntry?>(null)
    private val mutableQueue = MutableStateFlow(QueueSections.EMPTY)
    private val mutableSuggestions = MutableStateFlow<List<WaitingEntry>>(emptyList())
    private val mutableHistory = MutableStateFlow<List<RoomHistoryEntry>>(emptyList())
    private val mutableSkipVotes = MutableStateFlow<SkipVotes?>(null)
    private val mutablePresence = MutableStateFlow(Presence())
    private val mutableOutputs = MutableStateFlow<List<OutputView>>(emptyList())

    /** The whole room; null until the first state after a join, and after a kick. */
    val view: StateFlow<RoomView?> = mutableView.asStateFlow()

    /** The room's name, settings, control mode and rights (`state.room`). */
    val room: StateFlow<RoomInfo?> = mutableRoom.asStateFlow()

    /** What this socket may do (`room.you`): role, `canVote`, `canRequest`, …, restriction. */
    val you: StateFlow<RoomStateYou?> = mutableYou.asStateFlow()
    val timeline: StateFlow<Timeline?> = mutableTimeline.asStateFlow()
    val current: StateFlow<CurrentEntry?> = mutableCurrent.asStateFlow()
    val queue: StateFlow<QueueSections> = mutableQueue.asStateFlow()
    val suggestions: StateFlow<List<WaitingEntry>> = mutableSuggestions.asStateFlow()
    val history: StateFlow<List<RoomHistoryEntry>> = mutableHistory.asStateFlow()
    val skipVotes: StateFlow<SkipVotes?> = mutableSkipVotes.asStateFlow()
    val presence: StateFlow<Presence> = mutablePresence.asStateFlow()
    val outputs: StateFlow<List<OutputView>> = mutableOutputs.asStateFlow()

    /**
     * The timeline as it was a while ago, for requests-only mode ([requestsOnly]): every state is
     * pushed as it arrives (dated by its anchor or by the server clock then), and forgotten on a kick.
     */
    val delayed: DelayedTimeline<CurrentEntry?> = DelayedTimeline()

    /** Takes a new state (null: none, e.g. after a kick). */
    fun update(state: RoomState?) {
        val v = state?.let { RoomView.of(it) }
        if (v != null) delayed.push(v.timeline, v.current, serverNow()) else delayed.clear()
        mutableView.value = v
        mutableRoom.value = v?.room
        mutableYou.value = v?.you
        mutableTimeline.value = v?.timeline
        mutableCurrent.value = v?.current
        mutableQueue.value = v?.queue ?: QueueSections.EMPTY
        mutableSuggestions.value = v?.suggestions ?: emptyList()
        mutableHistory.value = v?.history ?: emptyList()
        mutableSkipVotes.value = v?.skipVotes
        mutablePresence.value = v?.presence ?: Presence()
        mutableOutputs.value = v?.outputs ?: emptyList()
    }

    /** The server's clock now (epoch ms, as clock sync estimates it). */
    fun serverNowMs(): Double = serverNow()

    /** Where the timeline is at [serverNowMs] (now by default); null without a state. */
    fun position(serverNowMs: Double = serverNow()): RoomPosition? = mutableView.value?.position(serverNowMs)

    /**
     * What requests-only mode shows at [serverNowMs]: the timeline and entry as they were the active
     * output's delay plus [nudgeMs] ago ([RequestsOnlyDelay]); null without a state. Before the first
     * change that old, it is the state received on joining.
     */
    fun requestsOnly(nudgeMs: Long, serverNowMs: Double = serverNow()): RequestsOnlyNow? {
        val v = mutableView.value ?: return null
        return requestsOnlyAt(v, nudgeMs, serverNowMs)
    }

    private fun requestsOnlyAt(v: RoomView, nudgeMs: Long, serverNowMs: Double): RequestsOnlyNow {
        val delay = RequestsOnlyDelay.of(v.outputs, v.settings, nudgeMs)
        val t = serverNowMs - delay.totalMs
        val then = delayed.atTime(t)
        val timeline = then?.timeline ?: v.timeline
        val current = if (then != null) then.value else v.current
        val position = RoomPosition(
            entryId = timeline.entryId ?: current?.entryId,
            state = timeline.state,
            positionMs = positionAt(timeline, t),
            msUntilStart = msUntilStart(timeline, t),
            durationMs = current?.item?.durationMs,
        )
        return RequestsOnlyNow(current, timeline, position, delay)
    }

    /**
     * Requests-only mode's progress bar and entry ([requestsOnly]) for the nudge in [nudgeMs]: at once on
     * every state or nudge change, then every [periodMs] while the delayed timeline plays, and right when
     * a change received earlier comes into effect (a skip shows up the delay after it happened). Repeats
     * are left out.
     */
    fun requestsOnlyPositions(nudgeMs: Flow<Long>, periodMs: Long = 250): Flow<RequestsOnlyNow?> {
        require(periodMs > 0) { "periodMs must be positive" }
        return combine(mutableView, nudgeMs) { v, n -> v to n }.flatMapLatest<Pair<RoomView?, Long>, RequestsOnlyNow?> { (v, n) ->
            if (v == null) {
                flowOf<RequestsOnlyNow?>(null)
            } else {
                flow<RequestsOnlyNow?> {
                    while (true) {
                        val now = serverNow()
                        val r = requestsOnlyAt(v, n, now)
                        emit(r)
                        val t = now - r.delay.totalMs
                        val untilChange = delayed.nextChangeAfter(t)?.let { it - t }
                        val p = r.position
                        val untilStart = if (p.starting) p.msUntilStart else null
                        val wait = listOfNotNull(
                            if (p.playing) periodMs.toDouble() else null,
                            untilChange,
                            untilStart,
                        ).minOrNull() ?: break
                        delay(ceil(wait).toLong().coerceIn(1, periodMs))
                    }
                }
            }
        }.distinctUntilChanged()
    }

    /**
     * The position for a progress bar: at once on every state change, then every [periodMs] while the
     * timeline plays (and right at a delayed start). A paused or idle timeline emits once. Repeats are
     * left out.
     */
    fun positions(periodMs: Long = 250): Flow<RoomPosition?> {
        require(periodMs > 0) { "periodMs must be positive" }
        return mutableView.flatMapLatest<RoomView?, RoomPosition?> { v ->
            if (v == null) {
                flowOf<RoomPosition?>(null)
            } else {
                flow<RoomPosition?> {
                    while (true) {
                        val p = v.position(serverNow())
                        emit(p)
                        if (!p.playing) break
                        val wait = if (p.starting) minOf(periodMs, ceil(p.msUntilStart).toLong().coerceAtLeast(1)) else periodMs
                        delay(wait)
                    }
                }
            }
        }.distinctUntilChanged()
    }
}
