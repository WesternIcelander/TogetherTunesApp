package io.siggi.togethertunes.desktop.instance

import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteRecursively
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class SingleInstanceTest {
    // Short: Unix domain socket paths are limited to about 100 bytes.
    private val dir: Path = Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")), "tt")
    private val socket: Path = dir.resolve("data").resolve(SingleInstance.SOCKET_NAME)

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun theFirstStartListensAndALaterStartHandsItsLinkOver() {
        val first = assertNotNull(SingleInstance.claim(socket, emptyList()))
        first.use {
            assertTrue(first.listening)
            val received = LinkedBlockingQueue<List<String>>()
            first.listen { received.put(it) }
            assertNull(SingleInstance.claim(socket, listOf("togethertunes://example.com/rooms/abc")), "the second start quits")
            assertEquals(listOf("togethertunes://example.com/rooms/abc"), received.poll(5, TimeUnit.SECONDS))
            // A start from the menu (no arguments) only brings the window up.
            assertNull(SingleInstance.claim(socket, emptyList()))
            assertEquals(emptyList(), received.poll(5, TimeUnit.SECONDS))
        }
        assertFalse(Files.exists(socket), "closing removes the socket")
    }

    @Test
    fun startsWhileTheAppIsStillStartingAreKept() {
        val first = assertNotNull(SingleInstance.claim(socket, emptyList()))
        first.use {
            // Not listening yet: the later starts are still acknowledged (they quit), and their links kept.
            assertNull(SingleInstance.claim(socket, listOf("togethertunes://a/rooms/1")))
            assertNull(SingleInstance.claim(socket, listOf("togethertunes://a/rooms/2")))
            val received = LinkedBlockingQueue<List<String>>()
            first.listen { received.put(it) }
            assertEquals(listOf("togethertunes://a/rooms/1"), received.poll(5, TimeUnit.SECONDS))
            assertEquals(listOf("togethertunes://a/rooms/2"), received.poll(5, TimeUnit.SECONDS))
            assertTrue(Files.exists(socket), "still this app's socket")
        }
    }

    @Test
    fun aSocketLeftByACrashIsTakenOver() {
        Files.createDirectories(socket.parent)
        // A bound socket that was closed without removing its file: nobody listens any more.
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { it.bind(UnixDomainSocketAddress.of(socket)) }
        assertTrue(Files.exists(socket))
        val instance = assertNotNull(SingleInstance.claim(socket, listOf("togethertunes://x/rooms/y")))
        instance.use { assertTrue(it.listening) }
    }

    @Test
    fun anUnusableSocketPathStillLetsTheAppStart() {
        // A path far beyond the socket address limit: the app runs on its own.
        val long = dir.resolve("x".repeat(200)).resolve(SingleInstance.SOCKET_NAME)
        val instance = assertNotNull(SingleInstance.claim(long, emptyList()))
        instance.use {
            assertFalse(it.listening)
            it.listen { error("never called") }
        }
    }

    @Test
    fun aLongDataFolderListensInTheTempFolder() {
        val short = dir.resolve("data")
        assertEquals(short.toAbsolutePath().resolve(SingleInstance.SOCKET_NAME), SingleInstance.socketPath(short, dir))
        val long = dir.resolve("x".repeat(120))
        val path = SingleInstance.socketPath(long, dir)
        assertEquals(dir.toAbsolutePath(), path.parent)
        assertTrue(path.fileName.toString().matches(Regex("togethertunes-[0-9a-f]{16}\\.sock")), path.toString())
        assertEquals(path, SingleInstance.socketPath(long, dir), "the same folder, the same socket")
        assertTrue(path != SingleInstance.socketPath(dir.resolve("y".repeat(120)), dir), "another folder, another socket")
        // And it works in the real temp folder (the default): a later start hands over.
        val real = SingleInstance.socketPath(long)
        val first = assertNotNull(SingleInstance.claim(real, emptyList()))
        first.use {
            assertTrue(it.listening, real.toString())
            assertNull(SingleInstance.claim(SingleInstance.socketPath(long), listOf("x")))
        }
        assertFalse(Files.exists(real))
    }

    @Test
    fun theMessageKeepsEachArgumentOnItsOwnLine() {
        val args = listOf("--flag", "togethertunes://h/rooms/r?x=1", "")
        assertEquals(listOf("--flag", "togethertunes://h/rooms/r?x=1"), SingleInstance.decode(SingleInstance.encode(args)))
        assertEquals(listOf("ab"), SingleInstance.decode(SingleInstance.encode(listOf("a\nb"))), "no line breaks inside one")
        assertNull(SingleInstance.decode("hello\nworld\n"), "not a message")
    }
}
