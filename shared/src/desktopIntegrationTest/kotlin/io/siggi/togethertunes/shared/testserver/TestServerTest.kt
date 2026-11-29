package io.siggi.togethertunes.shared.testserver

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The test server helper works: the server answers, and the fixture's users can get a bearer token. */
class TestServerTest {
    @Test
    fun serverInfoNamesTheServer() = runTest {
        HttpClient(OkHttp).use { http ->
            val r = http.get("${TestServer.baseUrl}/api/server-info")
            assertEquals(200, r.status.value)
            val info = Json.parseToJsonElement(r.bodyAsText()).jsonObject
            assertEquals("TogetherTunes", info.getValue("name").jsonPrimitive.content)
            assertEquals(TestServer.baseUrl, info.getValue("publicBaseUrl").jsonPrimitive.content)
        }
    }

    @Test
    fun fixtureUserGetsABearerToken() = runTest {
        val (username, password) = TestServer.user("A")
        HttpClient(OkHttp).use { http ->
            val r = http.post("${TestServer.baseUrl}/api/auth/token") {
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject { put("username", username); put("password", password) }.toString())
            }
            assertEquals(201, r.status.value, r.bodyAsText())
            val token = Json.parseToJsonElement(r.bodyAsText()).jsonObject.getValue("token").jsonPrimitive.content
            assertTrue(token.isNotEmpty())

            val me = http.get("${TestServer.baseUrl}/api/me") { header(HttpHeaders.Authorization, "Bearer $token") }
            assertEquals(200, me.status.value, me.bodyAsText())
            val user = Json.parseToJsonElement(me.bodyAsText()).jsonObject
            val username2 = (user["user"]?.jsonObject ?: user).getValue("username").jsonPrimitive.content
            assertEquals(username, username2)
        }
    }
}
