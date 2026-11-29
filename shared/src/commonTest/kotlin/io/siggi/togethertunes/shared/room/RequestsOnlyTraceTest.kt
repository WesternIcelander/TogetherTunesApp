package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.EstimatedDelays
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.webtraces.StepRunner
import io.siggi.togethertunes.shared.webtraces.WebTrace
import io.siggi.togethertunes.shared.webtraces.bool
import io.siggi.togethertunes.shared.webtraces.obj
import io.siggi.togethertunes.shared.webtraces.replay
import io.siggi.togethertunes.shared.webtraces.requireNum
import io.siggi.togethertunes.shared.webtraces.str
import io.siggi.togethertunes.shared.webtraces.traceNumber
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Replays the web's `remote` trace (tools/webtraces/modules/remote.mjs: every function of remote.ts and
 * DelayedTimeline) against [RequestsOnly.kt][outputDelay].
 *
 * The web takes raw JSON, the port the app's models: the trace's outputs and settings are turned into
 * [OutputView]s and [RoomSettings] the way the server's JSON would decode (an output whose `kind` isn't
 * a string can't be an [OutputView] and is left out, as the web filters it; a delay or `requestsOnly`
 * of the wrong JSON type counts as absent, which is the default).
 */
class RequestsOnlyTraceTest {
    private val trace = WebTrace.load("remote")

    @Test
    fun everyScenarioFollowsTheWeb() {
        val compared = trace.replay { _ ->
            val delayed = DelayedTimeline<JsonElement?>()
            StepRunner { step -> run(step, delayed) }
        }
        assertEquals(trace.scenarios.sumOf { it.steps.size }, compared)
        assertTrue(compared > 350, "compared $compared steps")
    }

    private fun run(step: WebTrace.Step, delayed: DelayedTimeline<JsonElement?>): JsonElement {
        val i = step.input
        return when (step.op) {
            "constants" -> buildJsonObject {
                put("OUTPUT_PREFERENCE", JsonArray(OUTPUT_PREFERENCE.map { JsonPrimitive(it) }))
                putJsonObject("DEFAULT_DELAYS_MS") { for ((k, v) in DEFAULT_DELAYS_MS) put(k, v) }
                put("MAX_DELAY_MS", MAX_DELAY_MS)
                put("NUDGE_STEP_MS", NUDGE_STEP_MS)
            }
            "chooseMode" -> JsonPrimitive(chooseMode(i.str("fromUrl"), i.str("stored")).wire)
            "forcedRequestsOnly" -> JsonPrimitive(forcedRequestsOnly(settings(i["settings"])))
            "effectiveMode" -> JsonPrimitive(effectiveMode(mode(i.str("chosen")), i.bool("forced")!!).wire)
            "modeLabel" -> JsonPrimitive(modeLabel(mode(i.str("mode"))))
            "modeKey" -> JsonPrimitive(modeKey(i.str("roomId")!!))
            "nudgeKey" -> JsonPrimitive(nudgeKey(i.str("roomId")!!))
            "outputDelay" -> {
                val d = outputDelay(outputs(i["outputs"]), settings(i["settings"]))
                buildJsonObject {
                    put("kind", d.kind)
                    put("delayMs", d.delayMs)
                }
            }
            "parseNudge" -> JsonPrimitive(parseNudge(i.str("stored")))
            "clampNudge" -> JsonPrimitive(clampNudge(i.requireNum("n")))
            "stepNudge" -> JsonPrimitive(stepNudge(long(i, "nudge"), i.requireNum("direction").toInt(), long(i, "outputDelayMs")))
            "effectiveDelay" -> JsonPrimitive(effectiveDelay(long(i, "outputDelayMs"), long(i, "nudge")))
            "formatSeconds" -> JsonPrimitive(formatSeconds(long(i, "ms"), i.bool("signed") ?: false))
            "push" -> {
                delayed.push(timeline(i.obj("timeline")!!), i["value"]?.takeIf { it !is JsonNull }, i.requireNum("receivedAt"))
                buildJsonObject { put("size", delayed.size) }
            }
            "atTime" -> {
                val r = delayed.atTime(i.requireNum("t"))
                if (r == null) JsonNull else buildJsonObject {
                    put("timeline", buildJsonObject {
                        put("state", r.timeline.state)
                        r.timeline.entryId?.let { put("entryId", it) }
                        put("anchorServerMs", r.timeline.anchorServerMs)
                        put("anchorPositionMs", r.timeline.anchorPositionMs)
                    })
                    put("value", r.value ?: JsonNull)
                }
            }
            "clear" -> {
                delayed.clear()
                buildJsonObject { put("size", delayed.size) }
            }
            else -> error("op ${step.op} isn't replayed")
        }
    }

    private fun mode(wire: String?): RoomMode = RoomMode.of(wire) ?: error("no mode $wire")

    private fun long(o: JsonObject, key: String): Long {
        val n = o.requireNum(key)
        assertEquals(floor(n), n, "$key is whole ms")
        return n.toLong()
    }

    private fun timeline(o: JsonObject) = Timeline(
        state = o.str("state")!!,
        entryId = o.str("entryId"),
        anchorServerMs = long(o, "anchorServerMs"),
        anchorPositionMs = long(o, "anchorPositionMs"),
    )

    /** A JSON number (not a string), as a whole number of ms. */
    private fun jsonLong(e: JsonElement?): Long? {
        val p = e as? JsonPrimitive ?: return null
        if (p.isString) return null
        val n = traceNumber(p) ?: return null
        assertEquals(floor(n), n, "a delay is whole ms")
        return n.toLong()
    }

    private fun outputs(e: JsonElement?): List<OutputView>? {
        val list = e as? JsonArray ?: return null
        return list.mapNotNull { o ->
            o as JsonObject
            val kind = (o["kind"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
            OutputView(kind = kind, status = o.str("status"), estimatedDelayMs = jsonLong(o["estimatedDelayMs"]))
        }
    }

    private fun settings(e: JsonElement?): RoomSettings? {
        val o = e as? JsonObject ?: return null
        val d = o["estimatedDelayMs"] as? JsonObject
        val defaults = EstimatedDelays()
        val requestsOnly = (o["requestsOnly"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
        return RoomSettings(
            requestsOnly = requestsOnly,
            estimatedDelayMs = EstimatedDelays(
                rtmp = jsonLong(d?.get("rtmp")) ?: defaults.rtmp,
                ts = jsonLong(d?.get("ts")) ?: defaults.ts,
                hls = jsonLong(d?.get("hls")) ?: defaults.hls,
                mp3 = jsonLong(d?.get("mp3")) ?: defaults.mp3,
            ),
        )
    }

    @Test
    fun theModelsDefaultDelaysAreTheWebs() {
        val d = EstimatedDelays()
        // So a setting the server left out falls back to the same delay as on the web.
        for (kind in OUTPUT_PREFERENCE) assertEquals(DEFAULT_DELAYS_MS[kind], d.forKind(kind), kind)
    }
}
