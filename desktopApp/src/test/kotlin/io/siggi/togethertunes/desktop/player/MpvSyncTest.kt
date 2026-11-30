package io.siggi.togethertunes.desktop.player

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.sync.PlaySource
import io.siggi.togethertunes.shared.sync.SourceResolver
import io.siggi.togethertunes.shared.sync.SyncEngine
import io.siggi.togethertunes.shared.time.CoroutineScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared [SyncEngine] driving real [MpvPlatformPlayer]s (no sound output) in real time: joining a playing
 * timeline mid-song holds it within the 40 ms band, and the audio-only switch crossfades between two mpv instances
 * without leaving it. Prints the measured drift (`MPVSYNC` lines). Skipped where libmpv or ffmpeg is missing.
 */
class MpvSyncTest {
    private val h = PlayerHarness()
    private val scope = CoroutineScope(SupervisorJob() + h.factory.dispatcher)
    private val engine = SyncEngine(
        players = h.factory,
        sources = SourceResolver { _, item, choice ->
            if (item.videoUrl != null && !choice.audioOnly) {
                PlaySource(MediaSource.File(TestMedia.video.absolutePath, hasVideo = true))
            } else {
                PlaySource(MediaSource.File((if (item.videoUrl != null) TestMedia.video else TestMedia.audio).absolutePath))
            }
        },
        serverNow = { System.currentTimeMillis().toDouble() },
        now = { System.nanoTime() / 1e6 },
        scheduler = CoroutineScheduler(scope),
    )

    @AfterTest
    fun tearDown() {
        h.on { engine.release() }
        scope.cancel()
        h.close()
    }

    private fun state(item: RoomItem, startedAgoMs: Long) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", name = "Room", controlMode = "open"),
        timeline = Timeline(TimelineState.PLAYING, "e1", System.currentTimeMillis() - startedAgoMs, 0),
        current = CurrentEntry(entryId = "e1", item = item),
    )

    /** Samples the heard drift every 100 ms for [ms]; returns the samples after the first one within 40 ms. */
    private fun steadyDrift(ms: Long, label: String): List<Double> {
        val all = mutableListOf<Double>()
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) {
            h.on { engine.debug() }.let { d ->
                d.driftMs?.let { all += it }
                if (System.getenv("MPVSYNC_VERBOSE") != null) { // every sample, for looking into a run
                    val p = d.player
                    val mp = h.factory.mainPlayer.value
                    println("MPVSYNC-DBG $label drift=${d.driftMs} rate=${d.rate} pos=${d.positionMs} seeks=${p?.seeks} lead=${p?.leadMs} settling=${p?.settling} ready=${p?.readyState} seeking=${p?.seeking} last=${p?.lastAction} speed=${mp?.mpvProperty("speed")} apts=${mp?.mpvProperty("audio-pts")} tpos=${mp?.mpvProperty("time-pos")}")
                }
            }
            Thread.sleep(100)
        }
        val first = all.indexOfFirst { abs(it) <= 40 }
        assertTrue(first >= 0, "$label: never within 40 ms: $all")
        val steady = all.drop(first).map { abs(it) }.sorted()
        println(
            "MPVSYNC $label: within 40 ms after ${first * 100} ms, then median %.1f ms, p95 %.1f ms, max %.1f ms (%d samples)"
                .format(steady[steady.size / 2], steady[(steady.size * 95 / 100).coerceAtMost(steady.size - 1)], steady.last(), steady.size),
        )
        return steady
    }

    @Test
    fun joiningMidSongHoldsTheTimeline() {
        val item = RoomItem(id = "a1", kind = "audio", status = "ready", durationMs = 30_000, title = "a1", audioUrl = "/m/a1/audio.m4a")
        h.on {
            engine.start()
            engine.update(state(item, startedAgoMs = 6000))
        }
        val steady = steadyDrift(9000, "audio join")
        assertTrue(steady[steady.size / 2] <= 20, "median ${steady[steady.size / 2]}")
        assertTrue(steady[steady.size * 95 / 100] <= 40, "p95 ${steady[steady.size * 95 / 100]}")
        val d = h.on { engine.debug() }
        val player = assertNotNull(d.player)
        assertFalse(player.paused)
        assertTrue(player.seeks >= 1, "started with a seek")
    }

    @Test
    fun theAudioOnlySwitchCrossfadesBetweenTwoInstances() {
        val item = RoomItem(
            id = "v1", kind = "video", status = "ready", durationMs = 30_000, title = "v1",
            audioUrl = "/m/v1/audio.m4a", videoUrl = "/m/v1/mezz.mp4",
        )
        h.on {
            engine.start()
            engine.update(state(item, startedAgoMs = 1500))
        }
        steadyDrift(10_000, "video join")
        assertNotNull(h.factory.videoPlayer.value, "the picture shows")
        h.on { engine.audioOnly = true }
        h.waitFor("the switch to audio only", 4000) { engine.debug().let { it.switching == null && it.source?.video == false } }
        val steady = steadyDrift(2500, "after the switch")
        assertTrue(steady[steady.size / 2] <= 40, "median after the switch ${steady[steady.size / 2]}")
        assertNull(h.factory.videoPlayer.value, "no picture in audio-only mode")
        assertNotNull(h.factory.mainPlayer.value, "the audio player is heard")
    }
}
