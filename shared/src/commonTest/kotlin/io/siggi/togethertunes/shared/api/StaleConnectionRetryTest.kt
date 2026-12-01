package io.siggi.togethertunes.shared.api

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A `408 Request Timeout` (the server's answer on a keep-alive connection that sat idle too long) is
 * retried once for an idempotent request and never for another one.
 */
class StaleConnectionRetryTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json; charset=utf-8")

    /** An [ApiClient] whose server answers 408 to the first [timeouts] requests, then `{}`; counts requests by method. */
    private fun client(timeouts: Int): Pair<ApiClient, MutableList<HttpMethod>> {
        val seen = mutableListOf<HttpMethod>()
        val engine = MockEngine { request ->
            seen += request.method
            if (seen.size <= timeouts) {
                respond("", HttpStatusCode.RequestTimeout, headersOf(HttpHeaders.Connection, "close"))
            } else {
                respond("{}", HttpStatusCode.OK, json)
            }
        }
        return ApiClient("https://tt.example", { "tok" }, engine) to seen
    }

    @Test
    fun getIsRetriedOnceAfter408() = runTest {
        val (api, seen) = client(timeouts = 1)
        api.use { assertEquals(JsonObject(emptyMap()), it.get<JsonObject>("/api/library")) }
        assertEquals(listOf(HttpMethod.Get, HttpMethod.Get), seen)
    }

    @Test
    fun idempotentMethodsAreRetried() = runTest {
        for (method in listOf(HttpMethod.Head, HttpMethod.Put, HttpMethod.Delete, HttpMethod.Options)) {
            val (api, seen) = client(timeouts = 1)
            api.use { it.send(method, "/api/items/x/pin") }
            assertEquals(listOf(method, method), seen, method.value)
        }
    }

    @Test
    fun postIsNotRetried() = runTest {
        val (api, seen) = client(timeouts = 1)
        val e = api.use {
            assertFailsWith<ApiException> { it.post<JsonObject, JsonObject>("/api/me/plays", buildJsonObject { put("plays", "x") }) }
        }
        assertEquals(408, e.status)
        assertEquals(listOf(HttpMethod.Post), seen)
    }

    @Test
    fun patchIsNotRetried() = runTest {
        val (api, seen) = client(timeouts = 1)
        val e = api.use { assertFailsWith<ApiException> { it.send(HttpMethod.Patch, "/api/me", JsonObject(emptyMap())) } }
        assertEquals(408, e.status)
        assertEquals(listOf(HttpMethod.Patch), seen)
    }

    @Test
    fun aSecond408IsTheError() = runTest {
        val (api, seen) = client(timeouts = 2)
        val e = api.use { assertFailsWith<ApiException> { it.get<JsonObject>("/api/library") } }
        assertEquals(408, e.status)
        assertEquals("Request Timeout", e.message)
        assertEquals(listOf(HttpMethod.Get, HttpMethod.Get), seen)
    }

    @Test
    fun otherErrorsAreNotRetried() = runTest {
        for (status in listOf(HttpStatusCode.ServiceUnavailable, HttpStatusCode.InternalServerError, HttpStatusCode.TooManyRequests)) {
            val seen = mutableListOf<HttpMethod>()
            val engine = MockEngine { request ->
                seen += request.method
                respond("", status)
            }
            ApiClient("https://tt.example", { "tok" }, engine).use { api ->
                assertFailsWith<ApiException> { api.get<JsonObject>("/api/library") }
            }
            assertEquals(1, seen.size, status.toString())
        }
    }
}
