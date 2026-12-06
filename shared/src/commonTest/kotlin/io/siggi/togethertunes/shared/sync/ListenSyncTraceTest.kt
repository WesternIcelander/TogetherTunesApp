package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.webtraces.StepRunner
import io.siggi.togethertunes.shared.webtraces.WebTrace
import io.siggi.togethertunes.shared.webtraces.bool
import io.siggi.togethertunes.shared.webtraces.num
import io.siggi.togethertunes.shared.webtraces.obj
import io.siggi.togethertunes.shared.webtraces.replay
import io.siggi.togethertunes.shared.webtraces.requireNum
import io.siggi.togethertunes.shared.webtraces.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Replays the web's `listensync` trace (tools/webtraces/modules/listensync.mjs) against [ListenSync.kt]'s
 * port: the constants, the pure functions (`chooseSource` too) and every DriftController, SeekLanding,
 * SeekLead, SeekGuard and SwitchGate scenario. (`syncModeFor` has no port.)
 */
class ListenSyncTraceTest {
    private val trace = WebTrace.load("listensync")

    @Test
    fun constantsMatchTheWeb() {
        val compared = trace.replay(scenarios = { it.name == "constants" }) {
            StepRunner {
                buildJsonObject { for ((k, v) in LISTEN_SYNC_CONSTANTS) put(k, v.toDouble()) }
            }
        }
        assertEquals(1, compared)
    }

    @Test
    fun pureFunctionsMatchTheWeb() {
        val names = setOf("inEndGuard", "dbToGain", "nextToPreload", "shouldPreload")
        val compared = trace.replay(scenarios = { it.name in names }) {
            StepRunner { step ->
                val i = step.input
                when (step.op) {
                    "inEndGuard" -> JsonPrimitive(inEndGuard(i.requireNum("targetMs"), i.requireNum("leadMs"), i.num("endMs")))
                    "dbToGain" -> JsonPrimitive(dbToGain(i.num("db")))
                    "shouldPreload" -> JsonPrimitive(shouldPreload(i.requireNum("remainingMs")))
                    "nextToPreload" -> {
                        val state = i.obj("state")!!
                        val queueJson = state["queue"] as JsonArray
                        val queue = queueJson.map { ApiJson.decodeFromJsonElement(WaitingEntry.serializer(), it) }
                        val current = state.obj("current")?.str("entryId")
                        val timeline = ApiJson.decodeFromJsonElement(Timeline.serializer(), state.obj("timeline")!!)
                        val next = nextToPreload(queue, current, timeline.next?.takeIf { timeline.state == TimelineState.PLAYING })
                        if (next == null) JsonNull else queueJson[queue.indexOf(next)]
                    }
                    else -> error("unknown op ${step.op}")
                }
            }
        }
        assertEquals(12 + 10 + 9 + 7, compared)
    }

    @Test
    fun plannedNextMatchesTheWeb() {
        val compared = trace.replay(scenarios = { it.name == "effectiveState" || it.name == "msUntilPlannedNext" }) {
            StepRunner { step ->
                val i = step.input
                val stateJson = i.obj("state")!!
                // The trace's states have only what the functions read; the app's model needs a room.
                val room = buildJsonObject {
                    put("id", "r1")
                    put("name", "Room")
                    put("controlMode", "open")
                }
                val state = ApiJson.decodeFromJsonElement(RoomState.serializer(), JsonObject(stateJson + ("room" to room)))
                val now = i.requireNum("serverNowMs")
                when (step.op) {
                    "effectiveState" -> {
                        val e = effectiveState(state, now)
                        buildJsonObject {
                            val t = e.timeline
                            put(
                                "timeline",
                                buildJsonObject {
                                    put("state", t.state)
                                    t.entryId?.let { put("entryId", it) }
                                    put("anchorServerMs", t.anchorServerMs)
                                    put("anchorPositionMs", t.anchorPositionMs)
                                    t.next?.let { n ->
                                        put(
                                            "next",
                                            buildJsonObject {
                                                put("entryId", n.entryId)
                                                put("startsAtServerMs", n.startsAtServerMs)
                                                put("committed", n.committed)
                                            },
                                        )
                                    }
                                },
                            )
                            put("current", e.current?.entryId?.let { JsonPrimitive(it) } ?: JsonNull)
                            put("queue", buildJsonArray { for (q in e.queue) add(JsonPrimitive(q.entryId)) })
                            val sv = e.skipVotes
                            put(
                                "skipVotes",
                                if (sv == null) {
                                    JsonNull
                                } else {
                                    buildJsonObject {
                                        put("entryId", sv.entryId)
                                        put("votes", sv.votes)
                                        put("needed", sv.needed)
                                    }
                                },
                            )
                        }
                    }
                    "msUntilPlannedNext" -> msUntilPlannedNext(state.timeline, state.current?.entryId, now)?.let { JsonPrimitive(it) } ?: JsonNull
                    else -> error("unknown op ${step.op}")
                }
            }
        }
        assertEquals(2 * 54, compared)
    }

    @Test
    fun chooseSourceMatchesTheWeb() {
        val compared = trace.replay(scenarios = { it.name == "chooseSource" }) {
            StepRunner { step ->
                val i = step.input
                val itemJson = i.obj("item")!!
                // The trace's items have only the fields that decide the source; the app's model needs an id.
                val item = ApiJson.decodeFromJsonElement(RoomItem.serializer(), JsonObject(itemJson + ("id" to JsonPrimitive("i1"))))
                val playable = (i["playableTypes"] as JsonArray).map { (it as JsonPrimitive).content }
                val src = chooseSource(
                    item,
                    canPlay = { it in playable },
                    avoidOriginal = i.bool("avoidOriginal")!!,
                    audioOnly = i.bool("audioOnly") ?: false,
                    maxGainDb = i.num("maxGainDb") ?: Double.POSITIVE_INFINITY,
                )
                if (src == null) {
                    JsonNull
                } else {
                    buildJsonObject {
                        put("url", src.url)
                        put("gainDb", src.gainDb)
                        put("video", src.video)
                        put("original", src.original)
                        src.originalSkippedGainDb?.let { put("originalSkippedGainDb", it) }
                    }
                }
            }
        }
        assertEquals(trace.scenarios.single { it.name == "chooseSource" }.steps.size, compared)
        assertTrue(compared >= 100, "compared $compared")
    }

    @Test
    fun seekGuardMatchesTheWeb() {
        val compared = trace.replay(scenarios = { it.name.startsWith("SeekGuard") }) { scenario ->
            val max = scenario.setup.num("max")
            val g = if (max == null) SeekGuard() else SeekGuard(max.toInt(), scenario.setup.requireNum("windowMs"))
            StepRunner { step ->
                when (step.op) {
                    "hardSeek" -> JsonPrimitive(g.hardSeek(step.input.requireNum("now")))
                    "reset" -> {
                        g.reset()
                        JsonNull
                    }
                    else -> error("unknown op ${step.op}")
                }
            }
        }
        assertEquals(trace.scenarios.filter { it.name.startsWith("SeekGuard") }.sumOf { it.steps.size }, compared)
    }

    @Test
    fun switchGateMatchesTheWeb() {
        val scenarios = trace.scenarios.filter { it.name.startsWith("SwitchGate") }
        assertEquals(4, scenarios.size)
        val compared = trace.replay(scenarios = { it.name.startsWith("SwitchGate") }) { scenario ->
            val since = scenario.setup.requireNum("now")
            val g = scenario.setup.num("steadyMs")?.let { SwitchGate(since, it) } ?: SwitchGate(since)
            StepRunner { step -> JsonPrimitive(g.sample(step.input.requireNum("now"), step.input.num("driftMs"))) }
        }
        assertEquals(scenarios.sumOf { it.steps.size }, compared)
    }

    @Test
    fun driftControllerMatchesTheWeb() {
        val scenarios = trace.scenarios.filter { it.name.startsWith("DriftController") }
        assertEquals(5, scenarios.size)
        val compared = trace.replay(scenarios = { it.name.startsWith("DriftController") }) { scenario ->
            val c = DriftController(if (scenario.setup.str("mode") == "seek") SyncMode.SEEK else SyncMode.RATE)
            fun state(action: SyncAction?) = buildJsonObject {
                when (action) {
                    null -> Unit
                    SyncAction.Seek -> put("action", buildJsonObject { put("kind", "seek") })
                    is SyncAction.Rate -> put("action", buildJsonObject { put("kind", "rate"); put("rate", action.rate) })
                }
                put("rate", c.rate)
                put("cooldownMs", c.cooldownMs)
                put("converged", c.converged)
                put("seekBandMs", c.seekBandMs)
            }
            StepRunner { step ->
                val i = step.input
                when (step.op) {
                    "decide" -> state(c.decide(i.requireNum("now"), i.requireNum("driftMs")))
                    "landed" -> {
                        val info = i.obj("info") ?: JsonObject(emptyMap())
                        c.landed(i.requireNum("driftMs"), LandingInfo(info.bool("stable") ?: true, info.num("delayMs")))
                        state(null)
                    }
                    "reset" -> {
                        c.reset()
                        state(null)
                    }
                    else -> error("unknown op ${step.op}")
                }
            }
        }
        assertEquals(scenarios.sumOf { it.steps.size }, compared)
    }

    @Test
    fun seekLandingMatchesTheWeb() {
        val compared = trace.replay(scenarios = { it.name.startsWith("SeekLanding") }) { scenario ->
            val s = scenario.setup
            val l = SeekLanding(s.requireNum("at"), s.str("why")!!, s.requireNum("leadMs"), s.bool("learn")!!)
            StepRunner { step ->
                val r = l.sample(step.input.requireNum("now"), step.input.requireNum("driftMs"))
                buildJsonObject {
                    put("result", landingJson(r))
                    l.seekedAt?.let { put("seekedAt", it) }
                }
            }
        }
        assertTrue(compared >= 25, "compared $compared")
    }

    @Test
    fun seekLeadMatchesTheWeb() {
        val compared = trace.replay(scenarios = { it.name.startsWith("SeekLead") }) { scenario ->
            val l = SeekLead(scenario.setup.num("initialMs") ?: 0.0)
            StepRunner { step ->
                val d = step.input.requireNum("driftMs")
                val res = if (step.op == "landed") l.landed(d) else l.guess(d)
                buildJsonObject {
                    put("result", res)
                    put("ms", l.ms)
                    put("samples", l.samples)
                }
            }
        }
        assertEquals(14 + 6 + 4, compared)
    }

    private fun landingJson(r: LandingResult): JsonElement = buildJsonObject {
        when (r) {
            LandingResult.Settling -> put("kind", "settling")
            LandingResult.Expired -> put("kind", "expired")
            is LandingResult.Lost -> {
                put("kind", "lost")
                put("driftMs", r.driftMs)
            }
            is LandingResult.Settled -> {
                put("kind", "settled")
                put("driftMs", r.driftMs)
                put("stable", r.stable)
                put("seekedDriftMs", r.seekedDriftMs)
                put("afterMs", r.afterMs)
            }
        }
    }
}
