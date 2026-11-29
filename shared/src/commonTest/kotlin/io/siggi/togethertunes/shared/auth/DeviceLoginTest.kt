package io.siggi.togethertunes.shared.auth

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceLoginTest {
    private val base = "https://tunes.example"
    private val info = AppLoginInfo(
        authorize = "$base/authorize",
        token = "$base/api/oauth/token",
        deviceAuthorization = "$base/api/oauth/device",
        scheme = "togethertunes",
        tokenIdleSeconds = 2592000,
    )
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val deviceCode = "dc_abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG"

    private fun codeJson(interval: Int? = 5, expiresIn: Int = 600, complete: Boolean = true) = buildString {
        append("""{"device_code":"$deviceCode","user_code":"BCDF-GHJK","verification_uri":"$base/link"""")
        if (complete) append(""","verification_uri_complete":"$base/link?code=BCDF-GHJK"""")
        append(""","expires_in":$expiresIn""")
        if (interval != null) append(""","interval":$interval""")
        append("}")
    }

    private val tokenJson = """
        {"access_token":"tok_abcdefghijklmnopqrstuvwxyz0123456789ABCDEFG","token_type":"Bearer","expires_in":2592000,
         "user":{"kind":"user","id":"0190c5a8-0000-7000-8000-000000000001","username":"siggi","displayName":"Siggi"}}
    """.trimIndent()

    private fun oauth(error: String, description: String? = null) =
        """{"error":"$error"${if (description != null) ""","error_description":"$description"""" else ""}}"""

    /** A poll answer: status + body, or `null` for a network failure. */
    private class Answer(val status: Int, val body: String)

    private class Sent(val url: String, val form: Map<String, String>, val atMs: Long)

    /**
     * A login whose device endpoint answers [codeAnswer] and whose token endpoint answers [polls] in
     * order (a `null` entry is a network failure); requests and their virtual times are recorded.
     */
    private fun TestScope.login(
        polls: List<Answer?>,
        codeAnswer: Answer = Answer(200, codeJson()),
    ): Pair<DeviceLogin, MutableList<Sent>> {
        val sent = mutableListOf<Sent>()
        val queue = ArrayDeque(polls)
        val scheduler = testScheduler
        val engine = MockEngine { request: HttpRequestData ->
            val form = (request.body as FormDataContent).formData
            sent += Sent(request.url.toString(), form.names().associateWith { form[it]!! }, scheduler.currentTime)
            assertEquals(HttpMethod.Post, request.method)
            assertNull(request.headers[HttpHeaders.Authorization])
            val answer = if (request.url.encodedPath == "/api/oauth/device") codeAnswer else queue.removeFirst()
                ?: throw RuntimeException("connection reset")
            respond(answer.body, HttpStatusCode.fromValue(answer.status), json)
        }
        return DeviceLogin(engine) to sent
    }

    private val pending = Answer(400, oauth("authorization_pending"))
    private val slowDown = Answer(400, oauth("slow_down"))
    private val token = Answer(200, tokenJson)

    @Test
    fun requestCode() = runTest {
        val (login, sent) = login(emptyList())
        val code = login.requestCode(base, info, "  Meta Quest 3  ", testScheduler.timeSource)
        assertEquals("$base/api/oauth/device", sent.single().url)
        assertEquals(mapOf("client_id" to "togethertunes-app", "device_name" to "Meta Quest 3"), sent.single().form)
        assertEquals("BCDF-GHJK", code.userCode)
        assertEquals("$base/link", code.verificationUri)
        assertEquals("$base/link?code=BCDF-GHJK", code.verificationUriComplete)
        assertEquals(600.seconds, code.expiresIn)
        assertEquals(5.seconds, code.interval)
        assertEquals("Meta Quest 3", code.deviceName)
        assertFalse(code.toString().contains(deviceCode))
        assertFalse(code.isFinished)
    }

    @Test
    fun requestCodeDefaultsAndChecks() = runTest {
        // No interval → 5 s (RFC 8628); no complete link → the plain link; no device name sent when blank.
        val (login, sent) = login(emptyList(), Answer(200, codeJson(interval = null, complete = false)))
        val code = login.requestCode(base, info.copy(deviceAuthorization = "https://evil.example/api/oauth/device"), " ")
        assertEquals("$base/api/oauth/device", sent.single().url)
        assertEquals(mapOf("client_id" to "togethertunes-app"), sent.single().form)
        assertEquals(5.seconds, code.interval)
        assertEquals("$base/link", code.verificationUriComplete)

        for (bad in listOf(
            """{"device_code":"","user_code":"A","verification_uri":"$base/link","expires_in":600}""",
            """{"device_code":"x","user_code":"A","verification_uri":"javascript:alert(1)","expires_in":600}""",
            """{"device_code":"x","user_code":"A","verification_uri":"$base/link","expires_in":0}""",
            "not json",
        )) {
            val (l, _) = login(emptyList(), Answer(200, bad))
            assertFailsWith<AppLoginInvalidResponseException>(bad) { l.requestCode(base, info, null) }
        }
        val (refused, _) = login(emptyList(), Answer(401, oauth("invalid_client", "Unknown client.")))
        val e = assertFailsWith<AppLoginTokenException> { refused.requestCode(base, info, null) }
        assertEquals("invalid_client", e.code)
        assertEquals("Unknown client.", e.message)
    }

    @Test
    fun pollsEveryIntervalWaitingBeforeTheFirst() = runTest {
        val (login, sent) = login(listOf(pending, pending, token))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        val result = login.awaitToken(code)
        assertEquals("siggi", result.user.username)
        val polls = sent.drop(1)
        assertEquals(listOf(5_000L, 10_000L, 15_000L), polls.map { it.atMs })
        for (p in polls) {
            assertEquals("$base/api/oauth/token", p.url)
            assertEquals(
                mapOf(
                    "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                    "device_code" to deviceCode,
                    "client_id" to "togethertunes-app",
                ),
                p.form,
            )
        }
        // One token per device code: never polled again.
        assertTrue(code.isFinished)
        assertFailsWith<AppLoginAlreadyUsedException> { login.awaitToken(code) }
        assertFailsWith<AppLoginAlreadyUsedException> { login.poll(code) }
        assertEquals(4, sent.size)
    }

    @Test
    fun slowDownAddsFiveSecondsForTheRest() = runTest {
        val (login, sent) = login(listOf(pending, slowDown, pending, slowDown, pending, token))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        login.awaitToken(code)
        // 5, then 5 (slow_down → 10), 10, 10 (slow_down → 15), 15, 15.
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 30_000L, 45_000L, 60_000L), sent.drop(1).map { it.atMs })
        assertEquals(15.seconds, code.interval)
    }

    @Test
    fun deniedStops() = runTest {
        val (login, sent) = login(listOf(pending, Answer(400, oauth("access_denied"))))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        val e = assertFailsWith<AppLoginDeniedException> { login.awaitToken(code) }
        assertEquals("access_denied", e.code)
        assertTrue(code.isFinished)
        assertFailsWith<AppLoginAlreadyUsedException> { login.awaitToken(code) }
        assertEquals(3, sent.size)
    }

    @Test
    fun expiredTokenFromServer() = runTest {
        val (login, _) = login(listOf(pending, Answer(400, oauth("expired_token"))))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        val e = assertFailsWith<AppLoginExpiredException> { login.awaitToken(code) }
        assertEquals("expired_token", e.code)
        assertTrue(code.isFinished)
    }

    @Test
    fun expiresLocallyWithoutPollingPastTheEnd() = runTest {
        val (login, sent) = login(List(10) { pending }, Answer(200, codeJson(expiresIn = 12)))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        assertFailsWith<AppLoginExpiredException> { login.awaitToken(code) }
        // Polls at 5 and 10; the next one (15) would be past 12, so it stops at 12.
        assertEquals(listOf(5_000L, 10_000L), sent.drop(1).map { it.atMs })
        assertEquals(12_000L, testScheduler.currentTime)
        assertEquals(0.seconds, code.remaining)
    }

    @Test
    fun invalidGrantStopsWithTheServersMessage() = runTest {
        val (login, _) = login(listOf(Answer(400, oauth("invalid_grant", "This code was already used."))))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        val e = assertFailsWith<AppLoginTokenException> { login.awaitToken(code) }
        assertEquals("invalid_grant", e.code)
        assertEquals("This code was already used.", e.message)
        assertTrue(code.isFinished)

        val (other, _) = login(listOf(Answer(400, "<html>")))
        val c2 = other.requestCode(base, info, null, testScheduler.timeSource)
        assertEquals("http_400", assertFailsWith<AppLoginTokenException> { other.awaitToken(c2) }.code)
    }

    @Test
    fun networkFailuresKeepPollingWithBackoff() = runTest {
        val (login, sent) = login(listOf(null, null, Answer(503, "busy"), pending, token))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        val progress = mutableListOf<Boolean>()
        val result = async { login.awaitToken(code) { progress += it } }
        assertEquals("siggi", result.await().user.username)
        // 5; failure → 10; failure → 20; 503 → 40; then back to 5.
        assertEquals(listOf(5_000L, 15_000L, 35_000L, 75_000L, 80_000L), sent.drop(1).map { it.atMs })
        assertEquals(listOf(true, true, true, false), progress)
    }

    @Test
    fun invalidTokenResponseFinishesTheCode() = runTest {
        val (login, _) = login(listOf(Answer(200, """{"access_token":"x","token_type":"mac","user":{"id":"u"}}""")))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        assertFailsWith<AppLoginInvalidResponseException> { login.awaitToken(code) }
        assertTrue(code.isFinished)
    }

    @Test
    fun singlePolls() = runTest {
        val (login, _) = login(listOf(pending, slowDown, token))
        val code = login.requestCode(base, info, null, testScheduler.timeSource)
        assertEquals(DevicePoll.Pending, login.poll(code))
        assertEquals(DevicePoll.SlowDown, login.poll(code))
        assertEquals(10.seconds, code.interval)
        val t = login.poll(code)
        assertTrue(t is DevicePoll.Token)
        assertFalse(t.toString().contains("tok_"))
        assertFailsWith<AppLoginAlreadyUsedException> { login.poll(code) }
    }
}
