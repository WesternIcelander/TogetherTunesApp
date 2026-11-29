package io.siggi.togethertunes.shared.auth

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
        system.put("s1", "bob", "newer-system-token")
        DesktopTokenStore.fallback(dir).apply {
            put("s1", "alice", "alice-token")
            put("s1", "bob", "older-file-token")
        }
        DesktopTokenStore.moveFallbackInto(system, dir)
        assertEquals("alice-token", system.tokens["s1" to "alice"])
        assertEquals("newer-system-token", system.tokens["s1" to "bob"], "a token already in the system store wins")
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

    private companion object {
        const val TEST_SERVICE = "io.siggi.togethertunes.test-token"
    }
}
