package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayer
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerModel
import io.siggi.togethertunes.shared.player.FakePlayerOp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.key
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [SyncEngine]'s source choice on [FakePlayer]s: the video ↔ audio-only crossfade (rooms.md#audio-only-switching),
 * originals given up for `audio.m4a`, audio-only rooms, and a preload kept through a switch. (The
 * tick-by-tick comparison with the web is [SyncEngineTraceTest]'s two scenarios for these.)
 */
class SourceSwitchTest {
    private class Env(
        model: FakePlayerModel = FakePlayerModel(),
        mode: SyncMode = SyncMode.RATE,
        canPlay: (String) -> Boolean = { true },
        maxGainDb: Double = DIRECT_MAX_GAIN_DB,
        maxPlayers: Int = 3,
    ) {
        val clock = VirtualClock(0.0)
        val library = FakeMediaLibrary()
        val factory = FakePlayerFactory(clock, model, library)
        val engine = SyncEngine(
            players = factory,
            sources = ChosenSourceResolver(canPlay, maxGainDb) { item, chosen ->
                // The files are as long as the items say.
                item.durationMs?.let { library.durations[chosen.url] = it.toDouble() }
                MediaSource.Url(chosen.url, hasVideo = chosen.video)
            },
            serverNow = { SERVER + clock.now },
            now = { clock.now },
            scheduler = clock,
            mode = mode,
            maxPlayers = maxPlayers,
        )
        var state: RoomState? = null

        fun s(ms: Double): Long = (SERVER + ms).toLong()

        fun update(state: RoomState?) {
            this.state = state
            engine.update(state)
        }

        fun timelineMs(): Double = positionAt(state!!.timeline, SERVER + clock.now)

        /** The player holding [url], if any. */
        fun holding(url: String): FakePlayer? = factory.players.firstOrNull { it.source?.key == url }

        /** The players that can be heard (playing with a gain above 0). */
        fun audible(): List<FakePlayer> = factory.players.filter { it.source != null && !it.paused && it.gain > 0 }

        fun runTo(t: Double, every: Double = 10.0, sample: (Double) -> Unit = {}) {
            while (clock.now + every <= t) {
                clock.advanceBy(every)
                sample(clock.now)
            }
            clock.advanceTo(t)
        }

        fun loads(url: String): Int = factory.opLog.count { (_, op) -> op is FakePlayerOp.Load && op.source == url }
    }

    private fun video(id: String, durationMs: Long = 120_000) = RoomItem(
        id = id, kind = "video", status = "ready", durationMs = durationMs, title = id,
        audioUrl = "/m/$id/audio.m4a", videoUrl = "/m/$id/mezz.mp4",
    )

    private fun audio(id: String, durationMs: Long = 120_000, gainDb: Double? = -4.5, type: String? = "audio/mpeg") = RoomItem(
        id = id, kind = "audio", status = "ready", durationMs = durationMs, title = id,
        audioUrl = "/m/$id/audio.m4a", originalUrl = "/m/$id/original", originalGainDb = gainDb, originalType = type,
    )

    private fun state(
        current: RoomItem,
        anchorServerMs: Long,
        anchorPositionMs: Long = 0,
        timelineState: String = TimelineState.PLAYING,
        entryId: String = "e1",
        next: Pair<String, RoomItem>? = null,
        audioOnlyEntry: Boolean = false,
    ) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
        timeline = Timeline(timelineState, entryId, anchorServerMs, anchorPositionMs),
        current = CurrentEntry(entryId = entryId, item = current, audioOnly = audioOnlyEntry),
        queue = listOfNotNull(next?.let { WaitingEntry(entryId = it.first, item = it.second) }),
    )

    @Test
    fun videoToAudioOnlyAndBackCrossfadesWithoutAGap() {
        val env = Env(FakePlayerModel(loadMs = 400.0, seekMs = 80.0))
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(4000.0)
        val mezz = env.holding("/m/v1/mezz.mp4")!!
        assertEquals(1.0, mezz.gain)

        env.engine.audioOnly = true
        val sw = env.engine.debug().switching!!
        assertEquals("/m/v1/mezz.mp4", sw.from!!.media.key)
        assertEquals("/m/v1/audio.m4a", sw.to!!.media.key)
        assertFalse(sw.fading)
        val audio = env.holding("/m/v1/audio.m4a")!!
        assertEquals(0.0, audio.gain, "the incoming player starts silent")
        var fadeStartedAt = Double.NaN
        var worstGap = 1.0
        env.runTo(9000.0) {
            // Something is always heard: the two gains add up to about 1 (a linear crossfade).
            val total = env.factory.players.filter { p -> p.source != null && !p.paused }.sumOf { p -> p.gain }
            worstGap = minOf(worstGap, total)
            if (fadeStartedAt.isNaN() && env.engine.debug().switching?.fading == true) fadeStartedAt = it
        }
        assertTrue(worstGap >= 0.99, "the sound dipped to $worstGap")
        assertFalse(fadeStartedAt.isNaN(), "the crossfade started")
        assertNull(env.engine.debug().switching)
        assertNull(env.holding("/m/v1/mezz.mp4"), "the video is emptied after the fade (stops the download)")
        val unload = mezz.ops.indexOfLast { it == FakePlayerOp.Unload }
        assertTrue(unload >= 0)
        assertEquals(1.0, audio.gain)
        assertEquals("/m/v1/audio.m4a", env.engine.debug().source!!.media.key)
        assertFalse(env.engine.debug().source!!.video)
        assertTrue(abs(audio.heardPositionMs - env.timelineMs()) <= STEADY_MS, "the audio is in sync")

        env.engine.audioOnly = false
        val back = env.holding("/m/v1/mezz.mp4")!!
        assertEquals(0.0, back.gain)
        assertEquals(1.0, audio.gain, "the audio stays audible while the video loads")
        worstGap = 1.0
        env.runTo(14_000.0) {
            val total = env.factory.players.filter { p -> p.source != null && !p.paused }.sumOf { p -> p.gain }
            worstGap = minOf(worstGap, total)
        }
        assertTrue(worstGap >= 0.99, "the sound dipped to $worstGap")
        assertNull(env.holding("/m/v1/audio.m4a"))
        assertEquals(1.0, back.gain)
        assertTrue(env.engine.debug().source!!.video)
        assertTrue(abs(back.heardPositionMs - env.timelineMs()) <= STEADY_MS)
        assertEquals(2, env.loads("/m/v1/mezz.mp4"))
        assertEquals(1, env.loads("/m/v1/audio.m4a"))
    }

    @Test
    fun theCrossfadeWaitsFor3SteadyTicksThenRampsOver150ms() {
        val env = Env(FakePlayerModel(loadMs = 100.0, seekMs = 20.0))
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(3000.0)
        env.engine.audioOnly = true
        val mezz = env.holding("/m/v1/mezz.mp4")!!
        val audio = env.holding("/m/v1/audio.m4a")!!
        var fadeAt = Double.NaN
        env.runTo(6000.0, every = 1.0) {
            if (fadeAt.isNaN() && audio.gain > 0) fadeAt = it
        }
        // Quick to load and in sync: three steady ticks (≥ 200 ms apart), well before the 3 s timeout.
        assertTrue(fadeAt - 3000 in 500.0..2000.0, "faded in at ${fadeAt - 3000} ms")
        val gains = audio.ops.filterIsInstance<FakePlayerOp.Gain>().map { it.gain }
        // 0 at the start, then 10 steps of 0.1 (every 15 ms over 150 ms).
        assertEquals(listOf(0.0) + (1..10).map { it / 10.0 }, gains.map { round(it * 1000) / 1000.0 })
        assertEquals(0.0, mezz.ops.filterIsInstance<FakePlayerOp.Gain>().last().gain, 1e-9)
    }

    @Test
    fun anIncomingPlayerThatNeverPlaysKeepsTheOutgoingOneAudible() {
        val env = Env()
        env.library.failures["/m/v1/audio.m4a"] = PlayerError(PlayerError.Kind.NETWORK)
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(2000.0)
        env.engine.audioOnly = true
        env.runTo(10_000.0) { assertEquals(1, env.audible().size) }
        val mezz = env.holding("/m/v1/mezz.mp4")!!
        assertEquals(1.0, mezz.gain, "still heard: a failing load never leaves a gap")
        assertFalse(mezz.paused)
        assertNotNull(env.engine.debug().switching)
    }

    @Test
    fun theTimeoutCrossfadesAfter3sIfTheIncomingPlayerPlaysButNeverSettles() {
        // A player whose clock runs 5 % fast: never within 40 ms for 3 ticks in a row while it nudges.
        val env = Env(FakePlayerModel(seekMs = 300.0, skewPpm = 0.0))
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(2000.0)
        env.factory.model = FakePlayerModel(seekMs = 300.0, skewPpm = 200_000.0)
        env.engine.audioOnly = true
        val audio = env.holding("/m/v1/audio.m4a")!!
        var fadeAt = Double.NaN
        env.runTo(8000.0) { if (fadeAt.isNaN() && audio.gain > 0) fadeAt = it }
        assertFalse(fadeAt.isNaN())
        assertTrue(fadeAt - 2000 >= SWITCH_TIMEOUT_MS - 10, "faded at ${fadeAt - 2000} ms")
    }

    @Test
    fun switchingWhilePausedHappensAtOnce() {
        val env = Env()
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(2000.0)
        env.update(state(video("v1"), env.s(2000.0), 2000, TimelineState.PAUSED))
        env.runTo(2500.0)
        env.engine.audioOnly = true
        assertNull(env.engine.debug().switching)
        assertNull(env.holding("/m/v1/mezz.mp4"), "nothing is heard: the video goes at once")
        val audio = env.holding("/m/v1/audio.m4a")!!
        env.runTo(3000.0)
        assertTrue(audio.paused)
        assertTrue(abs(audio.positionMs - 2000) <= PAUSED_SEEK_MS, "parked at the timeline: ${audio.positionMs}")
        env.update(state(video("v1"), env.s(3000.0), 2000))
        env.runTo(5000.0)
        assertFalse(audio.paused)
        assertEquals(1.0, audio.gain)
    }

    @Test
    fun togglingBackMidSwitchSwapsTheRoles() {
        val env = Env(FakePlayerModel(loadMs = 600.0))
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(3000.0)
        val mezz = env.holding("/m/v1/mezz.mp4")!!
        env.engine.audioOnly = true
        env.runTo(3300.0)
        env.engine.audioOnly = false
        assertNull(env.engine.debug().switching, "back to the player that was playing: no switch")
        assertNull(env.holding("/m/v1/audio.m4a"))
        assertEquals(1, env.loads("/m/v1/mezz.mp4"), "the video kept playing, never reloaded")
        assertEquals(1.0, mezz.gain)
        assertFalse(mezz.paused)

        // Mid-fade: the roles swap and the gains turn round from where they are.
        env.engine.audioOnly = true
        val audio = env.holding("/m/v1/audio.m4a")!!
        var swappedAt = Double.NaN
        env.runTo(10_000.0, every = 1.0) {
            if (env.engine.debug().switching?.fading == true && env.engine.audioOnly && audio.gain in 0.3..0.7) {
                env.engine.audioOnly = false
                swappedAt = it
                val sw = env.engine.debug().switching!!
                assertEquals("/m/v1/audio.m4a", sw.from!!.media.key, "the roles swapped")
                assertEquals("/m/v1/mezz.mp4", sw.to!!.media.key)
                assertFalse(sw.fading, "the swapped switch waits for its own gate")
            }
        }
        assertFalse(swappedAt.isNaN(), "toggled back mid-fade")
        assertFalse(env.engine.audioOnly)
        assertEquals(mezz, env.holding("/m/v1/mezz.mp4"))
        assertEquals(1.0, mezz.gain, 1e-9)
        assertNull(env.holding("/m/v1/audio.m4a"))
    }

    @Test
    fun anOriginalThatFailsToLoadIsGivenUpForAudioM4a() {
        val env = Env()
        env.library.failures["/m/a1/original"] = PlayerError(PlayerError.Kind.DECODE)
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0)))
        val first = env.engine.debug().source!!
        assertTrue(first.original)
        assertEquals(-4.5, first.gainDb)
        env.runTo(3000.0)
        val d = env.engine.debug()
        assertEquals("/m/a1/audio.m4a", d.source!!.media.key)
        assertFalse(d.source.original)
        assertEquals(setOf("a1"), d.fallback)
        val p = env.holding("/m/a1/audio.m4a")!!
        assertEquals(1.0, p.gain)
        assertTrue(abs(p.heardPositionMs - env.timelineMs()) <= STEADY_MS)
        // The same item later in the session: audio.m4a straight away.
        env.update(state(audio("a1"), env.s(3000.0), entryId = "e2"))
        env.runTo(3010.0)
        assertEquals(1, env.loads("/m/a1/original"))
    }

    @Test
    fun noAudioOutputKeepsTheOriginalAndItsErrorLineEndsWhenPlaybackRecovers() {
        val env = Env()
        env.library.failures["/m/a1/original"] = PlayerError(PlayerError.Kind.AUDIO_OUTPUT, message = "mpv: error -14")
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0)))
        env.runTo(100.0)
        assertEquals("player: No audio output device", env.engine.debug().lastError)
        assertEquals(emptySet(), env.engine.debug().fallback, "the file isn't to blame")
        // A device appears: the next song plays its original, and the error line goes.
        env.library.failures.clear()
        env.update(state(audio("a2"), env.s(1000.0), entryId = "e2"))
        env.runTo(5000.0)
        val d = env.engine.debug()
        assertEquals("/m/a2/original", d.source!!.media.key)
        assertEquals(emptySet(), d.fallback)
        assertNull(d.lastError)
        assertTrue(abs(env.holding("/m/a2/original")!!.heardPositionMs - env.timelineMs()) <= STEADY_MS)
    }

    @Test
    fun playerErrorLines() {
        assertEquals("player: No audio output device", playerErrorText(PlayerError(PlayerError.Kind.AUDIO_OUTPUT, message = "x")))
        assertEquals("player: HTTP 403", playerErrorText(PlayerError(PlayerError.Kind.HTTP, 403, "x")))
        assertEquals("player: OTHER", playerErrorText(PlayerError(PlayerError.Kind.OTHER, message = "secret")))
    }

    @Test
    fun anOriginalThatKeepsNeedingHardSeeksIsGivenUp() {
        val env = Env(FakePlayerModel(skewPpm = 400_000.0))
        env.engine.start()
        env.update(state(audio("a1"), env.s(0.0)))
        env.runTo(15_000.0)
        val d = env.engine.debug()
        assertEquals(setOf("a1"), d.fallback)
        assertEquals("/m/a1/audio.m4a", d.source!!.media.key)
    }

    @Test
    fun aPlayerThatCantAmplifyPlaysAudioM4aForAQuietOriginal() {
        val quiet = audio("a1", gainDb = 3.0)
        val direct = Env()
        direct.update(state(quiet, direct.s(0.0)))
        assertEquals("/m/a1/audio.m4a", direct.engine.debug().source!!.media.key)
        assertEquals(3.0, direct.engine.debug().source!!.originalSkippedGainDb)
        val loud = Env(FakePlayerModel(maxGain = 2.0), maxGainDb = maxGainDbOf(2.0))
        loud.update(state(quiet, loud.s(0.0)))
        loud.runTo(2000.0)
        assertTrue(loud.engine.debug().source!!.original)
        assertEquals(dbToGain(3.0), loud.holding("/m/a1/original")!!.gain, 1e-9)
        // A type the platform can't play: audio.m4a.
        val noFlac = Env(canPlay = { it != "audio/flac" })
        noFlac.update(state(audio("a1", type = "audio/flac"), noFlac.s(0.0)))
        assertFalse(noFlac.engine.debug().source!!.original)
    }

    @Test
    fun anAudioOnlyRoomsEntryPlaysItsAudioOnlyFileWhateverTheToggleSays() {
        val env = Env()
        env.engine.start()
        val item = RoomItem(id = "v1", kind = "video", status = "ready", durationMs = 61_000, audioUrl = "/m/v1/v/2/audio-only.m4a")
        env.update(state(item, env.s(0.0), audioOnlyEntry = true))
        env.runTo(2000.0)
        assertEquals("/m/v1/v/2/audio-only.m4a", env.engine.debug().source!!.media.key)
        env.engine.audioOnly = true
        env.runTo(3000.0)
        env.engine.audioOnly = false
        env.runTo(4000.0)
        assertNull(env.engine.debug().switching)
        assertEquals(1, env.loads("/m/v1/v/2/audio-only.m4a"), "the same file in both modes: nothing reloads")
        assertEquals(1, env.factory.players.size)
    }

    @Test
    fun aPreloadIsKeptThroughASwitch() {
        val env = Env(FakePlayerModel(loadMs = 300.0))
        env.engine.start()
        env.update(state(video("v1", 12_000), env.s(0.0), next = "e2" to video("v2", 30_000)))
        env.runTo(3000.0)
        assertNotNull(env.holding("/m/v2/mezz.mp4"), "preloaded 10 s before the end")
        env.engine.audioOnly = true
        // The next entry follows the mode too: its audio.m4a replaces the video preload.
        env.runTo(6000.0)
        assertEquals(3, env.factory.players.size, "playing, switching and preloading")
        assertNull(env.holding("/m/v1/mezz.mp4"))
        assertNull(env.holding("/m/v2/mezz.mp4"))
        val next = env.holding("/m/v2/audio.m4a")!!
        assertEquals(0.0, next.gain)
        assertTrue(next.paused)
        env.update(state(video("v2", 30_000), env.s(12_050.0), entryId = "e2"))
        env.runTo(14_000.0)
        assertEquals("/m/v2/audio.m4a", env.engine.debug().source!!.media.key)
        assertEquals(1, env.loads("/m/v2/audio.m4a"), "it plays from the preload")
        assertEquals(1.0, next.gain)
    }

    @Test
    fun theListenersGainAppliesDuringTheCrossfade() {
        val env = Env(FakePlayerModel(seekMs = 20.0))
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(2000.0)
        env.engine.listenerGain = 0.5
        env.engine.audioOnly = true
        var max = 0.0
        env.runTo(6000.0, every = 5.0) {
            max = maxOf(max, env.factory.players.filter { p -> p.source != null }.sumOf { p -> p.gain })
        }
        assertEquals(0.5, max, 0.01)
        assertEquals(0.5, env.holding("/m/v1/audio.m4a")!!.gain, 1e-9)
    }

    @Test
    fun releaseDuringAFadeStopsTheRamps() {
        val env = Env(FakePlayerModel(seekMs = 20.0))
        env.engine.start()
        env.update(state(video("v1"), env.s(0.0)))
        env.runTo(2000.0)
        env.engine.audioOnly = true
        env.runTo(8000.0, every = 1.0) {
            if (env.engine.debug().switching?.fading == true) env.engine.release()
        }
        assertTrue(env.factory.players.all { it.released })
    }

    companion object {
        const val SERVER = 1_800_000_000_000.0
    }
}
