package io.siggi.togethertunes.shared.player

import io.siggi.togethertunes.shared.time.VirtualClock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakePlayerTest {
    private val song = MediaSource.Url("https://tt.example/api/items/a/audio.m4a", mapOf("Authorization" to "Bearer x"))
    private val video = MediaSource.Url("https://tt.example/api/items/b/mezz.mp4", hasVideo = true)

    private class Setup(model: FakePlayerModel = FakePlayerModel()) {
        val clock = VirtualClock()
        val factory = FakePlayerFactory(clock, model)
        val events = mutableListOf<Pair<String, PlayerEvent>>()

        fun player(): FakePlayer = factory.create().also { p ->
            p.listener = PlayerListener { player, e -> events += (player as FakePlayer).name to e }
        }

        fun eventsOf(p: FakePlayer): List<PlayerEvent> = events.filter { it.first == p.name }.map { it.second }
    }

    private fun assertNear(expected: Double, actual: Double, tolerance: Double = 1e-6) =
        assertTrue(kotlin.math.abs(expected - actual) <= tolerance, "expected $expected, got $actual")

    @Test
    fun loadsAfterLoadMsWithTheLibrarysDurationAndStartPosition() {
        val s = Setup()
        s.factory.library.durations[song.url] = 90_000.0
        val p = s.player()
        p.load(song, startMs = 12_000.0)
        assertEquals(ReadyState.NONE, p.readyState)
        assertTrue(p.durationMs.isNaN())
        assertEquals(12_000.0, p.positionMs)
        assertEquals(emptyList(), p.buffered)
        assertEquals(song, p.source)
        assertTrue(s.events.isEmpty(), "no event from inside the call")
        s.clock.advanceTo(99.0)
        assertEquals(ReadyState.NONE, p.readyState)
        s.clock.advanceTo(100.0)
        assertEquals(ReadyState.READY, p.readyState)
        assertEquals(90_000.0, p.durationMs)
        assertEquals(listOf(TimeRange(0.0, 90_000.0)), p.buffered)
        assertEquals(
            listOf(PlayerEvent.ReadyStateChanged(ReadyState.METADATA), PlayerEvent.ReadyStateChanged(ReadyState.READY)),
            s.eventsOf(p),
        )
        assertTrue(p.paused)
        assertEquals(12_000.0, p.positionMs, "loading doesn't play")
    }

    @Test
    fun startPositionIsClampedToTheFile() {
        val s = Setup()
        s.factory.library.defaultDurationMs = 5_000.0
        val p = s.player()
        p.load(song, startMs = 9_000.0)
        s.clock.advanceBy(100.0)
        assertEquals(5_000.0, p.positionMs)
    }

    @Test
    fun playAdvancesAtTheRateWithSkewAndPauseStops() {
        val s = Setup(FakePlayerModel(skewPpm = 1000.0))
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.play()
        assertFalse(p.paused)
        s.clock.advanceBy(1000.0)
        assertNear(1001.0, p.positionMs)
        p.rate = 1.05
        s.clock.advanceBy(1000.0)
        assertNear(1001.0 + 1050.0 * 1.001, p.positionMs)
        p.pause()
        val at = p.positionMs
        s.clock.advanceBy(5000.0)
        assertEquals(at, p.positionMs)
        assertEquals(
            listOf(PlayerEvent.PausedChanged(false), PlayerEvent.PausedChanged(true)),
            s.eventsOf(p).filterIsInstance<PlayerEvent.PausedChanged>(),
        )
    }

    @Test
    fun playingBeforeReadyStartsWhenLoaded() {
        val s = Setup()
        val p = s.player()
        p.load(song)
        p.play()
        s.clock.advanceBy(100.0)
        assertEquals(0.0, p.positionMs)
        s.clock.advanceBy(250.0)
        assertNear(250.0, p.positionMs)
    }

    @Test
    fun seekRunsForSeekMsThenLandsAndFreezes() {
        val s = Setup(FakePlayerModel(seekMs = 40.0, freezeMs = 30.0))
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.play()
        s.clock.advanceBy(500.0)
        val results = mutableListOf<Boolean>()
        p.seek(20_000.0) { results += it }
        assertTrue(p.seeking)
        s.clock.advanceBy(39.0)
        assertTrue(p.seeking)
        assertNear(500.0, p.positionMs, 1e-9) // still the old position, standing still
        s.clock.advanceBy(1.0)
        assertFalse(p.seeking)
        assertEquals(listOf(true), results)
        assertEquals(20_000.0, p.positionMs)
        s.clock.advanceBy(30.0)
        assertEquals(20_000.0, p.positionMs, "frozen after landing")
        s.clock.advanceBy(100.0)
        assertNear(20_100.0, p.positionMs)
    }

    @Test
    fun aNewerSeekCancelsTheOlderOne() {
        val s = Setup()
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        val results = mutableListOf<String>()
        p.seek(1_000.0) { results += "a $it" }
        s.clock.advanceBy(20.0)
        p.seek(2_000.0) { results += "b $it" }
        s.clock.advanceBy(20.0)
        assertEquals(listOf("a false"), results)
        assertTrue(p.seeking)
        s.clock.advanceBy(20.0)
        assertEquals(listOf("a false", "b true"), results)
        assertEquals(2_000.0, p.positionMs)
    }

    @Test
    fun seekBeforeMetadataSetsTheStartAndSeekWithNothingLoadedFails() {
        val s = Setup()
        val p = s.player()
        val results = mutableListOf<Boolean>()
        p.seek(1_000.0) { results += it }
        p.load(song)
        p.seek(3_000.0) { results += it }
        assertFalse(p.seeking)
        s.clock.advanceBy(100.0)
        assertEquals(listOf(false, true), results)
        assertEquals(3_000.0, p.positionMs)
    }

    @Test
    fun aStuckSeekNeverLandsAndALoadCancelsIt() {
        val s = Setup(FakePlayerModel(seekMs = Double.POSITIVE_INFINITY))
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.play()
        val results = mutableListOf<Boolean>()
        p.seek(10_000.0) { results += it }
        s.clock.advanceBy(60_000.0)
        assertTrue(p.seeking)
        assertTrue(results.isEmpty())
        p.model = FakePlayerModel()
        p.load(song, startMs = 10_000.0) // the sync engine's reload
        s.clock.advanceBy(0.0)
        assertEquals(listOf(false), results)
        assertFalse(p.seeking)
        assertTrue(p.paused)
    }

    @Test
    fun rateChangesLoseThePositionLikeAVPlayer() {
        val s = Setup(FakePlayerModel(rateChangeLossMs = 30.0))
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.rate = 1.03 // paused: nothing lost
        p.play()
        s.clock.advanceBy(1000.0)
        assertNear(1030.0, p.positionMs)
        p.rate = 1.0
        assertNear(1000.0, p.positionMs)
        p.rate = 1.0 // unchanged: no op, nothing lost
        assertNear(1000.0, p.positionMs)
        assertEquals(
            listOf(FakePlayerOp.Rate(1.03), FakePlayerOp.Rate(1.0)),
            p.ops.filterIsInstance<FakePlayerOp.Rate>(),
        )
        assertFailsWith<IllegalArgumentException> { p.rate = 0.0 }
        assertFailsWith<IllegalArgumentException> { p.rate = Double.NaN }
    }

    @Test
    fun reachesTheEndAtTheRightTime() {
        val s = Setup(FakePlayerModel(freezeMs = 50.0))
        s.factory.library.defaultDurationMs = 10_000.0
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.seek(8_000.0)
        p.play()
        s.clock.advanceBy(40.0) // landed at 140, frozen until 190
        p.rate = 2.0 // 2000 ms of file left at double speed: ends at 190 + 1000
        s.clock.advanceTo(1189.0)
        assertFalse(p.ended)
        s.clock.advanceTo(1190.0)
        assertTrue(p.ended)
        assertTrue(p.paused)
        assertEquals(10_000.0, p.positionMs)
        val events = s.eventsOf(p)
        assertEquals(PlayerEvent.Ended, events.last())
        assertEquals(PlayerEvent.PausedChanged(true), events[events.size - 2])
        // Playing again at the end ends again at once; a seek clears it.
        p.play()
        assertFalse(p.ended)
        s.clock.advanceBy(0.0)
        assertTrue(p.ended)
        p.seek(0.0)
        assertFalse(p.ended)
    }

    @Test
    fun pausingAndRateChangesMoveTheEnd() {
        val s = Setup()
        s.factory.library.defaultDurationMs = 2_000.0
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.play()
        s.clock.advanceBy(1_000.0)
        p.pause()
        s.clock.advanceBy(5_000.0)
        assertFalse(p.ended)
        p.play()
        p.rate = 0.5 // 1000 ms left: 2000 ms
        s.clock.advanceBy(1_999.0)
        assertFalse(p.ended)
        s.clock.advanceBy(1.0)
        assertTrue(p.ended)
    }

    @Test
    fun prerollCompletesWhenReadyAndRemovesTheStartLatency() {
        val s = Setup(FakePlayerModel(startLatencyMs = 150.0))
        val p = s.player()
        p.load(song)
        val results = mutableListOf<Boolean>()
        p.preroll { results += it }
        s.clock.advanceBy(99.0)
        assertTrue(results.isEmpty())
        s.clock.advanceBy(1.0)
        assertEquals(listOf(true), results)
        assertTrue(p.prerolled)
        p.play()
        s.clock.advanceBy(100.0)
        assertNear(100.0, p.positionMs, 1e-9)

        // Without a preroll a play starts 150 ms late.
        p.pause()
        p.seek(0.0)
        s.clock.advanceBy(40.0)
        p.play()
        s.clock.advanceBy(150.0)
        assertEquals(0.0, p.positionMs)
        s.clock.advanceBy(100.0)
        assertNear(100.0, p.positionMs, 1e-9)
    }

    @Test
    fun prerollFailsWithNothingLoadedAndIsCancelledByALoadOrSeek() {
        val s = Setup()
        val p = s.player()
        val results = mutableListOf<String>()
        p.preroll { results += "empty $it" }
        p.load(song)
        p.preroll { results += "loading $it" }
        p.load(video)
        p.preroll { results += "seek $it" }
        s.clock.advanceBy(100.0)
        p.seek(5_000.0)
        p.preroll { results += "seeking $it" }
        s.clock.advanceBy(40.0)
        assertEquals(listOf("empty false", "loading false", "seek true", "seeking true"), results)
        val r2 = mutableListOf<Boolean>()
        p.preroll { r2 += it }
        p.seek(1_000.0)
        s.clock.advanceBy(0.0)
        assertEquals(listOf(true), r2, "already ready: completes at once")
    }

    @Test
    fun gainIsClampedAndOnlyChangesAreRecorded() {
        val s = Setup(FakePlayerModel(maxGain = 1.0))
        val p = s.player()
        p.gain = 0.5
        p.gain = 0.5
        p.gain = 2.0
        assertEquals(1.0, p.gain)
        assertEquals(1.0, p.maxGain)
        p.muted = true
        p.muted = true
        assertTrue(p.muted)
        assertEquals(
            listOf(FakePlayerOp.Gain(0.5), FakePlayerOp.Gain(1.0), FakePlayerOp.Muted(true)),
            p.ops,
        )
        assertFailsWith<IllegalArgumentException> { p.gain = -0.1 }
        val loud = FakePlayer("loud", { s.clock.now }, s.clock, FakePlayerModel(maxGain = 4.0))
        loud.gain = 2.0
        assertEquals(2.0, loud.gain)
    }

    @Test
    fun gainRateAndMutedSurviveALoad() {
        val s = Setup()
        val p = s.player()
        p.gain = 0.25
        p.muted = true
        p.rate = 1.03
        p.load(song)
        p.unload()
        assertEquals(0.25, p.gain)
        assertTrue(p.muted)
        assertEquals(1.03, p.rate)
    }

    @Test
    fun bufferingStopsAdvancing() {
        val s = Setup()
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.play()
        s.clock.advanceBy(1_000.0)
        p.setBuffering(true)
        assertEquals(ReadyState.METADATA, p.readyState)
        s.clock.advanceBy(2_000.0)
        assertNear(1_000.0, p.positionMs)
        assertFalse(p.paused, "buffering isn't a pause")
        p.setBuffering(false)
        s.clock.advanceBy(500.0)
        assertNear(1_500.0, p.positionMs)
        assertEquals(
            listOf(
                ReadyState.METADATA, ReadyState.READY, // load
                ReadyState.METADATA, ReadyState.READY, // buffering
            ),
            s.eventsOf(p).filterIsInstance<PlayerEvent.ReadyStateChanged>().map { it.state },
        )
    }

    @Test
    fun aBufferingLoadStaysAtMetadataAndPrerollWaits() {
        val s = Setup()
        val p = s.player()
        p.setBuffering(true)
        p.load(song)
        val results = mutableListOf<Boolean>()
        p.preroll { results += it }
        s.clock.advanceBy(500.0)
        assertEquals(ReadyState.METADATA, p.readyState)
        assertTrue(results.isEmpty())
        p.setBuffering(false)
        s.clock.advanceBy(0.0)
        assertEquals(ReadyState.READY, p.readyState)
        assertEquals(listOf(true), results)
    }

    @Test
    fun scriptedLoadFailureAndFailingMidPlay() {
        val s = Setup()
        val forbidden = PlayerError(PlayerError.Kind.HTTP, httpStatus = 403)
        s.factory.library.failures[song.url] = forbidden
        val p = s.player()
        p.load(song)
        val prerolls = mutableListOf<Boolean>()
        p.preroll { prerolls += it }
        s.clock.advanceBy(100.0)
        assertEquals(forbidden, p.error)
        assertEquals(listOf<PlayerEvent>(PlayerEvent.Error(forbidden)), s.eventsOf(p))
        assertEquals(listOf(false), prerolls)
        p.play()
        assertTrue(p.paused, "an errored player doesn't play")

        // A load clears the error; then the file fails while playing.
        p.load(video)
        assertNull(p.error)
        s.clock.advanceBy(100.0)
        p.play()
        s.clock.advanceBy(1_000.0)
        val decode = PlayerError(PlayerError.Kind.DECODE, message = "decoder failed")
        p.fail(decode)
        assertTrue(p.paused)
        assertEquals(decode, p.error)
        s.clock.advanceBy(0.0)
        assertEquals(PlayerEvent.Error(decode), s.eventsOf(p).last())
        assertNear(1_000.0, p.positionMs)
    }

    @Test
    fun outputLatencyAndNoise() {
        var noise = 0.0
        val s = Setup(FakePlayerModel(outputLatencyMs = 20.0, positionNoise = { noise }))
        val p = s.player()
        assertEquals(20.0, p.outputLatencyMs)
        p.load(song)
        s.clock.advanceBy(100.0)
        p.play()
        s.clock.advanceBy(1_000.0)
        noise = 120.0
        assertNear(1_120.0, p.positionMs)
        assertNear(1_000.0, p.truePositionMs)
        assertNear(980.0, p.heardPositionMs)
        p.outputLatencyMs = 180.0 // Bluetooth headphones
        p.outputLatencyMs = 180.0
        s.clock.advanceBy(0.0)
        assertNear(820.0, p.heardPositionMs)
        assertEquals(
            listOf(PlayerEvent.OutputLatencyChanged(180.0)),
            s.eventsOf(p).filterIsInstance<PlayerEvent.OutputLatencyChanged>(),
        )
    }

    @Test
    fun customBufferedRanges() {
        val s = Setup()
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.bufferedRanges = listOf(TimeRange(0.0, 8_000.0), TimeRange(30_000.0, 40_000.0))
        assertTrue(isBuffered(p.buffered, 7_000.0))
        assertFalse(isBuffered(p.buffered, 7_600.0))
        assertFalse(isBuffered(p.buffered, 20_000.0))
        assertTrue(isBuffered(p.buffered, 30_000.0))
    }

    @Test
    fun twoPlayersOnOneClockPreloadAndCrossfade() {
        val s = Setup()
        s.factory.library.durations[song.url] = 20_000.0
        val a = s.player()
        val b = s.player()
        assertEquals(listOf("player1", "player2"), s.factory.players.map { it.name })
        a.load(song)
        s.clock.advanceBy(100.0)
        a.play()
        s.clock.advanceBy(10_000.0)
        // 10 s before the end: the second player loads the next entry silently.
        b.gain = 0.0
        b.load(video)
        b.preroll { }
        s.clock.advanceBy(10_000.0)
        assertTrue(a.ended)
        assertEquals(ReadyState.READY, b.readyState)
        assertEquals(0.0, b.positionMs)
        b.play()
        b.gain = 1.0
        a.unload()
        s.clock.advanceBy(500.0)
        assertNear(500.0, b.positionMs)
        assertEquals(ReadyState.NONE, a.readyState)
        assertEquals(
            listOf(
                "player1" to FakePlayerOp.Load(song.url, 0.0),
                "player1" to FakePlayerOp.Play,
                "player2" to FakePlayerOp.Gain(0.0),
                "player2" to FakePlayerOp.Load(video.url, 0.0),
                "player2" to FakePlayerOp.Preroll,
                "player2" to FakePlayerOp.Play,
                "player2" to FakePlayerOp.Gain(1.0),
                "player1" to FakePlayerOp.Unload,
            ),
            s.factory.opLog,
        )
    }

    @Test
    fun releaseFailsWhatsPendingAndStopsEvents() {
        val s = Setup(FakePlayerModel(seekMs = 1_000.0))
        val p = s.player()
        p.load(song)
        s.clock.advanceBy(100.0)
        p.play()
        val results = mutableListOf<Boolean>()
        p.seek(5_000.0) { results += it }
        s.events.clear()
        p.release()
        p.release() // twice is fine
        s.clock.advanceBy(2_000.0)
        assertEquals(listOf(false), results)
        assertTrue(s.events.isEmpty())
        assertTrue(p.released)
        assertFailsWith<IllegalStateException> { p.play() }
        assertFailsWith<IllegalStateException> { p.load(song) }
        assertEquals(FakePlayerOp.Release, p.ops.last())
    }

    @Test
    fun localFilesPlayLikeUrls() {
        val s = Setup()
        val file = MediaSource.File("/data/pinned/abc/audio.m4a")
        s.factory.library.durations[file.path] = 3_000.0
        val p = s.player()
        p.load(file)
        s.clock.advanceBy(100.0)
        assertEquals(3_000.0, p.durationMs)
        assertEquals(FakePlayerOp.Load(file.path, 0.0), p.ops.single())
    }
}
