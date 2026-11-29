package io.siggi.togethertunes.shared.auth

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AppLoginLauncherTest {
    private val base = "https://tunes.example"
    private val info = AppLoginInfo(authorize = "$base/authorize", token = "$base/api/oauth/token")

    private val tokenJson = """
        {"access_token":"tok_abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG","token_type":"Bearer","expires_in":2592000,
         "user":{"kind":"user","id":"u1","username":"siggi","displayName":"Siggi"}}
    """.trimIndent()

    private fun login(sent: MutableList<HttpRequestData>) = AppLogin(
        MockEngine { request ->
            sent += request
            respond(tokenJson, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
        },
    )

    /** A launcher that plays the browser: [answer] builds the callback URL for the started request. */
    private class FakeLauncher(
        private val redirect: String,
        private val answer: (AppLoginRequest) -> String,
    ) : AppLoginLauncher {
        var opened: String? = null
        override suspend fun authorize(start: (redirectUri: String) -> AppLoginRequest): String {
            val request = start(redirect)
            opened = request.authorizeUrl
            return answer(request)
        }
    }

    @Test
    fun signsInThroughTheLauncher() = runTest {
        val sent = mutableListOf<HttpRequestData>()
        val launcher = FakeLauncher(AppLogin.APP_SCHEME_REDIRECT) { "${it.redirectUri}?code=abc&state=${it.state}" }
        val result = login(sent).signIn(launcher, base, info, "Pixel 9")
        assertEquals("u1", result.user.id)
        assertTrue(launcher.opened!!.startsWith("$base/authorize?"))
        assertTrue(launcher.opened!!.contains("device_name=Pixel+9") || launcher.opened!!.contains("device_name=Pixel%209"))
        assertEquals(1, sent.size)
    }

    @Test
    fun deniedAndWrongStateSendNothing() = runTest {
        val sent = mutableListOf<HttpRequestData>()
        val denied = FakeLauncher(AppLogin.APP_SCHEME_REDIRECT) { "${it.redirectUri}?error=access_denied&state=${it.state}" }
        assertFailsWith<AppLoginDeniedException> { login(sent).signIn(denied, base, info, null) }
        val wrong = FakeLauncher(AppLogin.loopbackRedirectUri(4000)) { "${it.redirectUri}?code=abc&state=other" }
        assertFailsWith<AppLoginStateMismatchException> { login(sent).signIn(wrong, base, info, null) }
        assertEquals(0, sent.size)
    }

    @Test
    fun launcherErrorsPassThrough() = runTest {
        val sent = mutableListOf<HttpRequestData>()
        for (error in listOf(AppLoginCancelledException(), AppLoginTimeoutException(), AppLoginBrowserException())) {
            val launcher = FakeLauncher(AppLogin.APP_SCHEME_REDIRECT) { throw error }
            val thrown = assertFailsWith<AppLoginException> { login(sent).signIn(launcher, base, info, null) }
            assertEquals(error.code, thrown.code)
            assertTrue(thrown.message.isNotEmpty())
        }
        assertEquals(0, sent.size)
    }

    @Test
    fun aDisallowedRedirectIsRefused() = runTest {
        val launcher = FakeLauncher("http://localhost:4000/callback") { error("not reached") }
        assertFailsWith<IllegalArgumentException> { login(mutableListOf()).signIn(launcher, base, info, null) }
    }
}
