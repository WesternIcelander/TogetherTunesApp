package io.siggi.togethertunes.shared.presence

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.Locale

/**
 * Discord's IPC sockets on the JVM (Windows and Linux; PLAN.md A9): `discord-ipc-N` as a Unix socket through
 * [SocketChannel] (in `$XDG_RUNTIME_DIR`, `$TMPDIR`, `$TMP`, `$TEMP` or `/tmp`, and their Flatpak and Snap
 * folders), or the named pipe `\\.\pipe\discord-ipc-N` through [RandomAccessFile] on Windows.
 */
class DiscordIpcTransport(
    private val windows: Boolean = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT).startsWith("windows"), // not-ui
    private val env: (String) -> String? = System::getenv,
) : PresenceTransport {
    override suspend fun open(slot: Int): PresenceConnection? = withContext(Dispatchers.IO) {
        if (windows) openPipe(slot) else unixPaths(slot).firstNotNullOfOrNull { openUnix(it) }
    }

    /** The places `discord-ipc-[slot]` may be, in order. */
    fun unixPaths(slot: Int): List<File> {
        val bases = listOf("XDG_RUNTIME_DIR", "TMPDIR", "TMP", "TEMP").mapNotNull { env(it)?.takeIf { v -> v.isNotEmpty() } } + "/tmp" // not-ui
        val name = "discord-ipc-$slot" // not-ui
        return bases.distinct().flatMap { base ->
            listOf("", "app/com.discordapp.Discord", "snap.discord").map { sub -> // not-ui
                if (sub.isEmpty()) File(base, name) else File(File(base, sub), name)
            }
        }.distinct()
    }

    private fun openUnix(path: File): PresenceConnection? {
        if (!path.exists()) return null
        return try {
            val ch = SocketChannel.open(StandardProtocolFamily.UNIX)
            try {
                ch.connect(UnixDomainSocketAddress.of(path.toPath()))
            } catch (e: IOException) {
                ch.close()
                return null
            }
            UnixConnection(ch)
        } catch (e: Exception) {
            null
        }
    }

    private fun openPipe(slot: Int): PresenceConnection? = try {
        PipeConnection(RandomAccessFile("\\\\.\\pipe\\discord-ipc-$slot", "rw")) // not-ui
    } catch (e: Exception) {
        null
    }

    /** A Unix socket; [alive] peeks without blocking and keeps a byte it read for the next [readFully]. */
    internal class UnixConnection(private val ch: SocketChannel) : PresenceConnection {
        private var pending: Byte? = null

        override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
            synchronized(this@UnixConnection) {
                val buf = ByteBuffer.wrap(bytes)
                while (buf.hasRemaining()) ch.write(buf)
            }
        }

        override suspend fun readFully(n: Int): ByteArray = withContext(Dispatchers.IO) {
            val out = ByteArray(n)
            var at = 0
            pending?.let {
                out[0] = it
                pending = null
                at = 1
            }
            val buf = ByteBuffer.wrap(out, at, n - at)
            while (buf.hasRemaining()) {
                if (ch.read(buf) < 0) throw EOFException("Discord closed the connection") // not-ui
            }
            out
        }

        override suspend fun alive(): Boolean = withContext(Dispatchers.IO) {
            if (pending != null) return@withContext true
            try {
                synchronized(ch.blockingLock()) {
                    ch.configureBlocking(false)
                    try {
                        val one = ByteBuffer.allocate(1)
                        when (ch.read(one)) {
                            -1 -> false
                            0 -> true
                            else -> {
                                pending = one.get(0)
                                true
                            }
                        }
                    } finally {
                        ch.configureBlocking(true)
                    }
                }
            } catch (e: IOException) {
                false
            }
        }

        override fun close() {
            try {
                ch.close()
            } catch (_: IOException) {
            }
        }
    }

    /**
     * A Windows named pipe. Reads and writes never overlap (the controller waits for each reply), which a synchronous
     * pipe handle needs; [alive] asks how many bytes are waiting (`PeekNamedPipe`), which fails once Discord quit.
     */
    internal class PipeConnection(private val file: RandomAccessFile) : PresenceConnection {
        private val peek = FileInputStream(file.fd)

        override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
            synchronized(this@PipeConnection) { file.write(bytes) }
        }

        override suspend fun readFully(n: Int): ByteArray = withContext(Dispatchers.IO) {
            val out = ByteArray(n)
            file.readFully(out)
            out
        }

        override suspend fun alive(): Boolean = withContext(Dispatchers.IO) {
            try {
                peek.available()
                true
            } catch (e: IOException) {
                false
            }
        }

        override fun close() {
            try {
                file.close()
            } catch (_: IOException) {
            }
        }
    }

    companion object {
        /** This process's ID. */
        fun pid(): Long = ProcessHandle.current().pid()
    }
}
