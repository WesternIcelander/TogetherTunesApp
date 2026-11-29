package io.siggi.togethertunes.shared.servers

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerCheckerTest {
    private class Unreachable : Exception("connection refused")

    private fun info(publicBaseUrl: String, apiVersion: Int = 1, name: String = "TogetherTunes") = """
        {"name":"$name","version":"1.0-SNAPSHOT","apiVersion":$apiVersion,"publicBaseUrl":"$publicBaseUrl",
         "iconUrl":"$publicBaseUrl/img/logo128.png","appLogin":{"authorize":"$publicBaseUrl/authorize",
         "token":"$publicBaseUrl/api/oauth/token","deviceAuthorization":"$publicBaseUrl/api/oauth/device",
         "scheme":"togethertunes","tokenIdleSeconds":2592000},"somethingNew":true}
    """.trimIndent()

    /** A checker whose fake network answers by URL: a JSON text, a status, a redirect `→url`, or unreachable (missing). */
    private fun checker(answers: Map<String, Any>): Pair<ServerChecker, MutableList<String>> {
        val asked = mutableListOf<String>()
        val engine = MockEngine { request ->
            val url = request.url.toString()
            asked += url
            when (val answer = answers[url]) {
                null -> throw Unreachable()
                is HttpStatusCode -> respondError(answer)
                is String -> if (answer.startsWith("→")) {
                    respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, answer.removePrefix("→")))
                } else {
                    respond(answer, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                }
                else -> error("bad answer")
            }
        }
        return ServerChecker(engine) to asked
    }

    @Test
    fun httpsServer() = runTest {
        val (checker, asked) = checker(mapOf("https://tunes.example/api/server-info" to info("https://tunes.example")))
        val server = checker.check("tunes.example")
        assertEquals("https://tunes.example", server.baseUrl)
        assertEquals(1, server.info.apiVersion)
        assertEquals("https://tunes.example/img/logo128.png", server.info.iconUrl)
        assertEquals("https://tunes.example/api/oauth/device", server.info.appLogin.deviceAuthorization)
        assertEquals(2592000L, server.info.appLogin.tokenIdleSeconds)
        assertNull(server.roomRef)
        assertEquals(listOf("https://tunes.example/api/server-info"), asked)
    }

    @Test
    fun roomLinkKeepsTheRoom() = runTest {
        val (checker, _) = checker(mapOf("https://tunes.example/api/server-info" to info("https://tunes.example")))
        val server = checker.check("https://tunes.example/rooms/party/now-playing")
        assertEquals("https://tunes.example", server.baseUrl)
        assertEquals("party", server.roomRef)
    }

    @Test
    fun plainHttpOnlyWhenHttpsDidNotAnswer() = runTest {
        val (checker, asked) = checker(mapOf("http://localhost:8080/api/server-info" to info("http://localhost:8080")))
        assertEquals("http://localhost:8080", checker.check("localhost:8080").baseUrl)
        assertEquals(listOf("https://localhost:8080/api/server-info", "http://localhost:8080/api/server-info"), asked)
    }

    @Test
    fun httpsAnswerThatIsNotTogetherTunesStopsThere() = runTest {
        val (checker, asked) = checker(mapOf(
            "https://tunes.example/api/server-info" to HttpStatusCode.NotFound,
            "http://tunes.example/api/server-info" to info("http://tunes.example"),
        ))
        assertFailsWith<NotATogetherTunesServerException> { checker.check("tunes.example") }
        assertFalse(asked.any { it.startsWith("http://") }, "never falls back to plain HTTP after an https answer")
    }

    @Test
    fun pathPrefixFallsBackToShorterPaths() = runTest {
        val (checker, asked) = checker(mapOf(
            "https://example.com/apps/tunes/api/server-info" to HttpStatusCode.NotFound,
            "https://example.com/apps/api/server-info" to info("https://example.com/apps"),
        ))
        val server = checker.check("https://example.com/apps/tunes/rooms/party")
        assertEquals("https://example.com/apps", server.baseUrl)
        assertEquals("party", server.roomRef)
        assertEquals(2, asked.size)
    }

    @Test
    fun usesThePublicBaseUrlAfterCheckingIt() = runTest {
        val (checker, asked) = checker(mapOf(
            "http://192.168.1.5:8080/api/server-info" to info("https://tunes.example/"),
            "https://tunes.example/api/server-info" to info("https://tunes.example"),
        ))
        val server = checker.check("http://192.168.1.5:8080")
        assertEquals("https://tunes.example", server.baseUrl)
        assertEquals(listOf("http://192.168.1.5:8080/api/server-info", "https://tunes.example/api/server-info"), asked)
    }

    @Test
    fun publicBaseUrlUnreachable() = runTest {
        val (checker, _) = checker(mapOf("http://192.168.1.5:8080/api/server-info" to info("https://tunes.example")))
        val e = assertFailsWith<PublicAddressUnreachableException> { checker.check("http://192.168.1.5:8080") }
        assertEquals("https://tunes.example", e.publicBaseUrl)
        assertTrue(e.message.contains("https://tunes.example"))
    }

    @Test
    fun publicBaseUrlNamingAnotherAddressIsRefused() = runTest {
        val (checker, _) = checker(mapOf(
            "http://192.168.1.5:8080/api/server-info" to info("https://tunes.example"),
            "https://tunes.example/api/server-info" to info("https://other.example"),
        ))
        assertFailsWith<PublicAddressUnreachableException> { checker.check("http://192.168.1.5:8080") }
    }

    @Test
    fun redirectToHttpsIsFollowed() = runTest {
        val (checker, asked) = checker(mapOf(
            "http://tunes.example/api/server-info" to "→https://tunes.example/api/server-info",
            "https://tunes.example/api/server-info" to info("https://tunes.example"),
        ))
        assertEquals("https://tunes.example", checker.check("http://tunes.example").baseUrl)
        assertEquals(2, asked.size)
    }

    @Test
    fun redirectElsewhereIsNotAServer() = runTest {
        val (checker, _) = checker(mapOf("https://tunes.example/api/server-info" to "→https://tunes.example/login"))
        assertFailsWith<NotATogetherTunesServerException> { checker.check("https://tunes.example") }
    }

    @Test
    fun redirectLoopEnds() = runTest {
        val (checker, asked) = checker(mapOf(
            "https://a.example/api/server-info" to "→https://b.example/api/server-info",
            "https://b.example/api/server-info" to "→https://a.example/api/server-info",
        ))
        assertFailsWith<NotATogetherTunesServerException> { checker.check("https://a.example") }
        assertEquals(ServerChecker.MAX_REDIRECTS + 1, asked.size)
    }

    @Test
    fun otherSoftwareIsNotAServer() = runTest {
        for (answer in listOf<Any>(info("https://x.example", name = "Jellyfin"), "<html>hi</html>", "{}", "[1]", HttpStatusCode.InternalServerError)) {
            val (checker, _) = checker(mapOf("https://x.example/api/server-info" to answer))
            assertFailsWith<NotATogetherTunesServerException>(answer.toString()) { checker.check("https://x.example") }
        }
    }

    @Test
    fun incompatibleApiVersions() = runTest {
        val (newer, _) = checker(mapOf("https://x.example/api/server-info" to info("https://x.example", apiVersion = ServerChecker.MAX_API_VERSION + 1)))
        val e = assertFailsWith<IncompatibleServerException> { newer.check("x.example") }
        assertTrue(e.serverIsNewer)
        assertEquals(IncompatibleServerException.MESSAGE_UPDATE_APP, e.message)
        assertEquals(ServerChecker.MAX_API_VERSION + 1, e.apiVersion)
        // `0` / missing isn't a TogetherTunes answer at all.
        val (none, _) = checker(mapOf("https://x.example/api/server-info" to info("https://x.example", apiVersion = 0)))
        assertFailsWith<NotATogetherTunesServerException> { none.check("x.example") }
    }

    @Test
    fun nothingAnswers() = runTest {
        val (checker, asked) = checker(emptyMap())
        val e = assertFailsWith<ServerUnreachableException> { checker.check("tunes.example") }
        assertEquals(ServerUnreachableException.MESSAGE, e.message)
        assertEquals(2, asked.size)
    }

    @Test
    fun invalidInputAsksNobody() = runTest {
        val (checker, asked) = checker(emptyMap())
        assertFailsWith<InvalidServerAddressException> { checker.check("not an address") }
        assertTrue(asked.isEmpty())
    }
}
