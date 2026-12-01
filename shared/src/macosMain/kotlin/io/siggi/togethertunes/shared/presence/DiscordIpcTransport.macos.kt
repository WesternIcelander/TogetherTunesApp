@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package io.siggi.togethertunes.shared.presence

import io.siggi.togethertunes.shared.prefs.KeyValueStore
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
import kotlinx.cinterop.value
import kotlinx.cinterop.IntVar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext
import platform.posix.AF_UNIX
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.EWOULDBLOCK
import platform.posix.MSG_DONTWAIT
import platform.posix.MSG_PEEK
import platform.posix.SHUT_RDWR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_NOSIGPIPE
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.getenv
import platform.posix.getpid
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.shutdown
import platform.osx.sockaddr_un
import platform.posix.socket
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Discord's IPC sockets on macOS (the SwiftUI Mac app; PLAN.md A9): `discord-ipc-N` is a Unix socket in the user's
 * `$TMPDIR` (Discord's own; the app isn't sandboxed, so it sees the same folder), with `$TMP`, `$TEMP` and `/tmp` as
 * fallbacks, opened with POSIX sockets. [env] reads the environment (tests point it at their own folder).
 */
class DiscordIpcTransport(private val env: (String) -> String?) : PresenceTransport {
    /** The process's own environment. */
    constructor() : this({ name -> getenv(name)?.toKString() })

    override suspend fun open(slot: Int): PresenceConnection? = withContext(Dispatchers.IO) {
        socketPaths(slot).firstNotNullOfOrNull { openUnix(it) }
    }

    /** The places `discord-ipc-[slot]` may be, in order. */
    fun socketPaths(slot: Int): List<String> {
        val bases = listOf("TMPDIR", "TMP", "TEMP").mapNotNull { env(it)?.takeIf { v -> v.isNotEmpty() } } + "/tmp" // not-ui
        val name = "discord-ipc-$slot" // not-ui
        return bases.map { base -> base.trimEnd('/') + "/" + name }.distinct()
    }

    private fun openUnix(path: String): PresenceConnection? {
        val bytes = path.encodeToByteArray()
        // sun_path holds 104 bytes including the terminating zero.
        if (bytes.size >= SUN_PATH_SIZE) return null
        val fd = socket(AF_UNIX, SOCK_STREAM, 0)
        if (fd < 0) return null
        val ok = memScoped {
            // A write to a socket Discord closed fails with EPIPE instead of killing the app with SIGPIPE.
            val one = alloc<IntVar>().apply { value = 1 }
            setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, one.ptr, sizeOf<IntVar>().convert())
            val addr = alloc<sockaddr_un>()
            addr.sun_len = sizeOf<sockaddr_un>().convert()
            addr.sun_family = AF_UNIX.convert()
            for (i in bytes.indices) addr.sun_path[i] = bytes[i]
            addr.sun_path[bytes.size] = 0
            connect(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_un>().convert()) == 0
        }
        if (!ok) {
            close(fd)
            return null
        }
        return PosixConnection(fd)
    }

    /**
     * A connected Unix socket. Reads and writes block on [Dispatchers.IO]; [alive] peeks without blocking (the byte
     * stays in the socket for the next read); [close] (from any thread) shuts the socket down first, which wakes a
     * read that is waiting.
     */
    internal class PosixConnection(private val fd: Int) : PresenceConnection {
        private val closed = AtomicBoolean(false)

        override suspend fun write(bytes: ByteArray) = withContext(Dispatchers.IO) {
            var at = 0
            bytes.usePinned { pinned ->
                while (at < bytes.size) {
                    val n = send(fd, pinned.addressOf(at), (bytes.size - at).convert(), 0)
                    if (n < 0) {
                        if (errno == EINTR) continue
                        throw DiscordIpcClosed("send failed (errno $errno)") // not-ui
                    }
                    at += n.toInt()
                }
            }
        }

        override suspend fun readFully(n: Int): ByteArray = withContext(Dispatchers.IO) {
            val out = ByteArray(n)
            var at = 0
            out.usePinned { pinned ->
                while (at < n) {
                    val r = recv(fd, pinned.addressOf(at), (n - at).convert(), 0)
                    when {
                        r > 0 -> at += r.toInt()
                        r == 0L -> throw DiscordIpcClosed("Discord closed the connection") // not-ui
                        errno == EINTR -> continue
                        else -> throw DiscordIpcClosed("recv failed (errno $errno)") // not-ui
                    }
                }
            }
            out
        }

        override suspend fun alive(): Boolean = withContext(Dispatchers.IO) {
            if (closed.load()) return@withContext false
            val one = ByteArray(1)
            val r = one.usePinned { recv(fd, it.addressOf(0), 1.convert(), MSG_PEEK or MSG_DONTWAIT) }
            when {
                r > 0 -> true
                r == 0L -> false
                else -> errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            shutdown(fd, SHUT_RDWR)
            close(fd)
        }
    }

    companion object {
        private const val SUN_PATH_SIZE = 104

        /** This process's ID. */
        fun pid(): Long = getpid().toLong()
    }
}

/**
 * The Discord status for the SwiftUI Mac app (PLAN.md A9): the shared [PresenceController] on [DiscordIpcTransport],
 * on its own main-thread scope, with the per-device setting in [store]. Swift feeds it the frame's
 * [io.siggi.togethertunes.shared.viewmodel.FrameViewModel.presence] and shows its question and setting.
 */
object MacDiscordStatus {
    /** The Discord application ID this build uses (gradle.properties' `discord.applicationId`; empty: none). */
    val applicationId: String get() = DiscordConfig.APPLICATION_ID

    /** The controller, started; null when this build has no application ID. */
    fun start(store: KeyValueStore): PresenceController? = start(store, applicationId, DiscordIpcTransport())

    /** As [start], with an application ID and transport of the caller's (tests). */
    fun start(store: KeyValueStore, applicationId: String, transport: PresenceTransport): PresenceController? {
        if (applicationId.isEmpty()) return null
        return PresenceController(
            applicationId = applicationId,
            transport = transport,
            store = store,
            scope = MainScope(),
            pid = DiscordIpcTransport.pid(),
            log = { println(it) },
        ).also { it.start() }
    }

    /** A transport that looks for Discord's sockets in [dir] only (tests: a fake Discord there). */
    fun transportIn(dir: String): PresenceTransport = DiscordIpcTransport { name -> if (name == "TMPDIR") dir else null } // not-ui
}
