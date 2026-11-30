package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerModel
import io.siggi.togethertunes.shared.player.FakePlayerOp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.key
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.loadsMedia
import io.siggi.togethertunes.shared.time.VirtualClock
import io.siggi.togethertunes.shared.webtraces.CompareOptions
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Replays the web's `listenplayer` trace (tools/webtraces/modules/listenplayer.mjs: `listen.ts`'s
 * ListenPlayer on scripted media elements) against [SyncEngine] on [FakePlayer]s with the same model:
 * what the loop does to the players tick by tick (loads, seeks, plays, pauses, rate and gain changes),
 * where each one is, and the debug state (drift, rate, lead, seeks, cooldown, settling, preloaded).
 *
 * The sound held by another window is [SyncEngine.loadsMedia] ([loadsMedia] of the holder).
 *
 * Not compared: the scenario of a later step (the listener's volume and mute), the elements' names (the web has a fixed pool of two `<audio>` and two `<video>` elements,
 * the app makes up to three players for both kinds; the snapshot lists the players holding audio before
 * those holding video, as the web's pool does, and the scenarios use them in the same order), and what
 * only the browser has (hidden, muted, the overlay, autoplay blocking, Web Audio). The recorder runs
 * without Web Audio, so the crossfade is the web's stepped `volume` ramp and originals with a positive
 * gain would play `audio.m4a` ([DIRECT_MAX_GAIN_DB]), as on a player that can't amplify.
 */
class SyncEngineTraceTest {
    private val trace = WebTrace.load("listenplayer")

    private val replayed = setOf(
        "video starts at 0 and plays steadily",
        "joining mid-song: start seek with latency, lead learnt",
        "a fast element clock: rate nudges",
        "a slow element clock: rate nudges up",
        "seek mode with a WebKit-like freeze after seeks",
        "someone seeks: a hard seek to the new anchor",
        "pause and resume",
        "preload the next entry and switch at the end",
        "a delayed start (anchor in the future)",
        "the room goes idle",
        "audio-only switch crossfades both ways",
        "an original that keeps needing hard seeks falls back to audio.m4a",
        "sound held elsewhere, then here",
    )

    private val options = CompareOptions(
        // The web's fake integrates the element clocks event by event, the FakePlayer computes them
        // from the clock; both round to 0.001 ms.
        absTolerance = 0.0015,
        ignore = setOf(
            "ops.el", "elements.el", "elements.tag", "elements.hidden", "elements.muted",
            "debug.soundHolder", "debug.blocked", "debug.overlayHidden", "debug.overlayText", "debug.containerHidden",
            "debug.element.deck", "debug.element.playPending",
        ),
    )

    @Test
    fun theSyncLoopFollowsTheWeb() {
        val present = trace.scenarios.map { it.name }.toSet()
        assertEquals(replayed, replayed.intersect(present), "the trace has every replayed scenario")
        val compared = trace.replay(scenarios = { it.name in replayed }, options = options) { scenario -> Replay(scenario.setup) }
        assertEquals(trace.scenarios.filter { it.name in replayed }.sumOf { it.steps.size }, compared)
    }

    private class Replay(setup: JsonObject) : StepRunner {
        private val clock = VirtualClock(0.0)
        private val factory: FakePlayerFactory
        private val engine: SyncEngine
        private var opsSeen = 0

        init {
            val e = setup.obj("element") ?: JsonObject(emptyMap())
            val d = FakePlayerModel()
            val model = FakePlayerModel(
                loadMs = e.num("loadMs") ?: d.loadMs,
                seekMs = e.num("seekMs") ?: d.seekMs,
                freezeMs = e.num("freezeMs") ?: d.freezeMs,
                skewPpm = e.num("skewPpm") ?: d.skewPpm,
            )
            val library = FakeMediaLibrary()
            for (it in setup["items"] as JsonArray) {
                val item = it.jsonObject
                for (k in listOf("audioUrl", "videoUrl", "originalUrl")) {
                    item.str(k)?.let { url -> library.durations[url] = item.requireNum("durationMs") }
                }
            }
            factory = FakePlayerFactory(clock, model, library)
            engine = SyncEngine(
                players = factory,
                sources = SourceResolver { _, item, choice -> webSource(item, choice) },
                serverNow = { SERVER_BASE + clock.now },
                now = { clock.now },
                scheduler = clock,
                mode = if (setup.str("mode") == "seek") SyncMode.SEEK else SyncMode.RATE,
            )
        }

        override fun run(step: WebTrace.Step): JsonElement {
            when (step.op) {
                "update" -> engine.update(parseState(step.input.obj("state")!!))
                "tick" -> {
                    clock.advanceTo(step.input.requireNum("at"))
                    engine.tick()
                }
                "setAudioOnly" -> engine.audioOnly = step.input.bool("on")!!
                "setSoundHolder" -> engine.loadsMedia = loadsMedia(SoundHolder.of(step.input.str("holder")!!))
                else -> error("op ${step.op} isn't replayed")
            }
            // The web's play() resolves a promise whose handler ticks again before the recorder takes
            // its snapshot; the player's PausedChanged event (0 ms) is the app's equivalent.
            clock.advanceTo(clock.now)
            return snapshot()
        }

        private fun snapshot(): JsonObject {
            val log = factory.opLog
            val ops = log.subList(opsSeen, log.size).mapNotNull { (_, op) -> opJson(op) }
            opsSeen = log.size
            val d = engine.debug()
            return buildJsonObject {
                put("ops", JsonArray(ops))
                put("elements", buildJsonArray {
                    // The web's pool: the <audio> elements first, then the <video> ones.
                    for (p in factory.players.sortedBy { it.source?.hasVideo == true }) {
                        val src = p.source ?: continue
                        add(buildJsonObject {
                            put("src", src.key)
                            put("readyState", webReadyState(p.readyState))
                            put("paused", p.paused)
                            put("seeking", p.seeking)
                            put("positionMs", round3(p.positionMs))
                            put("rate", p.rate)
                            put("volume", round3(p.gain))
                        })
                    }
                })
                put("debug", buildJsonObject {
                    d.source?.let {
                        put("source", it.media.key)
                        put("original", it.original)
                        put("gainDb", it.gainDb)
                    }
                    d.rate?.let { put("rate", it) }
                    d.driftMs?.let { put("driftMs", round3(it)) }
                    d.positionMs?.let { put("positionMs", round3(it)) }
                    put("audioOnly", d.audioOnly)
                    d.switching?.let { sw ->
                        put("switching", buildJsonObject {
                            sw.from?.let { put("from", it.media.key) }
                            sw.to?.let { put("to", it.media.key) }
                            put("fading", sw.fading)
                            sw.toDriftMs?.let { put("toDriftMs", round3(it)) }
                        })
                    }
                    put("preloaded", buildJsonArray { for (s in d.preloaded) add(JsonPrimitive(s.media.key)) })
                    put("fallback", buildJsonArray { for (id in d.fallback) add(JsonPrimitive(id)) })
                    val e = d.player
                    if (e != null) {
                        put("element", buildJsonObject {
                            put("readyState", webReadyState(e.readyState))
                            put("seeking", e.seeking)
                            put("paused", e.paused)
                            put("leadMs", round3(e.leadMs))
                            put("leadSamples", e.leadSamples)
                            put("seeks", e.seeks)
                            put("lostSeeks", e.lostSeeks)
                            put("reloads", e.reloads)
                            put("seekCooldownMs", e.seekCooldownMs)
                            put("seekBandMs", e.seekBandMs)
                            put("settling", e.settling)
                        })
                    }
                })
            }
        }
    }

    companion object {
        /** The recorder's server clock: SERVER_BASE + virtual now. */
        const val SERVER_BASE = 1_800_000_000_000.0

        /**
         * The web recorder's choice: [chooseSource] with every type playable (its fake `canPlayType`
         * says "maybe") and the direct path's gain limit (no Web Audio), the URLs as they are.
         */
        val webResolver = ChosenSourceResolver(canPlay = { true }, maxGainDb = DIRECT_MAX_GAIN_DB) { _, chosen ->
            MediaSource.Url(chosen.url, hasVideo = chosen.video)
        }

        fun webSource(item: RoomItem, choice: SourceChoice = SourceChoice()): PlaySource? = webResolver.sourceFor("", item, choice)

        /** A trace state: the recorder leaves the room info empty, which the app's model needs. */
        fun parseState(state: JsonObject): RoomState {
            val room = buildJsonObject {
                put("id", "r1")
                put("name", "Room")
                put("controlMode", "open")
            }
            return ApiJson.decodeFromJsonElement(RoomState.serializer(), JsonObject(state + ("room" to room)))
        }

        fun webReadyState(s: ReadyState): Int = when (s) {
            ReadyState.NONE -> 0
            ReadyState.METADATA -> 1
            ReadyState.READY -> 4
        }

        fun round3(x: Double): Double = if (x.isFinite()) floor(x * 1000 + 0.5) / 1000 else x

        /** A player op as the recorder writes an element op (without the element's name). */
        fun opJson(op: FakePlayerOp): JsonElement? = when (op) {
            is FakePlayerOp.Load -> buildJsonObject { put("op", "src"); put("url", op.source) }
            FakePlayerOp.Unload -> buildJsonObject { put("op", "srcRemoved") }
            is FakePlayerOp.Seek -> buildJsonObject { put("op", "seek"); put("toMs", round3(op.toMs)) }
            FakePlayerOp.Play -> buildJsonObject { put("op", "play") }
            FakePlayerOp.Pause -> buildJsonObject { put("op", "pause") }
            is FakePlayerOp.Rate -> buildJsonObject { put("op", "rate"); put("rate", op.rate) }
            is FakePlayerOp.Gain -> buildJsonObject { put("op", "volume"); put("volume", round3(op.gain)) }
            is FakePlayerOp.Muted -> buildJsonObject { put("op", "muted"); put("muted", op.muted) }
            // The web has no scheduled start; the trace's players don't have one either.
            is FakePlayerOp.StartAt, FakePlayerOp.Preroll, FakePlayerOp.Release -> null
        }
    }
}
