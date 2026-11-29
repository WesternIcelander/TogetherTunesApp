package io.siggi.togethertunes.shared.room

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Fake room sockets like the trace recorder's `FakeSocket` (tools/webtraces/modules/roomclient.mjs):
 * numbered from 1 in the order the connection opens them; a socket only takes `send` while open; a
 * close() the client makes is delivered as the socket's close event by [deliverCloses] (the replay calls
 * it at the end of each op).
 */
class FakeRoomSockets(private val token: (Int) -> String? = { null }) : RoomSocketFactory {
    inner class Socket(val id: Int, val url: String, val listener: RoomSocketListener) : RoomSocket {
        /** 0 connecting, 1 open, 3 closed (the web's readyState). */
        var readyState = 0
        var closeEventDue = false
        override val authToken: String? = token(id)
        override val isOpen: Boolean get() = readyState == 1

        override fun send(text: String): Boolean {
            check(readyState == 1) { "send on a socket that isn't open" }
            sent += id to Json.parseToJsonElement(text).jsonObject
            return true
        }

        override fun close() {
            if (readyState == 3) return
            readyState = 3
            closed += id
            closeEventDue = true
        }

        fun open() {
            readyState = 1
            listener.onOpen()
        }

        fun message(text: String) = listener.onMessage(text)

        fun serverClose() {
            readyState = 3
            listener.onClose()
        }
    }

    val sockets = mutableListOf<Socket>()
    val sent = mutableListOf<Pair<Int, JsonObject>>()
    val opened = mutableListOf<Pair<Int, String>>()
    val closed = mutableListOf<Int>()

    /** Set to make the next [open] throw (the web's `new WebSocket` failing). */
    var failNextOpen = false

    override fun open(url: String, listener: RoomSocketListener): RoomSocket {
        if (failNextOpen) {
            failNextOpen = false
            throw IllegalStateException("no network")
        }
        val s = Socket(sockets.size + 1, url, listener)
        sockets += s
        opened += s.id to url
        return s
    }

    fun socket(id: Int): Socket = sockets.getOrNull(id - 1) ?: throw AssertionError("no socket $id")

    /** Delivers the close events of the sockets the client closed. */
    fun deliverCloses() {
        while (true) {
            val s = sockets.firstOrNull { it.closeEventDue } ?: return
            s.closeEventDue = false
            s.listener.onClose()
        }
    }

    fun clearRecords() {
        sent.clear()
        opened.clear()
        closed.clear()
    }
}
