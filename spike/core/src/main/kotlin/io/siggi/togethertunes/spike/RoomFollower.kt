package io.siggi.togethertunes.spike

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Monotonic clock in epoch ms (like the web's `performance.timeOrigin + performance.now()`). */
object MonoClock {
    private val originMs = System.currentTimeMillis() - System.nanoTime() / 1e6
    fun now(): Double = originMs + System.nanoTime() / 1e6
}

data class SpikeItem(
    val id: String,
    val title: String,
    val video: Boolean,
    /** The file name to play from the signed URLs (`mezz.mp4` or `audio.m4a`). */
    val file: String,
)

/** The room's timeline as the spike needs it. */
data class TimelineSnap(
    val state: String,
    val entryId: String?,
    val anchorServerMs: Double,
    val anchorPositionMs: Double,
    val item: SpikeItem?,
) {
    fun positionAt(serverNowMs: Double): Double =
        if (state == "playing") maxOf(0.0, anchorPositionMs + (serverNowMs - anchorServerMs)) else anchorPositionMs
}

/**
 * Signs in with a password (`POST /api/auth/token`), joins the room over a bare WebSocket, keeps the
 * timeline from `state` / `timeline` / `queue`, and runs a simple clock sync: rounds of 8 sequential
 * `time` exchanges keeping the lowest RTT, every 15 s, smoothed with an EMA (α 0.3).
 */
class RoomFollower(
    val baseUrl: String,
    private val username: String,
    private val password: String,
    private val room: String,
    private val log: (String) -> Unit,
) {
    private val http = HttpClient(OkHttp) { install(WebSockets) }
    private val json = Json { ignoreUnknownKeys = true }
    private var token: String? = null

    @Volatile var offsetMs: Double? = null; private set
    @Volatile var rttMs: Double? = null; private set
    private val _timeline = MutableStateFlow<TimelineSnap?>(null)
    val timeline: StateFlow<TimelineSnap?> = _timeline
    @Volatile var connected = false; private set

    fun serverNow(): Double = MonoClock.now() + (offsetMs ?: 0.0)

    private suspend fun login(): String {
        token?.let { return it }
        val r = http.post("$baseUrl/api/auth/token") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("username", username); put("password", password) }.toString())
        }
        check(r.status.value == 201) { "sign-in failed: ${r.status}" }
        return json.parseToJsonElement(r.bodyAsText()).jsonObject.getValue("token").jsonPrimitive.content.also { token = it }
    }

    /** A signed URL for the item's file (`POST /api/items/{id}/media-urls`), with the base URL in front. */
    suspend fun signedUrl(item: SpikeItem): String {
        val r = http.post("$baseUrl/api/items/${item.id}/media-urls") {
            header("Authorization", "Bearer ${login()}")
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        check(r.status.value == 200) { "media-urls: ${r.status}" }
        val files = json.parseToJsonElement(r.bodyAsText()).jsonObject.getValue("files").jsonObject
        val path = (files[item.file] ?: files.getValue("audio.m4a")).jsonPrimitive.content
        return baseUrl + path
    }

    /** Runs until cancelled, reconnecting after a second when the socket drops. */
    suspend fun run() {
        while (true) {
            try {
                session()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("EVENT ws-error ${e.javaClass.simpleName}: ${e.message}")
            }
            connected = false
            delay(1000)
        }
    }

    private suspend fun session() {
        val tok = login()
        val wsUrl = baseUrl.replaceFirst("http", "ws") + "/ws"
        val arrivals = Channel<Triple<Double, Double, Double>>(Channel.UNLIMITED) // (t0, ts, t1)
        http.webSocket(wsUrl) {
            suspend fun sendJson(o: JsonObject) = send(Frame.Text(o.toString()))
            sendJson(buildJsonObject { put("type", "auth"); put("token", tok); put("rid", 1) })
            sendJson(buildJsonObject { put("type", "join"); put("room", room); put("mode", "listen"); put("rid", 2) })
            coroutineScope {
                val clock = launch {
                    while (true) {
                        var best: Pair<Double, Double>? = null // (rtt, offset)
                        repeat(8) {
                            val t0 = MonoClock.now()
                            sendJson(buildJsonObject { put("type", "time"); put("t0", t0) })
                            val reply = withTimeoutOrNull(2000) {
                                var r: Triple<Double, Double, Double>
                                do { r = arrivals.receive() } while (r.first != t0)
                                r
                            }
                            if (reply != null) {
                                val rtt = reply.third - t0
                                val off = reply.second - (t0 + reply.third) / 2
                                if (best == null || rtt < best!!.first) best = rtt to off
                            }
                        }
                        best?.let { (rtt, off) ->
                            val prev = offsetMs
                            offsetMs = if (prev == null || kotlin.math.abs(off - prev) > 1000) off else prev + 0.3 * (off - prev)
                            rttMs = rtt
                            log("CLOCK offset=%.2f rtt=%.2f sample=%.2f".format(offsetMs, rtt, off))
                        }
                        delay(15000)
                    }
                }
                try {
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        val t1 = MonoClock.now()
                        val msg = json.parseToJsonElement(frame.readText()).jsonObject
                        when (msg["type"]?.jsonPrimitive?.content) {
                            "time" -> arrivals.trySend(Triple(
                                msg.getValue("t0").jsonPrimitive.doubleOrNull ?: continue,
                                msg.getValue("ts").jsonPrimitive.doubleOrNull ?: continue, t1))
                            "ack" -> if (msg["rid"]?.jsonPrimitive?.longOrNull == 2L) { connected = true; log("EVENT joined $room") }
                            "error" -> log("EVENT ws error ${msg["code"]}: ${msg["message"]}")
                            "state", "timeline", "queue" -> if (msg["timeline"] != null) apply(msg)
                            "kicked" -> log("EVENT kicked ${msg["reason"]}")
                        }
                    }
                } finally {
                    clock.cancel()
                    arrivals.close()
                }
            }
        }
    }

    private fun apply(msg: JsonObject) {
        val t = msg.getValue("timeline").jsonObject
        val cur = msg["current"] as? JsonObject
        val item = (cur?.get("item") as? JsonObject)?.let { i ->
            val kind = i["kind"]?.jsonPrimitive?.content
            val asAudio = i["presentAsAudio"]?.jsonPrimitive?.booleanOrNull == true
            val video = kind == "video" && !asAudio && i["videoUrl"] != null
            val url = (if (video) i["videoUrl"] else i["audioUrl"])?.jsonPrimitive?.content ?: ""
            SpikeItem(
                id = i.getValue("id").jsonPrimitive.content,
                title = i["title"]?.jsonPrimitive?.content ?: "",
                video = video,
                file = url.substringAfterLast('/').substringBefore('?'),
            )
        }
        val snap = TimelineSnap(
            state = t["state"]?.jsonPrimitive?.content ?: "idle",
            entryId = t["entryId"]?.jsonPrimitive?.content,
            anchorServerMs = t["anchorServerMs"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            anchorPositionMs = t["anchorPositionMs"]?.jsonPrimitive?.doubleOrNull ?: 0.0,
            item = item,
        )
        if (snap != _timeline.value) {
            log("EVENT timeline ${snap.state} entry=${snap.entryId?.takeLast(8)} anchor=${snap.anchorServerMs.toLong()}/${snap.anchorPositionMs.toLong()} item=${item?.title}")
        }
        _timeline.value = snap
    }

    fun close() = http.close()
}
