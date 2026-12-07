package io.siggi.togethertunes.shared.testbuild

import io.ktor.http.Url
import io.ktor.http.encodeURLParameter
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListState
import kotlin.random.Random

/**
 * What a test build tells siggi.io about itself when it asks for `version.json` (PLAN.md A12, "Test builds report who
 * still uses them"; **for testing only**, like the update check): before the yearly device refresh Siggi sees which
 * testers' devices still run test builds. Sent only as the query of [TestBuildUpdates]' one GET per launch; nothing
 * else is sent anywhere, and only test builds have this code.
 *
 * No tokens, no URLs of other servers, no device name: [installId] (random, this install's own, see [installId]),
 * the [model] code, the [osVersion], this [build], the [platform] and the [accounts] on `*.siggi.io` servers only.
 */
data class TestBuildReport(
    /** `ios` or `android` (`p`). */
    val platform: String,
    /** This build's number (`b`). */
    val build: Int,
    /** This install's random id (`i`). */
    val installId: String,
    /** The model code (`m`): iOS `utsname.machine` (`iPad13,8`), Android manufacturer and model. */
    val model: String,
    /** The OS version (`os`). */
    val osVersion: String,
    /** `username@host` of the accounts on `*.siggi.io` servers (`u`); empty: left out. */
    val accounts: List<String> = emptyList(),
) {
    /** The query string (no `?`): every value URL-encoded, `u`'s entries each encoded and joined with `,`. */
    fun query(): String = buildList {
        add("i" to installId)
        add("m" to model)
        add("os" to osVersion)
        add("b" to build.toString())
        add("p" to platform)
    }.joinToString("&") { (k, v) -> "$k=${v.encodeURLParameter()}" } +
        (if (accounts.isEmpty()) "" else "&u=" + accounts.joinToString(",") { it.encodeURLParameter() })

    /** [url] with [query] added (after its own query, if it has one). */
    fun appendTo(url: String): String = url + (if ('?' in url) "&" else "?") + query()

    companion object {
        /** Where this install's id is kept in the device's prefs (never deleted at sign-out). */
        const val INSTALL_ID_KEY: String = "testBuild.installId"

        /** The domain whose subdomains' accounts are reported (Siggi, 2026-12-07). */
        private const val DOMAIN = "siggi.io"

        /**
         * This install's id: made once (random, UUID-shaped) and kept in [prefs]. Not the app's `deviceId`, which
         * the TogetherTunes servers see (play on several devices): this one goes only to siggi.io's download folder,
         * so the two can't be matched up, and it lives and goes with the test-build code. A store that fails gives a
         * new id each launch.
         */
        fun installId(prefs: KeyValueStore?): String {
            val saved = prefs?.getOrNull(INSTALL_ID_KEY)
            if (saved != null && UUID_SHAPE.matches(saved)) return saved
            val id = randomUuid()
            prefs?.setQuietly(INSTALL_ID_KEY, id)
            return id
        }

        private val UUID_SHAPE = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        /** A random (version 4) UUID. */
        internal fun randomUuid(random: Random = Random.Default): String {
            val b = random.nextBytes(16)
            b[6] = ((b[6].toInt() and 0x0f) or 0x40).toByte()
            b[8] = ((b[8].toInt() and 0x3f) or 0x80).toByte()
            val hex = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
        }

        /**
         * The host of [baseUrl], lowercased, when it is a subdomain of `siggi.io` (ends with `.siggi.io` on a label
         * boundary: `tt.siggi.io` yes; `siggi.io` itself, `notsiggi.io`, `siggi.io.example.com` no); else null. A port
         * isn't part of the host.
         */
        fun siggiHost(baseUrl: String): String? {
            val host = try {
                Url(baseUrl.trim()).host.lowercase()
            } catch (_: Exception) {
                return null
            }
            if (!host.endsWith(".$DOMAIN")) return null
            val sub = host.removeSuffix(".$DOMAIN")
            // Every label of the subdomain part must be a real one (no "..", nothing empty).
            if (sub.isEmpty() || sub.split('.').any { it.isEmpty() }) return null
            return host
        }

        /** `username@host` for every account stored on a `*.siggi.io` server in [state], in order, each once. */
        fun accounts(state: ServerListState): List<String> = state.servers.flatMap { server ->
            val host = siggiHost(server.baseUrl) ?: return@flatMap emptyList()
            server.accounts.mapNotNull { a -> a.username.trim().takeIf { it.isNotEmpty() }?.let { "$it@$host" } }
        }.distinct()

        /**
         * The accounts in the app's stored server list at [serverListPath] (read from the file: no network, so it
         * works at launch and offline). A list that can't be read gives none.
         */
        suspend fun storedAccounts(serverListPath: String?): List<String> {
            if (serverListPath == null) return emptyList()
            return try {
                val list = ServerList(FileServerListStorage(serverListPath))
                list.load()
                accounts(list.state.value)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                emptyList()
            }
        }
    }
}
