package io.siggi.togethertunes.shared.servers

import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import io.siggi.togethertunes.shared.api.model.ServerInfo
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerListTest {
    class MemoryStorage(var text: String? = null, var failWrites: Boolean = false) : ServerListStorage {
        override suspend fun read(): String? = text
        override suspend fun write(text: String) {
            if (failWrites) throw ServerListStorageException("disk full")
            this.text = text
        }
    }

    private fun checked(base: String, version: String = "1.0") = CheckedServer(
        base,
        ServerInfo("TogetherTunes", version, 1, base, "$base/img/logo128.png", AppLoginInfo(authorize = "$base/authorize", tokenIdleSeconds = 2592000)),
        null,
    )

    @Test
    fun addSeveralServers() = runTest {
        val storage = MemoryStorage()
        val list = ServerList(storage).apply { load() }
        assertTrue(list.state.value.servers.isEmpty())
        assertNull(list.state.value.activeServer)

        val a = list.add(checked("https://a.example"))
        assertEquals("a.example", a.name)
        assertEquals("https://a.example/img/logo128.png", a.iconUrl)
        assertEquals(a.id, list.state.value.activeServerId)
        val b = list.add(checked("http://b.example:8080/tt"), name = "  Home  ")
        assertEquals("Home", b.name)
        assertNotEquals(a.id, b.id)
        assertEquals(listOf(a.id, b.id), list.state.value.servers.map { it.id })
        assertEquals(b.id, list.state.value.activeServerId)

        // Persisted: a new list reads the same state back.
        val again = ServerList(storage).apply { load() }
        assertEquals(list.state.value, again.state.value)
    }

    @Test
    fun addingTheSameServerRefreshesIt() = runTest {
        val list = ServerList(MemoryStorage()).apply { load() }
        val a = list.add(checked("https://a.example"), name = "Mine")
        list.add(checked("https://b.example"))
        val again = list.add(checked("https://a.example", version = "1.1"))
        assertEquals(a.id, again.id)
        assertEquals("Mine", again.name, "an unnamed re-add keeps the name")
        assertEquals("1.1", again.version)
        assertEquals(2, list.state.value.servers.size)
        assertEquals(a.id, list.state.value.activeServerId)
    }

    @Test
    fun renameAndRemove() = runTest {
        val list = ServerList(MemoryStorage()).apply { load() }
        val a = list.add(checked("https://a.example"))
        val b = list.add(checked("https://b.example"))
        list.rename(a.id, "Party")
        assertEquals("Party", list.state.value.server(a.id)?.name)
        list.rename(a.id, " ")
        assertEquals("a.example", list.state.value.server(a.id)?.name)

        list.setActiveServer(a.id)
        list.remove(b.id)
        assertEquals(a.id, list.state.value.activeServerId, "removing another server keeps the active one")
        list.add(checked("https://c.example"))
        list.setActiveServer(a.id)
        list.remove(a.id)
        assertEquals("https://c.example", list.state.value.activeServer?.baseUrl, "the first remaining one is used")
        list.remove(list.state.value.activeServerId!!)
        assertNull(list.state.value.activeServerId)
        assertFailsWith<IllegalArgumentException> { list.setActiveServer("nope") }
    }

    @Test
    fun accounts() = runTest {
        val list = ServerList(MemoryStorage()).apply { load() }
        val s = list.add(checked("https://a.example"))
        list.putAccount(s.id, SavedAccount("u1", "alice", "Alice"))
        assertEquals("alice", list.state.value.activeServer?.activeAccount?.username)
        list.putAccount(s.id, SavedAccount("u2", "bob", "Bob"), makeActive = false)
        assertEquals("u1", list.state.value.activeServer?.activeAccountId)
        list.putAccount(s.id, SavedAccount("u1", "alice", "Alice B."))
        assertEquals(listOf("Alice B.", "Bob"), list.state.value.activeServer?.accounts?.map { it.displayName })
        list.setActiveAccount(s.id, "u2")
        assertEquals("bob", list.state.value.activeServer?.activeAccount?.username)
        assertFailsWith<IllegalArgumentException> { list.setActiveAccount(s.id, "u9") }
        list.removeAccount(s.id, "u2")
        assertNull(list.state.value.activeServer?.activeAccount)
        assertEquals(listOf("u1"), list.state.value.activeServer?.accounts?.map { it.userId })
        // Re-adding the server (checked again) keeps its accounts.
        list.add(checked("https://a.example"))
        assertEquals(listOf("u1"), list.state.value.activeServer?.accounts?.map { it.userId })
    }

    @Test
    fun unreadableListStartsEmpty() = runTest {
        for (text in listOf("not json", "[]", """{"servers":"x"}""")) {
            val list = ServerList(MemoryStorage(text)).apply { load() }
            assertTrue(list.state.value.servers.isEmpty(), text)
        }
    }

    @Test
    fun activeServerThatIsGoneFallsBackToTheFirst() = runTest {
        val storage = MemoryStorage()
        val list = ServerList(storage).apply { load() }
        val a = list.add(checked("https://a.example"))
        storage.text = storage.text!!.replace("\"activeServerId\":\"${a.id}\"", "\"activeServerId\":\"gone\"")
        val again = ServerList(storage).apply { load() }
        assertEquals(a.id, again.state.value.activeServerId)
    }

    @Test
    fun failedWriteChangesNothing() = runTest {
        val storage = MemoryStorage()
        val list = ServerList(storage).apply { load() }
        list.add(checked("https://a.example"))
        storage.failWrites = true
        val before = list.state.value
        assertFailsWith<ServerListStorageException> { list.add(checked("https://b.example")) }
        assertEquals(before, list.state.value)
    }

    @Test
    fun fileStorage() = runTest {
        val path = testTempDir() + "/servers-" + kotlin.random.Random.nextLong(Long.MAX_VALUE) + "/sub/" + ServerList.FILE_NAME
        val storage = FileServerListStorage(path)
        assertNull(storage.read())
        val list = ServerList(storage).apply { load() }
        list.add(checked("https://a.example"))
        list.add(checked("https://b.example"), name = "Ünïcode ♫")
        val again = ServerList(FileServerListStorage(path)).apply { load() }
        assertEquals(list.state.value, again.state.value)
        assertEquals("Ünïcode ♫", again.state.value.activeServer?.name)
    }
}

/** A folder for test files (the platform's temporary folder). */
internal expect fun testTempDir(): String

class ServerListTokensTest {
    private fun checked(base: String) = CheckedServer(base, ServerInfo("TogetherTunes", "1.0", 1, base, null, AppLoginInfo()), null)

    @Test
    fun removingDeletesTokens() = kotlinx.coroutines.test.runTest {
        val tokens = io.siggi.togethertunes.shared.auth.RecordingStore()
        val list = ServerList(ServerListTest.MemoryStorage(), tokens).apply { load() }
        val a = list.add(checked("https://a.example"))
        val b = list.add(checked("https://b.example"))
        tokens.put(a.id, "alice", "ta")
        tokens.put(a.id, "bob", "tb")
        tokens.put(b.id, "alice", "tc")
        list.putAccount(a.id, SavedAccount("alice"))
        list.putAccount(a.id, SavedAccount("bob"))

        list.removeAccount(a.id, "bob")
        assertNull(tokens.tokens[a.id to "bob"])
        assertEquals("ta", tokens.tokens[a.id to "alice"])

        list.remove(a.id)
        assertEquals(mapOf((b.id to "alice") to "tc"), tokens.tokens.toMap())
    }

    @Test
    fun failedTokenDeletionChangesNothing() = kotlinx.coroutines.test.runTest {
        val tokens = io.siggi.togethertunes.shared.auth.RecordingStore()
        val list = ServerList(ServerListTest.MemoryStorage(), tokens).apply { load() }
        val a = list.add(checked("https://a.example"))
        list.putAccount(a.id, SavedAccount("alice"))
        tokens.fail = true
        val before = list.state.value
        assertFailsWith<io.siggi.togethertunes.shared.auth.TokenStoreException> { list.removeAccount(a.id, "alice") }
        assertFailsWith<io.siggi.togethertunes.shared.auth.TokenStoreException> { list.remove(a.id) }
        assertEquals(before, list.state.value)
    }
}
