package io.siggi.togethertunes.shared.offline

import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.alone.ApiPlaysSender
import io.siggi.togethertunes.shared.alone.PlayReporter
import io.siggi.togethertunes.shared.alone.UuidV7Generator
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaysReport
import io.siggi.togethertunes.shared.api.model.PlaysResult
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.nio.file.Files
import java.util.Collections
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Back online against the live test server (PLAN.md A10): the app's API client goes through a local proxy that can
 * "lose the connection". While it's down, plays are queued as `offline` in the offline database and a playlist is
 * made on the server (through a direct client); when it's up again, [BackOnline]'s retry reaches the server by itself,
 * the 501 plays are reported in two pages (500 + 1) and show in the history as `offline`, a resend of their ids is
 * ignored, and the offline database has the new playlist. Bob's account, so alice's tests see nothing of it.
 */
class BackOnlineLiveTest {
    private val manifest = TestServer.manifest

    private fun itemId(key: String) = manifest.getValue("items").jsonObject.getValue(key).jsonObject.getValue("id").jsonPrimitive.content

    /** A TCP proxy to the test server whose connection can be cut ([down]: open connections close, new ones too). */
    private class Proxy(private val target: InetSocketAddress) : AutoCloseable {
        private val server = ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        private val open = Collections.synchronizedSet(HashSet<Socket>())

        @Volatile
        var down = false
            set(value) {
                field = value
                if (value) synchronized(open) { open.forEach { runCatching { it.close() } }; open.clear() }
            }

        val port: Int get() = server.localPort

        init {
            thread(isDaemon = true, name = "back-online-proxy") {
                while (!server.isClosed) {
                    val client = try { server.accept() } catch (_: Exception) { break }
                    if (down) { runCatching { client.close() }; continue }
                    val upstream = try { Socket(target.hostString, target.port) } catch (_: Exception) { client.close(); continue }
                    open += client
                    open += upstream
                    pump(client, upstream)
                    pump(upstream, client)
                }
            }
        }

        private fun pump(from: Socket, to: Socket) = thread(isDaemon = true) {
            try {
                val buf = ByteArray(16 * 1024)
                val input = from.getInputStream()
                val output = to.getOutputStream()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    output.write(buf, 0, n)
                    output.flush()
                }
            } catch (_: Exception) {
            } finally {
                runCatching { from.close() }
                runCatching { to.close() }
                open -= from
                open -= to
            }
        }

        override fun close() {
            down = true
            server.close()
        }
    }

    @Test
    fun queuedPlaysAreReportedAndTheDatabaseResyncedOnceTheServerIsBack() = runBlocking<Unit> {
        val token = TestServer.token("B")
        val uri = URI(TestServer.baseUrl)
        val proxy = Proxy(InetSocketAddress(uri.host, if (uri.port > 0) uri.port else 80))
        val reachability = ServerReachability()
        val dir = Files.createTempDirectory("back-online-live").toString()
        val databases = OfflineDatabases(dir, JdbcOfflineDriverFactory())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val direct = ApiClient(TestServer.baseUrl, BearerTokenSource { token })
        val app = ApiClient("http://127.0.0.1:${proxy.port}", BearerTokenSource { token }, reachability = reachability)
        val store = databases.open("live", "bob")
        var created: Playlist? = null
        try {
            val sync = OfflineSync(app, store)
            sync.sync()
            val reporter = PlayReporter(OfflinePlayQueueStorage(store, MemoryKeyValueStore()), ApiPlaysSender(app))
            var cameBack = 0
            BackOnline(
                reachability,
                scope,
                probe = { app.send(HttpMethod.Get, "/api/me") },
                cameBack = {
                    cameBack++
                    sync.sync()
                    reporter.flush()
                },
                retryDelaysMs = listOf(200, 500),
            ).start()

            // The connection goes.
            proxy.down = true
            assertFailsWith<NetworkException> { app.send(HttpMethod.Get, "/api/me") }
            assertTrue(reachability.offline.value)

            // Offline: 501 plays of two songs, over the last hours, queued as offline (in the offline database).
            val now = System.currentTimeMillis()
            val ids = UuidV7Generator()
            val songs = listOf(itemId("audioCover"), itemId("audioNoCover"))
            val plays = (0 until 501).map { i ->
                ReportedPlay(ids.next(), songs[i % 2], now - 3_600_000L + i * 1_000L + (now % 997), 1_000L + i, PlaySource.OFFLINE)
            }
            plays.forEach(reporter::enqueue)
            assertEquals(501, store.queuedPlays().size)
            assertEquals(501, reporter.flush().left, "kept while offline")

            // Meanwhile on the server (another device): a new playlist.
            val playlist = direct.post<JsonObject, Playlist>("/api/playlists", buildJsonObject { put("name", "Back online live test") })
            created = playlist
            delay(1_000)
            assertEquals(0, cameBack)

            // The connection comes back: the retry reaches the server, nothing else is asked.
            proxy.down = false
            withTimeout(30_000) {
                while (reporter.pending.isNotEmpty() || store.playlist(playlist.id) == null) delay(100)
            }
            assertTrue(!reachability.offline.value)
            assertTrue(cameBack >= 1)
            assertTrue(store.queuedPlays().isEmpty(), "the database's queue is empty")

            // The server has them, as offline plays at their times.
            val wanted = plays.map { it.playedAt }.toSet()
            val oldest = plays.minOf { it.playedAt }
            val history = direct.items("/api/me/history", PlayHistoryEntry.serializer(), 200)
                .takeWhile { it.playedAt >= oldest }
                .toList()
            val found = history.filter { it.source == PlaySource.OFFLINE && it.playedAt in wanted }
            assertEquals(501, found.size, "offline rows in the history")
            assertEquals(plays.associate { it.playedAt to it.itemId }, found.associate { it.playedAt to it.item.id })

            // Retried safely: the same ids again are ignored.
            val again = ApiPlaysSender(direct).send(PlaysReport(plays.take(500)))
            assertEquals(PlaysResult(accepted = 0, ignored = 500), again)
            reporter.enqueue(plays[0])
            assertEquals(1, reporter.flush().sent)
            val after = direct.items("/api/me/history", PlayHistoryEntry.serializer(), 200)
                .takeWhile { it.playedAt >= oldest }
                .toList()
                .count { it.source == PlaySource.OFFLINE && it.playedAt in wanted }
            assertEquals(501, after, "nothing counted twice")
            assertNotNull(store.playlist(playlist.id))
        } finally {
            scope.cancel()
            created?.let { runCatching { direct.delete("/api/playlists/${it.id}") } }
            store.close()
            databases.delete("live", "bob")
            app.close()
            direct.close()
            proxy.close()
        }
    }
}
