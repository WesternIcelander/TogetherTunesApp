package io.siggi.togethertunes.shared.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.awt.Desktop
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The desktop app login (RFC 8252 §7.3): a **one-shot loopback listener** on `127.0.0.1` with a random port
 * and the path `/callback`, the authorize URL opened in the **default browser**, and a small page for the
 * browser once it comes back ("You can close this window").
 *
 * - Only `GET /callback` counts; anything else (a favicon, a stray request) gets a 404 and the listener
 *   keeps waiting. An answer whose `state` doesn't match this login is refused the same way
 *   ([AppLoginRequest.parseCallback]), so another page can't end the login.
 * - The first matching answer completes the login and the listener closes. [timeout] (default 5 minutes:
 *   the user may have to sign in on the web first) throws [AppLoginTimeoutException]; cancelling the
 *   coroutine closes the listener too.
 * - The callback URL holds the code: nothing here logs it, and the page is sent with `no-store` and
 *   `no-referrer`.
 *
 * [openBrowser]: opens a URL in the default browser (tests pass a fake that plays the browser); it throws
 * when there is no browser, which becomes [AppLoginBrowserException].
 */
class LoopbackLoginLauncher(
    private val timeout: Duration = DEFAULT_TIMEOUT,
    private val openBrowser: (String) -> Unit = ::openInDefaultBrowser,
) : AppLoginLauncher {

    @Throws(AppLoginException::class, CancellationException::class)
    override suspend fun authorize(start: (redirectUri: String) -> AppLoginRequest): String {
        val server = withContext(Dispatchers.IO) {
            ServerSocket().apply { bind(InetSocketAddress(InetAddress.getByAddress(LOOPBACK), 0), BACKLOG) }
        }
        // Closing the socket ends the accept loop (and so the listener) however this returns.
        try {
            val request = start(AppLogin.loopbackRedirectUri(server.localPort))
            val result = CompletableDeferred<String>()
            Thread.ofVirtual().name("app-login-listener").start { acceptLoop(server, request, result) } // not-ui
            try {
                withContext(Dispatchers.IO) { openBrowser(request.authorizeUrl) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw AppLoginBrowserException(e)
            }
            return try {
                withTimeout(timeout) { result.await() }
            } catch (e: TimeoutCancellationException) {
                throw AppLoginTimeoutException()
            }
        } finally {
            server.close()
        }
    }

    private fun acceptLoop(server: ServerSocket, request: AppLoginRequest, result: CompletableDeferred<String>) {
        while (!server.isClosed && !result.isCompleted) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                return
            }
            // Each connection on its own thread: a browser's idle preconnect must not hold up the real request.
            Thread.ofVirtual().name("app-login-connection").start {
                socket.use { handle(it, request, result) }
            }
        }
    }

    private fun handle(socket: Socket, request: AppLoginRequest, result: CompletableDeferred<String>) {
        try {
            socket.soTimeout = READ_TIMEOUT_MS
            val head = readHead(socket.getInputStream()) ?: return
            val requestLine = head.substringBefore("\r\n").split(' ')
            if (requestLine.size != 3 || !requestLine[2].startsWith("HTTP/1.")) {
                respond(socket, 400, "Bad Request", null)
                return
            }
            val (method, target) = requestLine
            val path = target.substringBefore('?')
            if (path != CALLBACK_PATH) {
                respond(socket, 404, "Not Found", null)
                return
            }
            if (method != "GET") {
                respond(socket, 405, "Method Not Allowed", null)
                return
            }
            val callbackUrl = request.redirectUri + target.removePrefix(CALLBACK_PATH)
            val page = try {
                request.parseCallback(callbackUrl)
                Page.DONE
            } catch (_: AppLoginStateMismatchException) {
                // Not this login's answer: refuse it and keep waiting.
                respond(socket, 400, "Bad Request", Page.WRONG_LOGIN)
                return
            } catch (_: AppLoginDeniedException) {
                Page.DENIED
            } catch (_: AppLoginException) {
                Page.FAILED
            }
            synchronized(result) {
                if (result.isCompleted) {
                    respond(socket, 409, "Conflict", Page.ALREADY)
                } else {
                    respond(socket, 200, "OK", page)
                    result.complete(callbackUrl)
                }
            }
        } catch (_: IOException) {
            // The browser went away or sent nothing in time; keep waiting for another request.
        }
    }

    /** The request line and headers (up to the blank line), or `null` when the connection closed first. */
    private fun readHead(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            if (out.size() > MAX_HEAD_BYTES) throw IOException("request head too large") // not-ui
            matched = when {
                b == END[matched].code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == END.length) return out.toString(StandardCharsets.ISO_8859_1)
        }
    }

    private fun respond(socket: Socket, status: Int, reason: String, page: Page?) {
        val body = (page?.html ?: "").toByteArray(StandardCharsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\n")
            append("Connection: close\r\n\r\n")
        }
        try {
            socket.getOutputStream().apply {
                write(head.toByteArray(StandardCharsets.ISO_8859_1))
                write(body)
                flush()
            }
        } catch (_: SocketException) {
            // The browser closed the connection; nothing to tell it.
        }
    }

    /** The pages the browser sees after the redirect. */
    internal enum class Page(title: String, text: String) {
        DONE("Signed in", "You can close this window and go back to TogetherTunes."),
        DENIED("Not signed in", "Signing in was denied. You can close this window."),
        FAILED("Not signed in", "Signing in didn't work. You can close this window and try again in TogetherTunes."),
        WRONG_LOGIN("Not signed in", "This answer doesn't belong to the current sign-in. You can close this window."),
        ALREADY("TogetherTunes", "TogetherTunes already got an answer. You can close this window.");

        val html: String = """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
            <title>TogetherTunes</title>
            <style>
            :root { color-scheme: light dark; }
            body { font: 16px/1.5 system-ui, -apple-system, "Segoe UI", sans-serif; margin: 0; min-height: 100vh;
                   display: flex; align-items: center; justify-content: center; text-align: center; padding: 16px; box-sizing: border-box; }
            h1 { font-size: 1.4em; margin: 0 0 .4em; }
            p { margin: 0; opacity: .8; }
            </style></head>
            <body><main><h1>$title</h1><p>$text</p></main></body></html>
        """.trimIndent()
    }

    companion object {
        /** How long the listener waits for the browser by default. */
        val DEFAULT_TIMEOUT: Duration = 5.minutes

        private const val CALLBACK_PATH = "/callback"
        private const val END = "\r\n\r\n"
        private const val MAX_HEAD_BYTES = 16 * 1024
        private const val BACKLOG = 8
        private val READ_TIMEOUT_MS = 10.seconds.inWholeMilliseconds.toInt()
        private val LOOPBACK = byteArrayOf(127, 0, 0, 1)

        /**
         * Opens [url] in the default browser: `java.awt.Desktop` where it can browse, else the platform's
         * opener (`open` on macOS, `rundll32 url.dll,FileProtocolHandler` on Windows, `xdg-open` elsewhere).
         * Throws when none works.
         */
        fun openInDefaultBrowser(url: String) {
            val uri = URI(url)
            require(uri.scheme == "https" || uri.scheme == "http") { "Not a web address" } // not-ui
            val awtFailure = try {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(uri)
                    return
                }
                null
            } catch (e: Exception) {
                e
            } catch (e: LinkageError) {
                e // headless or no AWT
            }
            val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
            val command = when {
                os.startsWith("mac") -> listOf("open", url) // not-ui
                os.startsWith("windows") -> listOf("rundll32", "url.dll,FileProtocolHandler", url) // not-ui
                else -> listOf("xdg-open", url) // not-ui
            }
            try {
                val process = ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
                // xdg-open and open return quickly; a non-zero exit means no browser was found.
                if (process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() != 0) {
                    throw IOException("${command.first()} exited with ${process.exitValue()}") // not-ui
                }
            } catch (e: Exception) {
                awtFailure?.let { e.addSuppressed(it) }
                throw e
            }
        }
    }
}
