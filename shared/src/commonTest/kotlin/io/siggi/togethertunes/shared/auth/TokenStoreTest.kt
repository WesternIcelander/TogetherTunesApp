package io.siggi.togethertunes.shared.auth

import io.siggi.togethertunes.shared.servers.readTextFile
import io.siggi.togethertunes.shared.servers.testTempDir
import io.siggi.togethertunes.shared.servers.writeTextFileAtomically
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A stand-in cipher: XOR with a key byte, plus a checksum of the associated data so moved entries fail. */
internal class FakeCipher(private val key: Byte = 0x5a) : TokenCipher {
    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
        byteArrayOf(sum(associatedData)) + plaintext.map { (it.toInt() xor key.toInt()).toByte() }

    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray? {
        if (ciphertext.isEmpty() || ciphertext[0] != sum(associatedData)) return null
        return ciphertext.drop(1).map { (it.toInt() xor key.toInt()).toByte() }.toByteArray()
    }

    private fun sum(data: ByteArray): Byte = data.fold(key.toInt()) { acc, b -> acc * 31 + b }.toByte()
}

/** Records calls; [fail] makes every call throw. */
internal class RecordingStore : TokenStore {
    val tokens = HashMap<Pair<String, String>, String>()
    val calls = ArrayList<String>()
    var fail = false
    override val kind = TokenStorageKind.SYSTEM

    private fun call(name: String) {
        calls += name
        if (fail) throw TokenStoreException("store broken")
    }

    override suspend fun get(serverId: String, userId: String): String? {
        call("get $serverId $userId")
        return tokens[serverId to userId]
    }

    override suspend fun put(serverId: String, userId: String, token: String) {
        call("put $serverId $userId")
        tokens[serverId to userId] = token
    }

    override suspend fun delete(serverId: String, userId: String) {
        call("delete $serverId $userId")
        tokens.remove(serverId to userId)
    }

    override suspend fun deleteServer(serverId: String) {
        call("deleteServer $serverId")
        tokens.keys.removeAll { it.first == serverId }
    }
}

class TokenStoreTest {
    private fun tempPath() = testTempDir() + "/tokens-" + Random.nextLong(Long.MAX_VALUE) + "/sub/" + EncryptedFileTokenStore.FILE_NAME

    @Test
    fun encryptedFileContract() = runTest {
        checkTokenStoreContract(EncryptedFileTokenStore(tempPath(), FakeCipher(), TokenStorageKind.ENCRYPTED_FILE))
    }

    @Test
    fun cachingContract() = runTest {
        checkTokenStoreContract(CachingTokenStore(EncryptedFileTokenStore(tempPath(), FakeCipher(), TokenStorageKind.SYSTEM)))
    }

    @Test
    fun encryptedFileKeepsTokensEncryptedAcrossRuns() = runTest {
        val path = tempPath()
        val store = EncryptedFileTokenStore(path, FakeCipher(), TokenStorageKind.ENCRYPTED_FILE)
        store.put("s1", "alice", "secret-token-value")
        store.put("s2", "bob", "other-token-value")
        val text = readTextFile(path)!!
        assertFalse("secret-token-value" in text, "the file has no plaintext token")

        val again = EncryptedFileTokenStore(path, FakeCipher(), TokenStorageKind.ENCRYPTED_FILE)
        assertEquals("secret-token-value", again.get("s1", "alice"))
        assertEquals(
            setOf(Triple("s1", "alice", "secret-token-value"), Triple("s2", "bob", "other-token-value")),
            again.entries().toSet(),
        )
        // A different key (e.g. the Keystore key is gone): no token rather than a failure.
        assertNull(EncryptedFileTokenStore(path, FakeCipher(0x11), TokenStorageKind.ENCRYPTED_FILE).get("s1", "alice"))
    }

    @Test
    fun movedEntryDoesNotDecrypt() = runTest {
        val path = tempPath()
        EncryptedFileTokenStore(path, FakeCipher(), TokenStorageKind.SYSTEM).put("s1", "alice", "alice-token")
        writeTextFileAtomically(path, readTextFile(path)!!.replace("\"alice\"", "\"mallory\""))
        assertNull(EncryptedFileTokenStore(path, FakeCipher(), TokenStorageKind.SYSTEM).get("s1", "mallory"))
    }

    @Test
    fun damagedFileStartsEmpty() = runTest {
        val path = tempPath()
        writeTextFileAtomically(path, "{not json")
        val store = EncryptedFileTokenStore(path, FakeCipher(), TokenStorageKind.SYSTEM)
        assertNull(store.get("s1", "alice"))
        store.put("s1", "alice", "t")
        assertEquals("t", EncryptedFileTokenStore(path, FakeCipher(), TokenStorageKind.SYSTEM).get("s1", "alice"))
    }

    @Test
    fun cacheAsksTheStoreOnce() = runTest {
        val inner = RecordingStore()
        val store = CachingTokenStore(inner)
        assertNull(store.get("s", "u"))
        assertNull(store.get("s", "u"))
        store.put("s", "u", "t1")
        assertEquals("t1", store.get("s", "u"))
        assertEquals(listOf("get s u", "put s u"), inner.calls)

        store.put("s", "v", "t2")
        store.deleteServer("s")
        assertNull(store.get("s", "u"))
        assertNull(store.get("s", "v"))
        assertEquals(listOf("get s u", "put s u", "put s v", "deleteServer s", "get s u", "get s v"), inner.calls)
    }

    @Test
    fun cacheForgetsAfterAFailedChange() = runTest {
        val inner = RecordingStore()
        val store = CachingTokenStore(inner)
        store.put("s", "u", "old")
        inner.fail = true
        assertFailsWith<TokenStoreException> { store.put("s", "u", "new") }
        assertFailsWith<TokenStoreException> { store.get("s", "u") } // asks the store again instead of guessing
        inner.fail = false
        assertEquals("old", store.get("s", "u"))
        inner.fail = true
        assertFailsWith<TokenStoreException> { store.delete("s", "u") }
        inner.fail = false
        assertEquals("old", store.get("s", "u"))
    }

    @Test
    fun bearerTokenSourceReadsTheStore() = runTest {
        val store = RecordingStore()
        val source = store.bearerTokenSource("s", "u")
        assertNull(source.bearerToken())
        store.put("s", "u", "fresh")
        assertEquals("fresh", source.bearerToken())
        assertTrue(store.calls.all { it.endsWith("s u") })
    }
}
