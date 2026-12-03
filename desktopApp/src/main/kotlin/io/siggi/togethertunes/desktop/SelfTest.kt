package io.siggi.togethertunes.desktop

import io.siggi.togethertunes.desktop.mpv.LibMpvLocator
import io.siggi.togethertunes.desktop.mpv.MpvLocale
import io.siggi.togethertunes.desktop.player.MpvPlatformPlayerFactory
import io.siggi.togethertunes.desktop.player.MpvPlayerOptions
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.PlayerListener
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * `TogetherTunes --self-test` (PLAN.md A11): checks what an installed copy needs from its trimmed runtime (`jlink`) and
 * its bundled libraries, without a window: libmpv loads and starts (with no video or audio output) and has the decoders
 * the server's media use, the app's player plays a short tone to its end (through [MpvPlatformPlayerFactory], as in the
 * app, with mpv's `null` audio output), the SQLite driver (offline database) works, and TLS has the elliptic-curve key
 * exchanges.
 * Prints one line per check to standard output; the exit code is 0 when everything passed. Used by
 * `tools/linux-package.sh --test` and for checking an installation by hand.
 */
internal object SelfTest {
    const val ARG = "--self-test" // not-ui

    fun run(): Int {
        val results = listOf(
            "libmpv" to ::libmpv, // not-ui
            "playback" to ::playback, // not-ui
            "sqlite" to ::sqlite, // not-ui
            "tls" to ::tls, // not-ui
        ).map { (name, check) ->
            val (ok, detail) = try {
                true to check()
            } catch (e: Throwable) {
                false to "${e.javaClass.simpleName}: ${e.message}"
            }
            println("$name: ${if (ok) "OK" else "FAILED"} ($detail)") // not-ui
            ok
        }
        println("runtime: ${System.getProperty("java.home")} (${System.getProperty("java.version")})") // not-ui
        return if (results.all { it }) 0 else 1
    }

    private fun libmpv(): String {
        val loaded = LibMpvLocator.load()
        val lib = loaded.lib
        val localeWas = MpvLocale.ensureCNumeric()
        val ctx = lib.mpv_create() ?: error(MpvLocale.createFailedMessage())
        try {
            lib.mpv_set_option_string(ctx, "vo", "null") // not-ui
            lib.mpv_set_option_string(ctx, "ao", "null") // not-ui
            val err = lib.mpv_initialize(ctx)
            check(err >= 0) { "mpv_initialize: ${lib.mpv_error_string(err)}" } // not-ui
            val version = string(lib, ctx, "mpv-version") // not-ui
            val decoders = string(lib, ctx, "decoder-list").orEmpty() // not-ui
            // As a string, the list is one `codec=<name>` line per decoder (JSON-like in some versions).
            val missing = listOf("h264", "aac", "opus", "mp3", "flac").filter { // not-ui
                !Regex("(codec=|\"codec\":\")${Regex.escape(it)}(\n|\")").containsMatchIn(decoders)
            }
            check(missing.isEmpty()) { "decoders missing: $missing" } // not-ui
            val locale = localeWas?.let { ", LC_NUMERIC $it set to C" }.orEmpty() // not-ui
            return "${loaded.source}, client API ${loaded.apiMajor}.${loaded.apiMinor}, $version$locale" // not-ui
        } finally {
            lib.mpv_terminate_destroy(ctx)
        }
    }

    /** The app's own player path (factory, player thread, [MediaSource.File], events) on a 1.5 s tone. */
    private fun playback(): String {
        val wav = java.io.File.createTempFile("tt-selftest", ".wav") // not-ui
        try {
            wav.writeBytes(toneWav(1.5))
            val factory = MpvPlatformPlayerFactory(LibMpvLocator.load().lib, MpvPlayerOptions(audioOutput = "null")) // not-ui
            val result = CompletableFuture<String>()
            val started = System.nanoTime()
            factory.execute {
                try {
                    val p = factory.create()
                    p.listener = PlayerListener { player, e ->
                        when (e) {
                            is PlayerEvent.Error -> result.completeExceptionally(IllegalStateException(e.error.message))
                            is PlayerEvent.Ended -> result.complete(
                                "a %.1f s tone played to the end".format(Locale.ROOT, player.durationMs / 1000), // not-ui
                            )
                            else -> Unit
                        }
                    }
                    p.load(MediaSource.File(wav.path))
                    p.play()
                } catch (e: Throwable) {
                    result.completeExceptionally(e)
                }
            }
            try {
                val text = try {
                    result.get(20, TimeUnit.SECONDS)
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
                val took = (System.nanoTime() - started) / 1e9
                return "$text in %.1f s".format(Locale.ROOT, took) // not-ui
            } finally {
                factory.execute { factory.release() }
            }
        } finally {
            wav.delete()
        }
    }

    /** A mono 16-bit 48 kHz WAV file of a 440 Hz tone, [seconds] long. */
    private fun toneWav(seconds: Double): ByteArray {
        val rate = 48000
        val samples = (rate * seconds).toInt()
        val buf = java.nio.ByteBuffer.allocate(44 + samples * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray()).putInt(36 + samples * 2).put("WAVEfmt ".toByteArray()) // not-ui
        buf.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        buf.put("data".toByteArray()).putInt(samples * 2) // not-ui
        for (i in 0 until samples) buf.putShort((8000 * kotlin.math.sin(2 * Math.PI * 440 * i / rate)).toInt().toShort())
        return buf.array()
    }

    private fun string(lib: io.siggi.togethertunes.desktop.mpv.LibMpv, ctx: com.sun.jna.Pointer, name: String): String? {
        val p = lib.mpv_get_property_string(ctx, name) ?: return null
        return try {
            p.getString(0, "UTF-8") // not-ui
        } finally {
            lib.mpv_free(p)
        }
    }

    private fun sqlite(): String =
        java.sql.DriverManager.getConnection("jdbc:sqlite::memory:").use { c -> // not-ui
            c.createStatement().use { s ->
                s.executeQuery("select sqlite_version()").use { r -> // not-ui
                    r.next()
                    "SQLite ${r.getString(1)}" // not-ui
                }
            }
        }

    private fun tls(): String {
        val engine = javax.net.ssl.SSLContext.getDefault().createSSLEngine()
        val protocols = engine.enabledProtocols.toList()
        check("TLSv1.3" in protocols) { "no TLS 1.3: $protocols" } // not-ui
        val ecdhe = engine.enabledCipherSuites.count { it.contains("ECDHE") } // not-ui
        check(ecdhe > 0) { "no ECDHE cipher suites" } // not-ui
        javax.crypto.KeyAgreement.getInstance("X25519") // not-ui
        javax.crypto.KeyAgreement.getInstance("ECDH") // not-ui
        return "$protocols, $ecdhe ECDHE suites, X25519 and ECDH" // not-ui
    }
}
