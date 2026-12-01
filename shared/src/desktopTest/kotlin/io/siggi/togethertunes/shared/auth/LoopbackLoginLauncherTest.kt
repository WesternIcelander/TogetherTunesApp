package io.siggi.togethertunes.shared.auth

import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.IOException
import java.net.ConnectException
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LoopbackLoginLauncherTest {
    private val base = "https://tunes.example"
    private val info = AppLoginInfo(authorize = "$base/authorize", token = "$base/api/oauth/token")
    private val login = AppLogin()
    private val http = HttpClient.newHttpClient()

    private class Seen(val status: Int, val body: String, val headers: Map<String, List<String>>)

    private fun query(url: String): Map<String, String> = URI(url).rawQuery.split('&').associate {
        val (k, v) = it.split('=', limit = 2)
        URLDecoder.decode(k, StandardCharsets.UTF_8) to URLDecoder.decode(v, StandardCharsets.UTF_8)
    }

    private fun get(url: String, method: String = "GET"): Seen {
        val request = HttpRequest.newBuilder(URI(url)).method(method, HttpRequest.BodyPublishers.noBody()).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        return Seen(response.statusCode(), response.body(), response.headers().map())
    }

    /** Runs a login whose "browser" calls [browse] with the redirect URI and state on another thread. */
    private fun run(
        browse: (redirect: String, state: String) -> Unit,
        launcher: (open: (String) -> Unit) -> LoopbackLoginLauncher = { LoopbackLoginLauncher(10.seconds, it) },
    ): Pair<String, AppLoginRequest> = runBlocking {
        var started: AppLoginRequest? = null
        var browser: Thread? = null
        val l = launcher { url ->
            val p = query(url)
            browser = Thread.ofVirtual().start { browse(p.getValue("redirect_uri"), p.getValue("state")) }
        }
        val callback = l.authorize { redirect -> login.start(base, info, redirect, "Test").also { started = it } }
        // The browser may still be reading its page when authorize returns.
        browser!!.join(5000)
        callback to started!!
    }

    @Test
    fun answersTheBrowserAndReturnsTheCallback() {
        val pages = CopyOnWriteArrayList<Seen>()
        val (callback, request) = run({ redirect, state ->
            pages += get("$redirect?code=abc123&state=$state")
        })
        assertTrue(request.redirectUri.matches(Regex("""http://127\.0\.0\.1:\d+/callback""")), request.redirectUri)
        assertEquals("${request.redirectUri}?code=abc123&state=${request.state}", callback)
        assertEquals("abc123", request.parseCallback(callback))
        val page = pages.single()
        assertEquals(200, page.status)
        assertTrue(page.body.contains("You can close this window"), page.body)
        assertEquals(listOf("no-store"), page.headers["cache-control"])
        assertEquals(listOf("no-referrer"), page.headers["referrer-policy"])
        assertTrue(page.headers.getValue("content-type").single().startsWith("text/html"))
        assertFalse(page.body.contains("abc123"))
    }

    @Test
    fun theListenerClosesAfterTheAnswer() {
        val (_, request) = run({ redirect, state -> get("$redirect?code=x&state=$state") })
        assertClosedSoon(request.redirectUri)
    }

    /** The listener's port stops accepting connections (closing a socket a thread is blocked on can take a moment; a connection reset meanwhile is retried). */
    private fun assertClosedSoon(redirect: String) {
        val port = URI(redirect).port
        val deadline = System.currentTimeMillis() + 2000
        var closed = false
        while (!closed && System.currentTimeMillis() < deadline) {
            closed = try {
                Socket("127.0.0.1", port).close()
                Thread.sleep(20)
                false
            } catch (_: ConnectException) {
                true
            } catch (_: SocketException) {
                // reset while the listener is closing (seen under load): not closed yet, try again
                Thread.sleep(20)
                false
            }
        }
        assertTrue(closed, "port $port still accepts connections")
    }

    @Test
    fun strayRequestsAndOtherStatesDontEndTheLogin() {
        val seen = CopyOnWriteArrayList<Pair<String, Seen>>()
        val (callback, request) = run({ redirect, state ->
            val root = redirect.removeSuffix("/callback")
            // A browser's idle preconnect that never sends anything.
            val idle = Socket("127.0.0.1", URI(redirect).port)
            seen += "favicon" to get("$root/favicon.ico")
            seen += "other path" to get("$root/callbackx?code=x&state=$state")
            seen += "post" to get("$redirect?code=x&state=$state", "POST")
            seen += "wrong state" to get("$redirect?code=evil&state=not-$state")
            seen += "no state" to get("$redirect?code=evil")
            seen += "right" to get("$redirect?code=good&state=$state")
            idle.close()
        })
        assertEquals("good", request.parseCallback(callback))
        val byName = seen.toMap()
        assertEquals(404, byName.getValue("favicon").status)
        assertEquals(404, byName.getValue("other path").status)
        assertEquals(405, byName.getValue("post").status)
        assertEquals(400, byName.getValue("wrong state").status)
        assertTrue(byName.getValue("wrong state").body.contains("doesn't belong"))
        assertEquals(400, byName.getValue("no state").status)
        assertEquals(200, byName.getValue("right").status)
    }

    @Test
    fun deniedAndErrorsStillComeBack() {
        val pages = CopyOnWriteArrayList<Seen>()
        val (callback, request) = run({ redirect, state ->
            pages += get("$redirect?error=access_denied&state=$state")
        })
        assertFailsWith<AppLoginDeniedException> { request.parseCallback(callback) }
        assertTrue(pages.single().body.contains("denied"))

        val (other, otherRequest) = run({ redirect, state -> get("$redirect?error=server_error&state=$state") })
        assertFailsWith<AppLoginCallbackException> { otherRequest.parseCallback(other) }
    }

    @Test
    fun timesOut() {
        val launcher = LoopbackLoginLauncher(300.milliseconds) { }
        var redirect = ""
        runBlocking {
            assertFailsWith<AppLoginTimeoutException> {
                launcher.authorize { login.start(base, info, it, null).also { r -> redirect = r.redirectUri } }
            }
        }
        assertClosedSoon(redirect)
    }

    @Test
    fun noBrowser() {
        val launcher = LoopbackLoginLauncher(10.seconds) { throw IOException("no browser") }
        runBlocking {
            val e = assertFailsWith<AppLoginBrowserException> { launcher.authorize { login.start(base, info, it, null) } }
            assertEquals("no_browser", e.code)
        }
    }

    @Test
    fun cancellingClosesTheListener() {
        var redirect = ""
        val launcher = LoopbackLoginLauncher(10.seconds) { }
        runBlocking {
            val job = async {
                launcher.authorize { login.start(base, info, it, null).also { r -> redirect = r.redirectUri } }
            }
            while (redirect.isEmpty()) yield()
            Thread.sleep(50)
            job.cancelAndJoin()
        }
        assertClosedSoon(redirect)
    }

    @Test
    fun aFailingStartClosesTheListener() {
        val launcher = LoopbackLoginLauncher(10.seconds) { error("not opened") }
        runBlocking {
            assertFailsWith<IllegalStateException> { launcher.authorize { error("start failed") } }
        }
    }
}
