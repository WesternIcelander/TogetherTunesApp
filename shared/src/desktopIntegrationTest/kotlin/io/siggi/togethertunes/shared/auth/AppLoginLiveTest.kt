package io.siggi.togethertunes.shared.auth

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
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
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration.Companion.seconds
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
 * The app login against the live test server: the consent page's Allow / Deny is played by a cookie
 * session of fixture user A (what the system browser does), the rest is [AppLogin].
 */
class AppLoginLiveTest {
    private val base = TestServer.baseUrl

    /** Signs user A in like the web page does and returns the session cookie. */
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

    private fun origin(): String = Url(base).let { u -> "${u.protocol.name}://${u.hostWithPort}" }

    /** The consent page's POST: the `/authorize` URL's parameters plus [decision]; returns where the browser goes. */
    private suspend fun HttpClient.decide(cookie: String, authorizeUrl: String, decision: String): String {
        val params = Url(authorizeUrl).parameters
        val body = buildJsonObject {
            for (name in params.names()) put(name, params[name])
            put("decision", decision)
        }
        val response = post("$base/api/oauth/authorize") {
            header(HttpHeaders.Origin, origin())
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody(body.toString())
        }
        assertEquals(200, response.status.value, response.bodyAsText())
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("redirect").jsonPrimitive.content
    }

    @Test
    fun allowAndDeny() = runBlocking {
        val info = ServerChecker(OkHttp.create()).use { it.check(base).info }
        HttpClient(OkHttp) { followRedirects = false }.use { browser ->
            AppLogin(OkHttp.create()).use { login ->
                val cookie = browser.cookieSession()

                // Allow: the code comes back on the loopback redirect and is exchanged once.
                val request = login.start(base, info.appLogin, AppLogin.loopbackRedirectUri(53682), "Integration test Mac")
                val redirect = browser.decide(cookie, request.authorizeUrl, "allow")
                assertTrue(redirect.startsWith("http://127.0.0.1:53682/callback?"), redirect)
                val result = login.finish(request, redirect)
                assertEquals(TestServer.user("A").first, result.user.username)
                assertTrue(result.expiresInSeconds > 0)
                assertFailsWith<AppLoginAlreadyUsedException> { login.finish(request, redirect) }

                // The token works, and the session carries the device name.
                ApiClient(base, { result.accessToken }, OkHttp.create()).use { api ->
                    assertEquals(result.user.id, api.get<Me>("/api/me").id)
                    val sessions = api.get<JsonObject>("/api/me/sessions")
                    val items = sessions["items"]?.jsonArray ?: JsonArray(emptyList())
                    assertTrue(
                        items.any { it.jsonObject["label"]?.jsonPrimitive?.content == "Integration test Mac" },
                        sessions.toString(),
                    )
                }

                // Deny: access_denied with the state.
                val denied = login.start(base, info.appLogin, AppLogin.APP_SCHEME_REDIRECT, null)
                val deniedRedirect = browser.decide(cookie, denied.authorizeUrl, "deny")
                assertFailsWith<AppLoginDeniedException> { login.finish(denied, deniedRedirect) }
                assertTrue(!denied.isExchanged)
            }
        }
    }

    /** The desktop launcher end to end: the loopback listener gets the real redirect, then the code is exchanged. */
    @Test
    fun loopbackLauncher() = runBlocking {
        val info = ServerChecker(OkHttp.create()).use { it.check(base).info }
        HttpClient(OkHttp) { followRedirects = false }.use { browser ->
            AppLogin(OkHttp.create()).use { login ->
                val cookie = browser.cookieSession()
                var page = ""
                // The "default browser": consent as user A, then follow the redirect to the listener.
                val launcher = LoopbackLoginLauncher(30.seconds) { authorizeUrl ->
                    runBlocking {
                        val redirect = browser.decide(cookie, authorizeUrl, "allow")
                        val answer = browser.get(redirect)
                        assertEquals(200, answer.status.value)
                        page = answer.bodyAsText()
                    }
                }
                val result = login.signIn(launcher, base, info.appLogin, "Loopback test PC")
                assertEquals(TestServer.user("A").first, result.user.username)
                assertTrue(page.contains("You can close this window"), page)
                ApiClient(base, { result.accessToken }, OkHttp.create()).use { api ->
                    assertEquals(result.user.id, api.get<Me>("/api/me").id)
                }
            }
        }
    }
}
