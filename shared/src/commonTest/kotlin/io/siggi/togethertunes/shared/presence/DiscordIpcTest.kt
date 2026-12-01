package io.siggi.togethertunes.shared.presence

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DiscordIpcTest {
    @Test
    fun framesAreALittleEndianOpcodeAndLengthThenUtf8Json() {
        val bytes = DiscordIpc.encode(IpcFrame(DiscordIpc.OP_FRAME, """{"a":"é"}"""))
        assertContentEquals(byteArrayOf(1, 0, 0, 0, 10, 0, 0, 0), bytes.copyOf(8))
        assertEquals("""{"a":"é"}""", bytes.copyOfRange(8, bytes.size).decodeToString())
        assertEquals(1 to 10, DiscordIpc.header(bytes))
        // Large values: every byte in order.
        val big = DiscordIpc.encode(IpcFrame(0x01020304, "x".repeat(0x0105)))
        assertContentEquals(byteArrayOf(4, 3, 2, 1, 5, 1, 0, 0), big.copyOf(8))
    }

    @Test
    fun aFrameIsReadBackInPieces() = runTest {
        val conn = BytesConnection(DiscordIpc.encode(IpcFrame(DiscordIpc.OP_PING, "{}")) + DiscordIpc.encode(IpcFrame(DiscordIpc.OP_CLOSE, """{"code":4000}""")))
        val a = DiscordIpc.read(conn)
        assertEquals(DiscordIpc.OP_PING, a.op)
        assertEquals("{}", a.json)
        val b = DiscordIpc.read(conn)
        assertEquals(DiscordIpc.OP_CLOSE, b.op)
        assertEquals("4000", DiscordIpc.field(DiscordIpc.payload(b), "code"))
    }

    @Test
    fun anAbsurdLengthDropsTheConnection() = runTest {
        val bad = byteArrayOf(1, 0, 0, 0, -1, -1, -1, 127)
        assertFailsWith<DiscordIpcClosed> { DiscordIpc.read(BytesConnection(bad)) }
    }

    @Test
    fun theHandshakeAndSetActivity() {
        val h = DiscordIpc.handshake("1576739349901606933")
        assertEquals(DiscordIpc.OP_HANDSHAKE, h.op)
        assertEquals("""{"v":1,"client_id":"1576739349901606933"}""", h.json)
        val set = DiscordIpc.payload(DiscordIpc.setActivity(42, JsonObject(emptyMap()), "7"))!!
        assertEquals("SET_ACTIVITY", DiscordIpc.field(set, "cmd"))
        assertEquals("7", DiscordIpc.field(set, "nonce"))
        val args = set["args"]!!.jsonObject
        assertEquals(42, args["pid"]!!.jsonPrimitive.int)
        assertEquals(JsonObject(emptyMap()), args["activity"])
        // Cleared: an explicit null.
        val clear = DiscordIpc.payload(DiscordIpc.setActivity(42, null, "8"))!!
        assertEquals(JsonNull, clear["args"]!!.jsonObject["activity"])
    }

    /** Reads from fixed bytes, a few at a time. */
    private class BytesConnection(private val data: ByteArray) : PresenceConnection {
        private var at = 0

        override suspend fun write(bytes: ByteArray) = Unit

        override suspend fun readFully(n: Int): ByteArray {
            if (at + n > data.size) throw IllegalStateException("end of stream")
            return data.copyOfRange(at, at + n).also { at += n }
        }

        override suspend fun alive(): Boolean = at < data.size

        override fun close() = Unit
    }
}
