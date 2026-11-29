package io.siggi.togethertunes.shared.room

import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.siggi.togethertunes.shared.api.BearerTokenSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Opens room sockets with Ktor ([http] must have the `WebSockets` plugin). Everything runs in [scope],
 * whose dispatcher must run one thing at a time (the connection's, see [RoomClient]); the listener is
 * called from it. The bearer token is read from [tokens] just before each socket connects.
 */
class KtorRoomSocketFactory(
    private val http: HttpClient,
    private val tokens: BearerTokenSource,
    private val scope: CoroutineScope,
) : RoomSocketFactory {
    override fun open(url: String, listener: RoomSocketListener): RoomSocket = KtorRoomSocket(url, listener).also { it.start() }

    private inner class KtorRoomSocket(private val url: String, private val listener: RoomSocketListener) : RoomSocket {
        private var session: DefaultClientWebSocketSession? = null
        private var closed = false
        private var closeDelivered = false
        private var job: Job? = null
        private val outbox = RoomSocketOutbox()
        private val wake = Channel<Unit>(Channel.CONFLATED)

        override var authToken: String? = null
            private set

        override val isOpen: Boolean get() = session != null && !closed

        fun start() {
            job = scope.launch {
                try {
                    authToken = tokens.bearerToken()
                    if (closed) return@launch
                    val s = http.webSocketSession(url)
                    if (closed) {
                        s.close()
                        return@launch
                    }
                    session = s
                    val writer = launch { write(s) }
                    listener.onOpen()
                    for (frame in s.incoming) {
                        if (closed) break
                        if (frame is Frame.Text) listener.onMessage(frame.readText())
                    }
                    writer.cancel()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Couldn't connect, or the connection broke: reported as a close below.
                } finally {
                    closed = true
                    session?.let { s -> withContext(NonCancellable) { runCatching { s.close() } } }
                    deliverClose()
                }
            }
        }

        private suspend fun write(s: DefaultClientWebSocketSession) {
            for (signal in wake) {
                while (true) {
                    val text = outbox.poll() ?: break
                    s.send(Frame.Text(text))
                }
            }
        }

        override fun send(text: String): Boolean {
            if (!isOpen) return false
            if (!outbox.offer(text)) {
                // The connection can't keep up (or is stuck): start over rather than buffer without end.
                close()
                return false
            }
            wake.trySend(Unit)
            return true
        }

        override fun close() {
            if (closed) return
            closed = true
            outbox.clear()
            wake.close()
            job?.cancel()
            deliverClose()
        }

        /** The web's close event: once, later, on the connection's dispatcher. */
        private fun deliverClose() {
            if (closeDelivered) return
            closeDelivered = true
            scope.launch { listener.onClose() }
        }
    }
}
