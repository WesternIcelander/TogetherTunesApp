package io.siggi.togethertunes.shared.webtraces

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.add
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The recorded traces load, and the replay helper compares and reports the way the ports rely on. */
class WebTraceTest {
    @Test
    fun everyRecordedTraceLoads() {
        val index = WebTrace.index()
        assertTrue(Regex("[0-9a-f]{7}").matches(index.serverCommit), "server commit ${index.serverCommit}")
        for (module in listOf("clocksync", "roomclient", "listensync", "listenplayer", "remote", "soundwindow")) {
            assertTrue(module in index.traces, "$module is in the index")
        }
        for (name in index.traces) {
            val trace = WebTrace.load(name)
            assertEquals(name, trace.module)
            assertTrue(trace.source.startsWith("web/src/"), trace.source)
            assertEquals(index.serverCommit, trace.serverCommit, "$name was recorded with the others")
            assertTrue(trace.description.isNotBlank(), "$name describes how to replay it")
            assertTrue(trace.scenarios.isNotEmpty(), "$name has scenarios")
            assertEquals(trace.scenarios.size, trace.scenarios.map { it.name }.toSet().size, "$name's scenario names are unique")
            for (s in trace.scenarios) {
                assertTrue(s.steps.isNotEmpty(), "$name / ${s.name} has steps")
                for (step in s.steps) assertTrue(step.op.isNotEmpty())
            }
        }
    }

    // --- end to end on real traces, with one-line references for what isn't ported yet ---------

    @Test
    fun replaysClockSampleFromTheClocksyncTrace() {
        val compared = WebTrace.load("clocksync").replay(scenarios = { it.name == "sample" }) {
            StepRunner { step ->
                val t0 = step.input.requireNum("t0")
                val ts = step.input.requireNum("ts")
                val t1 = step.input.requireNum("t1")
                buildJsonObject {
                    put("rtt", t1 - t0)
                    put("offset", ts - (t0 + t1) / 2)
                }
            }
        }
        assertEquals(5, compared)
    }

    @Test
    fun replaysPositionAtFromTheRoomclientTrace() {
        val compared = WebTrace.load("roomclient").replay(scenarios = { it.name == "positionAt" }) {
            StepRunner { step ->
                val t = step.input.obj("timeline")!!
                val now = step.input.requireNum("serverNowMs")
                val anchorPos = t.requireNum("anchorPositionMs")
                JsonPrimitive(
                    if (t.str("state") == "playing") maxOf(0.0, anchorPos + (now - t.requireNum("anchorServerMs"))) else anchorPos,
                )
            }
        }
        assertEquals(20, compared)
    }

    @Test
    fun reportsTheFirstDifferenceWithScenarioStepAndPath() {
        val trace = WebTrace.load("clocksync")
        val e = assertFailsWith<AssertionError> {
            trace.replay(scenarios = { it.name == "sample" }) {
                StepRunner { step ->
                    val t0 = step.input.requireNum("t0")
                    val ts = step.input.requireNum("ts")
                    val t1 = step.input.requireNum("t1")
                    // Wrong on purpose from the third call: the offset without halving the round trip.
                    val offset = if (step.index < 2) ts - (t0 + t1) / 2 else ts - t1
                    buildJsonObject {
                        put("rtt", t1 - t0)
                        put("offset", offset)
                    }
                }
            }
        }
        val msg = e.message!!
        assertTrue("web trace clocksync" in msg, msg)
        assertTrue("scenario \"sample\"" in msg, msg)
        assertTrue("step 2 (sample)" in msg, msg)
        assertTrue("at out.offset" in msg, msg)
    }

    @Test
    fun anExceptionInThePortNamesTheStep() {
        val trace = WebTrace.parse("t", TRACE)
        val e = assertFailsWith<AssertionError> {
            trace.replay { StepRunner { step -> if (step.index == 1) error("boom") else JsonPrimitive(step.input.requireNum("x") * 2) } }
        }
        assertTrue("step 1 (double)" in e.message!!, e.message)
        assertTrue("boom" in e.message!!, e.message)
    }

    @Test
    fun filteredStepsStillRunButAreNotCompared() {
        val trace = WebTrace.parse("t", TRACE)
        var ran = 0
        val compared = trace.replay(steps = { it.op == "double" && it.index != 1 }) {
            StepRunner { step ->
                ran++
                if (step.index == 1) JsonPrimitive(-1) else JsonPrimitive(step.input.requireNum("x") * 2)
            }
        }
        assertEquals(3, ran)
        assertEquals(2, compared)
    }

    @Test
    fun parsesTheTraceFormat() {
        val trace = WebTrace.parse("t", TRACE)
        assertEquals("demo", trace.module)
        assertEquals("abc1234", trace.serverCommit)
        val s = trace.scenario("doubles")
        assertEquals(3, s.steps.size)
        assertEquals(JsonPrimitive(2), s.setup["factor"])
        assertEquals(Double.NaN, s.steps[2].input.num("x"))
        assertEquals("NaN", (s.steps[2].output as JsonPrimitive).content)
        assertFailsWith<AssertionError> { trace.scenario("none") }
    }

    // --- comparison rules -------------------------------------------------------------------------

    @Test
    fun numbersCompareWithTolerance() {
        assertNull(firstDifference(JsonPrimitive(3), JsonPrimitive(3.0)))
        assertNull(firstDifference(JsonPrimitive(0.30000000000000004), JsonPrimitive(0.3)))
        assertNull(firstDifference(JsonPrimitive(1e15), JsonPrimitive(1e15 + 0.5)))
        assertEquals("at out: expected 1.5, got 1.6", firstDifference(JsonPrimitive(1.5), JsonPrimitive(1.6)))
        assertNull(firstDifference(JsonPrimitive(1.5), JsonPrimitive(1.6), CompareOptions(absTolerance = 0.2)))
        assertTrue(firstDifference(JsonPrimitive(1), JsonPrimitive("1")) != null, "a number isn't a string")
        assertTrue(firstDifference(JsonPrimitive(1), JsonPrimitive(true)) != null, "nor a boolean")
    }

    @Test
    fun nonFiniteNumbersMatchTheirStrings() {
        assertNull(firstDifference(JsonPrimitive("NaN"), JsonPrimitive(Double.NaN)))
        assertNull(firstDifference(JsonPrimitive("Infinity"), JsonPrimitive(Double.POSITIVE_INFINITY)))
        assertNull(firstDifference(JsonPrimitive("-Infinity"), JsonPrimitive(Double.NEGATIVE_INFINITY)))
        assertNull(firstDifference(JsonPrimitive("NaN"), JsonPrimitive("NaN")))
        assertTrue(firstDifference(JsonPrimitive("Infinity"), JsonPrimitive(Double.NEGATIVE_INFINITY)) != null)
        assertTrue(firstDifference(JsonPrimitive("NaN"), JsonPrimitive(0)) != null)
        assertTrue(firstDifference(JsonPrimitive("Infinity"), JsonPrimitive(1e308)) != null)
    }

    @Test
    fun missingAndNullAreTheSame() {
        val expected = buildJsonObject { put("a", 1) }
        val actual = buildJsonObject {
            put("a", 1)
            put("b", JsonNull)
        }
        assertNull(firstDifference(expected, actual))
        assertNull(firstDifference(buildJsonObject { put("b", JsonNull) }, buildJsonObject { }))
        assertNull(firstDifference(JsonNull, null))
        assertEquals("at out.a: expected 1, got null", firstDifference(expected, buildJsonObject { }))
    }

    @Test
    fun extraMembersAreDifferencesUnlessAllowed() {
        val expected = buildJsonObject { put("a", 1) }
        val actual = buildJsonObject {
            put("a", 1)
            put("extra", "x")
        }
        assertEquals("at out.extra: not in the trace, got \"x\"", firstDifference(expected, actual))
        assertNull(firstDifference(expected, actual, CompareOptions(allowExtraKeys = true)))
    }

    @Test
    fun pathsPointIntoNestedValues() {
        val expected = buildJsonObject {
            putJsonObject("debug") { put("rate", 1) }
            put("elements", buildJsonArray {
                add(buildJsonObject { put("el", "audio1"); put("hidden", true) })
                add(buildJsonObject { put("el", "video2"); put("hidden", false) })
            })
        }
        val actual = buildJsonObject {
            putJsonObject("debug") { put("rate", 1) }
            put("elements", buildJsonArray {
                add(buildJsonObject { put("el", "audio1"); put("hidden", true) })
                add(buildJsonObject { put("el", "video2"); put("hidden", true) })
            })
        }
        assertEquals("at out.elements[1].hidden: expected false, got true", firstDifference(expected, actual))
        assertNull(firstDifference(expected, actual, CompareOptions(ignore = setOf("elements.hidden"))))
        assertNull(firstDifference(expected, actual, CompareOptions(ignore = setOf("elements"))))
        val shorter = buildJsonObject {
            putJsonObject("debug") { put("rate", 0.97) }
        }
        assertEquals("at out.debug.rate: expected 1, got 0.97", firstDifference(expected, shorter))
    }

    @Test
    fun arraysMustHaveTheSameLength() {
        val e = buildJsonArray { add(1); add(2) }
        val a = buildJsonArray { add(1) }
        assertTrue(firstDifference(e, a)!!.startsWith("at out: expected 2 elements, got 1"))
        assertEquals("at out[1]: expected 2, got 3", firstDifference(e, buildJsonArray { add(1); add(3); add(4) }))
    }

    private companion object {
        val TRACE = """
            {
              "module": "demo",
              "source": "web/src/demo.ts",
              "serverCommit": "abc1234",
              "serverDirty": false,
              "description": "Doubles x.",
              "scenarios": [
                {
                  "name": "doubles",
                  "setup": {"factor": 2},
                  "steps": [
                    {"op": "double", "in": {"x": 1}, "out": 2},
                    {"op": "double", "in": {"x": 2.5}, "out": 5},
                    {"op": "double", "in": {"x": "NaN"}, "out": "NaN"}
                  ]
                }
              ]
            }
        """.trimIndent()
    }
}
