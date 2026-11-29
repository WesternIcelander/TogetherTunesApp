package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.time.VirtualClock
import io.siggi.togethertunes.shared.webtraces.StepRunner
import io.siggi.togethertunes.shared.webtraces.WebTrace
import io.siggi.togethertunes.shared.webtraces.bool
import io.siggi.togethertunes.shared.webtraces.num
import io.siggi.togethertunes.shared.webtraces.obj
import io.siggi.togethertunes.shared.webtraces.replay
import io.siggi.togethertunes.shared.webtraces.requireNum
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Replays the web's clocksync trace (tools/webtraces/modules/clocksync.mjs) against [ClockSync]. */
class ClockSyncTraceTest {
    private val trace = WebTrace.load("clocksync")

    @Test
    fun sampleMatchesTheWeb() {
        val compared = trace.replay(scenarios = { it.name == "sample" }) {
            StepRunner { step ->
                val s = clockSample(step.input.requireNum("t0"), step.input.requireNum("ts"), step.input.requireNum("t1"))
                buildJsonObject {
                    put("rtt", s.rtt)
                    put("offset", s.offset)
                }
            }
        }
        assertEquals(5, compared)
    }

    @Test
    fun roundsMatchTheWeb() {
        val scenarios = trace.scenarios.filter { it.name != "sample" }
        assertTrue(scenarios.size >= 11, "the trace has the round scenarios")
        val compared = trace.replay(scenarios = { it.name != "sample" }) { scenario -> Replay(scenario.setup) }
        assertEquals(scenarios.sumOf { it.steps.size }, compared)
    }

    private class Replay(setup: JsonObject) : StepRunner {
        private val clock = VirtualClock(setup.requireNum("startMs"))
        private var connected = setup.bool("connected") ?: true
        private val sent = mutableListOf<Double>()
        private val updates = mutableListOf<Pair<Double, Double>>()
        private val sync: ClockSync

        init {
            val o = setup.obj("options") ?: JsonObject(emptyMap())
            val d = ClockSyncOptions()
            val options = ClockSyncOptions(
                exchanges = o.num("exchanges")?.toInt() ?: d.exchanges,
                intervalMs = o.num("intervalMs") ?: d.intervalMs,
                replyTimeoutMs = o.num("replyTimeoutMs") ?: d.replyTimeoutMs,
                alpha = o.num("alpha") ?: d.alpha,
                rttWindow = o.num("rttWindow")?.toInt() ?: d.rttWindow,
                rttSlackMs = o.num("rttSlackMs") ?: d.rttSlackMs,
                stepMs = o.num("stepMs") ?: d.stepMs,
            )
            sync = ClockSync(
                send = { t0 -> sent += t0; connected },
                scheduler = clock,
                options = options,
                now = { clock.now },
                wallClock = { Double.NaN }, // not part of the trace
            )
            sync.onUpdate = { offset, rtt -> updates += offset to rtt }
        }

        override fun run(step: WebTrace.Step): JsonElement {
            val input = step.input
            // Scripted ops carry no time: the recorder ran them at its clock's time, with nothing due before.
            if (step.op in setOf("start", "stop", "syncNow", "setConnected")) {
                clock.advanceTo((step.output as JsonObject).requireNum("now"))
            }
            when (step.op) {
                "start" -> sync.start()
                "stop" -> sync.stop()
                "syncNow" -> sync.syncNow()
                "setConnected" -> connected = input.bool("connected")!!
                "advanceTo" -> clock.advanceTo(input.requireNum("t"))
                "reply" -> {
                    val t1 = input.requireNum("t1")
                    clock.advanceTo(t1)
                    sync.reply(input.requireNum("t0"), input.requireNum("ts"), t1)
                }
                else -> throw AssertionError("unknown op ${step.op}")
            }
            val state = sync.state()
            val out = buildJsonObject {
                put("now", clock.now)
                put("sent", JsonArray(sent.map { JsonPrimitive(it) }))
                put("updates", JsonArray(updates.map { (o, r) -> buildJsonObject { put("offsetMs", o); put("rttMs", r) } }))
                put("offsetMs", sync.offsetMs?.let { JsonPrimitive(it) } ?: JsonNull)
                put("rttMs", sync.rttMs?.let { JsonPrimitive(it) } ?: JsonNull)
                put("running", state.running)
                put("roundInProgress", state.roundInProgress)
                put("recentRttsMs", JsonArray(state.recentRttsMs.map { JsonPrimitive(it) }))
                put("serverNowMs", if (sync.offsetMs != null) JsonPrimitive(sync.serverNow()) else JsonNull)
            }
            sent.clear()
            updates.clear()
            return out
        }
    }
}
