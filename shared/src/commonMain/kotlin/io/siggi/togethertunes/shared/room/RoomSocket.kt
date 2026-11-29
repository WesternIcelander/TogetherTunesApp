package io.siggi.togethertunes.shared.room

/**
 * One room WebSocket (`GET /ws`), as [RoomConnection] sees it: the web's `WebSocket`, cut down to what
 * the connection uses. [KtorRoomSocketFactory] makes real ones; tests use a fake.
 *
 * The listener's calls and the connection's calls into the socket happen on the connection's serial
 * dispatcher (see [RoomConnection]).
 */
interface RoomSocket {
    /** Open: [send] goes out (the web's `readyState === OPEN`). */
    val isOpen: Boolean

    /**
     * The bearer token this socket authenticates with (`{type:"auth"}`), read when it was opened;
     * `null` when none was available. Never logged.
     */
    val authToken: String?

    /** Queues a text frame; `false` when the socket isn't open (or it was too slow and is closing). */
    fun send(text: String): Boolean

    /**
     * Closes the socket. Like the web's `close()`, the listener still gets [RoomSocketListener.onClose]
     * afterwards (once, later, never from inside this call).
     */
    fun close()
}

/** What a [RoomSocket] reports, like the web's `onopen` / `onmessage` / `onclose`. */
interface RoomSocketListener {
    fun onOpen()

    /** A text frame (binary frames are dropped by the socket). */
    fun onMessage(text: String)

    /** The socket closed (by either side, or it failed to connect). Called once per socket. */
    fun onClose()
}

/** Opens room sockets (`new WebSocket(url)`). May throw; the connection then retries later. */
fun interface RoomSocketFactory {
    fun open(url: String, listener: RoomSocketListener): RoomSocket
}

/**
 * A bounded outbox for one socket. The server closes a socket whose outbox overflows (1024 messages,
 * `api.md` "Slow sockets"); the app does the same for its side: when this many frames are waiting to
 * be written, the connection is stuck, and the socket is closed and opened again instead of
 * buffering without end.
 */
class RoomSocketOutbox(val limit: Int = LIMIT) {
    private val queue = ArrayDeque<String>()

    /** Frames waiting to be written. */
    val size: Int get() = queue.size

    /** Adds [text]; `false` (and nothing added) when [limit] frames are already waiting. */
    fun offer(text: String): Boolean {
        if (queue.size >= limit) return false
        queue.addLast(text)
        return true
    }

    /** The oldest waiting frame, or null. */
    fun poll(): String? = queue.removeFirstOrNull()

    fun clear() = queue.clear()

    companion object {
        /** The server's `RoomSocket.OUTBOX_LIMIT`. */
        const val LIMIT = 1024
    }
}
