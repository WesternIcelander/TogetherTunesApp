package io.siggi.togethertunes.shared.offline

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NetworkException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Offline detection (PLAN.md A10): the server counts as unreachable when a request can't connect (or the room socket
 * drops), reachable again on the first answer of any status, and a device without a network is offline at once.
 */
class ServerReachabilityTest {
    @Test
    fun failuresMakeItOfflineAndTheFirstSuccessOnlineAgain() {
        val r = ServerReachability()
        assertFalse(r.offline.value)
        r.failed()
        assertTrue(r.offline.value)
        r.failed()
        assertTrue(r.offline.value)
        r.reached()
        assertFalse(r.offline.value)

        // No network on the device: offline at once, and online only once the server answers again.
        r.deviceNetwork(false)
        assertTrue(r.offline.value)
        r.reached()
        assertTrue(r.offline.value, "still no network")
        r.failed()
        r.deviceNetwork(true)
        assertTrue(r.offline.value, "a network again, but the server not reached yet")
        r.reached()
        assertFalse(r.offline.value)
    }

    @Test
    fun theApiClientReportsEveryRequest() = runTest {
        var mode = "ok"
        val engine = MockEngine { _ ->
            when (mode) {
                "down" -> throw RuntimeException("connection refused")
                "error" -> respond("""{"error":"boom","message":"Boom"}""", HttpStatusCode.InternalServerError, headersOf(HttpHeaders.ContentType, "application/json"))
                else -> respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        val r = ServerReachability()
        val api = ApiClient("https://tunes.example", engine = engine, reachability = r)

        mode = "down"
        assertFailsWith<NetworkException> { api.request(HttpMethod.Get, "/api/me", JsonObject.serializer()) }
        assertTrue(r.offline.value)
        // Any answer, an error too, means the server was reached.
        mode = "error"
        val e = assertFailsWith<ApiException> { api.request(HttpMethod.Get, "/api/me", JsonObject.serializer()) }
        assertFalse(e is NetworkException)
        assertFalse(r.offline.value)
        mode = "down"
        assertFailsWith<NetworkException> { api.send(HttpMethod.Post, "/api/x") }
        assertTrue(r.offline.value)
        mode = "ok"
        api.request(HttpMethod.Get, "/api/me", JsonObject.serializer())
        assertFalse(r.offline.value)
        api.close()
    }
}
