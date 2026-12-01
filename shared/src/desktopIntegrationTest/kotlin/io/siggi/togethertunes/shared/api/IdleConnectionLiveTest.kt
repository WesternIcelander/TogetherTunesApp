package io.siggi.togethertunes.shared.api

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A list loads after the client's connections sat idle past the server's keep-alive timeout. SiggiHTTP
 * advertises `Keep-Alive: timeout=15` and, 10 s after that, answers an idle connection with
 * `408 Request Timeout` before closing it; a client that sends its next request on such a pooled
 * connection reads the 408 as its answer. OkHttp retries a 408 once by itself, but only once, so with
 * several stale connections in the pool its retry lands on the next stale one.
 *
 * Two clients, each with several connections left idle:
 * - the app's own (the platform engine, whose pool drops idle connections before the server's timeout);
 * - one on an OkHttp engine with OkHttp's default pool (5 min idle), so its connections are still pooled
 *   when the server answers them with 408: the client's own retry of the GET must get the list.
 */
class IdleConnectionLiveTest {
    @Serializable
    data class PasswordLogin(val username: String, val password: String)

    @Serializable
    data class TokenAnswer(val token: String)

    private suspend fun ApiClient.list() = page("/api/library", LibraryEntry.serializer(), limit = 5)

    /** [n] requests at once, so the client opens (about) [n] connections and pools them. */
    private suspend fun ApiClient.parallel(n: Int) = coroutineScope {
        (1..n).map { async { list() } }.awaitAll().forEach { assertTrue(it.items.isNotEmpty()) }
    }

    @Test
    fun listLoadsAfterTheConnectionsSatIdle() = runBlocking {
        val (username, password) = TestServer.user("A")
        val token = ApiClient(TestServer.baseUrl).use { api ->
            api.post<PasswordLogin, TokenAnswer>("/api/auth/token", PasswordLogin(username, password), authenticated = false).token
        }
        val pool = ConnectionPool(10, 5, TimeUnit.MINUTES)
        val longPoolEngine = OkHttp.create { preconfigured = OkHttpClient.Builder().connectionPool(pool).build() }
        ApiClient(TestServer.baseUrl, { token }).use { app ->
            ApiClient(TestServer.baseUrl, { token }, longPoolEngine).use { longPool ->
                app.parallel(8)
                // Three stale connections: OkHttp's own retry uses up two, the client's retry the third,
                // and OkHttp's retry of that goes out on a new connection.
                repeat(20) { if (pool.idleConnectionCount() < 3) longPool.parallel(3) }
                assertTrue(pool.idleConnectionCount() >= 3, "connections pooled: ${pool.idleConnectionCount()}")
                // Past the server's 15 s keep-alive plus its 10 s grace, when it sends the 408 and closes.
                delay(27_000)
                assertTrue(app.list().items.isNotEmpty())
                assertTrue(longPool.list().items.isNotEmpty())
            }
        }
        longPoolEngine.close()
        Unit
    }
}
