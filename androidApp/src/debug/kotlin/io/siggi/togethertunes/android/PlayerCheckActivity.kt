package io.siggi.togethertunes.android

import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import io.siggi.togethertunes.android.player.AndroidPlayback
import io.siggi.togethertunes.android.player.ExoPlatformPlayer
import io.siggi.togethertunes.android.player.ExoPlatformPlayerFactory
import io.siggi.togethertunes.android.player.NowPlaying
import io.siggi.togethertunes.android.player.PlaybackControls
import io.siggi.togethertunes.android.player.PlayerVideo
import io.siggi.togethertunes.shared.alone.mediaUrl
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.abs

/**
 * Debug builds only: checks of the ExoPlayer [PlatformPlayer] against a test server, for an agent driving the
 * emulator (`adb reverse tcp:PORT tcp:PORT` first). Start it with
 * `adb shell am start -n io.siggi.togethertunes/io.siggi.togethertunes.android.PlayerCheckActivity --es baseUrl http://127.0.0.1:PORT --es token … --es audioId … --es videoId …`
 * (`--ez noVideoDecode true` leaves the video track out, for an emulator that can't decode H.264;
 * `--ei bgSeconds N` then keeps a song playing for N seconds, for the background check) and read
 * `adb logcat -s PlayerCheck`: one `CHECK <name> OK|FAILED …` line per check, then `DONE passed=… failed=…`,
 * and `BG …` lines while it keeps playing. The token is never logged.
 */
@OptIn(UnstableApi::class)
class PlayerCheckActivity : ComponentActivity() {
    private val lines = mutableStateListOf<String>()
    private var passed = 0
    private var failed = 0
    private val players = mutableListOf<PlatformPlayer>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val baseUrl = intent.getStringExtra("baseUrl").orEmpty().trimEnd('/') // not-ui
        val token = intent.getStringExtra("token").orEmpty() // not-ui
        val audioId = intent.getStringExtra("audioId").orEmpty() // not-ui
        val videoId = intent.getStringExtra("videoId").orEmpty() // not-ui
        val bgSeconds = intent.getIntExtra("bgSeconds", 0) // not-ui
        val noVideoDecode = intent.getBooleanExtra("noVideoDecode", false) // not-ui
        if (baseUrl.isEmpty()) {
            // Opened again without the extras (e.g. by the system from the media notification): nothing to check.
            finish()
            return
        }
        val factory = AndroidPlayback.factory(this)
        setContent {
            TogetherTunesTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        PlayerVideo(factory, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                        Column(Modifier.padding(8.dp)) {
                            for (l in lines) Text(l, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            try {
                run(factory, baseUrl, token, audioId, videoId, bgSeconds, noVideoDecode)
            } catch (e: Throwable) {
                result("run", false, "${e.javaClass.simpleName}: ${e.message} ${e.cause}")
            }
            log("DONE passed=$passed failed=$failed") // not-ui
            if (bgSeconds > 0) background(factory, bgSeconds)
        }
    }

    override fun onDestroy() {
        players.forEach { it.release() }
        AndroidPlayback.setControls(this, null)
        super.onDestroy()
    }

    private suspend fun run(factory: ExoPlatformPlayerFactory, base: String, token: String, audioId: String, videoId: String, bgSeconds: Int, noVideoDecode: Boolean) {
        val api = ApiClient(base, { token })
        val audio = api.get<ItemDetails>("/api/items/$audioId")
        val video = api.get<ItemDetails>("/api/items/$videoId")
        val bearer = mapOf("Authorization" to "Bearer $token") // not-ui
        val audioUrl = base + mediaUrl(audioId, audio.mediaVersion, "audio.m4a")
        val videoUrl = base + mediaUrl(videoId, video.mediaVersion, "mezz.mp4")

        // 1. The bearer header: plays; without it the server refuses at once (no retries).
        val a = create(factory)
        a.load(MediaSource.Url(audioUrl, bearer))
        val ready = awaitReady(a, 10_000)
        result("bearer", ready && abs(a.durationMs - (audio.durationMs ?: 0L).toDouble()) < 100, "ready=$ready duration=${a.durationMs}")

        val refused = create(factory)
        var t0 = SystemClock.elapsedRealtime()
        refused.load(MediaSource.Url(audioUrl))
        awaitError(refused, 10_000)
        var took = SystemClock.elapsedRealtime() - t0
        result("no-header", refused.error?.httpStatus in setOf(401, 403) && took < 3000, "error=${refused.error} after ${took}ms")

        t0 = SystemClock.elapsedRealtime()
        refused.load(MediaSource.Url(base + mediaUrl("01a2238a-0000-7000-8000-000000000000", 1, "audio.m4a"), bearer))
        awaitError(refused, 10_000)
        took = SystemClock.elapsedRealtime() - t0
        result("not-found", refused.error?.httpStatus == 404 && took < 3000, "error=${refused.error} after ${took}ms")
        refused.release()

        // 2. Exact seeks (audio, and video between keyframes), paused.
        for (pos in listOf(1234.0, 2501.0, 377.0, 3333.0)) {
            val landed = seek(a, pos)
            result("seek-audio-$pos", landed && abs(a.positionMs - pos) <= 1.0 && !a.seeking, "landed=$landed position=${a.positionMs}")
        }
        val v = create(factory)
        if (noVideoDecode) {
            // The emulator's system image can't decode H.264 (see the A0 spike): the video track is left out, the
            // rest (the mezzanine's audio, seeks, the picture choice, the crossfade) is checked all the same.
            val exo = (v as ExoPlatformPlayer).exoPlayer
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true).build()
        }
        v.load(MediaSource.Url(videoUrl, bearer, hasVideo = true))
        result("video-ready", awaitReady(v, 10_000), "duration=${v.durationMs} state=${v.readyState} error=${v.error} noVideoDecode=$noVideoDecode")
        for (pos in listOf(2517.0, 1111.0, 3900.0)) {
            val landed = seek(v, pos)
            result("seek-video-$pos", landed && abs(v.positionMs - pos) <= 1.0, "landed=$landed position=${v.positionMs}")
        }
        var pre = false
        v.preroll { pre = it }
        delay(200)
        result("preroll", pre, "")
        // A seek replaced by an unload completes false.
        var replaced: Boolean? = null
        v.seek(500.0) { replaced = it }
        v.unload()
        delay(100)
        result("seek-cancelled", replaced == false && v.readyState == ReadyState.NONE, "completed=$replaced state=${v.readyState}")

        // 3. Rates with the pitch kept: the position advances at the rate.
        for (rate in listOf(1.05, 0.95)) {
            seek(a, 0.0)
            a.rate = rate
            a.play()
            awaitPlaying(a)
            delay(300)
            // A least-squares line through samples every 20 ms (the emulator's audio position is noisy).
            val xs = mutableListOf<Double>()
            val ys = mutableListOf<Double>()
            val w0 = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - w0 < 2800 && !a.ended) {
                xs += (SystemClock.elapsedRealtime() - w0).toDouble()
                ys += a.positionMs
                delay(20)
            }
            val mx = xs.average()
            val my = ys.average()
            val slope = xs.indices.sumOf { (xs[it] - mx) * (ys[it] - my) } / xs.indices.sumOf { (xs[it] - mx) * (xs[it] - mx) }
            val params = (a as ExoPlatformPlayer).exoPlayer.playbackParameters
            result("rate-$rate", abs(slope - rate) < 0.03 && params.speed == rate.toFloat() && params.pitch == 1f,
                "slope=${"%.4f".format(slope)} speed=${params.speed} pitch=${params.pitch}")
            a.pause()
        }
        a.rate = 1.0

        // 4. The end.
        seek(a, a.durationMs - 400.0)
        var ended = false
        a.listener = PlayerListener { _, e -> if (e is PlayerEvent.Ended) ended = true }
        a.play()
        withTimeoutOrNull(3000) { while (!ended) delay(20) }
        result("ended", ended && a.ended && a.paused, "ended=${a.ended} paused=${a.paused}")
        a.listener = null

        // 5. Two players crossfading: audio → video, the picture and the heard player follow.
        v.load(MediaSource.Url(videoUrl, bearer, hasVideo = true))
        awaitReady(v, 10_000)
        seek(a, 500.0)
        seek(v, 500.0)
        a.gain = 1.0
        v.gain = 0.0
        a.play()
        v.play()
        awaitPlaying(a)
        awaitPlaying(v)
        val shownAtStart = factory.videoPlayer.value === (v as ExoPlatformPlayer).exoPlayer
        val mainAtStart = factory.mainPlayer.value === a
        for (step in 1..10) {
            a.gain = 1.0 - step / 10.0
            v.gain = step / 10.0
            delay(15)
        }
        val volumes = "a=${(a as ExoPlatformPlayer).exoPlayer.volume} v=${v.exoPlayer.volume}"
        val mainAfter = factory.mainPlayer.value === v
        a.unload()
        result("crossfade", shownAtStart && mainAtStart && mainAfter && a.exoPlayer.volume == 0f && v.exoPlayer.volume == 1f,
            "shown=$shownAtStart mainBefore=$mainAtStart mainAfter=$mainAfter $volumes")
        v.muted = true
        val mutedVolume = v.exoPlayer.volume
        v.muted = false
        result("mute", mutedVolume == 0f && v.exoPlayer.volume == 1f && v.gain == 1.0, "muted=$mutedVolume")
        result("output-latency", v.outputLatencyMs == 0.0, "outputLatencyMs=${v.outputLatencyMs} (in ExoPlayer's position)")

        // 6. The media session reports the heard player.
        AndroidPlayback.setNowPlaying(this, NowPlaying("Player check", "TogetherTunes")) // not-ui
        AndroidPlayback.setControls(this, object : PlaybackControls {
            override val canPlayPause = true
            override fun play() { players.lastOrNull { !(it as ExoPlatformPlayer).released }?.play() }
            override fun pause() { players.lastOrNull { !(it as ExoPlatformPlayer).released }?.pause() }
        })
        val session = AndroidPlayback.sessionPlayer(this)
        delay(300)
        result("session", session.playWhenReady && session.mediaMetadata.title == "Player check", "playWhenReady=${session.playWhenReady} state=${session.playbackState}")
        v.pause()
        if (bgSeconds <= 0) {
            a.release()
            v.release()
        } else {
            v.release()
            a.load(MediaSource.Url(audioUrl, bearer))
            awaitReady(a, 10_000)
        }
    }

    /** Keeps the song playing for [seconds] (looped), logging the position: press Home meanwhile. */
    private suspend fun background(factory: ExoPlatformPlayerFactory, seconds: Int) {
        val p = players.first { !(it as ExoPlatformPlayer).released }
        p.listener = PlayerListener { player, e -> if (e is PlayerEvent.Ended) { player.seek(0.0); player.play() } }
        p.play()
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < seconds * 1000L) {
            log("BG t=${(SystemClock.elapsedRealtime() - start) / 1000} position=${p.positionMs.toLong()} paused=${p.paused} state=${p.readyState} interrupted=${factory.interrupted}") // not-ui
            delay(1000)
        }
        p.pause()
        log("BG DONE") // not-ui
    }

    private fun create(factory: ExoPlatformPlayerFactory): PlatformPlayer = factory.create().also { players += it }

    private fun result(name: String, ok: Boolean, details: String) {
        if (ok) passed++ else failed++
        log("CHECK $name ${if (ok) "OK" else "FAILED"} $details") // not-ui
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        lines += line
    }

    private suspend fun awaitReady(p: PlatformPlayer, timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { while (p.readyState != ReadyState.READY || p.seeking) delay(10); true } ?: false

    private suspend fun awaitError(p: PlatformPlayer, timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { while (p.error == null) delay(10) }
    }

    private suspend fun awaitPlaying(p: PlatformPlayer) {
        withTimeoutOrNull(5000) { while (!(p as ExoPlatformPlayer).exoPlayer.isPlaying) delay(10) }
    }

    private suspend fun seek(p: PlatformPlayer, ms: Double): Boolean = suspendCancellableCoroutine { c ->
        p.seek(ms) { if (c.isActive) c.resume(it) }
    }

    private companion object {
        const val TAG = "PlayerCheck" // not-ui
    }
}
