package io.siggi.togethertunes.shared.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.hostWithPort
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The device code login against the live test server: the `/link` page's lookup and Allow / Deny are
 * played by a cookie session of fixture user A (the user's phone), the rest is [DeviceLogin].
 */
class DeviceLoginLiveTest {
    private val base = TestServer.baseUrl

    private fun origin(): String = Url(base).let { u -> "${u.protocol.name}://${u.hostWithPort}" }

    private suspend fun HttpClient.cookieSession(): String {
        val (username, password) = TestServer.user("A")
        val response = post("$base/api/auth/login") {
            header(HttpHeaders.Origin, origin())
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("username", username); put("password", password) }.toString())
        }
        assertEquals(200, response.status.value, response.bodyAsText())
        return response.headers.getAll(HttpHeaders.SetCookie).orEmpty().map { it.substringBefore(';') }
            .single { it.startsWith("sid=") }
    }

    /** The `/link` page: `POST /api/oauth/device/{path}` with [body] as user A. */
    private suspend fun HttpClient.linkPage(cookie: String, path: String, body: JsonObject): JsonObject {
        val response = post("$base/api/oauth/device/$path") {
            header(HttpHeaders.Origin, origin())
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        assertEquals(200, response.status.value, response.bodyAsText())
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject
    }

    @Test
    fun allowAndDeny() = runBlocking {
        val info = ServerChecker(OkHttp.create()).use { it.check(base).info }
        HttpClient(OkHttp) { followRedirects = false }.use { phone ->
            DeviceLogin(OkHttp.create()).use { login ->
                val cookie = phone.cookieSession()

                // Allow: entered in lower case without the dash, as people may type it.
                val code = login.requestCode(base, info.appLogin, "Meta Quest 3")
                assertTrue(code.verificationUri.endsWith("/link"), code.verificationUri)
                assertTrue(code.verificationUriComplete.contains(code.userCode), code.verificationUriComplete)
                val waiting = async { login.awaitToken(code) }
                val typed = code.userCode.replace("-", "").lowercase()
                val lookup = phone.linkPage(cookie, "lookup", buildJsonObject { put("user_code", typed) })
                assertEquals("Meta Quest 3", lookup["deviceName"]?.jsonPrimitive?.content)
                delay(1_000) // at least one authorization_pending first
                phone.linkPage(cookie, "approve", buildJsonObject { put("user_code", typed); put("decision", "allow") })
                val result = waiting.await()
                assertEquals(TestServer.user("A").first, result.user.username)
                assertTrue(code.isFinished)
                assertFailsWith<AppLoginAlreadyUsedException> { login.poll(code) }

                ApiClient(base, { result.accessToken }, OkHttp.create()).use { api ->
                    assertEquals(result.user.id, api.get<Me>("/api/me").id)
                    val sessions = api.get<JsonObject>("/api/me/sessions")
                    val items = sessions["items"]?.jsonArray ?: JsonArray(emptyList())
                    assertTrue(items.any { it.jsonObject["label"]?.jsonPrimitive?.content == "Meta Quest 3" }, sessions.toString())
                }

                // Deny.
                val denied = login.requestCode(base, info.appLogin, "Living room TV")
                val waitingDenied = async { runCatching { login.awaitToken(denied) } }
                phone.linkPage(cookie, "approve", buildJsonObject { put("user_code", denied.userCode); put("decision", "deny") })
                assertTrue(waitingDenied.await().exceptionOrNull() is AppLoginDeniedException)
                assertTrue(denied.isFinished)
            }
        }
    }
}
