@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package io.siggi.togethertunes.shared.presence

import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import platform.posix.AF_UNIX
import platform.posix.SHUT_RDWR
import platform.posix.SOCK_STREAM
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getpid
import platform.posix.listen
import platform.posix.mkdtemp
import platform.posix.recv
import platform.posix.rmdir
import platform.posix.send
import platform.posix.shutdown
import platform.osx.sockaddr_un
import platform.posix.socket
import platform.posix.unlink
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The macOS transport against a local fake Discord on a Unix socket in a folder of its own. */
class DiscordIpcTransportMacTest {
    @Test
    fun theSocketPathsAreInTmpdirWithTmpAsFallback() {
        val t = DiscordIpcTransport(mapOf("TMPDIR" to "/var/folders/xy/T/")::get)
        assertEquals(listOf("/var/folders/xy/T/discord-ipc-3", "/tmp/discord-ipc-3"), t.socketPaths(3))
    }

    @Test
    fun nothingListeningIsNoConnection() = runBlocking {
        val dir = tempDir()
        try {
            assertNull(DiscordIpcTransport(mapOf("TMPDIR" to dir)::get).open(7)?.also { it.close() })
        } finally {
            rmdir(dir)
        }
    }

    @Test
    fun aStatusReachesAFakeDiscordAndIsClearedWhenSwitchedOff() = runBlocking {
        val dir = tempDir()
        // Slot 1 (slot 0 doesn't exist).
        val server = FakeDiscord("$dir/discord-ipc-1")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on"))
        val controller = PresenceController(
            "1576739349901606933", MacDiscordStatus.transportIn(dir), store, scope, pid = DiscordIpcTransport.pid(), minIntervalMs = 0,
        )
        try {
            controller.show(PresenceActivity(PresenceRules.LISTENING, "Song", "Band", startMs = 1_000, endMs = 201_000))
            controller.start()
            withTimeout(10_000) { controller.connected.first { it } }
            withTimeout(10_000) { while (server.received.count { it.op == DiscordIpc.OP_FRAME } < 1) delay(10) }
            controller.setEnabled(false)
            withTimeout(10_000) { while (server.received.count { it.op == DiscordIpc.OP_FRAME } < 2) delay(10) }
            val received = server.received.toList()
            assertEquals(DiscordIpc.OP_HANDSHAKE, received[0].op)
            assertEquals("1576739349901606933", DiscordIpc.field(DiscordIpc.payload(received[0]), "client_id"))
            val sets = received.filter { it.op == DiscordIpc.OP_FRAME }.map { DiscordIpc.payload(it)!! }
            assertEquals(listOf("SET_ACTIVITY", "SET_ACTIVITY"), sets.map { DiscordIpc.field(it, "cmd") })
            val args = sets[0]["args"] as JsonObject
            assertEquals(getpid().toString(), DiscordIpc.field(args, "pid"))
            assertEquals("Song", DiscordIpc.field(args["activity"] as JsonObject, "details"))
            assertEquals(JsonNull, (sets[1]["args"] as JsonObject)["activity"])
        } finally {
            controller.close()
            scope.cancel()
            server.close()
            rmdir(dir)
        }
    }

    @Test
    fun aClosedPeerIsNotAliveAndAPeekedByteIsKept() = runBlocking {
        val dir = tempDir()
        val server = FakeDiscord("$dir/discord-ipc-0", serve = false)
        try {
            val conn = assertNotNull(DiscordIpcTransport(mapOf("TMPDIR" to dir)::get).open(0))
            val peer = withTimeout(5_000) { while (server.peer < 0) delay(10); server.peer }
            assertTrue(conn.alive())
            byteArrayOf(7, 8).usePinned { send(peer, it.addressOf(0), 2.convert(), 0) }
            delay(50)
            assertTrue(conn.alive())
            assertEquals(listOf<Byte>(7, 8), conn.readFully(2).toList())
            shutdown(peer, SHUT_RDWR)
            close(peer)
            delay(50)
            assertEquals(false, conn.alive())
            conn.close()
            // Closing twice is harmless.
            conn.close()
        } finally {
            server.close()
            rmdir(dir)
        }
    }

    /** A short temp folder (Unix socket paths are limited to 104 bytes; macOS's TMPDIR is long). */
    private fun tempDir(): String {
        val template = "/tmp/ttdXXXXXX".encodeToByteArray() + 0
        return template.usePinned { mkdtemp(it.addressOf(0))!!.toKString() }
    }

    /** A fake Discord on [path]: READY for the handshake, a reply with the nonce for every command. */
    private class FakeDiscord(private val path: String, serve: Boolean = true) {
        private val frames = AtomicReference(listOf<IpcFrame>())
        val received: List<IpcFrame> get() = frames.load()
        private val fd = socket(AF_UNIX, SOCK_STREAM, 0)
        private val peerFd = AtomicInt(-1)
        val peer: Int get() = peerFd.load()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        init {
            memScoped {
                val addr = alloc<sockaddr_un>()
                val bytes = path.encodeToByteArray()
                addr.sun_len = sizeOf<sockaddr_un>().convert()
                addr.sun_family = AF_UNIX.convert()
                for (i in bytes.indices) addr.sun_path[i] = bytes[i]
                addr.sun_path[bytes.size] = 0
                check(bind(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()) == 0) { "bind" }
            }
            check(listen(fd, 1) == 0) { "listen" }
            scope.launch {
                val p = accept(fd, null, null)
                if (p < 0) return@launch
                peerFd.store(p)
                if (serve) {
                    try {
                        serve(p)
                    } catch (_: Exception) {
                    }
                }
            }
        }

        private fun readFully(p: Int, n: Int): ByteArray {
            val out = ByteArray(n)
            var at = 0
            if (n == 0) return out
            out.usePinned { pinned ->
                while (at < n) {
                    val r = recv(p, pinned.addressOf(at), (n - at).convert(), 0)
                    if (r <= 0) throw IllegalStateException("closed")
                    at += r.toInt()
                }
            }
            return out
        }

        private fun send(p: Int, frame: IpcFrame) {
            val b = DiscordIpc.encode(frame)
            b.usePinned { send(p, it.addressOf(0), b.size.convert(), 0) }
        }

        private fun serve(p: Int) {
            while (true) {
                val (op, len) = DiscordIpc.header(readFully(p, 8))
                val frame = IpcFrame(op, readFully(p, len).decodeToString())
                frames.store(frames.load() + frame)
                when (op) {
                    DiscordIpc.OP_HANDSHAKE -> send(p, IpcFrame(DiscordIpc.OP_FRAME, """{"cmd":"DISPATCH","evt":"READY"}"""))
                    DiscordIpc.OP_FRAME -> {
                        val nonce = DiscordIpc.field(DiscordIpc.payload(frame), "nonce")
                        send(p, IpcFrame(DiscordIpc.OP_FRAME, """{"cmd":"SET_ACTIVITY","nonce":"$nonce"}"""))
                    }
                }
            }
        }

        fun close() {
            if (peer >= 0) {
                shutdown(peer, SHUT_RDWR)
                close(peer)
            }
            shutdown(fd, SHUT_RDWR)
            close(fd)
            scope.cancel()
            unlink(path)
        }
    }
}
