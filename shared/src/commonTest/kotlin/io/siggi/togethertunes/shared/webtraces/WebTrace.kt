package io.siggi.togethertunes.shared.webtraces

import io.siggi.togethertunes.shared.servers.readTextFile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A trace recorded from one of the server's web modules by the web trace recorder
 * (`tools/webtraces/`, `./gradlew :shared:recordWebTraces`): scripted scenarios, each a list of
 * steps with what was done to the module ([Step.op], [Step.input]) and what it answered or did
 * ([Step.output]). [description] says how the module was driven, so a replay can do the same to the
 * ported code; [replay] then compares every output and reports the first difference.
 *
 * Values follow the recorder's JSON rules: `undefined` members are left out (a missing member and
 * `null` mean the same), and NaN and ±Infinity are the strings "NaN", "Infinity" and "-Infinity".
 */
class WebTrace(
    /** The trace's file name without `.json` (normally the same as [module]). */
    val name: String,
    /** The web module (`clocksync`). */
    val module: String,
    /** Its source in the server repository (`web/src/clocksync.ts`). */
    val source: String,
    /** The server commit the trace was recorded from (7 hex digits). */
    val serverCommit: String,
    /** Whether the server's `web/src` had uncommitted changes when it was recorded. */
    val serverDirty: Boolean,
    val description: String,
    val scenarios: List<Scenario>,
) {
    class Scenario(
        /** The scenario's name, unique within the trace. */
        val name: String,
        /** How the scenario sets the module up (constructor arguments, fakes' parameters). */
        val setup: JsonObject,
        val steps: List<Step>,
    ) {
        override fun toString(): String = "scenario \"$name\""
    }

    class Step(
        /** Index within its scenario, from 0. */
        val index: Int,
        val op: String,
        val input: JsonObject,
        /** The recorded result; [JsonNull] where the module returned nothing. */
        val output: JsonElement,
    ) {
        override fun toString(): String = "step $index ($op)"
    }

    /** The scenario called [name]; fails when there is none. */
    fun scenario(name: String): Scenario =
        scenarios.firstOrNull { it.name == name } ?: throw AssertionError("web trace $name has no scenario \"$name\"")

    override fun toString(): String = "web trace $name (from server $serverCommit)"

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Loads `webtraces/<name>.json` from the trace folder. */
        fun load(name: String): WebTrace {
            val path = "$WEB_TRACES_DIR/$name.json"
            val text = readTextFile(path) ?: throw AssertionError("no web trace at $path (run ./gradlew :shared:recordWebTraces)")
            return parse(name, text)
        }

        /** The trace folder's `index.json`. */
        fun index(): WebTraceIndex {
            val path = "$WEB_TRACES_DIR/index.json"
            val text = readTextFile(path) ?: throw AssertionError("no web trace index at $path (run ./gradlew :shared:recordWebTraces)")
            val o = json.parseToJsonElement(text).jsonObject
            return WebTraceIndex(
                serverCommit = o.getValue("serverCommit").jsonPrimitive.content,
                serverDirty = o["serverDirty"]?.jsonPrimitive?.booleanOrNull ?: false,
                traces = o.getValue("traces").jsonArray.map { it.jsonPrimitive.content },
            )
        }

        fun parse(name: String, text: String): WebTrace {
            val o = json.parseToJsonElement(text).jsonObject
            fun str(key: String) = o[key]?.jsonPrimitive?.content ?: throw AssertionError("web trace $name: no \"$key\"")
            val scenarios = o.getValue("scenarios").jsonArray.map { se ->
                val s = se.jsonObject
                val steps = s.getValue("steps").jsonArray.mapIndexed { i, st ->
                    val step = st.jsonObject
                    Step(
                        index = i,
                        op = step.getValue("op").jsonPrimitive.content,
                        input = (step["in"] as? JsonObject) ?: JsonObject(emptyMap()),
                        output = step["out"] ?: JsonNull,
                    )
                }
                Scenario(s.getValue("name").jsonPrimitive.content, (s["setup"] as? JsonObject) ?: JsonObject(emptyMap()), steps)
            }
            return WebTrace(
                name = name,
                module = str("module"),
                source = str("source"),
                serverCommit = str("serverCommit"),
                serverDirty = o["serverDirty"]?.jsonPrimitive?.boolean ?: false,
                description = o["description"]?.jsonPrimitive?.content ?: "",
                scenarios = scenarios,
            )
        }
    }
}

/** `webtraces/index.json`: the traces present and the server commit of the last recording. */
data class WebTraceIndex(val serverCommit: String, val serverDirty: Boolean, val traces: List<String>)

// --- reading inputs ---------------------------------------------------------------------------

/** A number member, also "NaN" / "Infinity" / "-Infinity"; null when missing or null. */
fun JsonObject.num(key: String): Double? = this[key]?.let { traceNumber(it) }

/** A number member that must be there. */
fun JsonObject.requireNum(key: String): Double = num(key) ?: throw AssertionError("trace input has no number \"$key\": $this")

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

/** A trace value as a number (see [WebTrace] for the non-finite strings); null for anything else. */
fun traceNumber(e: JsonElement): Double? {
    val p = e as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    if (p.isString) {
        return when (p.content) {
            "NaN" -> Double.NaN
            "Infinity" -> Double.POSITIVE_INFINITY
            "-Infinity" -> Double.NEGATIVE_INFINITY
            else -> null
        }
    }
    if (p.booleanOrNull != null) return null
    return p.content.toDoubleOrNull()
}
