package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.appHttpClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.websocket.WebSockets
import io.siggi.togethertunes.shared.alone.JoinedRoom
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.NewRequest
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.listen.ListenRoom
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.sync.ClockSync
import io.siggi.togethertunes.shared.time.CoroutineScheduler
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why the connection stopped for good ([RoomClient.kicked]). */
data class RoomKick(
    /** `room_not_found`, `room_deleted`, the code of a refused join (`403`/`404`), or [RoomConnection.SESSION_ENDED]. */
    val reason: String,
)

/** A `request.progress` stage of a request ([RoomClient.request]). */
fun interface RequestProgress {
    fun progress(stage: String, text: String)
}

/**
 * The room socket for one account, ready for the view models: a [RoomConnection] on Ktor with the
 * bearer token, run on its own serial dispatcher, plus [clock] (clock sync, measured on every join and
 * every 30 s), with everything it learns as flows.
 *
 * - [connect] opens the socket, authenticates it with the token from [tokens], joins [room] in [mode]
 *   (with [windowId], when given) and keeps it joined (reconnecting with the web's delays) until [close].
 * - [request] sends a room action and returns its `ack` (or throws the server's error as an
 *   [ApiException]; a [io.siggi.togethertunes.shared.api.NetworkException] when not connected).
 * - A `kicked` `session_ended`, a missing token or one the server refuses calls [onSessionEnded] with the
 *   token the socket used (the account session signs out, [io.siggi.togethertunes.shared.session.AccountSession.roomClient]).
 *
 * Every method may be called from any thread. Nothing here logs; the token never leaves the socket's
 * `auth` message (CLAUDE.md "Secrets").
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomClient(
    baseUrl: String,
    val room: String,
    mode: String,
    val windowId: String?,
    private val tokens: BearerTokenSource,
    engine: HttpClientEngine? = null,
    private val onSessionEnded: suspend (token: String?) -> Unit = {},
    /** Told when the socket joined (the server reached) or dropped / couldn't connect (PLAN.md A10). */
    private val reachability: io.siggi.togethertunes.shared.offline.ServerReachability? = null,
    /** This install as one of the person's devices, sent with the join (play on several devices); only with a [windowId]. */
    private val device: DeviceIdentity? = null,
) : JoinedRoom, ListenRoom {
    private val dispatcher = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val http: HttpClient = appHttpClient(engine) {
        install(WebSockets) {
            // Finds a dead connection (a phone that changed networks) within a minute or so.
            pingIntervalMillis = 20_000
        }
    }

    /** The token the current socket was opened with (for [onSessionEnded]). */
    private var lastToken: String? = null

    private val mutableState = MutableStateFlow<RoomState?>(null)
    private val mutableConnected = MutableStateFlow(false)
    private val mutableActor = MutableStateFlow<Actor?>(null)
    private val mutableIngest = MutableStateFlow<Map<String, IngestStatus>>(emptyMap())
    private val mutableSound = MutableStateFlow<Boolean?>(null)
    private val mutableSoundHolder = MutableStateFlow(initialSoundHolder(windowId))
    private val mutableHolderMuted = MutableStateFlow<Boolean?>(null)
    private val mutableDevices = MutableStateFlow<DeviceList?>(null)
    private val mutableRemoteMutes = MutableSharedFlow<Boolean>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Tells the person's other windows this window's listener mute while it holds the sound (`sound.muted`). */
    private val muteReport = HolderMuteReport()

    /** The listener's mute as last given to [reportMuted]. */
    private var listenerMuted = false
    private val mutableMode = MutableStateFlow(RoomMode.of(mode) ?: RoomMode.LISTEN)
    private val mutableKicked = MutableStateFlow<RoomKick?>(null)
    private val mutableRequests = MutableSharedFlow<NewRequest>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The room state (full `state` with the deltas applied); null until the first after a join, and after a kick. See also [store]. */
    override val state: StateFlow<RoomState?> = mutableState.asStateFlow()

    /** Connected and joined. */
    override val connected: StateFlow<Boolean> = mutableConnected.asStateFlow()

    /** Who the socket is (`identity`). */
    val actor: StateFlow<Actor?> = mutableActor.asStateFlow()

    /** The last `ingest` message's items, by item id. */
    val ingest: StateFlow<Map<String, IngestStatus>> = mutableIngest.asStateFlow()

    /** Whether this window holds the person's sound (`sound` / `sound.released`); null until told. */
    val sound: StateFlow<Boolean?> = mutableSound.asStateFlow()

    /**
     * Where the person's sound plays ([SoundHolder], one window with sound per person): UNKNOWN until the
     * socket says (nothing may be loaded meanwhile), HERE without a [windowId]. With the mode it decides
     * whether media are loaded at all ([loadsMedia]).
     */
    override val soundHolder: StateFlow<SoundHolder> = mutableSoundHolder.asStateFlow()

    /**
     * The listener mute of the window that holds the person's sound, while another window does (`sound {holder: false,
     * muted}`); null while unknown (nobody holds it, the holder hasn't reported yet, or this window holds it).
     */
    val holderMuted: StateFlow<Boolean?> = mutableHolderMuted.asStateFlow()

    /** The person's devices as this window sees them (`devices`, play on several devices); null until the socket says. */
    val devices: StateFlow<DeviceList?> = mutableDevices.asStateFlow()

    /** `sound.mute`: another window of the person mutes (`true`) or unmutes this one, which holds the sound. */
    val remoteMutes: SharedFlow<Boolean> = mutableRemoteMutes.asSharedFlow()

    /** The mode the socket is joined in (listen or requests-only, [setMode]). */
    override val mode: StateFlow<RoomMode> = mutableMode.asStateFlow()

    /** Set when the connection stopped for good. */
    override val kicked: StateFlow<RoomKick?> = mutableKicked.asStateFlow()

    /** `request.new` (owner and moderators). */
    val requests: SharedFlow<NewRequest> = mutableRequests.asSharedFlow()

    /**
     * The room state for the view models: the timeline and position, the current entry, the queue's
     * sections, suggestions, history, skip votes, presence, outputs and `you.*`, each as a `StateFlow`;
     * positions on the server clock as [clock] estimates it.
     */
    val store: RoomStore = RoomStore(serverNow = { clock.serverNow() })

    private val scheduler = CoroutineScheduler(scope)

    private val connection: RoomConnection = RoomConnection(
        room = room,
        mode = mode,
        events = object : RoomEvents {
            override fun state(state: RoomState) {
                mutableState.value = state
                store.update(state)
            }

            override fun connection(connected: Boolean) {
                if (connected) reachability?.reached() else reachability?.failed()
                mutableConnected.value = connected
                if (connected) clock.start() else clock.stop()
            }

            override fun kicked(reason: String, final: Boolean) {
                mutableConnected.value = false
                mutableState.value = null
                store.update(null)
                clock.stop()
                mutableKicked.value = RoomKick(reason)
                mutableDevices.value = null
                if (reason == RoomConnection.SESSION_ENDED) {
                    val token = lastToken
                    scope.launch { onSessionEnded(token) }
                }
            }

            override fun request(request: NewRequest) {
                mutableRequests.tryEmit(request)
            }

            override fun identity(actor: Actor?) {
                mutableActor.value = actor
                // An anonymous socket gets no `sound` messages: it always plays.
                mutableSoundHolder.value = soundHolderOnIdentity(mutableSoundHolder.value, actor == null)
            }

            override fun time(t0: Double, ts: Double, t1: Double) = clock.reply(t0, ts, t1)

            override fun ingest(items: Map<String, IngestStatus>) {
                mutableIngest.value = items
            }

            override fun sound(holder: Boolean, muted: Boolean?) {
                mutableSound.value = holder
                mutableSoundHolder.value = soundHolderOnMessage(holder)
                mutableHolderMuted.value = if (holder) null else muted
                muteReport.sound(holder, listenerMuted)?.let { connection.reportMuted(it) }
            }

            override fun soundMute(muted: Boolean) {
                mutableRemoteMutes.tryEmit(muted)
            }

            override fun devices(list: DeviceList?) {
                mutableDevices.value = list
            }
        },
        windowId = windowId,
        url = roomSocketUrl(baseUrl),
        sockets = KtorRoomSocketFactory(http, BearerTokenSource { tokens.bearerToken().also { lastToken = it } }, scope),
        scheduler = scheduler,
        now = MonotonicClock::nowMs,
        device = device,
    )

    /** Clock sync over this socket: a round on every join, every 30 s, and on [ClockSync.syncNow]. */
    val clock: ClockSync = ClockSync(send = { t0 -> connection.sendTime(t0) }, scheduler = scheduler)

    /** [clock]'s estimate (offset and RTT) after every accepted round, for the listen controller's debug state. */
    override val clockEstimate: StateFlow<ClockEstimate?> get() = clock.estimate

    /** Opens the socket and joins the room. */
    override fun connect() {
        scope.launch { connection.connect() }
    }

    /** Opens a new socket at once (e.g. after signing in again); waiting requests fail. */
    fun reconnect() {
        scope.launch { connection.reconnect() }
    }

    /**
     * The listener's mute now (call on every change): while this window holds the sound it is told to the person's
     * other windows (`sound.muted`), and again after every `sound {holder: true}`.
     */
    fun reportMuted(muted: Boolean) {
        scope.launch {
            listenerMuted = muted
            muteReport.muted(muted)?.let { connection.reportMuted(it) }
        }
    }

    /** The app came to the foreground or its window got focus (`sound.focus`: `sound.activate` picks this window). */
    fun focusWindow() {
        scope.launch { connection.focusWindow() }
    }

    /** Takes the sound for this window (`sound.claim`; sent again after a reconnect until confirmed). */
    fun claimSound() {
        scope.launch { connection.claimSound() }
    }

    /**
     * "Move player here": takes the sound for this window. It becomes HERE at once (the player loads the
     * current entry now) and sends `sound.claim` (again after a reconnect until the server confirms it);
     * the person's other windows get `sound.released`. Nothing happens without a [windowId].
     */
    override fun moveSoundHere() {
        if (windowId == null) return
        scope.launch {
            mutableSoundHolder.value = SoundHolder.HERE
            connection.claimSound()
        }
    }

    /**
     * Switches the socket to [mode] (`{type:"mode"}`, and the mode of every later join). Requests-only
     * mode loads no media; the caller passes [effectiveMode] (the room may force requests-only mode).
     * Throws the server's error as an [ApiException]; when not joined, the mode only applies to the next join.
     */
    @Throws(ApiException::class, CancellationException::class)
    override suspend fun setMode(mode: RoomMode) {
        val joined = withContext(dispatcher) {
            if (connection.mode == mode.wire) return@withContext false
            connection.mode = mode.wire
            mutableMode.value = mode
            connection.joined
        }
        if (joined) request(buildJsonObject { put("type", "mode"); put("mode", mode.wire) })
    }

    /**
     * The app came back (foreground, wake from sleep, another network): checks the socket (a dead one is
     * replaced, a pending reconnect happens now; [RoomConnection.checkConnection]) and measures the clock again.
     */
    override fun checkConnection() {
        scope.launch {
            connection.checkConnection()
            clock.syncNow()
        }
    }

    /** Sends a message without waiting for a reply; `false` when not connected. */
    suspend fun send(msg: JsonObject): Boolean = withContext(dispatcher) { connection.send(msg) }

    /**
     * Sends a room action (`{type:"queue.add", itemId}`, …) with a `rid` and returns the `ack` message.
     * Throws the server's `error` as an [ApiException]. Cancelling the caller doesn't take back the request.
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun request(msg: JsonObject, progress: RequestProgress?): JsonObject = withContext(dispatcher) {
        suspendCancellableCoroutine { cont ->
            connection.request(msg, progress?.let { p -> { stage, text -> p.progress(stage, text) } }) { result ->
                if (cont.isActive) {
                    result.fold({ cont.resume(it) }, { cont.resumeWithException(it) })
                }
            }
        }
    }

    @Throws(ApiException::class, CancellationException::class)
    override suspend fun request(msg: JsonObject): JsonObject = request(msg, null)

    /** Now on the server clock, as [clock] estimates it. */
    override fun serverNow(): Double = clock.serverNow()

    /** Leaves the room and closes the socket for good. */
    override fun close() {
        scope.launch {
            connection.stop()
            clock.stop()
            mutableConnected.value = false
        }.invokeOnCompletion {
            scope.cancel()
            http.close()
        }
    }

    override fun toString(): String = "RoomClient(room=$room)"
}
