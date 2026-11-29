package io.siggi.togethertunes.shared.auth

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppLoginTest {
    private val base = "https://tunes.example"
    private val info = AppLoginInfo(
        authorize = "$base/authorize",
        token = "$base/api/oauth/token",
        deviceAuthorization = "$base/api/oauth/device",
        scheme = "togethertunes",
        tokenIdleSeconds = 2592000,
    )

    private val tokenJson = """
        {"access_token":"tok_abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG","token_type":"Bearer","expires_in":2592000,
         "user":{"kind":"user","id":"0190c5a8-0000-7000-8000-000000000001","username":"siggi","displayName":"Siggi",
         "roles":["admin"],"mustChangePassword":false,"name":"Siggi","isGuest":false,"hasPassword":true,
         "avatarUrl":"/avatars/x.jpg?v=1","permissions":["room.create"],"libraryVersion":12,"somethingNew":1}}
    """.trimIndent()

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    /** A login whose fake network answers every request with [answer]; the requests are recorded. */
    private fun login(
        answer: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ): Pair<AppLogin, MutableList<HttpRequestData>> {
        val sent = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            sent += request
            answer(request)
        }
        return AppLogin(engine) to sent
    }

    private fun callback(request: AppLoginRequest, query: String) = "${request.redirectUri}?$query"

    // ---- start ----

    @Test
    fun authorizeUrl() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.loopbackRedirectUri(53682), "  Siggi's MacBook & Co  ")
        val url = Url(request.authorizeUrl)
        assertEquals("https://tunes.example/authorize", "${url.protocol.name}://${url.host}${url.encodedPath}")
        val p = url.parameters
        assertEquals("code", p["response_type"])
        assertEquals("togethertunes-app", p["client_id"])
        assertEquals("http://127.0.0.1:53682/callback", p["redirect_uri"])
        assertEquals(Pkce.challengeOf(request.verifier), p["code_challenge"])
        assertEquals("S256", p["code_challenge_method"])
        assertEquals(request.state, p["state"])
        assertEquals("Siggi's MacBook & Co", p["device_name"])
        assertEquals("Siggi's MacBook & Co", request.deviceName)
        assertEquals("$base/api/oauth/token", request.tokenEndpoint)
        assertFalse(request.authorizeUrl.contains(request.verifier))
        assertFalse(request.toString().contains(request.verifier))
        assertFalse(request.toString().contains(request.state))
        assertFalse(request.isExchanged)
    }

    @Test
    fun eachStartIsNew() {
        val (login, _) = login { error("no request expected") }
        val a = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        val b = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        assertTrue(a.state != b.state && a.verifier != b.verifier)
        assertNull(Url(a.authorizeUrl).parameters["device_name"])
        assertNull(a.deviceName)
        assertEquals(AppLogin.APP_SCHEME_REDIRECT, Url(a.authorizeUrl).parameters["redirect_uri"])
    }

    @Test
    fun endpointsStayOnTheServer() {
        val (login, _) = login { error("no request expected") }
        // Missing, elsewhere, or a look-alike prefix: the standard paths under the base URL.
        for (bad in listOf("", "https://evil.example/api/oauth/token", "https://tunes.example.evil/x", "https://tunes.exampleX/api/oauth/token")) {
            val request = login.start(base, info.copy(authorize = bad, token = bad), AppLogin.APP_SCHEME_REDIRECT, null)
            assertTrue(request.authorizeUrl.startsWith("$base/authorize?"), request.authorizeUrl)
            assertEquals("$base/api/oauth/token", request.tokenEndpoint)
        }
        // A path prefix (publicBaseUrl may have one) and a trailing slash on the base.
        val prefixed = "https://example.com/tunes"
        val request = login.start("$prefixed/", AppLoginInfo(authorize = "$prefixed/authorize", token = "$prefixed/api/oauth/token"), AppLogin.APP_SCHEME_REDIRECT, null)
        assertTrue(request.authorizeUrl.startsWith("$prefixed/authorize?"))
        assertEquals("$prefixed/api/oauth/token", request.tokenEndpoint)
        val fallback = login.start(prefixed, AppLoginInfo(), AppLogin.APP_SCHEME_REDIRECT, null)
        assertTrue(fallback.authorizeUrl.startsWith("$prefixed/authorize?"))
        assertEquals("$prefixed/api/oauth/token", fallback.tokenEndpoint)
    }

    @Test
    fun redirectUris() {
        assertEquals("http://127.0.0.1:1/callback", AppLogin.loopbackRedirectUri(1))
        assertEquals("http://[::1]:65535/callback", AppLogin.loopbackRedirectUri(65535, ipv6 = true))
        assertFailsWith<IllegalArgumentException> { AppLogin.loopbackRedirectUri(0) }
        assertFailsWith<IllegalArgumentException> { AppLogin.loopbackRedirectUri(65536) }
        for (ok in listOf("togethertunes://auth/callback", "http://127.0.0.1:8080/callback", "http://[::1]:53682/callback")) {
            assertTrue(AppLogin.isAllowedRedirectUri(ok), ok)
        }
        for (bad in listOf(
            "http://localhost:8080/callback", "http://127.0.0.1/callback", "http://127.0.0.1:0/callback",
            "http://127.0.0.1:65536/callback", "http://127.0.0.1:080/callback", "http://127.0.0.1:8080/other",
            "http://127.0.0.1:8080/callback?x=1", "https://127.0.0.1:8080/callback", "togethertunes://auth/other",
            "togethertunes://auth/callback#x",
        )) {
            assertFalse(AppLogin.isAllowedRedirectUri(bad), bad)
        }
        val (login, _) = login { error("no request expected") }
        assertFailsWith<IllegalArgumentException> { login.start(base, info, "http://localhost:8080/callback", null) }
    }

    @Test
    fun deviceNames() {
        assertNull(AppLogin.cleanDeviceName(null))
        assertNull(AppLogin.cleanDeviceName("   "))
        assertEquals("Pixel 9", AppLogin.cleanDeviceName(" Pixel 9 "))
        assertEquals("x".repeat(64), AppLogin.cleanDeviceName("x".repeat(70)))
        // 64 characters, counting a surrogate pair as one, never cutting one in half.
        val emoji = "🎵"
        assertEquals(emoji.repeat(64), AppLogin.cleanDeviceName(emoji.repeat(65)))
        assertEquals("a".repeat(63) + emoji, AppLogin.cleanDeviceName("a".repeat(63) + emoji + "b"))
        // Cutting doesn't leave a trailing space.
        assertEquals("a".repeat(63), AppLogin.cleanDeviceName("a".repeat(63) + " b"))
    }

    // ---- the redirect ----

    @Test
    fun callbackWithCode() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.loopbackRedirectUri(53682), null)
        assertEquals("the-code", request.parseCallback(callback(request, "code=the-code&state=${request.state}")))
        // Order doesn't matter; unknown extra parameters are fine.
        assertEquals("c2", request.parseCallback(callback(request, "state=${request.state}&iss=x&code=c2")))
    }

    @Test
    fun callbackOnTheAppScheme() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        assertEquals("abc", request.parseCallback("togethertunes://auth/callback?code=abc&state=${request.state}"))
        assertEquals("abc", request.parseCallback("TogetherTunes://AUTH/callback?code=abc&state=${request.state}"))
        assertFailsWith<AppLoginCallbackException> { request.parseCallback("togethertunes://other/callback?code=abc&state=${request.state}") }
        assertFailsWith<AppLoginCallbackException> { request.parseCallback("togethertunes://auth/cb?code=abc&state=${request.state}") }
    }

    @Test
    fun encodedState() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        // The server sends state back URL-encoded; base64url has nothing to encode, but %-escapes still decode.
        val escaped = request.state.map { "%" + it.code.toString(16).padStart(2, '0').uppercase() }.joinToString("")
        assertEquals("abc", request.parseCallback(callback(request, "code=abc&state=$escaped")))
    }

    @Test
    fun stateMustMatch() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        val other = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        assertFailsWith<AppLoginStateMismatchException> { request.parseCallback(callback(request, "code=abc")) }
        assertFailsWith<AppLoginStateMismatchException> { request.parseCallback(callback(request, "code=abc&state=${other.state}")) }
        assertFailsWith<AppLoginStateMismatchException> { request.parseCallback(callback(request, "code=abc&state=")) }
        assertFailsWith<AppLoginStateMismatchException> { request.parseCallback(callback(request, "code=abc&state=${request.state}x")) }
        // An error with someone else's state isn't this login's answer either.
        assertFailsWith<AppLoginStateMismatchException> { request.parseCallback(callback(request, "error=access_denied&state=${other.state}")) }
    }

    @Test
    fun denied() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.loopbackRedirectUri(53682), null)
        val e = assertFailsWith<AppLoginDeniedException> { request.parseCallback(callback(request, "error=access_denied&state=${request.state}")) }
        assertEquals("access_denied", e.code)
    }

    @Test
    fun otherErrors() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.loopbackRedirectUri(53682), null)
        val e = assertFailsWith<AppLoginCallbackException> {
            request.parseCallback(callback(request, "error=server_error&error_description=Something%20broke&state=${request.state}"))
        }
        assertEquals("server_error", e.code)
        assertEquals("Something broke", e.message)
        val missing = assertFailsWith<AppLoginCallbackException> { request.parseCallback(callback(request, "state=${request.state}")) }
        assertEquals("bad_redirect", missing.code)
        assertFailsWith<AppLoginCallbackException> { request.parseCallback(callback(request, "code=&state=${request.state}")) }
    }

    @Test
    fun callbackAddressAndParameters() {
        val (login, _) = login { error("no request expected") }
        val request = login.start(base, info, AppLogin.loopbackRedirectUri(53682), null)
        val q = "code=abc&state=${request.state}"
        for (bad in listOf(
            "http://127.0.0.1:53683/callback?$q", "http://127.0.0.2:53682/callback?$q", "http://127.0.0.1:53682/other?$q",
            "https://127.0.0.1:53682/callback?$q", "http://[::1]:53682/callback?$q",
            // Repeated parameters are refused rather than guessed.
            "http://127.0.0.1:53682/callback?$q&code=def", "http://127.0.0.1:53682/callback?$q&state=${request.state}",
        )) {
            assertFailsWith<AppLoginCallbackException>(bad) { request.parseCallback(bad) }
        }
        assertEquals("abc", request.parseCallback("http://127.0.0.1:53682/callback?$q"))
    }

    // ---- the exchange ----

    @Test
    fun exchange() = runTest {
        val (login, sent) = login { respond(tokenJson, HttpStatusCode.OK, json) }
        val request = login.start(base, info, AppLogin.loopbackRedirectUri(53682), "Mac")
        val result = login.finish(request, callback(request, "code=the-code&state=${request.state}"))
        assertEquals("tok_abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG", result.accessToken)
        assertEquals(2592000L, result.expiresInSeconds)
        assertEquals("0190c5a8-0000-7000-8000-000000000001", result.user.id)
        assertEquals("siggi", result.user.username)
        assertEquals(listOf("admin"), result.user.roles)
        assertEquals(listOf("room.create"), result.user.permissions)
        assertEquals(12L, result.user.libraryVersion)
        assertFalse(result.toString().contains(result.accessToken))

        assertEquals(1, sent.size)
        val r = sent.single()
        assertEquals(HttpMethod.Post, r.method)
        assertEquals("https://tunes.example/api/oauth/token", r.url.toString())
        assertNull(r.headers[HttpHeaders.Authorization])
        assertNull(r.headers[HttpHeaders.Cookie])
        val body = assertIs<FormDataContent>(r.body)
        assertEquals("application/x-www-form-urlencoded", body.contentType.withoutParameters().toString())
        val form = body.formData
        assertEquals(setOf("grant_type", "code", "redirect_uri", "client_id", "code_verifier"), form.names())
        assertEquals("authorization_code", form["grant_type"])
        assertEquals("the-code", form["code"])
        assertEquals("http://127.0.0.1:53682/callback", form["redirect_uri"])
        assertEquals("togethertunes-app", form["client_id"])
        assertEquals(request.verifier, form["code_verifier"])
        assertTrue(request.isExchanged)
    }

    @Test
    fun successIsNeverRepeated() = runTest {
        val (login, sent) = login { respond(tokenJson, HttpStatusCode.OK, json) }
        val request = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        val url = callback(request, "code=abc&state=${request.state}")
        login.finish(request, url)
        // A second exchange of the same code would revoke the first token: refused before sending.
        assertFailsWith<AppLoginAlreadyUsedException> { login.finish(request, url) }
        assertFailsWith<AppLoginAlreadyUsedException> { login.exchange(request, "another") }
        assertEquals(1, sent.size)
    }

    @Test
    fun networkErrorIsNotRetried() = runTest {
        val (login, sent) = login { throw IllegalStateException("connection reset") }
        val request = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        val e = assertFailsWith<AppLoginNetworkException> { login.exchange(request, "abc") }
        assertEquals("network_error", e.code)
        assertEquals(1, sent.size)
        // The request may have reached the server: the user starts again.
        assertFailsWith<AppLoginAlreadyUsedException> { login.exchange(request, "abc") }
        assertEquals(1, sent.size)
    }

    @Test
    fun oauthErrors() = runTest {
        val (login, sent) = login {
            respond("""{"error":"invalid_grant","error_description":"The code has expired"}""", HttpStatusCode.BadRequest, json)
        }
        val request = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        val e = assertFailsWith<AppLoginTokenException> { login.exchange(request, "abc") }
        assertEquals(400, e.status)
        assertEquals("invalid_grant", e.error)
        assertEquals("invalid_grant", e.code)
        assertEquals("The code has expired", e.message)
        assertFailsWith<AppLoginAlreadyUsedException> { login.exchange(request, "abc") }
        assertEquals(1, sent.size)

        val (login2, _) = login { respond("""{"error":"invalid_client"}""", HttpStatusCode.Unauthorized, json) }
        val e2 = assertFailsWith<AppLoginTokenException> { login2.exchange(login2.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null), "abc") }
        assertEquals(401, e2.status)
        assertEquals("invalid_client", e2.error)
        assertEquals(AppLogin.TOKEN_FAILED, e2.message)
    }

    @Test
    fun nonOAuthErrorBody() = runTest {
        val (login, _) = login { respond("<html>Bad gateway</html>", HttpStatusCode.BadGateway) }
        val e = assertFailsWith<AppLoginTokenException> { login.exchange(login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null), "abc") }
        assertEquals(502, e.status)
        assertEquals("http_502", e.error)
    }

    @Test
    fun redirectsAreNotFollowed() = runTest {
        val (login, sent) = login { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://evil.example/steal")) }
        val e = assertFailsWith<AppLoginTokenException> { login.exchange(login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null), "abc") }
        assertEquals(302, e.status)
        assertEquals(1, sent.size)
    }

    @Test
    fun unreadableSuccess() = runTest {
        for (body in listOf(
            "not json",
            """{"token_type":"Bearer","expires_in":1,"user":{"id":"u"}}""",
            """{"access_token":"t","token_type":"mac","expires_in":1,"user":{"id":"u"}}""",
            """{"access_token":"t","token_type":"Bearer","expires_in":1}""",
        )) {
            val (login, _) = login { respond(body, HttpStatusCode.OK, json) }
            val e = assertFailsWith<AppLoginInvalidResponseException>(body) { login.exchange(login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null), "abc") }
            assertEquals("invalid_response", e.code)
        }
        // "bearer" in any case is fine (RFC 6749 §5.1: case-insensitive).
        val (login, _) = login { respond("""{"access_token":"t","token_type":"bearer","expires_in":5,"user":{"id":"u"}}""", HttpStatusCode.OK, json) }
        assertEquals("t", login.exchange(login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null), "abc").accessToken)
    }

    @Test
    fun badCallbackSendsNothing() = runTest {
        val (login, sent) = login { respond(tokenJson, HttpStatusCode.OK, json) }
        val request = login.start(base, info, AppLogin.APP_SCHEME_REDIRECT, null)
        assertFailsWith<AppLoginStateMismatchException> { login.finish(request, callback(request, "code=abc&state=nope")) }
        assertFailsWith<AppLoginDeniedException> { login.finish(request, callback(request, "error=access_denied&state=${request.state}")) }
        assertFailsWith<AppLoginCallbackException> { login.exchange(request, "") }
        assertEquals(0, sent.size)
        assertFalse(request.isExchanged)
        // The right answer still works afterwards.
        login.finish(request, callback(request, "code=abc&state=${request.state}"))
        assertEquals(1, sent.size)
    }
}
