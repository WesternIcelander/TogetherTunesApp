package io.siggi.togethertunes.desktop

import io.siggi.togethertunes.desktop.mpv.LibMpvLocator

/**
 * `TogetherTunes --self-test` (PLAN.md A11): checks what an installed copy needs from its trimmed runtime (`jlink`) and
 * its bundled libraries, without a window: libmpv loads and starts (with no video or audio output) and has the decoders
 * the server's media use, the SQLite driver (offline database) works, and TLS has the elliptic-curve key exchanges.
 * Prints one line per check to standard output; the exit code is 0 when everything passed. Used by
 * `tools/linux-package.sh --test` and for checking an installation by hand.
 */
internal object SelfTest {
    const val ARG = "--self-test" // not-ui

    fun run(): Int {
        val results = listOf(
            "libmpv" to ::libmpv, // not-ui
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
        val ctx = lib.mpv_create() ?: error("mpv_create failed") // not-ui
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
            return "${loaded.source}, client API ${loaded.apiMajor}.${loaded.apiMinor}, $version" // not-ui
        } finally {
            lib.mpv_terminate_destroy(ctx)
        }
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
