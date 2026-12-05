package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.NewRequest
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.time.Scheduler
import io.siggi.togethertunes.shared.time.VirtualClock
import io.siggi.togethertunes.shared.webtraces.CompareOptions
import io.siggi.togethertunes.shared.webtraces.StepRunner
import io.siggi.togethertunes.shared.webtraces.WebTrace
import io.siggi.togethertunes.shared.webtraces.obj
import io.siggi.togethertunes.shared.webtraces.replay
import io.siggi.togethertunes.shared.webtraces.requireNum
import io.siggi.togethertunes.shared.webtraces.str
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Replays the web's roomclient trace (tools/webtraces/modules/roomclient.mjs) against [RoomConnection]
 * on [FakeRoomSockets] and a [VirtualClock], without `auth` (the web authenticates with its cookie).
 * `positionAt` and `soundWindowId` are replayed by [TimelineTraceTest] and [SoundWindowTest].
 */
class RoomConnectionTraceTest {
    private val trace = WebTrace.load("roomclient")

    /** The recorder's client clock origin (`TIME_ORIGIN` in tools/webtraces/lib/globals.mjs). */
    private val timeOrigin = 1_800_000_000_000.0

    /** Encodes the port's values with their defaults; the trace has only what the web had. */
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    private val connectionScenarios = { s: WebTrace.Scenario -> s.name != "positionAt" && s.name != "soundWindowId" }

    @Test
    fun connectionMatchesTheWeb() {
        val scenarios = trace.scenarios.filter(connectionScenarios)
        assertTrue(scenarios.size >= 11, "the trace has the connection scenarios")
        val compared = trace.replay(
            scenarios = connectionScenarios,
            options = CompareOptions(
                // The app's models carry defaults the web's objects leave out.
                allowExtraKeys = true,
                // The recorder's ingest message uses made-up fields; the port keeps only IngestStatus's.
                // The web keeps the `state` message itself as the state, `type` included.
                ignore = setOf("events.items.i5.stage", "events.items.i5.percent", "events.state.type"),
            ),
        ) { scenario -> Replay(scenario.setup) }
        assertEquals(scenarios.sumOf { it.steps.size }, compared)
    }

    private inner class Replay(setup: JsonObject) : StepRunner {
        private val clock = VirtualClock(0.0)
        private val timers = mutableListOf<Double>()
        private val sockets = FakeRoomSockets()
        private val events = mutableListOf<JsonObject>()
        private val settled = mutableListOf<JsonObject>()
        private val progress = mutableListOf<JsonObject>()
        private val conn: RoomConnection

        init {
            val scheduler = Scheduler { delayMs, action ->
                timers += if (delayMs.isFinite() && delayMs > 0) delayMs else 0.0
                clock.schedule(delayMs, action)
            }
            conn = RoomConnection(
                room = setup.str("room")!!,
                mode = setup.str("mode")!!,
                events = object : RoomEvents {
                    override fun state(state: RoomState) = event("state") {
                        put("state", json.encodeToJsonElement(RoomState.serializer(), state))
                    }
                    override fun connection(connected: Boolean) = event("connection") { put("connected", connected) }
                    override fun kicked(reason: String, final: Boolean) = event("kicked") {
                        put("reason", reason)
                        put("final", final)
                    }
                    override fun request(request: NewRequest) = event("request") {
                        put("request", json.encodeToJsonElement(NewRequest.serializer(), request))
                    }
                    override fun identity(actor: Actor?) = event("identity") {
                        if (actor != null) put("actor", json.encodeToJsonElement(Actor.serializer(), actor))
                    }
                    override fun time(t0: Double, ts: Double, t1: Double) = event("time") {
                        put("t0", t0)
                        put("ts", ts)
                        put("t1", t1)
                    }
                    override fun ingest(items: Map<String, IngestStatus>) = event("ingest") {
                        put("items", json.encodeToJsonElement(MapSerializer(String.serializer(), IngestStatus.serializer()), items))
                    }
                    override fun sound(holder: Boolean, muted: Boolean?) = event("sound") {
                        put("holder", holder)
                        if (muted != null) put("muted", muted)
                    }
                    override fun soundMute(muted: Boolean) = event("soundMute") { put("muted", muted) }
                },
                windowId = setup.str("windowId"),
                url = roomSocketUrl("https://tt.example"),
                sockets = sockets,
                scheduler = scheduler,
                now = { timeOrigin + clock.now },
                authenticate = false,
            )
        }

        private fun event(type: String, fill: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) {
            events += buildJsonObject {
                put("type", type)
                fill()
            }
        }

        override fun run(step: WebTrace.Step): JsonElement {
            val input = step.input
            var result: Boolean? = null
            when (step.op) {
                "connect" -> conn.connect()
                "open" -> sockets.socket(input.requireNum("socket").toInt()).open()
                "message" -> sockets.socket(input.requireNum("socket").toInt()).message(input.getValue("data").toString())
                "raw" -> sockets.socket(input.requireNum("socket").toInt()).message(input.str("text")!!)
                "serverClose" -> sockets.socket(input.requireNum("socket").toInt()).serverClose()
                "advanceTo" -> clock.advanceTo(input.requireNum("t"))
                "request" -> {
                    val call = input.requireNum("call")
                    conn.request(input.obj("msg")!!, { stage, text ->
                        progress += buildJsonObject { put("call", call); put("stage", stage); put("text", text) }
                    }) { r ->
                        settled += buildJsonObject {
                            put("call", call)
                            r.fold({ ack ->
                                put("ok", true)
                                put("ack", ack)
                            }, { e ->
                                e as ApiException
                                put("ok", false)
                                put("error", buildJsonObject {
                                    put("status", e.status)
                                    put("code", e.code)
                                    put("message", e.message)
                                })
                            })
                        }
                    }
                }
                "send" -> result = conn.send(input.obj("msg")!!)
                "sendTime" -> result = conn.sendTime(input.requireNum("t0"))
                "claimSound" -> conn.claimSound()
                "reportMuted" -> conn.reportMuted(input.getValue("muted").jsonPrimitive.boolean)
                "reconnect" -> conn.reconnect()
                "stop" -> conn.stop()
                else -> throw AssertionError("unknown op ${step.op}")
            }
            sockets.deliverCloses()
            val out = buildJsonObject {
                if (result != null) put("result", result)
                put("sent", JsonArray(sockets.sent.map { (id, msg) -> buildJsonObject { put("socket", id); put("msg", msg) } }))
                put("events", JsonArray(events.toList()))
                put("opened", JsonArray(sockets.opened.map { (id, url) -> buildJsonObject { put("socket", id); put("url", url) } }))
                put("closed", JsonArray(sockets.closed.map { JsonPrimitive(it) }))
                put("timers", JsonArray(timers.map { JsonPrimitive(it) }))
                put("settled", JsonArray(settled.toList()))
                put("progress", JsonArray(progress.toList()))
                put("joined", conn.joined)
            }
            sockets.clearRecords()
            events.clear()
            timers.clear()
            settled.clear()
            progress.clear()
            return out
        }
    }
}
