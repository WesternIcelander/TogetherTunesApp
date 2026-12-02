package io.siggi.togethertunes.desktop.instance

import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * One app per user (PLAN.md A11): a `togethertunes:` link opened by the OS starts the app's launcher again, and that
 * second process hands its arguments to the running app and quits, so the link opens in the window that is already
 * there instead of a second app joining the room again.
 *
 * The running app listens on a Unix domain socket in its data folder (Java 16+; Windows 10 1803+ has them too). A start
 * that finds a listener sends it its arguments and gets an acknowledgement; a socket file nobody listens on (the app
 * crashed) is removed and taken over. Where the socket can't be used at all, every start runs on its own (as before).
 *
 * The message is `TTAPP1`, then one argument per line, then the end of the stream; the reply is `OK`.
 */
class SingleInstance private constructor(private val server: ServerSocketChannel?, private val path: Path?) : AutoCloseable {
    @Volatile private var closed = false

    /** Whether this process owns the socket (false: it couldn't be used, so nothing is received). */
    val listening: Boolean get() = server != null

    // Starts received before [listen] (the app is still starting): kept, then handed over in order.
    private val lock = Any()
    private var handler: ((List<String>) -> Unit)? = null
    private val early = mutableListOf<List<String>>()

    /**
     * Passes the arguments of each later start to [onStart] (an empty list: started without arguments, e.g. from the
     * menu, so the window should just come to the front), first those that came while the app was starting. Starts are
     * acknowledged as soon as they arrive (the socket is served from [claim] on), so a later start never waits for this
     * app to finish starting, and never takes the socket over from it.
     */
    fun listen(onStart: (List<String>) -> Unit) {
        val queued = synchronized(lock) {
            handler = onStart
            early.toList().also { early.clear() }
        }
        queued.forEach(onStart)
    }

    private fun received(args: List<String>) {
        val h = synchronized(lock) {
            handler ?: run {
                early += args
                null
            }
        }
        h?.invoke(args)
    }

    private fun serve() {
        val server = server ?: return
        val thread = Thread({
            while (!closed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    if (!closed) System.err.println("Single instance: ${e.message}") // not-ui
                    return@Thread
                }
                // Each start on its own (virtual) thread, so one that never finishes its message blocks no other.
                Thread.ofVirtual().start {
                    try {
                        client.use { ch ->
                            val args = readMessage(ch) ?: return@use
                            ch.write(ByteBuffer.wrap(ACK.toByteArray(StandardCharsets.UTF_8)))
                            received(args)
                        }
                    } catch (e: Exception) {
                        System.err.println("Single instance: ${e.message}") // not-ui
                    }
                }
            }
        }, "single-instance") // not-ui
        thread.isDaemon = true
        thread.start()
    }

    override fun close() {
        closed = true
        runCatching { server?.close() }
        path?.let { runCatching { Files.deleteIfExists(it) } }
    }

    companion object {
        private const val MAGIC = "TTAPP1" // not-ui
        private const val ACK = "OK\n" // not-ui
        private const val MAX_MESSAGE = 64 * 1024
        private const val REPLY_TIMEOUT_MS = 5000L

        /** The socket's file name in the app's data folder. */
        const val SOCKET_NAME = "instance.sock" // not-ui

        /** Socket addresses are limited (104 bytes on macOS, 108 on Linux and Windows), so longer paths aren't used. */
        internal const val MAX_PATH_BYTES = 100

        /**
         * Where the app with data folder [dataDir] listens: `instance.sock` in it, or, when that path is too long for a
         * socket address, a file in [tempDir] named after the data folder (so two data folders never share one).
         */
        fun socketPath(dataDir: Path, tempDir: Path = Path.of(System.getProperty("java.io.tmpdir"))): Path { // not-ui
            val inData = dataDir.toAbsolutePath().resolve(SOCKET_NAME)
            if (inData.toString().toByteArray(StandardCharsets.UTF_8).size <= MAX_PATH_BYTES) return inData
            val digest = java.security.MessageDigest.getInstance("SHA-256") // not-ui
                .digest(dataDir.toAbsolutePath().toString().toByteArray(StandardCharsets.UTF_8))
            val id = digest.take(8).joinToString("") { "%02x".format(it) } // not-ui
            return tempDir.toAbsolutePath().resolve("togethertunes-$id.sock") // not-ui
        }

        /**
         * Becomes the app's one instance (listening on [socket]), or, when another instance is running, hands it [args]
         * and returns null: the caller then quits. When the socket can't be used, returns an instance that doesn't
         * listen, so the app still starts.
         */
        fun claim(socket: Path, args: List<String>): SingleInstance? {
            repeat(3) {
                if (send(socket, args)) return null
                // Nobody answered: a socket file left by a crash is taken over.
                runCatching { Files.deleteIfExists(socket) }
                try {
                    Files.createDirectories(socket.parent)
                    val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
                    try {
                        server.bind(UnixDomainSocketAddress.of(socket))
                    } catch (e: IOException) {
                        server.close()
                        // Another start bound it in between: try handing over again.
                        return@repeat
                    }
                    return SingleInstance(server, socket).also { it.serve() }
                } catch (e: Exception) {
                    // No Unix domain sockets here (or the path is too long): run without.
                    System.err.println("Single instance: not available (${e.message})") // not-ui
                    return SingleInstance(null, null)
                }
            }
            return SingleInstance(null, null)
        }

        /** Hands [args] to the instance listening on [socket]; false when there is none (or it didn't answer). */
        internal fun send(socket: Path, args: List<String>): Boolean {
            if (!Files.exists(socket)) return false
            return try {
                SocketChannel.open(StandardProtocolFamily.UNIX).use { ch ->
                    // A hung app shouldn't hang this start forever; Unix domain channels have no read timeout, so a
                    // watchdog closes the channel, which ends a blocked read.
                    val watchdog = Thread({
                        try {
                            Thread.sleep(REPLY_TIMEOUT_MS)
                            runCatching { ch.close() }
                        } catch (_: InterruptedException) {
                        }
                    }, "single-instance-timeout") // not-ui
                    watchdog.isDaemon = true
                    watchdog.start()
                    try {
                        ch.connect(UnixDomainSocketAddress.of(socket))
                        ch.write(ByteBuffer.wrap(encode(args).toByteArray(StandardCharsets.UTF_8)))
                        ch.shutdownOutput()
                        val reply = ByteBuffer.allocate(ACK.length)
                        while (reply.hasRemaining()) {
                            if (ch.read(reply) < 0) break
                        }
                        reply.flip()
                        StandardCharsets.UTF_8.decode(reply).toString() == ACK
                    } finally {
                        watchdog.interrupt()
                    }
                }
            } catch (e: Exception) {
                false
            }
        }

        /** The message for [args]; line breaks inside an argument (never in a link) are dropped. */
        internal fun encode(args: List<String>): String = buildString {
            append(MAGIC).append('\n')
            for (a in args) append(a.replace("\r", "").replace("\n", "")).append('\n')
        }

        /** The arguments in [text], or null when it isn't a message. */
        internal fun decode(text: String): List<String>? {
            val lines = text.split('\n')
            if (lines.firstOrNull() != MAGIC) return null
            return lines.drop(1).dropLastWhile { it.isEmpty() }
        }

        private fun readMessage(ch: SocketChannel): List<String>? {
            val buf = ByteBuffer.allocate(MAX_MESSAGE)
            while (buf.hasRemaining()) {
                if (ch.read(buf) < 0) break
            }
            buf.flip()
            return decode(StandardCharsets.UTF_8.decode(buf).toString())
        }
    }
}
