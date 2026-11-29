package io.siggi.togethertunes.spike.android

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.compose.PlayerSurface
import io.siggi.togethertunes.spike.RoomFollower
import io.siggi.togethertunes.spike.SpikeDebug
import io.siggi.togethertunes.spike.SpikePlayer
import io.siggi.togethertunes.spike.SyncLoop
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** ExoPlayer as a spike player: exact seeks, `PlaybackParameters` speed (pitch kept by Sonic). */
@OptIn(UnstableApi::class)
class ExoSpikePlayer(val exo: ExoPlayer) : SpikePlayer {
    override val name = "ExoPlayer"

    init {
        exo.setSeekParameters(SeekParameters.EXACT)
    }

    override fun load(url: String, video: Boolean, startMs: Double) {
        exo.setPlaybackParameters(PlaybackParameters(1f))
        exo.setMediaItem(MediaItem.fromUri(url), startMs.toLong())
        exo.prepare()
        exo.playWhenReady = true
    }

    override fun positionMs(): Double? =
        if (exo.playbackState == Player.STATE_READY && exo.isPlaying) exo.currentPosition.toDouble() else null

    override fun seek(ms: Double) = exo.seekTo(ms.toLong())
    override fun setRate(rate: Double) = exo.setPlaybackParameters(PlaybackParameters(rate.toFloat()))
    override fun setPaused(paused: Boolean) { exo.playWhenReady = !paused }
    override fun stop() = exo.stop()
}

/**
 * `adb reverse tcp:PORT tcp:PORT`, then
 * `adb shell am start -n io.siggi.togethertunes.spike/.SpikeActivity -e baseUrl http://127.0.0.1:PORT -e user alice -e password …`
 */
class SpikeActivity : ComponentActivity() {
    private var exo: ExoPlayer? = null
    private var follower: RoomFollower? = null

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val baseUrl = intent.getStringExtra("baseUrl") ?: "http://127.0.0.1:18080"
        val user = intent.getStringExtra("user") ?: "alice"
        val password = intent.getStringExtra("password") ?: "alice-test-password"
        val room = intent.getStringExtra("room") ?: "testroom"
        val log: (String) -> Unit = { Log.i("SPIKE", "SPIKE[android] $it") }

        val exo = ExoPlayer.Builder(this, androidx.media3.exoplayer.DefaultRenderersFactory(this).setEnableDecoderFallback(true)).build().also { this.exo = it }
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                log("EVENT player error ${error.errorCodeName}: ${error.message} ${error.cause}")
            }
            override fun onPlaybackStateChanged(playbackState: Int) = log("EVENT exo state=$playbackState")
        })
        val follower = RoomFollower(baseUrl, user, password, room, log).also { this.follower = it }
        val loop = SyncLoop(follower, ExoSpikePlayer(exo), Dispatchers.Main.immediate, log, correct = intent.getStringExtra("correct") != "false",
            smoothMs = intent.getStringExtra("smoothMs")?.toDouble() ?: 0.0)
        lifecycleScope.launch(Dispatchers.Default) { follower.run() }
        lifecycleScope.launch { loop.run() }

        setContent {
            val d by loop.debug.collectAsState()
            TogetherTunesTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)) {
                            PlayerSurface(exo, Modifier.fillMaxSize())
                        }
                        Text(debugText(d), Modifier.padding(12.dp), fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        exo?.release()
        follower?.close()
        super.onDestroy()
    }
}

private fun debugText(d: SpikeDebug): String = buildString { // not-ui (throwaway spike)
    appendLine("ExoPlayer  ${d.state}  ${d.title}")
    appendLine("drift %s ms   rate %.2f   lead %.0f ms".format(d.driftMs?.let { "%.1f".format(it) } ?: "-", d.rate, d.leadMs))
    appendLine("last 10 s: median |drift| %s ms, max %s ms".format(
        d.medianAbs10s?.let { "%.1f".format(it) } ?: "-", d.maxAbs10s?.let { "%.1f".format(it) } ?: "-"))
    append("clock offset %s ms, rtt %s ms  %s".format(
        d.offsetMs?.let { "%.1f".format(it) } ?: "-", d.rttMs?.let { "%.1f".format(it) } ?: "-", d.note))
}
