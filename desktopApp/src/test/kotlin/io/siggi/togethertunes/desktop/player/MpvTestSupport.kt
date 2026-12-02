package io.siggi.togethertunes.desktop.player

import com.sun.net.httpserver.HttpServer
import io.siggi.togethertunes.desktop.mpv.LibMpv
import io.siggi.togethertunes.desktop.mpv.LibMpvLocator
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlayerEvent
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Test media made once per test JVM with ffmpeg (the tests are skipped where libmpv or ffmpeg is missing). */
object TestMedia {
    val dir: File by lazy { Files.createTempDirectory("tt-mpv-test").toFile().apply { deleteOnExit() } }

    private val ffmpeg: String? by lazy {
        listOf("/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg", "/usr/bin/ffmpeg").firstOrNull { File(it).canExecute() }
    }

    /** 30 s of a 440 Hz tone, AAC (like `audio.m4a`). */
    val audio: File by lazy {
        make("audio.m4a", "-f", "lavfi", "-i", "sine=frequency=440:duration=30", "-c:a", "aac", "-b:a", "128k")
    }

    /** 30 s of 320×180 30 fps H.264 (2 s closed GOPs, no B-frames) + AAC (like `mezz.mp4`). */
    val video: File by lazy {
        make(
            "mezz.mp4",
            "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=30:duration=30",
            "-f", "lavfi", "-i", "sine=frequency=330:duration=30",
            "-c:v", "libx264", "-preset", "veryfast", "-g", "60", "-bf", "0", "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", "128k", "-shortest",
        )
    }

    /** Not a media file. */
    val garbage: File by lazy { File(dir, "garbage.m4a").apply { writeText("this is not a media file\n".repeat(200)) } }

    private fun make(name: String, vararg args: String): File {
        val out = File(dir, name)
        val ff = ffmpeg
        assumeTrue(ff != null, "ffmpeg not installed")
        val p = ProcessBuilder(listOf(ff!!, "-y", "-loglevel", "error") + args + out.path).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) { "ffmpeg failed: $log" }
        return out
    }

    fun lib(): LibMpv {
        val loaded = LibMpvLocator.loadOrNull()
        assumeTrue(loaded != null, "libmpv not installed")
        return loaded!!.lib
    }
}

/**
 * A factory without sound output (`ao=null`; `MPV_TEST_AO=coreaudio` etc. and `MPV_TEST_HWDEC` to try the real
 * output and decoder by hand) and a way to run code on its player thread, plus every event the
 * players sent.
 */
class PlayerHarness : AutoCloseable {
    val factory = MpvPlatformPlayerFactory(
        TestMedia.lib(),
        MpvPlayerOptions(
            audioOutput = System.getenv("MPV_TEST_AO") ?: "null",
            hwdec = System.getenv("MPV_TEST_HWDEC") ?: "no",
            // ao=null pretends to have a 200 ms device buffer that a paused seek doesn't empty, so mpv's position
            // after one is off by it (real outputs aren't); a small one keeps the tests' positions meaningful.
            extra = if (System.getenv("MPV_TEST_AO") == null) mapOf("ao-null-buffer" to "0.02") else emptyMap(),
            // Without an output mpv starts within ~8 ms of `pause=no` (the default is for real outputs).
            initialUnpauseLeadMs = if (System.getenv("MPV_TEST_AO") == null) 8.0 else MpvPlatformPlayer.INITIAL_UNPAUSE_LEAD_MS,
        ),
    )
    val events = CopyOnWriteArrayList<Pair<PlatformPlayer, PlayerEvent>>()

    fun <T> on(action: () -> T): T {
        val f = CompletableFuture<T>()
        factory.execute {
            try {
                f.complete(action())
            } catch (t: Throwable) {
                f.completeExceptionally(t)
            }
        }
        try {
            return f.get(10, TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            // Show where the player thread is stuck.
            Thread.getAllStackTraces().filterKeys { it.name.startsWith("tt-player") || it.name.startsWith("mpv") }
                .forEach { (t, st) -> System.err.println("${t.name}:\n  " + st.joinToString("\n  ")) }
            throw e
        }
    }

    fun newPlayer(): PlatformPlayer = on {
        factory.create().also { p -> p.listener = io.siggi.togethertunes.shared.player.PlayerListener { pl, e -> events += pl to e } }
    }

    /** Waits until [condition] (checked on the player thread) holds. */
    fun waitFor(what: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!on(condition)) {
            check(System.nanoTime() < end) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    /** Completes with a callback's value (registered on the player thread). */
    fun <T> callback(start: ((T) -> Unit) -> Unit): T {
        val f = CompletableFuture<T>()
        on { start { f.complete(it) } }
        return f.get(10, TimeUnit.SECONDS)
    }

    override fun close() {
        on { factory.release() }
    }
}

/**
 * A tiny HTTP server for the media files, with Range support, that wants `Authorization: Bearer good` (else 403)
 * and answers 404 for anything else than `/media/…` files it knows.
 */
class MediaServer(private val files: Map<String, File>, private val latencyMs: Long = 0) : AutoCloseable {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val base: String get() = "http://127.0.0.1:${server.address.port}"

    /** The Authorization headers of every request (to check what was sent). */
    val authorizations = CopyOnWriteArrayList<String?>()

    /** The bytes sent per path (body bytes of 200 / 206 answers). */
    val served = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()

    fun servedBytes(path: String): Long = served[path]?.get() ?: 0

    init {
        server.createContext("/") { ex ->
            ex.use {
                // Like a server some way off: each answer starts after the latency.
                if (latencyMs > 0) Thread.sleep(latencyMs)
                val auth = ex.requestHeaders.getFirst("Authorization")
                authorizations += auth
                val file = files[ex.requestURI.path]
                if (file == null) {
                    ex.sendResponseHeaders(404, -1)
                    return@use
                }
                if (auth != "Bearer good") {
                    ex.sendResponseHeaders(403, -1)
                    return@use
                }
                val bytes = file.readBytes()
                val range = ex.requestHeaders.getFirst("Range")?.let { Regex("""bytes=(\d+)-(\d*)""").find(it) }
                ex.responseHeaders.add("Accept-Ranges", "bytes")
                ex.responseHeaders.add("Content-Type", if (file.name.endsWith(".mp4")) "video/mp4" else "audio/mp4")
                if (range == null) {
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    if (ex.requestMethod != "HEAD") send(ex, bytes, 0, bytes.size)
                } else {
                    val from = range.groupValues[1].toInt()
                    val to = range.groupValues[2].toIntOrNull()?.coerceAtMost(bytes.size - 1) ?: (bytes.size - 1)
                    if (from >= bytes.size) {
                        ex.responseHeaders.add("Content-Range", "bytes */${bytes.size}")
                        ex.sendResponseHeaders(416, -1)
                        return@use
                    }
                    ex.responseHeaders.add("Content-Range", "bytes $from-$to/${bytes.size}")
                    ex.sendResponseHeaders(206, (to - from + 1).toLong())
                    if (ex.requestMethod != "HEAD") send(ex, bytes, from, to - from + 1)
                }
            }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        server.start()
    }

    /** Writes the body in pieces, counting what got out (a client that stops reading ends it early). */
    private fun send(ex: com.sun.net.httpserver.HttpExchange, bytes: ByteArray, from: Int, n: Int) {
        val counter = served.getOrPut(ex.requestURI.path) { java.util.concurrent.atomic.AtomicLong() }
        var at = from
        val end = from + n
        try {
            while (at < end) {
                val k = minOf(16 * 1024, end - at)
                ex.responseBody.write(bytes, at, k)
                counter.addAndGet(k.toLong())
                at += k
            }
        } catch (_: java.io.IOException) {
            // The client went away.
        }
    }

    override fun close() = server.stop(0)
}
