package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.FakeMediaLibrary
import io.siggi.togethertunes.shared.player.FakePlayer
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerModel
import io.siggi.togethertunes.shared.player.FakePlayerOp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.modeKey
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.sync.ChosenSource
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.time.VirtualClock
import io.siggi.togethertunes.shared.time.VirtualClockDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [ListenController] on [FakePlayer]s, a fake room connection and a virtual clock: the room state
 * reaches the engine, the mode (chosen, forced, remembered) and the sound holder decide whether media
 * load, audio only is remembered and crossfades, volume and mute reach the players, and the debug state.
 */
class ListenControllerTest {
    private class FakeRoom(private val clock: VirtualClock, val offsetMs: Double) : ListenRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val connected = MutableStateFlow(true)
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val clockEstimate = MutableStateFlow<ClockEstimate?>(ClockEstimate(offsetMs, 24.5))
        val modeCalls = mutableListOf<RoomMode>()
        var moves = 0
        var connectionChecks = 0

        override fun serverNow(): Double = offsetMs + clock.now

        override suspend fun setMode(mode: RoomMode) {
            modeCalls += mode
            this.mode.value = mode
        }

        override fun moveSoundHere() {
            moves++
            soundHolder.value = SoundHolder.HERE
        }

        override fun checkConnection() {
            connectionChecks++
        }
    }

    private class Env(
        val prefs: MemoryKeyValueStore = MemoryKeyValueStore(),
        model: FakePlayerModel = FakePlayerModel(),
        chosenMode: RoomMode = RoomMode.LISTEN,
        holder: SoundHolder = SoundHolder.HERE,
        token: String? = "secret-token",
        maxGain: Double = 1.0,
    ) {
        val clock = VirtualClock(0.0)
        val room = FakeRoom(clock, 1_800_000_000_000.0).also {
            it.mode.value = chosenMode
            it.soundHolder.value = holder
        }
        val library = FakeMediaLibrary()
        val factory = FakePlayerFactory(clock, model.copy(maxGain = maxGain), library)
        val scope = CoroutineScope(SupervisorJob() + VirtualClockDispatcher(clock))
        val controller = ListenController(
            room = room,
            players = factory,
            media = { item, chosen ->
                bearerMedia(BASE, { token })(item, chosen)?.also { m ->
                    item.durationMs?.let { library.durations[(m as MediaSource.Url).url] = it.toDouble() }
                }
            },
            scope = scope,
            prefs = prefs,
            maxGain = maxGain,
            scheduler = clock,
            now = { clock.now },
        )

        fun s(ms: Double): Long = (room.offsetMs + ms).toLong()

        fun player(i: Int = 0): FakePlayer = factory.players[i]

        fun heardDrift(i: Int = 0): Double =
            player(i).heardPositionMs - positionAt(room.state.value!!.timeline, room.serverNow())

        fun run(ms: Double) {
            val end = clock.now + ms
            while (clock.now + 50 <= end) clock.advanceBy(50.0)
            clock.advanceTo(end)
        }
    }

    private fun audio(id: String, durationMs: Long = 120_000) =
        RoomItem(id = id, kind = "audio", status = "ready", durationMs = durationMs, title = id, audioUrl = "/media/$id/audio.m4a")

    private fun video(id: String, durationMs: Long = 120_000) = RoomItem(
        id = id, kind = "video", status = "ready", durationMs = durationMs, title = id,
        audioUrl = "/media/$id/audio.m4a", videoUrl = "/media/$id/mezz.mp4",
    )

    private fun state(item: RoomItem?, anchorServerMs: Long, settings: RoomSettings = RoomSettings(), anchorPositionMs: Long = 0) = RoomState(
        version = 1,
        room = RoomInfo(id = "room-1", name = "Room", controlMode = "open", settings = settings),
        timeline = if (item == null) {
            Timeline(TimelineState.IDLE, null, anchorServerMs, 0)
        } else {
            Timeline(TimelineState.PLAYING, "e1", anchorServerMs, anchorPositionMs)
        },
        current = item?.let { CurrentEntry(entryId = "e1", item = it) },
    )

    private fun FakePlayer.loads() = ops.filterIsInstance<FakePlayerOp.Load>()

    @Test
    fun playsTheRoomInSyncWithTheBearerHeaderAndShowsTheDebugState() {
        val env = Env(model = FakePlayerModel(loadMs = 300.0, seekMs = 120.0, outputLatencyMs = 30.0))
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(-20_000.0))
        env.run(10_000.0)

        val p = env.player()
        val src = p.source as MediaSource.Url
        assertEquals("$BASE/media/a1/audio.m4a", src.url)
        assertEquals(mapOf("Authorization" to "Bearer secret-token"), src.headers)
        assertTrue(abs(env.heardDrift()) < 40.0, "heard drift ${env.heardDrift()}")

        val d = env.controller.debug.value
        assertTrue(d.connected)
        assertEquals(RoomMode.LISTEN, d.mode)
        assertEquals(SoundHolder.HERE, d.soundHolder)
        assertTrue(d.loadsMedia)
        assertEquals(env.room.offsetMs, d.offsetMs)
        assertEquals(24.5, d.rttMs)
        assertEquals("audio.m4a", d.source)
        assertEquals(30.0, d.outputLatencyMs)
        assertNotNull(d.rate)
        assertNotNull(d.seekLeadMs)
        assertTrue(abs(d.driftMs!!) < 40.0, "debug drift ${d.driftMs}")
        val text = d.lines().joinToString("\n")
        assertTrue("Clock offset +1800000000000.0 ms · RTT 24.5 ms" in text, text)
        assertTrue("Source audio.m4a" in text, text)
        assertFalse("secret-token" in text || "secret-token" in d.toString(), "no token in the debug state")
    }

    @Test
    fun theDebugStateIsRefreshedWhileRunningAndTheForegroundSyncsTheClock() {
        val env = Env()
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)
        val first = env.controller.debug.value
        env.run(LISTEN_DEBUG_MS)
        val second = env.controller.debug.value
        assertTrue(second.engine.positionMs!! > first.engine.positionMs!!, "refreshed")
        env.room.clockEstimate.value = ClockEstimate(env.room.offsetMs + 3.0, 12.0)
        assertEquals(12.0, env.controller.debugNow().rttMs)
        env.controller.onForeground()
        assertEquals(1, env.room.connectionChecks)
    }

    @Test
    fun nothingLoadsUntilThisWindowHoldsTheSound() {
        val env = Env(holder = SoundHolder.UNKNOWN)
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(2000.0)
        assertTrue(env.factory.players.all { it.loads().isEmpty() }, "nothing loaded while unknown")
        assertEquals("No media loaded", env.controller.debug.value.lines()[2])

        env.room.soundHolder.value = SoundHolder.HERE
        env.run(2000.0)
        assertEquals(1, env.player().loads().size)
        assertFalse(env.player().paused)

        // Another window of the person took the sound: emptied at once.
        env.room.soundHolder.value = SoundHolder.ELSEWHERE
        env.run(100.0)
        assertNull(env.player().source)

        env.controller.moveSoundHere()
        env.run(2000.0)
        assertEquals(1, env.room.moves)
        assertNotNull(env.player().source)
        assertTrue(abs(env.heardDrift()) < 40.0)
    }

    @Test
    fun theRoomCanForceRequestsOnlyModeAndTheChoiceComesBack() {
        val env = Env()
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)
        assertNotNull(env.player().source)

        env.room.state.value = state(audio("a1"), env.s(0.0), RoomSettings(requestsOnly = true))
        env.run(100.0)
        assertEquals(RoomMode.REMOTE, env.controller.mode.value)
        assertTrue(env.controller.forcedRequestsOnly.value)
        assertEquals(listOf(RoomMode.REMOTE), env.room.modeCalls)
        assertNull(env.player().source, "requests-only mode loads no media")
        assertFalse(env.controller.debugNow().loadsMedia)

        // The toggle is ignored while forced.
        env.controller.switchMode(RoomMode.LISTEN)
        env.run(100.0)
        assertEquals(RoomMode.REMOTE, env.controller.mode.value)
        assertEquals(listOf(RoomMode.REMOTE), env.room.modeCalls)

        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)
        assertEquals(RoomMode.LISTEN, env.controller.mode.value)
        assertEquals(listOf(RoomMode.REMOTE, RoomMode.LISTEN), env.room.modeCalls)
        assertNotNull(env.player().source)
    }

    @Test
    fun aHeldSoundLoadsNothingUntilTheSoundLeavesOrMovesHere() {
        val env = Env()
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)
        assertNotNull(env.player().source)

        // The headphones went away and the server is asked to take the sound: silent here at once.
        env.controller.holdSound()
        assertTrue(env.controller.soundHeld.value)
        assertFalse(env.controller.engine.loadsMedia)
        env.run(1000.0)
        assertTrue(env.factory.players.all { it.source == null || it.paused }, "nothing sounds here")
        assertEquals(emptyList(), env.room.modeCalls, "the room isn't told anything")

        // The server took the sound (sound.released): the hold is over, still nothing loads.
        env.room.soundHolder.value = SoundHolder.ELSEWHERE
        env.run(100.0)
        assertFalse(env.controller.soundHeld.value)
        assertFalse(env.controller.engine.loadsMedia)
        // Activated here again (another device's list): plays.
        env.room.soundHolder.value = SoundHolder.HERE
        env.run(1000.0)
        assertTrue(env.controller.engine.loadsMedia)
        assertNotNull(env.factory.players.firstOrNull { it.source != null && !it.paused })

        // Held again, then "Move player here": plays again.
        env.controller.holdSound()
        env.run(500.0)
        assertFalse(env.controller.engine.loadsMedia)
        env.controller.moveSoundHere()
        assertFalse(env.controller.soundHeld.value)
        assertTrue(env.controller.engine.loadsMedia)

        // Held, then a refused deactivation falls back to requests-only mode: the hold ends with the mode switch.
        env.controller.holdSound()
        env.controller.switchMode(RoomMode.REMOTE)
        assertFalse(env.controller.soundHeld.value)
        assertFalse(env.controller.engine.loadsMedia)
    }

    @Test
    fun theModeToggleIsRememberedPerRoom() {
        val env = Env()
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)

        env.controller.switchMode(RoomMode.REMOTE)
        env.run(100.0)
        assertEquals(RoomMode.REMOTE.wire, env.prefs.get(modeKey("room-1")))
        assertEquals(listOf(RoomMode.REMOTE), env.room.modeCalls)
        assertNull(env.player().source)
        assertFalse(env.controller.audioOnlyToggle.value.enabled, "no audio-only switch in requests-only mode")

        env.controller.switchMode(RoomMode.LISTEN)
        env.run(1000.0)
        assertEquals(RoomMode.LISTEN.wire, env.prefs.get(modeKey("room-1")))
        assertNotNull(env.factory.players.firstOrNull { it.source != null })
    }

    @Test
    fun startingInRequestsOnlyModeLoadsNothing() {
        val env = Env(chosenMode = RoomMode.REMOTE)
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(2000.0)
        assertTrue(env.factory.players.isEmpty())
        assertEquals(emptyList(), env.room.modeCalls, "already joined in requests-only mode")
        assertEquals(RoomMode.REMOTE, env.controller.debug.value.mode)
    }

    @Test
    fun audioOnlyIsRememberedAndCrossfades() {
        val prefs = MemoryKeyValueStore()
        val env = Env(prefs)
        env.controller.start()
        env.room.state.value = state(video("v1"), env.s(-5000.0))
        env.run(5000.0)
        assertEquals("$BASE/media/v1/mezz.mp4", (env.player(0).source as MediaSource.Url).url)
        assertTrue(env.controller.audioOnlyToggle.value.shown)
        assertTrue(env.controller.audioOnlyToggle.value.enabled)

        env.controller.setAudioOnly(true)
        assertEquals("1", prefs.get(AUDIO_ONLY_KEY))
        assertTrue(env.controller.audioOnlyToggle.value.checked)
        env.run(5000.0)
        val audible = env.factory.players.filter { it.source != null }
        assertEquals(1, audible.size, "the outgoing player is emptied after the crossfade")
        assertEquals("$BASE/media/v1/audio.m4a", (audible[0].source as MediaSource.Url).url)
        assertEquals("audio.m4a", env.controller.debug.value.source)
        assertNull(env.controller.debug.value.engine.switching)

        // A new controller (another room, the next start) starts in audio-only mode.
        val env2 = Env(prefs)
        assertTrue(env2.controller.audioOnly.value)
        env2.controller.start()
        env2.room.state.value = state(video("v1"), env2.s(0.0))
        env2.run(1000.0)
        assertEquals(listOf("$BASE/media/v1/audio.m4a"), env2.player().loads().map { it.source })
    }

    @Test
    fun theToggleIsHiddenInAnAudioOnlyRoom() {
        val env = Env()
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0), RoomSettings(audioOnly = true))
        env.run(100.0)
        assertFalse(env.controller.audioOnlyToggle.value.shown)
    }

    @Test
    fun volumeAndMuteReachThePlayers() {
        val env = Env()
        env.controller.start()
        env.controller.setVolume(0.5)
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)
        assertEquals(0.5, env.player().gain)
        env.controller.setMuted(true)
        assertEquals(0.0, env.player().gain)
        env.controller.setVolume(0.25)
        assertEquals(0.0, env.player().gain, "still muted")
        env.controller.setMuted(false)
        assertEquals(0.25, env.player().gain)
        assertFalse(env.player().paused, "muting doesn't pause")
    }

    @Test
    fun anOriginalPlaysWithItsGainWhereThePlayerCanAmplify() {
        val original = RoomItem(
            id = "o1", kind = "audio", status = "ready", durationMs = 120_000, title = "o1",
            audioUrl = "/media/o1/audio.m4a", originalUrl = "/media/o1/original", originalType = "audio/flac", originalGainDb = 6.0,
        )
        val amp = Env(maxGain = 4.0)
        amp.controller.start()
        amp.room.state.value = state(original, amp.s(0.0))
        amp.run(1000.0)
        assertEquals("$BASE/media/o1/original", (amp.player().source as MediaSource.Url).url)
        assertEquals("original (original, +6.0 dB)", amp.controller.debug.value.source)
        assertTrue(abs(amp.player().gain - 1.9953) < 0.001, "gain ${amp.player().gain}")

        // A player that can't amplify plays audio.m4a instead.
        val flat = Env(maxGain = 1.0)
        flat.controller.start()
        flat.room.state.value = state(original, flat.s(0.0))
        flat.run(1000.0)
        assertEquals("$BASE/media/o1/audio.m4a", (flat.player().source as MediaSource.Url).url)
    }

    @Test
    fun aKickStopsPlaybackAndCloseReleasesThePlayers() {
        val env = Env()
        env.controller.start()
        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)
        env.room.state.value = null
        env.run(100.0)
        assertNull(env.player().source)

        env.room.state.value = state(audio("a1"), env.s(0.0))
        env.run(1000.0)
        assertNotNull(env.player().source)
        env.controller.close()
        assertTrue(env.factory.players.all { it.released })
        assertFalse(env.controller.debug.value.loadsMedia)
        // Nothing follows the room any more.
        env.room.state.value = state(audio("a2"), env.s(1000.0))
        env.run(1000.0)
        assertEquals(1, env.factory.players.size)
        assertEquals(0, env.clock.pendingTimers, "no timers left")
    }

    @Test
    fun bearerMediaMakesUrlsAbsoluteAndKeepsTheTokenOnItsServer() {
        val item = audio("a1")
        val media = bearerMedia("https://tt.example/", { "tok" })
        val own = media(item, ChosenSource("/media/a1/audio.m4a", 0.0, video = false, original = false)) as MediaSource.Url
        assertEquals("https://tt.example/media/a1/audio.m4a", own.url)
        assertEquals(mapOf("Authorization" to "Bearer tok"), own.headers)
        assertFalse("tok" in own.toString())
        val video = media(item, ChosenSource("media/a1/mezz.mp4", 0.0, video = true, original = false)) as MediaSource.Url
        assertEquals("https://tt.example/media/a1/mezz.mp4", video.url)
        assertTrue(video.hasVideo)
        val sameHost = media(item, ChosenSource("HTTPS://TT.example/x", 0.0, video = false, original = false)) as MediaSource.Url
        assertEquals(mapOf("Authorization" to "Bearer tok"), sameHost.headers)
        val other = media(item, ChosenSource("https://cdn.example/a.m4a?sig=abc", 0.0, video = false, original = false)) as MediaSource.Url
        assertEquals(emptyMap(), other.headers, "no token for another origin")
        val prefix = media(item, ChosenSource("https://tt.example.evil/a", 0.0, video = false, original = false)) as MediaSource.Url
        assertEquals(emptyMap(), prefix.headers)
        val noToken = bearerMedia("https://tt.example", { null })(item, ChosenSource("/a", 0.0, false, false)) as MediaSource.Url
        assertEquals(emptyMap(), noToken.headers)
    }

    @Test
    fun sourceNamesAndNumbersForTheOverlay() {
        assertEquals("audio.m4a", describeSource(MediaSource.Url("https://h/media/x/audio.m4a?sig=secret&exp=1"), false, 0.0))
        assertEquals("song.flac (local)", describeSource(MediaSource.File("/data/cache/song.flac"), false, 0.0))
        assertEquals("original (original, -2.5 dB)", describeSource(MediaSource.Url("https://h/media/x/original"), true, -2.5))
        assertEquals("original (original)", describeSource(MediaSource.Url("https://h/media/x/original"), true, 0.0))
        assertEquals("+1.3", formatFixed(1.25, 1, signed = true))
        assertEquals("-1.3", formatFixed(-1.25, 1))
        assertEquals("0.0", formatFixed(-0.01, 1, signed = true))
        assertEquals("12", formatFixed(11.5, 0))
        assertEquals("1.030", formatFixed(1.03, 3))
    }

    private companion object {
        const val BASE = "https://tt.example"
    }
}
