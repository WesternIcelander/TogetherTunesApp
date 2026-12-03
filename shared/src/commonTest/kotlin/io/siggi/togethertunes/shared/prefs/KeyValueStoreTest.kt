package io.siggi.togethertunes.shared.prefs

import io.siggi.togethertunes.shared.offline.platformMediaFileSystem
import io.siggi.togethertunes.shared.servers.testTempDir
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Removing an account's part of the prefs ([KeyValueStore.removeAll]) in memory, through a prefix, and in files. */
class KeyValueStoreTest {
    private fun fill(store: KeyValueStore) {
        store.set("togethertunes.volume", "0.5")
        store.set("account.s1.u1.alone.state", "{}")
        store.set("account.s1.u1.alone.away", "{}")
        store.set("account.s1.u1.appearance", "{}")
        store.set("account.s1.u1.tt.upload.abc", "{}")
        store.set("account.s1.u2.alone.state", "bob")
        store.set("account.s2.u1.alone.state", "other server")
        store.set("account.old.u9.appearance", "left behind")
    }

    private fun check(store: KeyValueStore) {
        fill(store)
        store.removeAll("account.s1.u1.")
        assertNull(store.get("account.s1.u1.alone.state"))
        assertNull(store.get("account.s1.u1.alone.away"))
        assertNull(store.get("account.s1.u1.appearance"))
        assertNull(store.get("account.s1.u1.tt.upload.abc"))
        assertEquals("bob", store.get("account.s1.u2.alone.state"))
        assertEquals("other server", store.get("account.s2.u1.alone.state"))
        assertEquals("0.5", store.get("togethertunes.volume"))

        // Every account but those still in the list.
        store.removeAll("account.", except = listOf("account.s1.u2.", "account.s2.u1."))
        assertNull(store.get("account.old.u9.appearance"))
        assertEquals("bob", store.get("account.s1.u2.alone.state"))
        assertEquals("other server", store.get("account.s2.u1.alone.state"))
        assertEquals("0.5", store.get("togethertunes.volume"))

        // Through an account's prefixed view.
        PrefixedKeyValueStore(store, "account.s1.u2.").removeAll("")
        assertNull(store.get("account.s1.u2.alone.state"))
        assertEquals("other server", store.get("account.s2.u1.alone.state"))
    }

    @Test
    fun memoryStoreRemovesAnAccountsKeys() {
        val store = MemoryKeyValueStore()
        check(store)
        assertEquals(setOf("togethertunes.volume", "account.s2.u1.alone.state"), store.keys)
    }

    @Test
    fun fileStoreDeletesAnAccountsFiles() {
        val dir = testTempDir() + "/kv-" + Random.nextLong(Long.MAX_VALUE)
        val files = platformMediaFileSystem()
        try {
            val store = FileKeyValueStore(dir)
            check(store)
            assertEquals(listOf("account.s2.u1.alone.state.kv", "togethertunes.volume.kv"), files.list(dir).sorted())
            // A removed key leaves no file behind.
            store.set("togethertunes.volume", null)
            assertNull(store.get("togethertunes.volume"))
            assertEquals(listOf("account.s2.u1.alone.state.kv"), files.list(dir))
            // A missing folder: nothing to remove.
            FileKeyValueStore("$dir/missing").removeAll("account.")
        } finally {
            files.deleteRecursively(dir)
        }
    }
}
