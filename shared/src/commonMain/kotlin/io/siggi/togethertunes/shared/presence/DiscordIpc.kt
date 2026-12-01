package io.siggi.togethertunes.shared.presence

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// Discord's local IPC (PLAN.md A9, "Discord status"): the desktop Discord client listens on `discord-ipc-0` … `9`
// (a Unix socket, or a named pipe on Windows). Every message is a frame: a little-endian int32 opcode, a
// little-endian int32 payload length, then that many bytes of UTF-8 JSON. The app sends the handshake
// `{v: 1, client_id}` (Discord answers with a `READY` dispatch, or closes), then `SET_ACTIVITY` commands with a
// nonce, and answers a `PING` with a `PONG` carrying the same payload.

/** One IPC frame. */
class IpcFrame(val op: Int, val json: String) {
    override fun toString(): String = "IpcFrame($op, $json)"
}

/** A frame Discord sent that ends the connection (`CLOSE`, or an error where a reply was expected). */
class DiscordIpcClosed(message: String) : Exception(message)

object DiscordIpc {
    const val OP_HANDSHAKE = 0
    const val OP_FRAME = 1
    const val OP_CLOSE = 2
    const val OP_PING = 3
    const val OP_PONG = 4

    /** The number of sockets Discord may listen on (`discord-ipc-0` … `9`). */
    const val SLOTS = 10

    /** Larger payloads aren't Discord's (it never sends more than a few KB); the connection is dropped. */
    const val MAX_PAYLOAD = 1 shl 20

    private val json = Json { ignoreUnknownKeys = true }

    /** [frame] as bytes: opcode and length (little-endian int32 each), then the UTF-8 payload. */
    fun encode(frame: IpcFrame): ByteArray {
        val payload = frame.json.encodeToByteArray()
        val out = ByteArray(8 + payload.size)
        putIntLe(out, 0, frame.op)
        putIntLe(out, 4, payload.size)
        payload.copyInto(out, 8)
        return out
    }

    /** The opcode and payload length in an 8-byte header. */
    fun header(bytes: ByteArray): Pair<Int, Int> {
        require(bytes.size >= 8) { "short header" } // not-ui
        return getIntLe(bytes, 0) to getIntLe(bytes, 4)
    }

    /** Reads one frame from [connection]. */
    suspend fun read(connection: PresenceConnection): IpcFrame {
        val (op, length) = header(connection.readFully(8))
        if (length < 0 || length > MAX_PAYLOAD) throw DiscordIpcClosed("bad frame length $length") // not-ui
        val payload = if (length == 0) ByteArray(0) else connection.readFully(length)
        return IpcFrame(op, payload.decodeToString())
    }

    suspend fun write(connection: PresenceConnection, frame: IpcFrame) = connection.write(encode(frame))

    /** The handshake for [clientId] (the Discord application's ID). */
    fun handshake(clientId: String): IpcFrame =
        IpcFrame(OP_HANDSHAKE, buildJsonObject { put("v", 1); put("client_id", clientId) }.toString())

    /** `SET_ACTIVITY` for this process ([pid]); [activity] null clears the status. */
    fun setActivity(pid: Long, activity: JsonObject?, nonce: String): IpcFrame = IpcFrame(
        OP_FRAME,
        buildJsonObject {
            put("cmd", "SET_ACTIVITY")
            put("args", buildJsonObject {
                put("pid", pid)
                put("activity", activity ?: JsonNull)
            })
            put("nonce", nonce)
        }.toString(),
    )

    /** The parsed payload of a frame, or null when it isn't a JSON object. */
    fun payload(frame: IpcFrame): JsonObject? = try {
        json.parseToJsonElement(frame.json) as? JsonObject
    } catch (e: Exception) {
        null
    }

    /** A string field of [obj] (null when missing or not a string). */
    fun field(obj: JsonObject?, name: String): String? = obj?.get(name)?.let {
        try {
            it.jsonPrimitive.contentOrNull
        } catch (e: Exception) {
            null
        }
    }

    private fun putIntLe(b: ByteArray, at: Int, v: Int) {
        b[at] = v.toByte()
        b[at + 1] = (v ushr 8).toByte()
        b[at + 2] = (v ushr 16).toByte()
        b[at + 3] = (v ushr 24).toByte()
    }

    private fun getIntLe(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or
            ((b[at + 2].toInt() and 0xff) shl 16) or ((b[at + 3].toInt() and 0xff) shl 24)
}

/**
 * Where Discord's IPC sockets are found (the platforms: Unix sockets on Linux and macOS, named pipes on Windows).
 * [open] gives a raw byte connection to socket [slot] (0 … 9), or null when nothing listens there.
 */
interface PresenceTransport {
    suspend fun open(slot: Int): PresenceConnection?
}

/** A raw byte connection to Discord. Calls are serialized by the caller; [close] may come from any thread. */
interface PresenceConnection {
    suspend fun write(bytes: ByteArray)

    /** Exactly [n] bytes; throws at the end of the stream or on an error. */
    suspend fun readFully(n: Int): ByteArray

    /**
     * Whether the other side is still there, without blocking (a pending byte is kept for the next read). False after
     * Discord quit or restarted.
     */
    suspend fun alive(): Boolean

    fun close()
}
