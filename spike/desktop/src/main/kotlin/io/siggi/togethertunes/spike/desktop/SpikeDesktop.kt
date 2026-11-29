package io.siggi.togethertunes.spike.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.siggi.togethertunes.desktop.mpv.LibMpv
import io.siggi.togethertunes.desktop.mpv.LibMpvLocator
import io.siggi.togethertunes.desktop.mpv.Mpv
import io.siggi.togethertunes.desktop.mpv.MpvSoftwareRenderer
import io.siggi.togethertunes.desktop.mpv.MpvVideo
import io.siggi.togethertunes.desktop.mpv.MpvVideoFrames
import io.siggi.togethertunes.spike.RoomFollower
import io.siggi.togethertunes.spike.SpikeDebug
import io.siggi.togethertunes.spike.SpikePlayer
import io.siggi.togethertunes.spike.SyncLoop
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/** libmpv as a spike player: `hr-seek` for exact seeks, `speed` with pitch correction (mpv's default `scaletempo2`). */
class MpvSpikePlayer(private val mpv: Mpv) : SpikePlayer {
    override val name = "libmpv"
    @Volatile private var loading = false

    init {
        mpv.addEventListener { id, _ ->
            if (id == LibMpv.EVENT_PLAYBACK_RESTART) loading = false
        }
    }

    override fun load(url: String, video: Boolean, startMs: Double) {
        loading = true
        mpv.setProperty("speed", 1.0)
        mpv.setProperty("start", "%.3f".format(startMs / 1000))
        mpv.setProperty("pause", false)
        mpv.command("loadfile", url, "replace")
    }

    override fun positionMs(): Double? {
        if (loading) return null
        if (mpv.getFlag("seeking") == true || mpv.getFlag("core-idle") == true) return null
        return mpv.getDouble("time-pos")?.times(1000)
    }

    override fun seek(ms: Double) = mpv.command("seek", "%.3f".format(ms / 1000), "absolute+exact")
    override fun setRate(rate: Double) = mpv.setProperty("speed", rate)
    override fun setPaused(paused: Boolean) = mpv.setProperty("pause", paused)
    override fun stop() = mpv.command("stop")
}

/**
 * `./gradlew :spike:desktop:run --args="<baseUrl> <user> <password> [room] [--seconds N] [--log file]"`
 */
fun main(args: Array<String>) {
    val positional = args.filter { !it.startsWith("--") && args.getOrNull(args.indexOf(it) - 1)?.startsWith("--") != true }
    if (positional.size < 3) {
        System.err.println("usage: <baseUrl> <user> <password> [room] [--seconds N] [--log file]")
        exitProcess(2)
    }
    val (baseUrl, user, password) = positional
    val room = positional.getOrNull(3) ?: "testroom"
    val seconds = args.indexOf("--seconds").takeIf { it >= 0 }?.let { args[it + 1].toLong() }
    val logFile = args.indexOf("--log").takeIf { it >= 0 }?.let { File(args[it + 1]) }
    val logOut = logFile?.printWriter()
    val log: (String) -> Unit = { line ->
        val l = "SPIKE[desktop] $line"
        println(l)
        logOut?.apply { println(l); flush() }
    }

    val mpv = Mpv(LibMpvLocator.load().lib)
    mpv.setOption("vo", "libmpv")
    mpv.setOption("keep-open", "yes")
    mpv.setOption("terminal", "no")
    mpv.setOption("hr-seek", "yes")
    mpv.setOption("idle", "yes")
    mpv.initialize()
    val size = AtomicReference<Pair<Int, Int>?>()
    val frames = MpvVideoFrames()
    val renderer = MpvSoftwareRenderer(mpv, { size.get() }, frames::publish)
    fun updateSize() {
        val w = mpv.getLong("dwidth"); val h = mpv.getLong("dheight")
        size.set(if (w != null && h != null) w.toInt() to h.toInt() else null)
    }
    mpv.observe("dwidth", LibMpv.FORMAT_INT64) { updateSize() }
    mpv.observe("dheight", LibMpv.FORMAT_INT64) { updateSize() }
    val player = MpvSpikePlayer(mpv)
    mpv.startEventLoop()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val follower = RoomFollower(baseUrl, user, password, room, log)
    val loop = SyncLoop(follower, player, Executors.newSingleThreadExecutor { Thread(it, "spike-player").apply { isDaemon = true } }.asCoroutineDispatcher(), log)
    scope.launch { follower.run() }
    scope.launch { loop.run() }

    fun shutdown() {
        scope.cancel()
        renderer.close()
        mpv.close()
        frames.close()
        follower.close()
        logOut?.close()
    }

    application {
        Window(
            onCloseRequest = { shutdown(); exitApplication() },
            title = "Sync spike (libmpv)", // not-ui (throwaway spike)
            state = rememberWindowState(width = 900.dp, height = 650.dp),
        ) {
            if (seconds != null) {
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    delay(seconds * 1000)
                    shutdown()
                    exitApplication()
                }
            }
            val d by loop.debug.collectAsState()
            TogetherTunesTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        MpvVideo(frames, Modifier.fillMaxWidth().weight(1f))
                        Text(debugText("libmpv", d), Modifier.padding(12.dp), fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

fun debugText(player: String, d: SpikeDebug): String = buildString { // not-ui (throwaway spike)
    appendLine("$player  ${d.state}  ${d.title}")
    appendLine("drift %s ms   rate %.2f   lead %.0f ms".format(d.driftMs?.let { "%.1f".format(it) } ?: "-", d.rate, d.leadMs))
    appendLine("last 10 s: median |drift| %s ms, max %s ms".format(
        d.medianAbs10s?.let { "%.1f".format(it) } ?: "-", d.maxAbs10s?.let { "%.1f".format(it) } ?: "-"))
    append("clock offset %s ms, rtt %s ms  %s".format(
        d.offsetMs?.let { "%.1f".format(it) } ?: "-", d.rttMs?.let { "%.1f".format(it) } ?: "-", d.note))
}
