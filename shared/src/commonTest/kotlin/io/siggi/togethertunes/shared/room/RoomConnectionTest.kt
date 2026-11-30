package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the trace doesn't cover: the app's `auth`, stopping with requests waiting, the outbox, URLs and outputs. */
class RoomConnectionTest {
    private class Harness(token: String? = "secret-token", windowId: String? = "app-window-1") {
        val clock = VirtualClock(0.0)
        val sockets = FakeRoomSockets { token }
        val log = mutableListOf<String>()
        val identities = mutableListOf<String>()
        var state: RoomState? = null
        val conn = RoomConnection(
            room = "testroom",
            mode = "listen",
            events = object : RoomEvents {
                override fun state(state: RoomState) {
                    this@Harness.state = state
                    log += "state ${state.version}"
                }
                override fun connection(connected: Boolean) {
                    log += "connection $connected"
                }
                override fun kicked(reason: String, final: Boolean) {
                    log += "kicked $reason $final"
                }
                override fun identity(actor: io.siggi.togethertunes.shared.api.model.Actor?) {
                    identities += actor?.id ?: "anonymous"
                }
            },
            windowId = windowId,
            url = roomSocketUrl("https://tt.example/"),
            sockets = sockets,
            scheduler = clock,
            now = { clock.now },
        )

        fun sent(): List<JsonObject> = sockets.sent.map { it.second }.also { sockets.sent.clear() }

        fun message(socket: Int, json: String) {
            sockets.socket(socket).message(json)
            sockets.deliverCloses()
        }
    }

    private fun JsonObject.type() = getValue("type").jsonPrimitive.content
    private fun JsonObject.rid() = getValue("rid").jsonPrimitive.content

    @Test
    fun authenticatesBeforeJoining() {
        val h = Harness()
        h.conn.connect()
        assertEquals(listOf(1 to "wss://tt.example/ws"), h.sockets.opened)
        h.sockets.socket(1).open()
        // The server's identity when the socket opens (anonymous until `auth`) isn't passed on: the window would
        // count as anonymous and hold the sound for a moment.
        h.message(1, """{"type":"identity"}""")
        assertNull(h.conn.actor)
        assertEquals(emptyList(), h.identities)
        val auth = h.sent().single()
        assertEquals("auth", auth.type())
        assertEquals("secret-token", auth.getValue("token").jsonPrimitive.content)
        assertEquals("1", auth.rid())
        h.message(1, """{"type":"identity","actor":{"kind":"user","id":"u1","name":"Alice"}}""")
        assertEquals("u1", h.conn.actor?.id)
        assertEquals(listOf("u1"), h.identities)
        h.message(1, """{"type":"ack","rid":1}""")
        val join = h.sent().single()
        assertEquals("join", join.type())
        assertEquals("testroom", join.getValue("room").jsonPrimitive.content)
        assertEquals("listen", join.getValue("mode").jsonPrimitive.content)
        assertEquals("app-window-1", join.getValue("windowId").jsonPrimitive.content)
        assertEquals("2", join.rid())
        assertFalse(h.conn.joined)
        h.message(1, """{"type":"ack","rid":2}""")
        assertTrue(h.conn.joined)
        assertEquals(listOf("connection true"), h.log)

        // After a reconnect the new socket authenticates again.
        h.sockets.socket(1).serverClose()
        h.clock.advanceTo(500.0)
        h.sockets.socket(2).open()
        assertEquals("auth", h.sent().single().type())
    }

    @Test
    fun aRefusedTokenEndsTheSession() {
        val h = Harness()
        h.conn.connect()
        h.sockets.socket(1).open()
        h.sent()
        h.message(1, """{"type":"error","rid":1,"status":401,"code":"invalid_token","message":"Invalid token"}""")
        assertEquals(listOf("kicked ${RoomConnection.SESSION_ENDED} true"), h.log)
        assertTrue(h.conn.isStopped)
        assertEquals(listOf(1), h.sockets.closed)
        assertEquals(0, h.clock.pendingTimers, "no reconnect")
        assertTrue(h.sent().isEmpty(), "no join")
    }

    @Test
    fun noTokenEndsTheSession() {
        val h = Harness(token = null)
        h.conn.connect()
        h.sockets.socket(1).open()
        assertTrue(h.sent().isEmpty(), "nothing is sent without a token")
        assertEquals(listOf("kicked ${RoomConnection.SESSION_ENDED} true"), h.log)
        assertTrue(h.conn.isStopped)
    }

    @Test
    fun anotherAuthErrorRetries() {
        val h = Harness()
        h.conn.connect()
        h.sockets.socket(1).open()
        h.sent()
        h.message(1, """{"type":"error","rid":1,"status":500,"code":"internal","message":"Try again"}""")
        assertEquals(listOf("connection false"), h.log)
        assertFalse(h.conn.isStopped)
        h.clock.advanceTo(500.0)
        assertEquals(2, h.sockets.sockets.size)
    }

    @Test
    fun aSocketThatCannotBeOpenedIsRetried() {
        val h = Harness()
        h.sockets.failNextOpen = true
        h.conn.connect()
        assertTrue(h.sockets.sockets.isEmpty())
        h.clock.advanceTo(499.0)
        assertTrue(h.sockets.sockets.isEmpty())
        h.clock.advanceTo(500.0)
        assertEquals(1, h.sockets.sockets.size)
    }

    @Test
    fun stoppingFailsTheWaitingRequests() {
        val h = Harness()
        h.conn.connect()
        h.sockets.socket(1).open()
        h.message(1, """{"type":"ack","rid":1}""")
        h.message(1, """{"type":"ack","rid":2}""")
        val results = mutableListOf<Result<JsonObject>>()
        h.conn.request(buildJsonObject { put("type", "next") }) { results += it }
        h.conn.stop()
        val e = assertIs<NetworkException>(results.single().exceptionOrNull())
        assertEquals("network_error", e.code)
        assertEquals(listOf(1), h.sockets.closed)
    }

    @Test
    fun errorsAreTheApiExceptionsOfTheirStatus() {
        val h = Harness()
        h.conn.connect()
        h.sockets.socket(1).open()
        h.message(1, """{"type":"ack","rid":1}""")
        h.message(1, """{"type":"ack","rid":2}""")
        h.sent()
        val results = mutableListOf<Result<JsonObject>>()
        h.conn.request(buildJsonObject { put("type", "queue.remove"); put("entryId", "nope") }) { results += it }
        assertEquals("3", h.sent().single().rid())
        h.message(1, """{"type":"error","rid":3,"status":404,"code":"entry_not_found","message":"No such entry"}""")
        val e = assertIs<NotFoundException>(results.single().exceptionOrNull())
        assertEquals("entry_not_found", e.code)
        assertEquals("No such entry", e.message)
        // A string rid isn't one the connection sent.
        h.conn.request(buildJsonObject { put("type", "next") }) { results += it }
        h.message(1, """{"type":"ack","rid":"4"}""")
        assertEquals(1, results.size)
        h.message(1, """{"type":"ack","rid":4,"changed":true}""")
        assertEquals("true", results[1].getOrThrow().getValue("changed").jsonPrimitive.content)
    }

    @Test
    fun aDeltaThatCannotBeReadAsksForTheFullState() {
        val h = Harness()
        h.conn.connect()
        h.sockets.socket(1).open()
        h.message(1, """{"type":"ack","rid":1}""")
        h.message(1, """{"type":"state","version":3,"room":{"id":"r","name":"R","controlMode":"open"},"timeline":{"state":"idle"}}""")
        h.message(1, """{"type":"ack","rid":2}""")
        h.sent()
        h.message(1, """{"type":"timeline","version":4,"timeline":"broken"}""")
        assertEquals(listOf("sync"), h.sent().map { it.type() })
        assertEquals(3, h.state?.version)
        h.message(1, """{"type":"timeline","version":4,"timeline":{"state":"playing","entryId":"e1","anchorServerMs":5,"anchorPositionMs":0}}""")
        assertEquals(4, h.state?.version)
        assertEquals("playing", h.state?.timeline?.state)
        // A state this client can't read is ignored like an unknown message.
        h.message(1, """{"type":"state","version":9}""")
        assertEquals(4, h.state?.version)
    }

    @Test
    fun kickedFromTheRoomClearsTheState() {
        val h = Harness()
        h.conn.connect()
        h.sockets.socket(1).open()
        h.message(1, """{"type":"ack","rid":1}""")
        h.message(1, """{"type":"state","version":1,"room":{"id":"r","name":"R","controlMode":"open"},"timeline":{"state":"idle"}}""")
        h.message(1, """{"type":"ack","rid":2}""")
        h.message(1, """{"type":"kicked","reason":"room_deleted"}""")
        assertNull(h.conn.state)
        assertTrue(h.conn.isStopped)
        assertEquals("kicked room_deleted true", h.log.last())
    }

    @Test
    fun aJoinRefusedWith404IsFinal() {
        val h = Harness()
        h.conn.connect()
        h.sockets.socket(1).open()
        h.message(1, """{"type":"ack","rid":1}""")
        h.message(1, """{"type":"error","rid":2,"status":404,"code":"room_not_found","message":"No such room"}""")
        assertEquals(listOf("kicked room_not_found true"), h.log)
        assertTrue(h.conn.isStopped)
    }

    @Test
    fun socketUrls() {
        assertEquals("wss://tt.example/ws", roomSocketUrl("https://tt.example"))
        assertEquals("wss://tt.example:8443/ws", roomSocketUrl("https://tt.example:8443/"))
        assertEquals("ws://localhost:8080/ws", roomSocketUrl("http://localhost:8080"))
        assertEquals("ws://192.168.1.5/tt/ws", roomSocketUrl("HTTP://192.168.1.5/tt"))
        assertFailsWith<IllegalArgumentException> { roomSocketUrl("ftp://x") }
    }

    @Test
    fun theOutboxIsCapped() {
        val outbox = RoomSocketOutbox()
        assertEquals(1024, outbox.limit)
        repeat(1024) { assertTrue(outbox.offer("m$it")) }
        assertFalse(outbox.offer("one too many"))
        assertEquals(1024, outbox.size)
        assertEquals("m0", outbox.poll())
        assertTrue(outbox.offer("fits again"))
        outbox.clear()
        assertNull(outbox.poll())
    }

    // outputs.test.mjs "output.status: replaces, adds in order, removes on off, ignores malformed messages"
    @Test
    fun outputStatus() {
        fun msg(s: String) = Json.parseToJsonElement(s).jsonObject
        val start = listOf(OutputView("rtmp", "connecting", 5000), OutputView("hls", "ready", 8000))
        var list = applyOutputStatus(start, msg("""{"type":"output.status","kind":"rtmp","status":"connected","estimatedDelayMs":6000}"""))
        assertEquals(OutputView("rtmp", "connected", 6000), list[0])
        assertEquals("connecting", start[0].status, "the input list isn't changed")
        // no delay in the message: the known one stays
        list = applyOutputStatus(list, msg("""{"kind":"rtmp","status":"retrying","detail":"Connection refused"}"""))
        assertEquals(OutputView("rtmp", "retrying", 6000, "Connection refused"), list[0])
        // a new one goes in its place: rtmp, ts, hls
        list = applyOutputStatus(list, msg("""{"kind":"ts","status":"ready","estimatedDelayMs":2000}"""))
        assertEquals(listOf("rtmp", "ts", "hls"), list.map { it.kind })
        list = applyOutputStatus(list, msg("""{"kind":"rtmp","status":"off"}"""))
        assertEquals(listOf("ts", "hls"), list.map { it.kind })
        list = applyOutputStatus(list, msg("""{"kind":"rtmp","status":"off"}"""))
        assertEquals(listOf("ts", "hls"), list.map { it.kind })
        assertEquals(list, applyOutputStatus(list, msg("""{"kind":3,"status":"ready"}""")))
        assertEquals(list, applyOutputStatus(list, msg("""{"kind":"ts"}""")))
        assertEquals(listOf(OutputView("hls", "ready")), applyOutputStatus(emptyList(), msg("""{"kind":"hls","status":"ready"}""")))
        // MP3 goes last
        list = applyOutputStatus(listOf(OutputView("hls", "ready")), msg("""{"kind":"mp3","status":"ready"}"""))
        list = applyOutputStatus(list, msg("""{"kind":"rtmp","status":"connecting"}"""))
        assertEquals(listOf("rtmp", "hls", "mp3"), list.map { it.kind })
        assertEquals(listOf("rtmp", "ts", "hls", "mp3"), OUTPUT_KINDS)
    }

    @Test
    fun apiExceptionCarriesTheServerFields() {
        val h = Harness()
        h.conn.connect()
        val results = mutableListOf<Result<JsonObject>>()
        h.conn.request(buildJsonObject { put("type", "play") }) { results += it }
        val e = assertIs<ApiException>(results.single().exceptionOrNull())
        assertEquals(0, e.status)
        assertEquals("Not connected to the room", e.message)
    }
}
