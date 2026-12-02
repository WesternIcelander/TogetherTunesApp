package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.FakePlayerOp
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.key
import io.siggi.togethertunes.shared.sync.ChosenSourceResolver
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [AlonePlayback] on the fake player and a virtual clock: the player follows the local timeline, and the timeline waits for the player. */
class AlonePlaybackTest {
    private class Rig {
        val f = AloneFixture()
        val factory = FakePlayerFactory(f.clock)
        val sources = ChosenSourceResolver { _, chosen -> MediaSource.Url("https://tt.test" + chosen.url, hasVideo = chosen.video) }
        val playback = AlonePlayback(f.session, factory, sources, f.clock, { f.clock.now })
        val session get() = f.session
        val player get() = factory.players.single()

        fun run(ms: Double) = f.clock.advanceBy(ms)
    }

    private fun assertNear(expected: Double, actual: Double, delta: Double, message: String = "") =
        assertTrue(abs(expected - actual) <= delta, "$message expected $expected ± $delta, was $actual")

    @Test
    fun theQueuePlaysThroughOnThePlayer() {
        val r = Rig()
        r.playback.start()
        r.session.add(listOf(song("a"), song("b")))
        r.run(1_000.0)
        assertEquals("https://tt.test/media/a/v/1/audio.m4a", r.player.source?.key)
        assertTrue(!r.player.paused)
        r.run(10_000.0)
        // the timeline waited for the 100 ms load, then both run together
        assertNear(r.session.positionMs(), r.player.positionMs, 50.0)
        r.run(50_000.0)
        assertEquals("b", r.session.currentId, "the end of a starts b")
        assertEquals("https://tt.test/media/b/v/1/audio.m4a", r.player.source?.key)
        assertEquals("a", r.f.finished.single().itemId)
        r.run(61_000.0)
        assertNull(r.session.currentId)
        assertEquals(TimelineState.IDLE, r.session.currentTimeline.state)
        assertNull(r.player.source, "emptied when idle")
        assertTrue(r.player.ops.none { it is FakePlayerOp.Seek }, "nothing seeks while it just plays")
    }

    @Test
    fun offlineAVideoWhoseVideoIsntHerePlaysItsAudioFromWhereItIs() {
        val f = AloneFixture()
        val factory = FakePlayerFactory(f.clock)
        val sources = ChosenSourceResolver { _, chosen -> MediaSource.Url("https://tt.test" + chosen.url, hasVideo = chosen.video) }
        var offline = false
        val playback = AlonePlayback(f.session, factory, sources, f.clock, { f.clock.now }, audioOnlyFor = { offline && it.id == "v" })
        playback.start()
        val video = song("v").copy(kind = "video", videoUrl = "/media/v/v/1/mezz.mp4")
        f.session.add(listOf(video))
        f.clock.advanceBy(10_000.0)
        val player = factory.players.single()
        assertEquals("https://tt.test/media/v/v/1/mezz.mp4", player.source?.key)
        // the connection goes; only the audio is on the device: it takes over at the position
        offline = true
        f.clock.advanceBy(500.0)
        assertEquals("https://tt.test/media/v/v/1/audio.m4a", player.source?.key)
        f.clock.advanceBy(1_000.0)
        assertNear(11_400.0, player.positionMs, 300.0)
        assertNear(f.session.positionMs(), player.positionMs, 100.0)
        assertEquals(false, playback.choiceFor(song("a")).audioOnly, "other songs keep the listener's choice")
    }

    @Test
    fun pauseSeekAndSkipAreDoneOnThePlayer() {
        val r = Rig()
        r.playback.start()
        r.session.add(listOf(song("a"), song("b")))
        r.run(5_000.0)
        r.session.pause()
        r.run(300.0)
        assertTrue(r.player.paused)
        val at = r.player.positionMs
        r.run(5_000.0)
        assertEquals(at, r.player.positionMs)
        r.session.seek(30_000.0)
        r.run(300.0)
        assertNear(30_000.0, r.player.positionMs, 1.0)
        assertTrue(r.player.paused)
        r.session.play()
        r.run(2_000.0)
        assertNear(32_000.0, r.player.positionMs, 100.0)
        assertNear(r.session.positionMs(), r.player.positionMs, 50.0)
        r.session.next()
        r.run(500.0)
        assertEquals("https://tt.test/media/b/v/1/audio.m4a", r.player.source?.key)
        assertTrue(r.player.positionMs < 1_000.0)
    }

    @Test
    fun theTimelineWaitsWhileThePlayerBuffers() {
        val r = Rig()
        r.playback.start()
        r.session.add(listOf(song("a")))
        r.run(5_000.0)
        val before = r.player.positionMs
        r.player.setBuffering(true)
        r.run(3_000.0)
        assertNear(before, r.session.positionMs(), 300.0, "the progress bar waits too")
        r.player.setBuffering(false)
        r.run(2_000.0)
        assertNear(before + 2_000.0, r.player.positionMs, 300.0)
        assertNear(r.session.positionMs(), r.player.positionMs, 300.0)
        assertTrue(r.player.ops.none { it is FakePlayerOp.Seek }, "no part of the song is skipped")
    }

    @Test
    fun aFileThatFailsIsSkipped() {
        val r = Rig()
        r.factory.library.failures["https://tt.test/media/bad/v/1/audio.m4a"] = PlayerError(PlayerError.Kind.HTTP, 404)
        r.playback.start()
        r.session.add(listOf(song("bad"), song("good")))
        r.run(1_000.0)
        assertEquals("good", r.session.currentId)
        assertEquals("skipped", r.session.state.value.history.first().state)
    }

    @Test
    fun audioOnlyLoadsTheAudioAtTheSamePosition() {
        val r = Rig()
        val video = song("v").copy(kind = "video", videoUrl = "/media/v/v/1/mezz.mp4")
        r.playback.start()
        r.session.add(listOf(video))
        r.run(4_000.0)
        assertEquals("https://tt.test/media/v/v/1/mezz.mp4", r.player.source?.key)
        val at = r.player.positionMs
        r.playback.audioOnly = true
        r.run(300.0)
        assertEquals("https://tt.test/media/v/v/1/audio.m4a", r.player.source?.key)
        assertNear(at, r.player.positionMs, 400.0)
        r.run(2_000.0)
        assertNear(r.session.positionMs(), r.player.positionMs, 300.0)
    }

    @Test
    fun stopReleasesThePlayerAndSavesThePosition() {
        val r = Rig()
        r.playback.start()
        r.session.add(listOf(song("a")))
        r.run(8_000.0)
        r.playback.stop()
        assertTrue(r.player.released)
        val restored = r.f.newSession()
        assertNear(8_000.0, restored.positionMs(), 300.0)
        r.playback.volume = 0.5 // harmless after stop
    }
}
