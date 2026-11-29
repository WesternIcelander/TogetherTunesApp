package io.siggi.togethertunes.shared.servers

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [ServerChecker] and [ServerList] against the live test server (plain HTTP on 127.0.0.1). */
class ServerCheckerLiveTest {
    private val base = TestServer.baseUrl
    private val hostPort = base.removePrefix("http://")

    @Test
    fun typedForms() = runBlocking {
        ServerChecker(OkHttp.create()).use { checker ->
            // No scheme: https fails on the plain-HTTP port, then http answers.
            val bare = checker.check(hostPort)
            assertEquals(base, bare.baseUrl)
            assertEquals(1, bare.info.apiVersion)
            assertEquals("TogetherTunes", bare.info.name)
            assertEquals("$base/img/logo128.png", bare.info.iconUrl)

            val room = checker.check("$base/rooms/testroom/now-playing")
            assertEquals(base, room.baseUrl)
            assertEquals("testroom", room.roomRef)
            assertEquals("testroom", checker.check("$hostPort/r/testroom").roomRef)
            assertEquals(base, checker.check("$base/library/").baseUrl)
            // A path below the root that isn't the server's: tried first, then the root.
            assertEquals(base, checker.check("$base/somewhere/else").baseUrl)

            // Nothing listening.
            assertFailsWith<ServerUnreachableException> { checker.check("http://127.0.0.1:1") }
        }
        Unit
    }

    @Test
    fun storedList() = runBlocking {
        val dir = Files.createTempDirectory("servers")
        try {
            val path = dir.resolve(ServerList.FILE_NAME).toString()
            val list = ServerList(FileServerListStorage(path)).apply { load() }
            val checked = ServerChecker(OkHttp.create()).use { it.check(base) }
            val saved = list.add(checked)
            assertEquals(hostPort, saved.name)
            assertEquals(checked.info.appLogin, saved.appLogin)
            val again = ServerList(FileServerListStorage(path)).apply { load() }
            assertEquals(saved, again.state.value.activeServer)
        } finally {
            dir.toFile().deleteRecursively()
        }
        Unit
    }
}
