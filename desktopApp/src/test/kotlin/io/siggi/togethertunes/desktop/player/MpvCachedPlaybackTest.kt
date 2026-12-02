package io.siggi.togethertunes.desktop.player

import io.siggi.togethertunes.desktop.mpv.MpvCacheStreams
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.offline.JdbcOfflineDriverFactory
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.sync.PlaySource
import io.siggi.togethertunes.shared.sync.SourceResolver
import io.siggi.togethertunes.shared.sync.SyncEngine
import io.siggi.togethertunes.shared.testing.PlayerCacheRig
import io.siggi.togethertunes.shared.time.CoroutineScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Play while downloading on desktop (PLAN.md A10): mpv reads through the shared range reader over `ttcache://`
 * ([MpvCacheStreams]) from a local HTTP server with a little latency. From an empty cache an item starts about as
 * fast as streaming it, exact seeks still land, the cached file is complete afterwards and every byte came from the
 * server once; and A3's sync check (the shared engine joining mid-song, audio and video) holds through the reader.
 * `MPVCACHE` lines print the measurements. Skipped where libmpv or ffmpeg is missing.
 */
class MpvCachedPlaybackTest {
    private val h = PlayerHarness()
    private val audioRef = MediaRef("a1", 1, "audio.m4a")
    private val videoRef = MediaRef("v1", 1, "mezz.mp4")
    private val server = MediaServer(
        mapOf(
            "/media/a1/v/1/audio.m4a" to TestMedia.audio,
            "/media/s1/v/1/audio.m4a" to TestMedia.audio, // the same file, streamed
            "/media/v1/v/1/mezz.mp4" to TestMedia.video,
        ),
        latencyMs = 40,
    )
    private val dir: File = Files.createTempDirectory("tt-mpv-cache").toFile()
    private val rig = PlayerCacheRig(dir.path, server.base, "good", JdbcOfflineDriverFactory())
    private val scope = CoroutineScope(SupervisorJob() + h.factory.dispatcher)
    private var engine: SyncEngine? = null

    @AfterTest
    fun tearDown() {
        engine?.let { e -> h.on { e.release() } }
        scope.cancel()
        h.close()
        rig.close()
        server.close()
        dir.deleteRecursively()
    }

    private fun now() = System.nanoTime() / 1e6

    /** Loads [source], waits until it is ready, plays it and waits until it moves; the ms to ready and to moving. */
    private fun start(p: PlatformPlayer, source: MediaSource): Pair<Double, Double> {
        val t0 = now()
        h.on { p.load(source, 0.0) }
        h.waitFor("ready") { p.readyState == ReadyState.READY || p.error != null }
        assertNull(h.on { p.error }, "no error")
        val ready = now() - t0
        h.on { p.play() }
        h.waitFor("moving") { p.positionMs > 100 }
        return ready to now() - t0
    }

    @Test
    fun anItemFromAnEmptyCacheStartsLikeAStreamAndIsStoredOnce() {
        // Warm up mpv's decoders and output once, so neither measurement carries the first start's costs.
        val warm = h.newPlayer()
        start(warm, MediaSource.File(TestMedia.audio.absolutePath))
        h.on { warm.release() }

        val streamed = h.newPlayer()
        val (streamReady, streamMoving) = start(streamed, MediaSource.Url("${server.base}/media/s1/v/1/audio.m4a", mapOf("Authorization" to "Bearer good")))
        h.on { streamed.unload() }

        val cached = h.newPlayer()
        val (cacheReady, cacheMoving) = start(cached, rig.source(audioRef))
        println("MPVCACHE start: stream ready %.0f ms, moving %.0f ms; cache ready %.0f ms, moving %.0f ms".format(streamReady, streamMoving, cacheReady, cacheMoving))
        assertTrue(cacheMoving <= streamMoving * 2 + 300, "through the cache $cacheMoving ms, streamed $streamMoving ms")

        // Exact seeks through the reader (A3: audio on the ms), on a second player of the partly cached file (one that
        // hasn't played yet: after playing, `ao=null`'s simulated device buffer offsets the position a little).
        val seeker = h.newPlayer()
        h.on { seeker.load(rig.source(audioRef), 0.0) }
        h.waitFor("ready") { seeker.readyState == ReadyState.READY || seeker.error != null }
        for (target in listOf(12_345.0, 3_210.0, 25_001.0)) {
            val landed = h.callback<Boolean> { cb -> seeker.seek(target, cb) }
            assertTrue(landed)
            val at = h.on { seeker.positionMs }
            assertTrue(abs(at - target) <= 1, "seek to $target landed at $at")
        }
        h.on { seeker.release() }

        // The rest follows in the background: the copy is complete, equal to the file, and every byte came once.
        val path = runBlocking { rig.awaitComplete(audioRef, 20_000) }
        assertNotNull(path, "the cached copy is complete")
        assertContentEquals(TestMedia.audio.readBytes(), File(path).readBytes())
        val length = TestMedia.audio.length()
        val served = runBlocking { rig.bytesServed(audioRef) }
        val twice = runBlocking { rig.bytesServedTwice(audioRef) }
        println("MPVCACHE bytes: file $length, served $served (twice $twice) in ${runBlocking { rig.requests(audioRef) }} requests; the server wrote ${server.servedBytes("/media/a1/v/1/audio.m4a")}")
        assertEquals(0, twice, "no byte twice")
        assertEquals(length, served, "each byte once")

        // Unloading lets the stream go.
        h.on { cached.unload() }
        h.waitFor("the stream closed") { MpvCacheStreams.openStreams == 0 }
    }

    @Test
    fun aFailedReadEndsTheFileWithAnError() {
        val p = h.newPlayer()
        h.on { p.load(rig.source(MediaRef("missing", 1, "audio.m4a")), 0.0) }
        h.waitFor("the error", 30_000) { p.error != null }
        val e = h.on { p.error }!!
        println("MPVCACHE missing file: ${e.kind} ${e.message}")
        assertTrue(h.events.any { (pl, ev) -> pl === p && ev is PlayerEvent.Error })
    }

    // ---- A3's sync check through the reader -----------------------------------------------------

    private fun engine(): SyncEngine = SyncEngine(
        players = h.factory,
        sources = SourceResolver { _, item, choice ->
            if (item.videoUrl != null && !choice.audioOnly) PlaySource(rig.source(videoRef, hasVideo = true)) else PlaySource(rig.source(audioRef))
        },
        serverNow = { System.currentTimeMillis().toDouble() },
        now = { System.nanoTime() / 1e6 },
        scheduler = CoroutineScheduler(scope),
    ).also { engine = it }

    private fun state(item: RoomItem, startedAgoMs: Long) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
        timeline = Timeline(TimelineState.PLAYING, "e1", System.currentTimeMillis() - startedAgoMs, 0),
        current = CurrentEntry(entryId = "e1", item = item),
    )

    /** The drift every 100 ms for [ms]; the samples after the first one within 40 ms (as in `MpvSyncTest`). */
    private fun steadyDrift(e: SyncEngine, ms: Long, label: String): List<Double> {
        val all = mutableListOf<Double>()
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) {
            h.on { e.debug() }.let { d ->
                d.driftMs?.let { all += it }
                if (System.getenv("MPVSYNC_VERBOSE") != null) println("MPVCACHE-DBG $label drift=${d.driftMs} rate=${d.rate} pos=${d.positionMs} seeks=${d.player?.seeks} ready=${d.player?.readyState} last=${d.player?.lastAction}")
            }
            Thread.sleep(100)
        }
        val first = all.indexOfFirst { abs(it) <= 40 }
        assertTrue(first >= 0, "$label: never within 40 ms: $all")
        val steady = all.drop(first).map { abs(it) }.sorted()
        println(
            "MPVCACHE sync $label: within 40 ms after ${first * 100} ms, then median %.1f ms, p95 %.1f ms, max %.1f ms (%d samples)"
                .format(steady[steady.size / 2], steady[(steady.size * 95 / 100).coerceAtMost(steady.size - 1)], steady.last(), steady.size),
        )
        return steady
    }

    @Test
    fun joiningMidSongHoldsTheTimelineThroughTheReader() {
        val e = engine()
        val item = RoomItem(id = "a1", kind = "audio", status = "ready", durationMs = 30_000, title = "a1", audioUrl = "/media/a1/v/1/audio.m4a")
        h.on {
            e.start()
            e.update(state(item, startedAgoMs = 6000))
        }
        val steady = steadyDrift(e, 8000, "audio join")
        assertTrue(steady[steady.size / 2] <= 20, "median ${steady[steady.size / 2]}")
        assertTrue(steady[steady.size * 95 / 100] <= 40, "p95 ${steady[steady.size * 95 / 100]}")
        assertEquals(0, runBlocking { rig.bytesServedTwice(audioRef) })
    }

    @Test
    fun joiningAVideoMidSongHoldsTheTimelineThroughTheReader() {
        val e = engine()
        val item = RoomItem(
            id = "v1", kind = "video", status = "ready", durationMs = 30_000, title = "v1",
            audioUrl = "/media/v1/v/1/audio.m4a", videoUrl = "/media/v1/v/1/mezz.mp4",
        )
        h.on {
            e.start()
            e.update(state(item, startedAgoMs = 1500))
        }
        val steady = steadyDrift(e, 8000, "video join")
        assertTrue(steady[steady.size / 2] <= 40, "median ${steady[steady.size / 2]}")
        assertNotNull(h.factory.videoPlayer.value, "the picture shows")
        val path = runBlocking { rig.awaitComplete(videoRef, 20_000) }
        assertNotNull(path, "the video's cached copy is complete")
        assertEquals(0, runBlocking { rig.bytesServedTwice(videoRef) })
        assertEquals(TestMedia.video.length(), runBlocking { rig.bytesServed(videoRef) })
    }
}
