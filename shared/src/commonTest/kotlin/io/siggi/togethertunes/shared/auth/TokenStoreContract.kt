package io.siggi.togethertunes.shared.auth

import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * What every [TokenStore] must do; each platform's test calls it with its implementation. Uses random server
 * ids and deletes what it stored, so it can run against the user's real keychain / credential store.
 */
internal suspend fun checkTokenStoreContract(store: TokenStore) {
    val server = "test-" + Random.nextLong(Long.MAX_VALUE).toString(16)
    val other = "test-" + Random.nextLong(Long.MAX_VALUE).toString(16)
    try {
        assertNull(store.get(server, "u1"), "nothing stored yet")
        store.delete(server, "u1") // deleting nothing is fine
        store.deleteServer(server)

        store.put(server, "u1", "token-one")
        assertEquals("token-one", store.get(server, "u1"))
        store.put(server, "u1", "token-one-again")
        assertEquals("token-one-again", store.get(server, "u1"), "put replaces")

        val long = "Ü♫-" + "x".repeat(MAX_TOKEN_BYTES - 6)
        assertEquals(MAX_TOKEN_BYTES, long.encodeToByteArray().size)
        store.put(server, "u2 ünïcode@id", long)
        store.put(other, "u1", "token-other")
        assertEquals(long, store.get(server, "u2 ünïcode@id"))
        assertEquals("token-other", store.get(other, "u1"))
        assertEquals("token-one-again", store.get(server, "u1"))

        store.delete(server, "u1")
        assertNull(store.get(server, "u1"))
        assertEquals(long, store.get(server, "u2 ünïcode@id"), "delete removes only that account")

        store.put(server, "u3", "token-three")
        store.deleteServer(server)
        assertNull(store.get(server, "u2 ünïcode@id"))
        assertNull(store.get(server, "u3"))
        assertEquals("token-other", store.get(other, "u1"), "deleteServer leaves other servers alone")

        assertFailsWith<IllegalArgumentException> { store.put(server, "u1", "") }
        assertFailsWith<IllegalArgumentException> { store.put(server, "u1", "x".repeat(MAX_TOKEN_BYTES + 1)) }
        assertFailsWith<IllegalArgumentException> { store.put("", "u1", "t") }
        assertFailsWith<IllegalArgumentException> { store.put("a/b", "u1", "t") }
        assertFailsWith<IllegalArgumentException> { store.get(server, "") }
    } finally {
        store.deleteServer(server)
        store.deleteServer(other)
    }
    assertNull(store.get(other, "u1"))
}
