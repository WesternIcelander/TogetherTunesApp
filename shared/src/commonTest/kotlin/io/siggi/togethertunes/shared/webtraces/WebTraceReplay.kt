package io.siggi.togethertunes.shared.webtraces

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlin.math.abs
import kotlin.math.max

/**
 * How a replay compares a recorded output with the port's.
 *
 * @property absTolerance numbers within this much of each other are equal…
 * @property relTolerance …or within this fraction of the larger one
 * @property ignore output members not compared, as dotted paths below the step's output without array
 *     indices (`debug.element.leadMs` matches `out.debug.element.leadMs` and `elements.hidden` every
 *     `out.elements[i].hidden`)
 * @property allowExtraKeys whether the port may answer members the trace doesn't have (with a value
 *     other than null)
 */
data class CompareOptions(
    val absTolerance: Double = 1e-6,
    val relTolerance: Double = 1e-9,
    val ignore: Set<String> = emptySet(),
    val allowExtraKeys: Boolean = false,
)

/** Runs one step of a scenario against the ported code and returns its output, shaped like the trace's. */
fun interface StepRunner {
    fun run(step: WebTrace.Step): JsonElement?
}

/** [StepRunner] for ported code that suspends. */
fun interface SuspendStepRunner {
    suspend fun run(step: WebTrace.Step): JsonElement?
}

/**
 * Replays the trace: for every scenario [scenarios] accepts, [runner] makes a fresh runner (set up
 * from [WebTrace.Scenario.setup]) that runs the scenario's steps in order; every step [steps]
 * accepts is compared with the recorded output. Steps that aren't accepted are still run (so the
 * ported code's state follows the trace) but not compared.
 *
 * Throws an [AssertionError] naming the trace, scenario, step, its input and the path of the first
 * difference. Returns the number of steps compared, so a test can check that its filters matched.
 */
fun WebTrace.replay(
    scenarios: (WebTrace.Scenario) -> Boolean = { true },
    steps: (WebTrace.Step) -> Boolean = { true },
    options: CompareOptions = CompareOptions(),
    runner: (WebTrace.Scenario) -> StepRunner,
): Int {
    var compared = 0
    for (scenario in this.scenarios) {
        if (!scenarios(scenario)) continue
        val r = runner(scenario)
        for (step in scenario.steps) {
            val actual = runStep(scenario, step) { r.run(step) }
            if (!steps(step)) continue
            check(scenario, step, actual, options)
            compared++
        }
    }
    return compared
}

/** [replay] for ported code that suspends (call it from `runTest`). */
suspend fun WebTrace.replaySuspending(
    scenarios: (WebTrace.Scenario) -> Boolean = { true },
    steps: (WebTrace.Step) -> Boolean = { true },
    options: CompareOptions = CompareOptions(),
    runner: suspend (WebTrace.Scenario) -> SuspendStepRunner,
): Int {
    var compared = 0
    for (scenario in this.scenarios) {
        if (!scenarios(scenario)) continue
        val r = runner(scenario)
        for (step in scenario.steps) {
            val actual = try {
                r.run(step)
            } catch (e: AssertionError) {
                throw e
            } catch (e: Exception) {
                throw AssertionError("${where(scenario, step)}: the port threw $e", e)
            }
            if (!steps(step)) continue
            check(scenario, step, actual, options)
            compared++
        }
    }
    return compared
}

private inline fun WebTrace.runStep(scenario: WebTrace.Scenario, step: WebTrace.Step, run: () -> JsonElement?): JsonElement? =
    try {
        run()
    } catch (e: AssertionError) {
        throw e
    } catch (e: Exception) {
        throw AssertionError("${where(scenario, step)}: the port threw $e", e)
    }

private fun WebTrace.where(scenario: WebTrace.Scenario, step: WebTrace.Step): String =
    "$this, $scenario, $step with input ${step.input}"

private fun WebTrace.check(scenario: WebTrace.Scenario, step: WebTrace.Step, actual: JsonElement?, options: CompareOptions) {
    val diff = firstDifference(step.output, actual ?: JsonNull, options) ?: return
    throw AssertionError("${where(scenario, step)}: $diff")
}

/**
 * The first difference between a recorded value and the port's, as "at <path>: expected …, got …",
 * or null when they match under [options]. Missing members and null are equal, numbers compare
 * with the tolerances (NaN equals NaN; the trace's "NaN"/"Infinity"/"-Infinity" strings equal those
 * numbers), arrays element by element.
 */
fun firstDifference(expected: JsonElement?, actual: JsonElement?, options: CompareOptions = CompareOptions()): String? =
    diff(expected ?: JsonNull, actual ?: JsonNull, "out", "", options)

private fun diff(e: JsonElement, a: JsonElement, path: String, key: String, o: CompareOptions): String? {
    if (key.isNotEmpty() && key in o.ignore) return null
    if (e is JsonNull || a is JsonNull) {
        return if (e is JsonNull && a is JsonNull) null else mismatch(path, e, a)
    }
    return when (e) {
        is JsonObject -> {
            if (a !is JsonObject) return mismatch(path, e, a)
            for (k in (e.keys + a.keys).sorted()) {
                val sub = if (key.isEmpty()) k else "$key.$k"
                if (sub in o.ignore) continue
                val ev = e[k] ?: JsonNull
                val av = a[k] ?: JsonNull
                if (k !in e && av !is JsonNull && o.allowExtraKeys) continue
                if (k !in e && av !is JsonNull) return "at $path.$k: not in the trace, got ${short(av)}"
                diff(ev, av, "$path.$k", sub, o)?.let { return it }
            }
            null
        }
        is JsonArray -> {
            if (a !is JsonArray) return mismatch(path, e, a)
            for (i in 0 until minOf(e.size, a.size)) diff(e[i], a[i], "$path[$i]", key, o)?.let { return it }
            if (e.size != a.size) "at $path: expected ${e.size} elements, got ${a.size} (expected ${short(e)}, got ${short(a)})" else null
        }
        is JsonPrimitive -> {
            if (a !is JsonPrimitive) return mismatch(path, e, a)
            val en = traceNumber(e)
            val an = traceNumber(a)
            if (en != null && an != null && (!e.isString || !a.isString || e.content != a.content)) {
                return if (numbersEqual(en, an, o)) null else mismatch(path, e, a)
            }
            if (e.isString != a.isString) return mismatch(path, e, a)
            if (!e.isString && e.booleanOrNull != null) return if (e.booleanOrNull == a.booleanOrNull) null else mismatch(path, e, a)
            if (e.content == a.content) null else mismatch(path, e, a)
        }
    }
}

private fun numbersEqual(x: Double, y: Double, o: CompareOptions): Boolean {
    if (x.isNaN() || y.isNaN()) return x.isNaN() && y.isNaN()
    if (x.isInfinite() || y.isInfinite()) return x == y
    val d = abs(x - y)
    return d <= o.absTolerance || d <= o.relTolerance * max(abs(x), abs(y))
}

private fun mismatch(path: String, e: JsonElement, a: JsonElement) = "at $path: expected ${short(e)}, got ${short(a)}"

private fun short(e: JsonElement): String {
    val s = e.toString()
    return if (s.length <= 300) s else s.take(300) + "…"
}
