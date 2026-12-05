package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.NewRequest
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.ServerMessage
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.time.Cancellable
import io.siggi.togethertunes.shared.time.MonotonicClock
import io.siggi.togethertunes.shared.time.Scheduler
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

// Port of web/src/roomclient.ts's RoomConnection (docs/api.md#websocket): one socket, joined to one room.
//
// The connection keeps the socket open (reconnecting after 0.5 / 1 / 2 / 5 / 10 s, then every 10 s),
// authenticates it with the bearer token (`{type:"auth"}`, the app's addition: the web uses its
// cookie) and joins the room after every (re)connect, sends requests with a `rid` and matches the
// `ack` / `error` replies, and keeps the room state up to date from `state` (full) and the
// `timeline` / `queue` / `presence` deltas. Deltas carry consecutive versions; a gap means a message
// was missed, and the connection asks for the full state again (`sync`). Unknown messages are ignored.
//
// Not ported: the web's guest identity (`identity_required` → `POST /api/me/guest`); the app is
// signed in only, so such a refusal is passed on like any other error.

/** What the connection tells its owner (the web's `RoomEvents`). Every method defaults to nothing. */
interface RoomEvents {
    /** The state changed (full state, a delta, or an `output.status`). */
    fun state(state: RoomState) {}

    /** Connected and joined (`true`), or the connection was lost and is being retried (`false`). */
    fun connection(connected: Boolean) {}

    /**
     * Taken out of the room for good ([final]; the connection stopped): `room_not_found`,
     * `room_deleted`, a join refused with `403`/`404` (its code), or [RoomConnection.SESSION_ENDED]
     * (the account must sign in again).
     */
    fun kicked(reason: String, final: Boolean) {}

    /** `request.new` (owner and moderators). */
    fun request(request: NewRequest) {}

    /** The socket's identity (`identity`): the user it authenticated as, or null while anonymous. */
    fun identity(actor: Actor?) {}

    /** A `time` reply: the [t0] sent, the server's clock [ts] and when it arrived [t1] (client clock). */
    fun time(t0: Double, ts: Double, t1: Double) {}

    /** An `ingest` message: what the ingest of the entries' items that aren't ready is doing. */
    fun ingest(items: Map<String, IngestStatus>) {}

    /**
     * Whether this window has the sound (`sound`; `false` after `sound.released`). [muted]: the holder window's
     * listener mute as a window without the sound is told it (`sound {holder: false, muted}`); null while unknown,
     * and always for the holder and after `sound.released`.
     */
    fun sound(holder: Boolean, muted: Boolean?) {}

    /** Another window of the person mutes (`true`) or unmutes this one, which holds the sound (`sound.mute`). */
    fun soundMute(muted: Boolean) {}

    /**
     * The person's devices as this window sees them (`devices`, play on several devices); null when the socket became
     * anonymous (no devices then).
     */
    fun devices(list: DeviceList?) {}
}

/**
 * The room connection, a port of the web's `RoomConnection`.
 *
 * - [room]: the room's id or slug; [mode] `listen` or `remote`; [windowId]: sent with `join` (one
 *   window with sound per person), none: this connection takes no part. [device]: this install as one of the
 *   person's devices (`deviceId`, `deviceKind`, `deviceName` with the join; play on several devices), only with a
 *   [windowId].
 * - [url]: the socket URL (`wss://host/ws`, see [roomSocketUrl]); [sockets] opens sockets on it.
 * - [authenticate]: send `{type:"auth", token}` with the socket's [RoomSocket.authToken] before every
 *   `join` (the app is signed in only, so a socket without a token, or a token the server refuses with
 *   `401`, ends the session: [RoomEvents.kicked] with [SESSION_ENDED]). `false` joins as the socket
 *   is, like the web (the trace replay).
 *
 * Not thread-safe, like the web module it ports: every call, the socket listener's calls and the
 * [scheduler]'s actions must run on one thread or a dispatcher that runs one thing at a time.
 * [RoomClient] does that and is what the apps use.
 */
class RoomConnection(
    val room: String,
    var mode: String,
    private val events: RoomEvents,
    val windowId: String?,
    private val url: String,
    private val sockets: RoomSocketFactory,
    private val scheduler: Scheduler,
    private val now: () -> Double = MonotonicClock::nowMs,
    private val authenticate: Boolean = true,
    private val device: DeviceIdentity? = null,
) {
    private class Pending(
        val done: (Result<JsonObject>) -> Unit,
        val progress: ((stage: String, text: String) -> Unit)?,
    )

    /** The room as this connection knows it (the last `state`, with the deltas applied); null until the first. */
    var state: RoomState? = null
        private set

    /** The last `ingest` message's items, by item id. */
    var ingest: Map<String, IngestStatus> = emptyMap()
        private set

    /** The socket's actor (the signed-in user once authenticated); null while anonymous. */
    var actor: Actor? = null
        private set

    private var ws: RoomSocket? = null
    private var nextRid = 1L
    private val pending = LinkedHashMap<Long, Pending>()
    private var attempt = 0
    private var stopped = false

    /** Connected and joined. */
    var joined: Boolean = false
        private set

    private var reconnectTimer: Cancellable? = null

    /** Messages received so far; [checkConnection] compares it with the count when it started. */
    private var messageCount = 0L

    /** [checkConnection]'s wait for an answer. */
    private var checkTimer: Cancellable? = null

    /** `sound.claim` was asked for and not confirmed yet (sent again after a reconnect). */
    private var claimPending = false

    /** The last `devices` message (null until one came; anonymous sockets get none). */
    var devices: DeviceList? = null
        private set

    /** Whether [stop] was called (or the connection stopped itself after a final kick). */
    val isStopped: Boolean get() = stopped

    private fun joinMessage(): JsonObject = buildJsonObject {
        put("type", "join")
        put("room", room)
        put("mode", mode)
        if (windowId != null) {
            put("windowId", windowId)
            if (device != null) {
                put("deviceId", device.id)
                put("deviceKind", device.kind)
                device.name?.takeIf { it.isNotBlank() }?.let { put("deviceName", it) }
            }
        }
    }

    /**
     * The app came to the foreground (or its window got focus): it is the window `sound.activate` picks for this device
     * (`sound.focus`; nothing without a window id or while not joined).
     */
    fun focusWindow() {
        if (windowId == null || !joined) return
        send(message("sound.focus"))
    }

    /** Takes the sound for this window (`sound.claim`); other windows of the person get `sound.released`. */
    fun claimSound() {
        if (windowId == null) return
        claimPending = true
        send(message("sound.claim"))
    }

    /**
     * The holder window's listener mute, for the person's other windows (`sound.muted`; acked, a failure is ignored:
     * the next `sound {holder: true}` after a reconnect makes the caller report again).
     */
    fun reportMuted(muted: Boolean) {
        if (windowId == null) return
        sendRequest(buildJsonObject { put("type", "sound.muted"); put("muted", muted) }, null) {}
    }

    /** Opens the socket (and keeps it open until [stop]). */
    fun connect() {
        if (stopped) return
        lateinit var socket: RoomSocket
        val listener = object : RoomSocketListener {
            override fun onOpen() = opened(socket)
            override fun onMessage(text: String) = received(text)
            override fun onClose() = closed(socket)
        }
        socket = try {
            sockets.open(url, listener)
        } catch (e: Exception) {
            if (e is kotlin.coroutines.cancellation.CancellationException) throw e
            scheduleReconnect()
            return
        }
        ws = socket
    }

    private fun opened(socket: RoomSocket) {
        if (ws !== socket) return
        if (!authenticate) {
            join(socket)
            return
        }
        val token = socket.authToken
        if (token == null) {
            endSession()
            return
        }
        sendRequest(buildJsonObject { put("type", "auth"); put("token", token) }, null) { result ->
            val e = result.exceptionOrNull()
            when {
                e == null -> if (ws === socket) join(socket)
                e is ApiException && e.status == 401 -> if (ws === socket) endSession()
                else -> socket.close()
            }
        }
    }

    private fun endSession() {
        stop()
        events.kicked(SESSION_ENDED, true)
    }

    private fun join(socket: RoomSocket) {
        sendRequest(joinMessage(), null) { result ->
            val e = result.exceptionOrNull()
            if (e == null) {
                attempt = 0
                joined = true
                if (claimPending) send(message("sound.claim"))
                events.connection(true)
            } else if (e is ApiException && (e.status == 403 || e.status == 404)) {
                // The room is gone, private, or banned us: nothing to retry.
                stop()
                events.kicked(e.code, true)
            } else {
                socket.close()
            }
        }
    }

    private fun closed(socket: RoomSocket) {
        if (ws !== socket) return
        ws = null
        joined = false
        val lost = takePending()
        if (!stopped) {
            events.connection(false)
            scheduleReconnect()
        }
        rejectAll(lost, "Connection lost")
    }

    /**
     * Opens a new socket at once (e.g. after signing in again: the token is read when a socket opens).
     * Requests still waiting fail; the room's state comes again with the join. Reports no "connection
     * lost" meanwhile.
     */
    fun reconnect() {
        if (stopped) return
        reconnectTimer?.cancel()
        reconnectTimer = null
        val old = ws
        ws = null
        joined = false
        val lost = takePending()
        old?.close()
        attempt = 0
        connect()
        rejectAll(lost, "Reconnecting")
    }

    /**
     * Checks the connection now, the app's addition (the web relies on the browser): the app came back to the
     * foreground, the device woke up, or the network changed (Wi-Fi ↔ mobile data), so the socket may be dead
     * without having noticed (a suspended app, a socket bound to the network that's gone).
     *
     * - Waiting to reconnect: connects at once (the backoff starts over).
     * - A socket (open or still opening): an open one sends a `time` message (its reply, like any message,
     *   shows it's alive; clock sync ignores a reply it didn't ask for). Unless a message arrives within
     *   [timeoutMs], the socket counts as dead and is replaced at once ([reconnect]).
     * - Stopped, or never connected: nothing.
     */
    fun checkConnection(timeoutMs: Double = CHECK_TIMEOUT_MS) {
        if (stopped) return
        val socket = ws
        if (socket == null) {
            if (reconnectTimer == null) return
            reconnectTimer?.cancel()
            reconnectTimer = null
            attempt = 0
            connect()
            return
        }
        val before = messageCount
        if (socket.isOpen) sendTime()
        checkTimer?.cancel()
        checkTimer = scheduler.schedule(timeoutMs) {
            checkTimer = null
            if (!stopped && ws === socket && messageCount == before) reconnect()
        }
    }

    /**
     * Closes the socket for good. Requests still waiting fail (the web leaves them waiting; the app's
     * suspending requests must end).
     */
    fun stop() {
        stopped = true
        reconnectTimer?.cancel()
        reconnectTimer = null
        checkTimer?.cancel()
        checkTimer = null
        val old = ws
        ws = null
        joined = false
        val lost = takePending()
        old?.close()
        rejectAll(lost, "Left the room")
    }

    private fun takePending(): List<Pending> {
        val list = pending.values.toList()
        pending.clear()
        return list
    }

    private fun rejectAll(list: List<Pending>, message: String) {
        for (p in list) p.done(Result.failure(NetworkException(message)))
    }

    private fun scheduleReconnect() {
        if (stopped || reconnectTimer != null) return
        val delay = RECONNECT_DELAYS_MS[minOf(attempt, RECONNECT_DELAYS_MS.size - 1)]
        attempt++
        reconnectTimer = scheduler.schedule(delay) {
            reconnectTimer = null
            connect()
        }
    }

    /** Sends a message without waiting for a reply; `false` when the socket isn't open. */
    fun send(msg: JsonObject): Boolean {
        val socket = ws
        if (socket == null || !socket.isOpen) return false
        return socket.send(msg.toString())
    }

    /** Sends `{type:"time", t0}` (clock sync; [t0] from the client clock). */
    fun sendTime(t0: Double = now()): Boolean = send(buildJsonObject { put("type", "time"); put("t0", t0) })

    /**
     * Sends a room action with a `rid`; [done] gets its `ack` message (the whole message, e.g.
     * `entryId`) or an [ApiException]: the server's `error`, or a [NetworkException] when the socket
     * isn't open or closes first. [progress] gets the request's `request.progress` messages. [done] may
     * be called before this returns (not connected).
     */
    fun request(
        msg: JsonObject,
        progress: ((stage: String, text: String) -> Unit)? = null,
        done: (Result<JsonObject>) -> Unit,
    ) = sendRequest(msg, progress, done)

    private fun sendRequest(
        msg: JsonObject,
        progress: ((stage: String, text: String) -> Unit)?,
        done: (Result<JsonObject>) -> Unit,
    ) {
        val rid = nextRid++
        if (!send(JsonObject(msg + ("rid" to JsonPrimitive(rid))))) {
            done(Result.failure(NetworkException("Not connected to the room")))
            return
        }
        pending[rid] = Pending(done, progress)
    }

    private fun received(text: String) {
        messageCount++
        val msg = try {
            ApiJson.parseToJsonElement(text)
        } catch (_: Exception) {
            return
        } as? JsonObject ?: return
        onMessage(msg)
    }

    private fun onMessage(msg: JsonObject) {
        when (val type = (msg["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
            "ack", "error" -> {
                val rid = numericRid(msg) ?: return
                val p = pending.remove(rid) ?: return
                if (type == "ack") {
                    p.done(Result.success(msg))
                } else {
                    val status = jsNumber(msg["status"] ?: JsonPrimitive(0)).let { if (it.isFinite()) it.toInt() else 0 }
                    val code = jsString(msg["code"]) ?: "error"
                    val message = jsString(msg["message"]) ?: "Request failed"
                    p.done(Result.failure(ApiException.of(status, ApiError(code, message), null, message)))
                }
            }
            "request.progress" -> {
                val rid = numericRid(msg) ?: return
                pending[rid]?.progress?.invoke(jsString(msg["stage"]) ?: "", jsString(msg["text"]) ?: "")
            }
            "ingest" -> {
                // Not a room change (no version): kept beside the state until the next one.
                val items = msg["items"] as? JsonObject
                ingest = items?.mapNotNull { (id, v) -> decodeOrNull(IngestStatus.serializer(), v)?.let { id to it } }?.toMap()
                    ?: emptyMap()
                events.ingest(ingest)
            }
            "time" -> {
                val t0 = jsNumber(msg["t0"])
                val ts = jsNumber(msg["ts"])
                if (t0.isFinite() && ts.isFinite()) events.time(t0, ts, now())
            }
            "sound", "sound.released" -> {
                val holder = type == "sound" && (msg["holder"] as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull == true } == true
                if (holder) {
                    claimPending = false
                } else if (claimPending && type == "sound") {
                    return // A claim on its way wins over the state from before it.
                }
                val muted = (msg["muted"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
                events.sound(holder, muted)
            }
            "sound.mute" -> {
                val muted = (msg["muted"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: return
                events.soundMute(muted)
            }
            "devices" -> {
                val list = Devices.parse(msg) ?: return
                devices = list
                events.devices(list)
            }
            "identity" -> {
                actor = msg["actor"]?.let { decodeOrNull(Actor.serializer(), it) }
                // A socket that authenticates is anonymous only until its `auth` (the server says so when it
                // opens): not passed on, or the window would count as anonymous (always holding the sound) and
                // load media until the `sound` message after the join. The identity after `auth` follows.
                if (actor == null && authenticate) return
                if (actor == null && devices != null) {
                    devices = null // anonymous: no devices
                    events.devices(null)
                }
                events.identity(actor)
            }
            "state" -> {
                val s = decodeOrNull(RoomState.serializer(), msg) ?: return
                state = s
                events.state(s)
            }
            "timeline", "queue", "presence" -> applyDelta(type, msg)
            "output.status" -> {
                // Not a room change (no version): applied to the state as it is.
                val s = state ?: return
                val next = s.copy(outputs = applyOutputStatus(s.outputs, msg))
                state = next
                events.state(next)
            }
            "request.new" -> {
                val r = msg["request"]?.let { decodeOrNull(NewRequest.serializer(), it) } ?: return
                events.request(r)
            }
            "kicked" -> {
                val reason = jsString(msg["reason"]) ?: ""
                joined = false
                state = null
                if (reason == ROOM_CLOSED) {
                    // The room's executor restarted: join again.
                    events.connection(false)
                    sendRequest(joinMessage(), null) { result ->
                        if (result.isSuccess) {
                            joined = true
                            events.connection(true)
                        } else {
                            ws?.close()
                        }
                    }
                    return
                }
                stop()
                events.kicked(reason, true)
            }
            else -> {
                // Unknown types (newer servers) are no-ops.
            }
        }
    }

    private fun applyDelta(type: String, msg: JsonObject) {
        val s = state ?: return // a full state comes first after every join
        val version = jsNumber(msg["version"])
        if (version <= s.version) return // old news
        if (version != s.version + 1.0) {
            // Missed one: ask for everything again.
            send(message("sync"))
            return
        }
        val next = when (type) {
            "presence" -> decodeOrNull(ServerMessage.Presence.serializer(), msg)?.let { d ->
                s.copy(version = d.version, presence = d.presence)
            }
            "timeline" -> decodeOrNull(ServerMessage.Timeline.serializer(), msg)?.let { d ->
                s.copy(version = d.version, timeline = d.timeline, current = d.current, skipVotes = d.skipVotes)
            }
            else -> decodeOrNull(ServerMessage.Queue.serializer(), msg)?.let { d -> applyQueueDelta(s, d) }
        }
        if (next == null) {
            // A delta this client can't read: the full state is the way back.
            send(message("sync"))
            return
        }
        state = next
        events.state(next)
    }

    private fun applyQueueDelta(s: RoomState, d: ServerMessage.Queue): RoomState {
        val byId = LinkedHashMap<String, WaitingEntry>()
        for (e in s.queue) byId[e.entryId] = e
        for (e in s.suggestions) byId[e.entryId] = e
        for (id in d.removed) byId.remove(id)
        for (e in d.upsert) byId[e.entryId] = e
        fun pick(ids: List<String>): List<WaitingEntry> = ids.mapNotNull { byId[it] }
        return s.copy(
            version = d.version,
            queue = pick(d.order),
            suggestions = pick(d.suggestionOrder),
            timeline = d.timeline,
            current = d.current,
            history = d.history ?: s.history,
            skipVotes = d.skipVotes,
            presence = d.presence ?: s.presence,
        )
    }

    companion object {
        /** The reconnect delays: 0.5, 1, 2, 5, then every 10 s. */
        val RECONNECT_DELAYS_MS: List<Double> = listOf(500.0, 1000.0, 2000.0, 5000.0, 10000.0)

        /** How long [checkConnection] waits for any message before it replaces the socket. */
        const val CHECK_TIMEOUT_MS: Double = 5000.0

        /** `kicked` reason: the room's executor restarted; the connection joins again by itself. */
        const val ROOM_CLOSED = "room_closed"

        /** `kicked` reason: the account's session ended (revoked, expired, disabled): sign in again. */
        const val SESSION_ENDED = "session_ended"

        private fun message(type: String) = buildJsonObject { put("type", type) }

        /** A `rid` the connection sent: only numbers (the web's `typeof rid === "number"`). */
        private fun numericRid(msg: JsonObject): Long? {
            val p = msg["rid"] as? JsonPrimitive ?: return null
            if (p.isString || p is JsonNull) return null
            val d = p.doubleOrNull ?: return null
            return if (d == kotlin.math.floor(d) && kotlin.math.abs(d) < 9.0e15) d.toLong() else null
        }

        /** The web's `String(x ?? default)`: null for a missing or null member. */
        private fun jsString(e: JsonElement?): String? = when (e) {
            null, is JsonNull -> null
            is JsonPrimitive -> e.content
            else -> e.toString()
        }

        /** The web's `Number(x)`: NaN for missing, objects and text that isn't a number. */
        private fun jsNumber(e: JsonElement?): Double = when (e) {
            null -> Double.NaN
            is JsonNull -> 0.0
            is JsonPrimitive -> when {
                !e.isString && e.booleanOrNull != null -> if (e.booleanOrNull == true) 1.0 else 0.0
                e.isString && e.content.isBlank() -> 0.0
                else -> e.content.trim().toDoubleOrNull() ?: Double.NaN
            }
            else -> Double.NaN
        }

        private fun <T> decodeOrNull(serializer: kotlinx.serialization.DeserializationStrategy<T>, e: JsonElement): T? =
            try {
                ApiJson.decodeFromJsonElement(serializer, e)
            } catch (_: Exception) {
                null
            }
    }
}

/** The kinds of program outputs in the order the room state lists them (`outputs.ts` `OUTPUT_KINDS`). */
val OUTPUT_KINDS: List<String> = listOf("rtmp", "ts", "hls", "mp3")

/**
 * The state's outputs after an `output.status` message (`outputs.ts` `applyOutputStatus`): the output
 * of that kind is replaced (keeping its `estimatedDelayMs` if the message has none), added, or removed
 * when it is `off`. The result keeps the order RTMP, `.ts`, HLS, MP3. Malformed messages change nothing.
 */
fun applyOutputStatus(outputs: List<OutputView>, msg: JsonObject): List<OutputView> {
    val list = outputs.toMutableList()
    val kind = (msg["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return list
    val status = (msg["status"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return list
    val i = list.indexOfFirst { it.kind == kind }
    if (status == "off") {
        if (i >= 0) list.removeAt(i)
        return list
    }
    val delay = (msg["estimatedDelayMs"] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.doubleOrNull
    val next = OutputView(
        kind = kind,
        status = status,
        estimatedDelayMs = delay?.toLong() ?: if (i >= 0) list[i].estimatedDelayMs else null,
        detail = (msg["detail"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
    )
    if (i >= 0) list[i] = next else list.add(next)
    fun rank(k: String) = OUTPUT_KINDS.indexOf(k).let { if (it < 0) OUTPUT_KINDS.size else it }
    return list.sortedBy { rank(it.kind) }
}

/** The room socket's URL for a server's base URL: `https://host` → `wss://host/ws` (`http` → `ws`). */
fun roomSocketUrl(baseUrl: String): String {
    val base = baseUrl.trimEnd('/')
    val rest = when {
        base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring(8)
        base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring(7)
        else -> throw IllegalArgumentException("not an http(s) URL")
    }
    return "$rest/ws"
}
