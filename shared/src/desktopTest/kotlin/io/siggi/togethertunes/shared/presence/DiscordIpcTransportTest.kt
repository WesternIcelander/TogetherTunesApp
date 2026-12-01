package io.siggi.togethertunes.shared.presence

import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The JVM transport against a local fake Discord on a Unix socket (Linux's way; macOS has them too). */
class DiscordIpcTransportTest {
    @Test
    fun theSocketPathsCoverXdgTmpFlatpakAndSnap() {
        val t = DiscordIpcTransport(windows = false, env = mapOf("XDG_RUNTIME_DIR" to "/run/user/1000", "TMPDIR" to "/tmp")::get)
        assertEquals(
            listOf(
                "/run/user/1000/discord-ipc-2", "/run/user/1000/app/com.discordapp.Discord/discord-ipc-2", "/run/user/1000/snap.discord/discord-ipc-2",
                "/tmp/discord-ipc-2", "/tmp/app/com.discordapp.Discord/discord-ipc-2", "/tmp/snap.discord/discord-ipc-2",
            ),
            t.unixPaths(2).map { it.path },
        )
    }

    @Test
    fun aStatusReachesAFakeDiscordOnAUnixSocketAndIsClearedWhenSwitchedOff() {
        val dir = shortTempDir()
        // Flatpak's folder, slot 1 (slot 0 doesn't exist).
        val flatpak = File(dir, "app/com.discordapp.Discord").apply { mkdirs() }
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(File(flatpak, "discord-ipc-1").toPath()))
        val received = CopyOnWriteArrayList<IpcFrame>()
        val twoActivities = CountDownLatch(2)
        val serverThread = Thread {
            try {
                server.accept().use { ch -> serve(ch, received, twoActivities) }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val store = MemoryKeyValueStore(mapOf(PresenceController.SETTING_KEY to "on"))
        val controller = PresenceController(
            "1576739349901606933", DiscordIpcTransport(windows = false, env = mapOf("XDG_RUNTIME_DIR" to dir.path)::get), store, scope,
            pid = DiscordIpcTransport.pid(), minIntervalMs = 0,
        )
        try {
            controller.show(PresenceActivity(PresenceRules.LISTENING, "Song", "Band", startMs = 1_000, endMs = 201_000))
            controller.start()
            runBlocking { withTimeout(10_000) { controller.connected.first { it } } }
            // Wait for the first status, then switch off: cleared.
            runBlocking { withTimeout(10_000) { while (received.count { it.op == DiscordIpc.OP_FRAME } < 1) kotlinx.coroutines.delay(10) } }
            controller.setEnabled(false)
            assertTrue(twoActivities.await(10, TimeUnit.SECONDS), "the status and its clearing")
            val handshake = DiscordIpc.payload(received[0])!!
            assertEquals(DiscordIpc.OP_HANDSHAKE, received[0].op)
            assertEquals("1576739349901606933", DiscordIpc.field(handshake, "client_id"))
            val sets = received.filter { it.op == DiscordIpc.OP_FRAME }.map { DiscordIpc.payload(it)!! }
            assertEquals(listOf("SET_ACTIVITY", "SET_ACTIVITY"), sets.map { DiscordIpc.field(it, "cmd") })
            val args = sets[0]["args"] as kotlinx.serialization.json.JsonObject
            assertEquals(ProcessHandle.current().pid().toString(), DiscordIpc.field(args, "pid"))
            assertEquals("Song", DiscordIpc.field(args["activity"] as kotlinx.serialization.json.JsonObject, "details"))
            assertEquals(kotlinx.serialization.json.JsonNull, (sets[1]["args"] as kotlinx.serialization.json.JsonObject)["activity"])
        } finally {
            controller.close()
            scope.cancel()
            server.close()
            serverThread.join(2_000)
            dir.deleteRecursively()
        }
    }

    @Test
    fun aClosedPeerIsNotAlive() = runBlocking {
        val dir = shortTempDir()
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(File(dir, "discord-ipc-0").toPath()))
        try {
            val conn = DiscordIpcTransport(windows = false, env = mapOf("TMPDIR" to dir.path)::get).open(0)!!
            val peer = server.accept()
            assertTrue(conn.alive())
            // A byte that arrives is kept for the next read.
            peer.write(ByteBuffer.wrap(byteArrayOf(7, 8)))
            Thread.sleep(50)
            assertTrue(conn.alive())
            assertEquals(listOf<Byte>(7, 8), conn.readFully(2).toList())
            peer.close()
            Thread.sleep(50)
            assertEquals(false, conn.alive())
            conn.close()
        } finally {
            server.close()
            dir.deleteRecursively()
        }
    }

    /** A temp dir with a short path (Unix socket paths are limited to about 100 bytes; macOS's TMPDIR is long). */
    private fun shortTempDir(): File = Files.createTempDirectory(java.nio.file.Path.of("/tmp"), "tt").toFile()

    /** The fake Discord: READY for the handshake, a reply with the nonce for every command. */
    private fun serve(ch: SocketChannel, received: MutableList<IpcFrame>, activities: CountDownLatch) {
        fun readFully(n: Int): ByteArray {
            val buf = ByteBuffer.allocate(n)
            while (buf.hasRemaining()) if (ch.read(buf) < 0) throw java.io.EOFException()
            return buf.array()
        }
        fun send(frame: IpcFrame) {
            val b = ByteBuffer.wrap(DiscordIpc.encode(frame))
            while (b.hasRemaining()) ch.write(b)
        }
        while (true) {
            val (op, len) = DiscordIpc.header(readFully(8))
            val frame = IpcFrame(op, readFully(len).decodeToString())
            received += frame
            when (op) {
                DiscordIpc.OP_HANDSHAKE -> send(IpcFrame(DiscordIpc.OP_FRAME, """{"cmd":"DISPATCH","evt":"READY"}"""))
                DiscordIpc.OP_FRAME -> {
                    val nonce = DiscordIpc.field(DiscordIpc.payload(frame), "nonce")
                    send(IpcFrame(DiscordIpc.OP_FRAME, """{"cmd":"SET_ACTIVITY","nonce":"$nonce"}"""))
                    activities.countDown()
                }
            }
        }
    }
}
