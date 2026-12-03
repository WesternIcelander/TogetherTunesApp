package io.siggi.togethertunes.shared.auth

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class DesktopTokenStoreTest {
    private val os = System.getProperty("os.name").lowercase()
    private fun tempDir(): File = Files.createTempDirectory("tt-tokens").toFile()

    /**
     * The system store of the OS this runs on (macOS Keychain, Windows Credential Manager, libsecret), filed under
     * a test service name. On macOS it must work; elsewhere a missing Secret Service (headless Linux) skips it.
     */
    private fun systemStoreOrSkip(): SystemTokenStore? {
        val store = DesktopTokenStore.systemStore(TEST_SERVICE)
        try {
            store.probe()
        } catch (e: Throwable) {
            if (os.startsWith("mac")) fail("The macOS Keychain should work here: $e")
            println("System credential store not available, skipped: $e")
            return null
        }
        return store
    }

    @Test
    fun systemStoreContract() = runTest {
        val store = systemStoreOrSkip() ?: return@runTest
        checkTokenStoreContract(store)
        checkTokenStoreContract(CachingTokenStore(store))
    }

    @Test
    fun fallbackContract() = runTest {
        checkTokenStoreContract(DesktopTokenStore.fallback(tempDir()))
    }

    @Test
    fun fallbackFiles() = runTest {
        val dir = tempDir()
        val store = DesktopTokenStore.fallback(dir)
        assertEquals(TokenStorageKind.ENCRYPTED_FILE, store.kind)
        store.put("s1", "alice", "plain-token-text")
        val tokens = File(dir, DesktopTokenStore.FILE_NAME)
        val key = File(dir, DesktopTokenStore.KEY_FILE_NAME)
        assertFalse("plain-token-text" in tokens.readText())
        assertEquals(32, key.length())
        if (!os.startsWith("windows")) {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(key.toPath())))
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(tokens.toPath())))
        }
        assertEquals("plain-token-text", DesktopTokenStore.fallback(dir).get("s1", "alice"))

        // Without the key file the tokens are gone, not an error.
        key.delete()
        assertNull(DesktopTokenStore.fallback(dir).get("s1", "alice"))
    }

    @Test
    fun fallbackMovesIntoTheSystemStore() = runTest {
        val dir = tempDir()
        val system = RecordingStore()
        system.put("s1", "bob", "older-system-token")
        system.put("s2", "carol", "carol-token")
        DesktopTokenStore.fallback(dir).apply {
            put("s1", "alice", "alice-token")
            put("s1", "bob", "newer-file-token")
        }
        DesktopTokenStore.moveFallbackInto(system, dir)
        assertEquals("alice-token", system.tokens["s1" to "alice"])
        // The file was only written while the system store couldn't be used: its token is the newer one.
        assertEquals("newer-file-token", system.tokens["s1" to "bob"], "the fallback's token replaces the system store's")
        assertEquals("carol-token", system.tokens["s2" to "carol"], "accounts only in the system store stay")
        assertFalse(File(dir, DesktopTokenStore.FILE_NAME).exists())
        assertFalse(File(dir, DesktopTokenStore.KEY_FILE_NAME).exists())
    }

    @Test
    fun openPicksTheSystemStoreOrTheFallback() = runTest {
        val dir = tempDir()
        val opened = DesktopTokenStore.open(dir.absolutePath)
        assertTrue(opened.store is CachingTokenStore)
        if (systemStoreOrSkip() != null) {
            assertNull(opened.systemStoreProblem)
            assertEquals(TokenStorageKind.SYSTEM, opened.store.kind)
        } else {
            assertTrue(opened.systemStoreProblem!!.isNotEmpty())
            assertEquals(TokenStorageKind.ENCRYPTED_FILE, opened.store.kind)
            opened.store.put("s1", "alice", "t")
            assertTrue(File(dir, DesktopTokenStore.FILE_NAME).exists())
            assertEquals("t", DesktopTokenStore.open(dir.absolutePath).store.get("s1", "alice"))
        }
    }

    /** A system store in memory whose calls can hang (a Secret Service that never answers). */
    private class FakeSystemStore(private val hangRead: Boolean = false, private val hangWrite: Boolean = false) : SystemTokenStore() {
        val tokens = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, String>()
        private val never = java.util.concurrent.CountDownLatch(1)

        override fun read(serverId: String, userId: String): String? {
            if (hangRead) never.await()
            return tokens[serverId to userId]
        }

        override fun write(serverId: String, userId: String, token: String) {
            if (hangWrite) never.await()
            tokens[serverId to userId] = token
        }

        override fun remove(serverId: String, userId: String) {
            tokens.remove(serverId to userId)
        }

        override fun removeServer(serverId: String) {
            tokens.keys.removeIf { it.first == serverId }
        }
    }

    @Test
    fun openUsesASystemStoreThatAnswers() = runTest {
        val system = FakeSystemStore()
        val opened = DesktopTokenStore.open(tempDir().absolutePath, DesktopTokenStore.ANSWER_TIMEOUT_MS, system = { system })
        assertNull(opened.systemStoreProblem)
        assertEquals(TokenStorageKind.SYSTEM, opened.store.kind)
        opened.store.put("s1", "alice", "t")
        assertEquals("t", system.tokens["s1" to "alice"])
        assertEquals(setOf("s1" to "alice"), system.tokens.keys, "the probe's entries are gone")
    }

    @Test
    fun openMovesTheFallbacksNewerTokenIntoTheSystemStore() = runTest {
        val dir = tempDir()
        // A run without the system store signed in again: the file has the token the server knows now.
        DesktopTokenStore.fallback(dir).put("s1", "alice", "newer-file-token")
        val system = FakeSystemStore().apply { tokens["s1" to "alice"] = "stale-system-token" }
        val opened = DesktopTokenStore.open(dir.absolutePath, DesktopTokenStore.ANSWER_TIMEOUT_MS, system = { system })
        assertEquals(TokenStorageKind.SYSTEM, opened.store.kind, "no notice: the system store is used")
        assertEquals("newer-file-token", opened.store.get("s1", "alice"))
        assertEquals("newer-file-token", system.tokens["s1" to "alice"])
        assertFalse(File(dir, DesktopTokenStore.FILE_NAME).exists())
        assertFalse(File(dir, DesktopTokenStore.KEY_FILE_NAME).exists())
    }

    @Test
    fun openFallsBackQuicklyWhenTheSystemStoreNeverAnswers() = runTest {
        val started = System.nanoTime()
        val opened = DesktopTokenStore.open(tempDir().absolutePath, answerTimeoutMs = 300, system = { FakeSystemStore(hangRead = true) })
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(tookMs < 5_000, "took $tookMs ms")
        assertEquals(TokenStorageKind.ENCRYPTED_FILE, opened.store.kind)
        assertTrue("didn't answer" in opened.systemStoreProblem!!, opened.systemStoreProblem)
    }

    @Test
    fun openFallsBackWhenTheProbeRunsOut() = runTest {
        val opened = DesktopTokenStore.open(
            tempDir().absolutePath, answerTimeoutMs = 2_000, probeTimeoutMs = 300, system = { FakeSystemStore(hangWrite = true) },
        )
        assertEquals(TokenStorageKind.ENCRYPTED_FILE, opened.store.kind)
        assertTrue("test entry" in opened.systemStoreProblem!!, opened.systemStoreProblem)
    }

    @Test
    fun deferredStoreWaitsForTheOpenedOne() = runTest {
        val opening = kotlinx.coroutines.CompletableDeferred<OpenedTokenStore>()
        val store = DeferredTokenStore(opening)
        assertEquals(TokenStorageKind.SYSTEM, store.kind, "no notice before the store is known")
        val read = async { store.get("s1", "alice") }
        testScheduler.advanceUntilIdle()
        assertFalse(read.isCompleted)
        val file = DesktopTokenStore.fallback(tempDir())
        file.put("s1", "alice", "t")
        opening.complete(OpenedTokenStore(CachingTokenStore(file), "no service"))
        assertEquals("t", read.await())
        assertEquals(TokenStorageKind.ENCRYPTED_FILE, store.kind)
        store.put("s1", "bob", "u")
        assertEquals("u", file.get("s1", "bob"))
    }

    private companion object {
        const val TEST_SERVICE = "io.siggi.togethertunes.test-token"
    }
}
