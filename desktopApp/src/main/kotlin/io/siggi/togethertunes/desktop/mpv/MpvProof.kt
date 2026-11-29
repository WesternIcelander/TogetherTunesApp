package io.siggi.togethertunes.desktop.mpv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.delay
import java.lang.management.ManagementFactory
import kotlin.system.exitProcess

/**
 * The A0 libmpv proof (temporary; the A3 desktop player builds on [Mpv] and [MpvSoftwareRenderer]): plays one local
 * file with sound and shows its video in a Compose window through the software render API.
 *
 * `./gradlew :desktopApp:run --args="--mpv-proof <file> [--seconds N] [--hwdec no|auto-copy]"`
 *
 * Prints the render stats and the process CPU every 5 s; `--seconds` quits after N seconds (for measuring).
 */
fun mpvProof(args: List<String>) {
    val file = args.getOrNull(args.indexOf("--mpv-proof") + 1) ?: run {
        System.err.println("usage: --mpv-proof <file> [--seconds N] [--hwdec no|auto-copy]")
        exitProcess(2)
    }
    val seconds = args.indexOf("--seconds").takeIf { it >= 0 }?.let { args[it + 1].toLong() }
    val hwdec = args.indexOf("--hwdec").takeIf { it >= 0 }?.let { args[it + 1] } ?: "no"

    val loaded = LibMpvLocator.load()
    println("libmpv: ${loaded.source} (client API ${loaded.apiMajor}.${loaded.apiMinor})")

    val mpv = Mpv(loaded.lib)
    mpv.setOption("vo", "libmpv") // frames only through the render API, never mpv's own window
    mpv.setOption("hwdec", hwdec)
    mpv.setOption("keep-open", "yes")
    mpv.setOption("terminal", "no")
    mpv.initialize()

    val videoSizeRef = java.util.concurrent.atomic.AtomicReference<Pair<Int, Int>?>()
    val frames = MpvVideoFrames()
    val renderer = MpvSoftwareRenderer(mpv, { videoSizeRef.get() }, frames::publish)

    var position by mutableStateOf(0.0)
    var duration by mutableStateOf(0.0)
    var paused by mutableStateOf(false)
    var stats by mutableStateOf("")
    mpv.observe("dwidth", LibMpv.FORMAT_INT64) { w ->
        val h = mpv.getLong("dheight")
        videoSizeRef.set(if (w is Long && h != null) w.toInt() to h.toInt() else null)
    }
    mpv.observe("dheight", LibMpv.FORMAT_INT64) { h ->
        val w = mpv.getLong("dwidth")
        videoSizeRef.set(if (h is Long && w != null) w.toInt() to h.toInt() else null)
    }
    mpv.observe("time-pos", LibMpv.FORMAT_DOUBLE) { position = (it as? Double) ?: 0.0 }
    mpv.observe("duration", LibMpv.FORMAT_DOUBLE) { duration = (it as? Double) ?: 0.0 }
    mpv.observe("pause", LibMpv.FORMAT_FLAG) { paused = it == true }
    mpv.addEventListener { id, error ->
        if (id == LibMpv.EVENT_END_FILE && error < 0) System.err.println("mpv: end of file with error $error")
    }
    mpv.startEventLoop()
    mpv.command("loadfile", file)

    fun shutdown() {
        renderer.close()
        mpv.close()
        frames.close()
    }

    application {
        Window(
            onCloseRequest = {
                shutdown()
                exitApplication()
            },
            title = "libmpv proof", // not-ui (temporary A0 proof window)
            state = rememberWindowState(width = 1000.dp, height = 700.dp),
        ) {
            LaunchedEffect(Unit) {
                val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
                val started = System.nanoTime()
                var lastWall = started
                var lastCpu = os.processCpuTime
                var lastFrames = 0L
                var lastNanos = 0L
                var lastDrawn = 0L
                while (true) {
                    delay(5000)
                    val now = System.nanoTime()
                    val cpu = os.processCpuTime
                    val rendered = renderer.framesRendered.get()
                    val nanos = renderer.renderNanos.get()
                    val drawn = frames.framesDrawn
                    val wallS = (now - lastWall) / 1e9
                    val cpuPct = (cpu - lastCpu) / 1e9 / wallS * 100
                    val fps = (rendered - lastFrames) / wallS
                    val drawFps = (drawn - lastDrawn) / wallS
                    val renderMs = if (rendered > lastFrames) (nanos - lastNanos) / 1e6 / (rendered - lastFrames) else 0.0
                    stats = "%s, render %.1f fps (%.1f ms incl. waiting), drawn %.1f fps, CPU %.0f%% of one core"
                        .format(videoSizeRef.get()?.let { "${it.first}x${it.second}" } ?: "-", fps, renderMs, drawFps, cpuPct)
                    println("stats: $stats, hwdec=$hwdec, t=${"%.0f".format((now - started) / 1e9)}s")
                    lastWall = now; lastCpu = cpu; lastFrames = rendered; lastNanos = nanos; lastDrawn = drawn
                    if (seconds != null && (now - started) / 1e9 >= seconds) {
                        shutdown()
                        exitApplication()
                    }
                }
            }
            TogetherTunesTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        MpvVideo(frames, Modifier.fillMaxWidth().weight(1f))
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Button(onClick = { mpv.setProperty("pause", !paused) }) {
                                Text(if (paused) "Play" else "Pause")
                            }
                            Text("%.1f / %.1f s".format(position, duration))
                            Text(stats)
                        }
                    }
                }
            }
        }
    }
}
