package io.siggi.togethertunes.shared.room

import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.webtraces.StepRunner
import io.siggi.togethertunes.shared.webtraces.WebTrace
import io.siggi.togethertunes.shared.webtraces.num
import io.siggi.togethertunes.shared.webtraces.obj
import io.siggi.togethertunes.shared.webtraces.replay
import io.siggi.togethertunes.shared.webtraces.requireNum
import io.siggi.togethertunes.shared.webtraces.str
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [positionAt] and [msUntilStart] replay the web's `roomclient` and `listensync` traces. */
class TimelineTraceTest {
    @Test
    fun positionAtFollowsTheRoomclientTrace() {
        val compared = WebTrace.load("roomclient").replay(scenarios = { it.name == "positionAt" }) {
            StepRunner { step ->
                val t = step.input.obj("timeline")!!
                val now = step.input.requireNum("serverNowMs")
                JsonPrimitive(positionAt(t.str("state")!!, t.requireNum("anchorServerMs"), t.requireNum("anchorPositionMs"), now))
            }
        }
        assertEquals(20, compared)
    }

    @Test
    fun msUntilStartFollowsTheListensyncTrace() {
        val compared = WebTrace.load("listensync").replay(scenarios = { it.name == "msUntilStart" }) {
            StepRunner { step ->
                val t = step.input.obj("timeline")!!
                val now = step.input.requireNum("serverNowMs")
                JsonPrimitive(msUntilStart(t.str("state")!!, t.requireNum("anchorServerMs"), t.requireNum("anchorPositionMs"), now))
            }
        }
        assertEquals(28, compared)
    }

    @Test
    fun theTimelineOverloadsAgreeWithTheTraces() {
        // The traces' anchors are whole ms, so the model's Long anchors give the same answers.
        var checked = 0
        for ((trace, scenario) in listOf("roomclient" to "positionAt", "listensync" to "msUntilStart")) {
            WebTrace.load(trace).replay(scenarios = { it.name == scenario }) {
                StepRunner { step ->
                    val t = step.input.obj("timeline")!!
                    val pos = t.requireNum("anchorPositionMs")
                    val at = t.requireNum("anchorServerMs")
                    assertTrue(pos == kotlin.math.floor(pos) && at == kotlin.math.floor(at))
                    val timeline = Timeline(state = t.str("state")!!, entryId = t.str("entryId"), anchorServerMs = at.toLong(), anchorPositionMs = pos.toLong())
                    val now = step.input.num("serverNowMs")!!
                    checked++
                    JsonPrimitive(if (scenario == "positionAt") positionAt(timeline, now) else msUntilStart(timeline, now))
                }
            }
        }
        assertEquals(48, checked)
    }
}
