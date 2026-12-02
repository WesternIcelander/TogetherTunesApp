package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.alone.AloneCopy
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.room.ForkPlay
import io.siggi.togethertunes.shared.room.RoomFork
import io.siggi.togethertunes.shared.room.RoomLink
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.time.Cancellable
import io.siggi.togethertunes.shared.time.CoroutineScheduler
import io.siggi.togethertunes.shared.time.Scheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A room connection ([inner], the room socket) that keeps playing while the connection is lost (PLAN.md A10 "Offline
 * detection and the room fork"): [state] is the server's state while connected, and the read-only [RoomFork] of the
 * last state once the socket drops after having been joined. The listen controller plays whatever [state] says, so
 * the fork plays with the usual sync engine, and the room's screens show it.
 *
 * - **The fork starts at once** when the connection is lost (playback just continues) and ends on reconnect: once
 *   joined again, as soon as the server's state comes (or after [freshStateMs] if it came before the join's answer or
 *   is unchanged), [state] is the server's again and the engine syncs to it, jumping to whatever the room plays now.
 * - [link]: LIVE, RECONNECTING (the fork plays) or WAITING (the fork ran out: "Waiting for the connection…").
 * - [local] says whether an entry has a complete local copy (null: still looked up; call [localChanged] when an
 *   answer comes); entries without one are skipped. [failed] skips the fork's current entry when its file can't be
 *   played here. [onPlayed] gets the songs the fork played to their end (queued as offline plays).
 * - [forkCopy]: what "Switch to alone mode" takes: the fork's current song at its position and the rest of its
 *   queue (both sections).
 * - A kick (the state null) ends everything: no fork.
 *
 * Runs on [scope]'s dispatcher (the players' thread), like the controller: call every method from it.
 */
class ForkingRoom(
    private val inner: ListenRoom,
    private val scope: CoroutineScope,
    private val scheduler: Scheduler = CoroutineScheduler(scope),
    private val freshStateMs: Double = FRESH_STATE_MS,
) : ListenRoom {
    /** Whether an entry has a complete copy on the device (null: still being looked up). */
    var local: (entryId: String, item: RoomItem) -> Boolean? = { _, _ -> false }

    /** A song the fork played to its end. */
    var onPlayed: ((ForkPlay) -> Unit)? = null

    private val mutableState = MutableStateFlow(inner.state.value)
    private val mutableLink = MutableStateFlow(RoomLink.LIVE)
    private val jobs = ArrayList<Job>()
    @kotlin.concurrent.Volatile
    private var fork: RoomFork? = null
    private var timer: Cancellable? = null
    private var freshTimer: Cancellable? = null
    private var joinedOnce = false

    /** When (server clock) each item's file last failed here: not local for a fork (from [FAILED_RECENTLY_MS] before it). */
    private val failedAt = HashMap<String, Double>()

    /** A state came from the server since the connection was lost (the rejoin's). */
    private var freshSinceLoss = false
    private var started = false
    private var closed = false

    override val state: StateFlow<RoomState?> = mutableState.asStateFlow()

    /** Live, reconnecting (the fork plays) or waiting (the fork ran out). */
    val link: StateFlow<RoomLink> = mutableLink.asStateFlow()

    override val connected: StateFlow<Boolean> get() = inner.connected
    override val soundHolder: StateFlow<SoundHolder> get() = inner.soundHolder
    override val mode: StateFlow<RoomMode> get() = inner.mode
    override val clockEstimate: StateFlow<ClockEstimate?> get() = inner.clockEstimate

    override fun serverNow(): Double = inner.serverNow()

    override suspend fun setMode(mode: RoomMode) = inner.setMode(mode)

    override fun moveSoundHere() = inner.moveSoundHere()

    override fun checkConnection() = inner.checkConnection()

    /** Starts following the room connection. */
    fun start() {
        if (started || closed) return
        started = true
        jobs += scope.launch { inner.state.collect { onInnerState(it) } }
        jobs += scope.launch { inner.connected.collect { onConnected(it) } }
    }

    /** A lookup was answered: a fork waiting for one goes on. */
    fun localChanged() {
        if (fork != null) step()
    }

    /**
     * The file of [itemId] couldn't be played: while forked, the current entry is skipped at once (the next local one
     * plays), and an upcoming one (a player loading it ahead) is skipped when it comes. A failure shortly before the
     * connection was lost (the network going) counts for the fork too.
     */
    fun failed(itemId: String) {
        failedAt[itemId] = serverNow()
        val f = fork ?: return
        if (f.state.current?.item?.id != itemId) return
        report(f.skipCurrent(serverNow()))
        publish()
    }

    /**
     * The fork now as local alone mode's starting point ("Switch to alone mode"): its current song at its position
     * (playing or paused as it is) and the rest of its queue, Requests and From Playlist; null while not forked.
     */
    fun forkCopy(): AloneCopy? {
        val s = fork?.state ?: return null
        val cur = s.current
        val position = if (cur == null) {
            0L
        } else {
            val p = maxOf(0.0, positionAt(s.timeline, serverNow())).toLong()
            val d = cur.item.durationMs
            if (d != null && d >= 0) minOf(p, d) else p
        }
        return AloneCopy(
            current = cur?.item,
            positionMs = position,
            playing = cur != null && s.timeline.state == TimelineState.PLAYING,
            queue = s.queue.map { it.item },
        )
    }

    /** Stops following (the caller closes [inner]). */
    fun close() {
        if (closed) return
        closed = true
        for (j in jobs) j.cancel()
        jobs.clear()
        timer?.cancel()
        freshTimer?.cancel()
        fork = null
    }

    private fun onInnerState(s: RoomState?) {
        if (closed) return
        if (s == null) {
            // Kicked (or not joined yet): nothing to fork.
            endFork()
            mutableState.value = null
            return
        }
        if (fork == null) {
            mutableState.value = s
            return
        }
        freshSinceLoss = true
        if (inner.connected.value) goLive()
    }

    private fun onConnected(connected: Boolean) {
        if (closed) return
        if (connected) {
            joinedOnce = true
            if (fork == null) return
            if (freshSinceLoss) {
                goLive()
            } else {
                freshTimer?.cancel()
                freshTimer = scheduler.schedule(freshStateMs) {
                    freshTimer = null
                    if (!closed && fork != null && inner.connected.value) goLive()
                }
            }
            return
        }
        freshTimer?.cancel()
        freshTimer = null
        val last = inner.state.value
        if (fork != null || !joinedOnce || last == null) return
        // Lost: the fork continues from the last state at once.
        freshSinceLoss = false
        val since = serverNow() - FAILED_RECENTLY_MS
        failedAt.entries.removeAll { it.value < since }
        fork = RoomFork(last) { entryId, item -> if (item.id in failedAt) false else local(entryId, item) }
        step()
    }

    private fun goLive() {
        endFork()
        mutableState.value = inner.state.value
    }

    private fun endFork() {
        fork = null
        timer?.cancel()
        timer = null
        freshTimer?.cancel()
        freshTimer = null
        mutableLink.value = RoomLink.LIVE
    }

    /** Moves the fork on to now and waits for its next change. */
    private fun step() {
        val f = fork ?: return
        report(f.advance(serverNow()))
        publish()
    }

    private fun publish() {
        val f = fork ?: return
        mutableState.value = f.state
        mutableLink.value = if (f.ranOut) RoomLink.WAITING else RoomLink.RECONNECTING
        timer?.cancel()
        timer = null
        val at = f.nextChangeAt() ?: return
        timer = scheduler.schedule(at - serverNow()) {
            timer = null
            if (!closed && fork === f) step()
        }
    }

    private fun report(plays: List<ForkPlay>) {
        for (p in plays) onPlayed?.invoke(p)
    }

    companion object {
        /** How long after the rejoin the fork waits for the server's state before following the one it has. */
        const val FRESH_STATE_MS = 3000.0

        /** A file that failed this long before the connection was lost still counts as failed for the fork. */
        const val FAILED_RECENTLY_MS = 60_000.0
    }
}
