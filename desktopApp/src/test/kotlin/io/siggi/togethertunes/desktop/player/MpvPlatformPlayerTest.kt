package io.siggi.togethertunes.desktop.player

import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.ReadyState
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * [MpvPlatformPlayer] on real libmpv (no sound output) with files made by ffmpeg: loading, exact seeks, preroll,
 * rate, the end, gain and mute, the bearer header over HTTP and the errors. Skipped where libmpv or ffmpeg is missing.
 */
class MpvPlatformPlayerTest {
    private val h = PlayerHarness()

    @AfterTest
    fun tearDown() = h.close()

    private fun audio() = MediaSource.File(TestMedia.audio.absolutePath)
    private fun video() = MediaSource.File(TestMedia.video.absolutePath, hasVideo = true)

    @Test
    fun loadsPausedAtTheStartPositionWithItsDuration() {
        val p = h.newPlayer()
        h.on { p.load(audio(), 2500.0) }
        assertEquals(ReadyState.NONE, h.on { p.readyState })
        assertEquals(2500.0, h.on { p.positionMs })
        assertTrue(h.on { p.durationMs }.isNaN())
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        assertTrue(h.on { p.paused })
        assertTrue(abs(h.on { p.durationMs } - 30_000) < 50, "duration ${h.on { p.durationMs }}")
        assertTrue(abs(h.on { p.positionMs } - 2500) <= 1, "start ${h.on { p.positionMs }}")
        val states = h.events.map { it.second }.filterIsInstance<PlayerEvent.ReadyStateChanged>().map { it.state }
        assertEquals(listOf(ReadyState.READY), states, "ready once the file has started at its start position")
        assertEquals(listOf(TimeRangeOf(0.0, h.on { p.durationMs })), h.on { p.buffered }.map { TimeRangeOf(it.startMs, it.endMs) })
    }

    @Test
    fun seeksLandExactlyWhilePaused() {
        val p = h.newPlayer()
        h.on { p.load(audio()) }
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        for (target in listOf(1234.0, 7777.0, 377.0, 25_001.0)) {
            val landed = h.callback<Boolean> { cb -> p.seek(target, cb) }
            assertTrue(landed)
            assertFalse(h.on { p.seeking })
            val pos = h.on { p.positionMs }
            assertTrue(abs(pos - target) <= 1, "audio seek to $target landed at $pos")
        }
        // A video between keyframes (every 2 s): not the keyframe before, but the first frame at or after the target
        // (mpv starts the audio there too), so within one frame (33 ms at 30 fps).
        h.on { p.load(video()) }
        h.waitFor("video ready") { p.readyState == ReadyState.READY }
        for (target in listOf(2517.0, 1111.0, 9900.0)) {
            assertTrue(h.callback<Boolean> { cb -> p.seek(target, cb) })
            val pos = h.on { p.positionMs }
            assertTrue(pos >= target - 1 && pos <= target + 34, "video seek to $target landed at $pos")
        }
    }

    @Test
    fun aReplacedSeekOrPrerollCompletesFalse() {
        val p = h.newPlayer()
        h.on { p.load(audio()) }
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        assertTrue(h.callback<Boolean> { cb -> p.preroll(cb) })
        val first = java.util.concurrent.CompletableFuture<Boolean>()
        val second = java.util.concurrent.CompletableFuture<Boolean>()
        h.on {
            p.seek(5000.0) { first.complete(it) }
            p.seek(6000.0) { second.complete(it) }
        }
        assertFalse(first.get())
        assertTrue(second.get())
        val unloaded = java.util.concurrent.CompletableFuture<Boolean>()
        h.on {
            p.seek(8000.0) { unloaded.complete(it) }
            p.unload()
        }
        assertFalse(unloaded.get())
        assertEquals(ReadyState.NONE, h.on { p.readyState })
        assertFalse(h.callback<Boolean> { cb -> p.preroll(cb) })
        // A seek before the file is open only moves the start.
        h.on {
            p.load(audio())
            p.seek(4321.0)
        }
        h.waitFor("ready at the moved start") { p.readyState == ReadyState.READY }
        assertTrue(abs(h.on { p.positionMs } - 4321) <= 1, "moved start ${h.on { p.positionMs }}")
    }

    @Test
    fun playsAtTheRateWithThePitchKept() {
        val p = h.newPlayer()
        h.on { p.load(audio(), 1000.0) }
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        for (rate in listOf(1.05, 0.95)) {
            h.on {
                p.rate = rate
                p.play()
            }
            assertFalse(h.on { p.paused })
            Thread.sleep(300)
            val samples = mutableListOf<Pair<Double, Double>>()
            repeat(20) {
                samples += System.nanoTime() / 1e6 to h.on { p.positionMs }
                Thread.sleep(50)
            }
            val slope = slope(samples)
            assertTrue(abs(slope - rate) < 0.01, "rate $rate: position moved at $slope")
            assertEquals("yes", h.on { (p as MpvPlatformPlayer).mpvProperty("audio-pitch-correction") })
            h.on { p.pause() }
        }
        Thread.sleep(100) // the pause reaches the audio output a few ms after the call
        val at = h.on { p.positionMs }
        Thread.sleep(300)
        assertTrue(abs(h.on { p.positionMs } - at) < 1, "paused stays put")
    }

    @Test
    fun scheduledStartsRunFromThePositionAtTheMoment() {
        val p = h.newPlayer() as MpvPlatformPlayer
        h.on { p.load(audio()) }
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        assertTrue(p.scheduledStart)
        for (round in 1..3) {
            val from = 4000.0 * round
            val moment = MpvPlatformPlayer.nowMs() + 250
            val set = h.callback<Boolean> { cb -> p.startAt(from, 250.0, cb) }
            assertTrue(set)
            assertFalse(h.on { p.paused })
            Thread.sleep(700)
            val err = h.on { p.positionMs } - (from + (MpvPlatformPlayer.nowMs() - moment))
            println("MPVSTART round $round: %.1f ms off, unpause lead %.1f ms".format(err, p.unpauseLeadMs))
            assertTrue(abs(err) <= 30, "round $round: $err ms off the moment")
            h.on { p.pause() }
        }
        // A moment already past: it plays as if it had started then.
        val moment = MpvPlatformPlayer.nowMs()
        assertTrue(h.callback<Boolean> { cb -> p.startAt(20_000.0, 0.0, cb) })
        Thread.sleep(600)
        val err = h.on { p.positionMs } - (20_000 + (MpvPlatformPlayer.nowMs() - moment))
        assertTrue(abs(err) <= 40, "a late start is $err ms off")
        // A pause before the seek landed completes it with false and stays paused.
        val cancelled = java.util.concurrent.CompletableFuture<Boolean>()
        h.on {
            p.startAt(2000.0, 300.0) { cancelled.complete(it) }
            p.pause()
        }
        assertFalse(cancelled.get())
        Thread.sleep(500)
        assertTrue(h.on { p.paused })
        val at = h.on { p.positionMs }
        Thread.sleep(200)
        assertTrue(abs(h.on { p.positionMs } - at) < 1, "still paused")
    }

    @Test
    fun theEndPausesAndSendsEnded() {
        val p = h.newPlayer()
        h.on { p.load(audio(), 29_400.0) }
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        h.on { p.play() }
        h.waitFor("ended", 5000) { p.ended }
        assertTrue(h.on { p.paused })
        val events = h.events.map { it.second }
        assertTrue(PlayerEvent.Ended in events)
        assertEquals(PlayerEvent.PausedChanged(true), events.last { it is PlayerEvent.PausedChanged })
        // A seek clears it.
        assertTrue(h.callback<Boolean> { cb -> p.seek(1000.0, cb) })
        assertFalse(h.on { p.ended })
    }

    @Test
    fun gainIsCubicInMpvsVolumeAndMuteIsSeparate() {
        val p = h.newPlayer() as MpvPlatformPlayer
        h.on { p.load(audio()) }
        h.waitFor("ready") { p.readyState == ReadyState.READY }
        assertEquals(1000.0, p.maxGain)
        fun volume() = p.mpvProperty("volume")?.toDouble() ?: -1.0 // thread-safe read, also inside waitFor
        h.on { p.gain = 0.125 }
        h.waitFor("volume 50") { abs((p.mpvProperty("volume")?.toDouble() ?: 0.0) - 50) < 0.01 }
        h.on { p.gain = 2.0 } // an original's +6 dB
        h.waitFor("volume 126") { abs((p.mpvProperty("volume")?.toDouble() ?: 0.0) - 125.992) < 0.01 }
        h.on { p.gain = 5000.0 }
        assertEquals(1000.0, h.on { p.gain })
        h.waitFor("volume 1000") { abs(volume() - 1000) < 0.01 }
        h.on { p.muted = true }
        h.waitFor("muted") { p.mpvProperty("mute") == "yes" }
        assertEquals(1000.0, h.on { p.gain })
        h.on { p.gain = 0.0 }
        h.waitFor("silent") { abs(volume()) < 0.01 }
    }

    @Test
    fun theBearerHeaderIsSentAndRefusalsCarryTheirStatus() {
        MediaServer(mapOf("/media/a/audio.m4a" to TestMedia.audio)).use { server ->
            val p = h.newPlayer()
            val url = "${server.base}/media/a/audio.m4a"
            h.on { p.load(MediaSource.Url(url, mapOf("Authorization" to "Bearer good")), 3000.0) }
            h.waitFor("ready over HTTP") { p.readyState == ReadyState.READY }
            assertTrue(abs(h.on { p.positionMs } - 3000) <= 1)
            assertTrue(h.callback<Boolean> { cb -> p.seek(20_000.0, cb) })
            assertTrue(server.authorizations.isNotEmpty() && server.authorizations.all { it == "Bearer good" })
            val buffered = h.on { p.buffered }
            assertTrue(buffered.isNotEmpty() && buffered[0].endMs > 20_000, "buffered $buffered")

            // Without the header: 403 (and the next load sends no header from before).
            h.on { p.load(MediaSource.Url(url)) }
            h.waitFor("403") { p.error != null }
            assertEquals(PlayerError(PlayerError.Kind.HTTP, 403, h.on { p.error!!.message }), h.on { p.error })
            assertEquals(ReadyState.NONE, h.on { p.readyState })
            assertTrue(server.authorizations.last() == null)
            assertTrue(h.events.any { it.second is PlayerEvent.Error })

            h.on { p.load(MediaSource.Url("${server.base}/media/missing/audio.m4a", mapOf("Authorization" to "Bearer good"))) }
            h.waitFor("404") { p.error != null }
            assertEquals(404, h.on { p.error!!.httpStatus })
            assertFalse(h.on { p.error!!.message.contains("127.0.0.1") }, "no URL in the message")

            // load() clears the error.
            h.on { p.load(MediaSource.Url(url, mapOf("Authorization" to "Bearer good"))) }
            assertEquals(null, h.on { p.error })
            h.waitFor("ready again") { p.readyState == ReadyState.READY }
        }
    }

    @Test
    fun localFilesThatCantPlay() {
        val p = h.newPlayer()
        h.on { p.load(MediaSource.File(TestMedia.dir.resolve("missing.m4a").absolutePath)) }
        h.waitFor("missing file") { p.error != null }
        assertEquals(PlayerError.Kind.FILE, h.on { p.error!!.kind })
        h.on { p.load(MediaSource.File(TestMedia.garbage.absolutePath)) }
        h.waitFor("garbage") { p.error != null }
        assertEquals(PlayerError.Kind.DECODE, h.on { p.error!!.kind })
        assertFalse(h.callback<Boolean> { cb -> p.seek(10.0, cb) })
    }

    @Test
    fun twoPlayersCrossfadeAndThePictureFollowsTheLouderVideo() {
        val a = h.newPlayer() as MpvPlatformPlayer
        val v = h.newPlayer() as MpvPlatformPlayer
        h.on {
            a.load(audio(), 2000.0)
            v.load(video(), 2000.0)
            v.gain = 0.0
        }
        h.waitFor("both ready") { a.readyState == ReadyState.READY && v.readyState == ReadyState.READY }
        assertEquals(v, h.factory.videoPlayer.value, "the only video, though silent and paused")
        assertEquals(a, h.factory.mainPlayer.value)
        h.on {
            a.play()
            v.play()
        }
        // A stepped 150 ms fade like the sync engine's.
        for (step in 1..10) {
            h.on {
                a.gain = 1 - step / 10.0
                v.gain = step / 10.0
            }
            Thread.sleep(15)
        }
        assertEquals(v, h.factory.mainPlayer.value)
        h.waitFor("frames from the video player") { v.frames.takeLatestForDraw() != null }
        assertEquals(null, a.frames.takeLatestForDraw(), "vid=no: the audio player renders nothing")
        h.on { a.unload() }
        assertEquals(v, h.factory.mainPlayer.value)
        h.on { v.unload() }
        assertEquals(null, h.factory.videoPlayer.value)
        assertEquals(null, h.factory.mainPlayer.value)
    }

    @Test
    fun helpers() {
        assertEquals(100.0, mpvVolumeFor(1.0), 1e-9)
        assertEquals(50.0, mpvVolumeFor(0.125), 1e-9)
        assertEquals(0.0, mpvVolumeFor(-1.0))
        assertEquals(403, httpStatusIn("https: HTTP error 403 Forbidden"))
        assertEquals(null, httpStatusIn("Opening done"))
        assertTrue(validHeader("Authorization", "Bearer abc"))
        assertFalse(validHeader("Authorization", "Bearer abc\r\nX-Evil: 1"))
        assertFalse(validHeader("Bad Name", "x"))
        assertEquals("1.234500", seconds(1234.5))
        val old = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("is-IS"))
            assertEquals("1.050000", number(1.05), "never the locale's comma")
        } finally {
            java.util.Locale.setDefault(old)
        }
        assertNotNull(TestMedia.audio)
    }

    private data class TimeRangeOf(val start: Double, val end: Double)

    private fun slope(samples: List<Pair<Double, Double>>): Double {
        val n = samples.size
        val mx = samples.sumOf { it.first } / n
        val my = samples.sumOf { it.second } / n
        val num = samples.sumOf { (it.first - mx) * (it.second - my) }
        val den = samples.sumOf { (it.first - mx) * (it.first - mx) }
        return num / den
    }
}
