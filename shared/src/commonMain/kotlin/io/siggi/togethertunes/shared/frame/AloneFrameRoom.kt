package io.siggi.togethertunes.shared.frame

import io.siggi.togethertunes.shared.alone.AlonePlayback
import io.siggi.togethertunes.shared.alone.AloneSession
import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.alone.LOCAL_ALONE_ROOM_ID
import io.siggi.togethertunes.shared.alone.LocalPlay
import io.siggi.togethertunes.shared.alone.roomItemOf
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.listen.PlaybackCache
import io.siggi.togethertunes.shared.offline.Availability
import io.siggi.togethertunes.shared.offline.NOT_ON_DEVICE
import io.siggi.togethertunes.shared.offline.OFFLINE_CODE
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.sync.SourceResolver
import io.siggi.togethertunes.shared.time.CoroutineScheduler
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.concurrent.Volatile

/**
 * Where local alone mode's media come from: the [resolver] (local copies, the range cache, bearer header or signed
 * URLs), whether an entry without a source yet should [waitForSource] (signed URLs or a local lookup still on their
 * way), [clear] when the playback stops, and the [cache] that pre-caches the next queue entries (PLAN.md A10; null:
 * none).
 */
class AloneMedia(
    val resolver: SourceResolver,
    val waitForSource: (entryId: String, item: RoomItem) -> Boolean = { _, _ -> false },
    val clear: () -> Unit = {},
    val cache: PlaybackCache? = null,
)

/**
 * Local alone mode as the frame's room (CLAUDE.md "Alone mode is local"; PLAN.md A2/A6): the device's own
 * [AloneSession] played by an [AlonePlayback] on the platform's players, shown like a room (its state says
 * `room.alone`, so the panel says "On your own" and has no Leave).
 *
 * The room actions the frame sends (`play`, `pause`, `seek`, `next`, `previous`, `queue.remove`,
 * `queue.move`, `queue.request`) and adding songs ([queueItem], [addPlaylist]) are done on the session.
 * Nothing goes to the server. The session and the playback live on the players' thread ([dispatcher]; null:
 * the caller's, the main thread on Android and Apple), so every call is passed there; [state] can be read
 * anywhere. [start] begins playing, [close] stops (the position is saved) and leaves the session to the
 * [io.siggi.togethertunes.shared.alone.RoomSwitcher], which uses it on the same thread.
 */
class AloneFrameRoom(
    private val session: AloneSession,
    private val players: PlatformPlayerFactory,
    /** Makes the media sources on the players' scope (signed URLs fetch there). */
    private val media: (CoroutineScope) -> AloneMedia,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher? = null,
    private val now: () -> Double = MonotonicClock::nowMs,
    /**
     * What can play on this device now (PLAN.md A10 "Alone mode offline"; null: everything, always online). The
     * session is told of every change ([AloneSession.availabilityChanged]); songs that aren't on the device can't be
     * added offline, and a video whose video file isn't here plays as audio.
     */
    private val availability: StateFlow<Availability>? = null,
) : FrameRoom {
    private val playerScope: CoroutineScope = dispatcher?.let { CoroutineScope(SupervisorJob() + it) } ?: CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private var playback: AlonePlayback? = null
    @Volatile
    private var sources: AloneMedia? = null
    private var cacheJob: Job? = null

    @Volatile
    private var closed = false

    private val mutableMode = MutableStateFlow(RoomMode.LISTEN)
    private val mutableAudioOnly = MutableStateFlow(false)
    private val mutableToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
    private val mutableLoads = MutableStateFlow(true)
    private var gain = 1.0
    private var muted = false

    override val ref: String = LOCAL_ALONE_ROOM_ID
    override val state: StateFlow<RoomState?> = session.state
    override val stopped: StateFlow<String?> = MutableStateFlow(null)
    override val mode: StateFlow<RoomMode> = mutableMode.asStateFlow()
    override val forcedRequestsOnly: StateFlow<Boolean> = MutableStateFlow(false)
    override val audioOnly: StateFlow<Boolean> = mutableAudioOnly.asStateFlow()
    override val audioOnlyToggle: StateFlow<AudioOnlyToggle> = mutableToggle.asStateFlow()
    override val loadsMedia: StateFlow<Boolean> = mutableLoads.asStateFlow()

    /** The sidebar's dots and the device's play history, on the session (its setters on the players' thread). */
    override val localAutoplay: LocalAutoplay = object : LocalAutoplay {
        override val playlists: StateFlow<Set<String>> = session.autoplayPlaylists
        override val plays: StateFlow<List<LocalPlay>> = session.localPlays

        override fun setPlaylists(ids: Set<String>) = onPlayerThread { if (!closed) session.setAutoplayPlaylists(ids) }

        override fun setSongs(playlistId: String, items: List<RoomItem>) =
            onPlayerThread { if (!closed) session.setAutoplaySongs(playlistId, items) }
    }

    init {
        if (availability != null) {
            playerScope.launch {
                availability.drop(1).collect { if (!closed) session.availabilityChanged() }
            }
        }
    }

    /** Starts playing the local state (paused stays paused). */
    fun start() = onPlayerThread { startPlayback() }

    private fun startPlayback() {
        if (closed || playback != null) return
        val m = media(playerScope)
        sources = m
        val p = AlonePlayback(
            session, players, m.resolver, CoroutineScheduler(playerScope), now, m.waitForSource,
            audioOnlyFor = { item -> availability?.value?.audioOnly(item) == true },
        )
        p.audioOnly = mutableAudioOnly.value
        p.volume = if (muted) 0.0 else gain
        playback = p
        p.start()
        val cache = m.cache
        if (cache != null) {
            cacheJob = playerScope.launch { session.state.collect { refreshCache() } }
        }
    }

    /** The next queue entries are pre-cached as the playback would choose their files (on the players' thread). */
    private fun refreshCache() {
        val m = sources ?: return
        val p = playback ?: return
        m.cache?.update(session.state.value) { entryId, item -> m.resolver.sourceFor(entryId, item, p.choiceFor(item)) }
    }

    private fun stopPlayback() {
        cacheJob?.cancel()
        cacheJob = null
        sources?.cache?.close()
        playback?.stop()
        playback = null
        sources?.clear?.invoke()
        sources = null
    }

    override fun serverNow(): Double = now()

    override suspend fun send(msg: JsonObject): Boolean {
        if (closed) return false
        return onSession { apply(msg) }
    }

    override suspend fun request(msg: JsonObject): JsonObject {
        if (closed) throw ApiException(0, "not_connected", NOT_CONNECTED)
        val ok = onSession { apply(msg) }
        if (!ok) throw ApiException(400, "not_possible_alone", NOT_POSSIBLE)
        return JsonObject(emptyMap())
    }

    override suspend fun queueItem(item: ItemSummary, how: DoubleClickAction): QueueOutcome {
        val roomItem = roomItemOf(item)
        if (availability?.value?.playable(item.id) == false) throw ApiException(0, OFFLINE_CODE, NOT_ON_DEVICE)
        return onSession {
            if (how == DoubleClickAction.PLAY_NOW) {
                if (!session.playNow(roomItem)) throw ApiException(422, "item_not_playable", CANT_PLAY)
                QueueOutcome.PLAYING
            } else {
                val r = session.add(listOf(roomItem))
                if (r.entryIds.isEmpty()) throw ApiException(422, "item_not_playable", CANT_PLAY)
                QueueOutcome.ADDED
            }
        }
    }

    override suspend fun addPlaylist(playlistId: String, items: List<ItemSummary>, shuffle: Boolean): AddAllOutcome {
        val list = items.map(::roomItemOf)
        val r = onSession { session.addAll(list, shuffle) }
        return AddAllOutcome(r.entryIds.size, suggested = false, leftOut = r.skipped)
    }

    override fun setAudioOnly(on: Boolean) {
        mutableAudioOnly.value = on
        mutableToggle.value = mutableToggle.value.copy(checked = on)
        onPlayerThread {
            playback?.audioOnly = on
            refreshCache()
        }
    }

    override fun setRequestsOnly(on: Boolean) {
        mutableMode.value = if (on) RoomMode.REMOTE else RoomMode.LISTEN
        mutableLoads.value = !on
        mutableToggle.value = mutableToggle.value.copy(enabled = !on)
        onPlayerThread { if (on) stopPlayback() else startPlayback() }
    }

    override fun setVolume(gain: Double, muted: Boolean) {
        this.gain = gain
        this.muted = muted
        onPlayerThread { playback?.volume = if (muted) 0.0 else gain }
    }

    override fun onForeground() = Unit

    override fun diagnostics(): List<String> = sources?.cache?.status?.value.orEmpty().map { it.line }

    override fun close() {
        if (closed) return
        closed = true
        onPlayerThread {
            stopPlayback()
            playerScope.cancel()
        }
    }

    /** A room action on the session; false when it doesn't apply (unknown, or nothing to act on). */
    private fun apply(msg: JsonObject): Boolean {
        when (msg.string("type")) {
            "play" -> session.play()
            "pause" -> session.pause()
            "next" -> session.next()
            "previous" -> session.previous()
            "seek" -> {
                val pos = (msg["positionMs"] as? JsonPrimitive)?.doubleOrNull ?: return false
                session.seek(pos)
            }
            "queue.remove" -> return session.remove(msg.string("entryId") ?: return false)
            "queue.request" -> return session.request(msg.string("entryId") ?: return false)
            "queue.move" -> {
                val ids = (msg["entryIds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: return false
                return session.move(ids, msg.string("beforeEntryId"), msg.string("section"))
            }
            else -> return false
        }
        return true
    }

    private suspend fun <T> onSession(block: () -> T): T =
        if (dispatcher == null) block() else withContext(dispatcher) { block() }

    private fun onPlayerThread(block: () -> Unit) {
        if (dispatcher == null) block() else playerScope.launch { block() }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    companion object {
        const val NOT_CONNECTED = "Not connected."
        const val NOT_POSSIBLE = "That can't be done on your own."
        const val CANT_PLAY = "This item can't be played."
    }
}

