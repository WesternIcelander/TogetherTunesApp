package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.TokenStorageKind
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.TimeRange
import io.siggi.togethertunes.shared.room.RoomClient
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The debug screen against the live test server: add the server, sign in with a token, see the fixture room
 * in `GET /api/rooms`, join it over the real room socket, see the current entry and the debug lines, the
 * player get the media URL with the bearer header, and pause and play the room.
 */
class DebugViewModelLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val roomSlug = manifest.getValue("room").jsonObject.getValue("slug").jsonPrimitive.content
    private val aliceId = manifest.getValue("users").jsonObject.getValue("A").jsonObject.getValue("id").jsonPrimitive.content

    private class MemoryTokens : TokenStore {
        val map = ConcurrentHashMap<Pair<String, String>, String>()
        override val kind = TokenStorageKind.SYSTEM
        override suspend fun get(serverId: String, userId: String) = map[serverId to userId]
        override suspend fun put(serverId: String, userId: String, token: String) {
            map[serverId to userId] = token
        }
        override suspend fun delete(serverId: String, userId: String) {
            map.remove(serverId to userId)
        }
        override suspend fun deleteServer(serverId: String) {
            map.keys.removeAll { it.first == serverId }
        }
    }

    /** Records what it was given; never becomes ready (no decoding here). */
    private class NullPlayer : PlatformPlayer {
        override var listener: PlayerListener? = null
        override var source: MediaSource? = null
        override fun load(source: MediaSource, startMs: Double) {
            this.source = source
        }
        override fun unload() {
            source = null
        }
        override fun preroll(onComplete: (Boolean) -> Unit) = onComplete(false)
        override fun seek(positionMs: Double, onComplete: ((Boolean) -> Unit)?) {
            onComplete?.invoke(false)
        }
        override fun play() = Unit
        override fun pause() = Unit
        override val paused = true
        override var rate = 1.0
        override var gain = 1.0
        override val maxGain = 1.0
        override var muted = false
        override val positionMs = 0.0
        override val durationMs = Double.NaN
        override val readyState = ReadyState.NONE
        override val seeking = false
        override val ended = false
        override val error: PlayerError? = null
        override val buffered: List<TimeRange> = emptyList()
        override val outputLatencyMs = 0.0
        override fun release() {
            source = null
        }
    }

    private suspend fun token(user: String): String = HttpClient(OkHttp).use { http ->
        val (username, password) = TestServer.user(user)
        val r = http.post("$base/api/auth/token") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("username", username); put("password", password) }.toString())
        }
        assertEquals(201, r.status.value, r.bodyAsText())
        Json.parseToJsonElement(r.bodyAsText()).jsonObject.getValue("token").jsonPrimitive.content
    }

    private suspend inline fun <reified T : DebugScreen> DebugViewModel.await(crossinline ok: (T) -> Boolean = { true }): T =
        withTimeout(20_000) { state.first { it is T && ok(it) } as T }

    @Test
    fun signInPickTheRoomListenAndControlIt(): Unit = runBlocking {
        val dir = Files.createTempDirectory("debugvm")
        val tokens = MemoryTokens()
        val list = ServerList(FileServerListStorage(dir.resolve("servers.json").toString()), tokens)
        val players = mutableListOf<NullPlayer>()
        val factory = PlatformPlayerFactory { NullPlayer().also { synchronized(players) { players += it } } }
        val dispatcher = Dispatchers.Default.limitedParallelism(1)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val sessions = SessionManager(list, tokens)
        val vm = DebugViewModel(list, tokens, sessions, DebugPlayback(factory), scope, "Live test")
        val token = token("A")
        val adder = RoomClient(base, roomSlug, "remote", null, BearerTokenSource { token })
        try {
            withContext(dispatcher) { vm.start() }
            vm.await<DebugScreen.Servers>()
            withContext(dispatcher) { vm.addServer(base) }
            vm.await<DebugScreen.SignIn>()
            withContext(dispatcher) { vm.finishSignIn(AppLoginResult(token, 2_592_000, Me(kind = "user", id = aliceId, username = "alice"))) }
            val rooms = vm.await<DebugScreen.Rooms> { !it.loading }
            val room = rooms.rooms.first { it.slug == roomSlug }

            // Something to play: alice adds an item from a second (requests-only) socket.
            adder.connect()
            val roomState = withTimeout(20_000) { adder.state.filterNotNull().first() }
            if (roomState.current == null) {
                val recent = (roomState.history.map { it.item.id } + roomState.queue.map { it.item.id }).toSet()
                val itemId = manifest.getValue("items").jsonObject.values
                    .map { it.jsonObject.getValue("id").jsonPrimitive.content }.first { it !in recent }
                adder.request(buildJsonObject { put("type", "queue.add"); put("itemId", itemId) })
            }

            withContext(dispatcher) { vm.join(room) }
            val listening = vm.await<DebugScreen.Listening> { it.connected && it.title != null }
            assertTrue(listening.canControl, listening.toString())
            assertTrue(listening.debugLines.first().startsWith("Connected"), listening.debugLines.toString())
            assertTrue(listening.debugLines.none { token in it })
            // An earlier live test's alice window may still hold the sound (the server keeps it for 10 s
            // after that window closes), and then this window loads nothing until it takes the sound.
            if (listening.soundElsewhere) {
                withContext(dispatcher) { vm.moveSoundHere() }
                vm.await<DebugScreen.Listening> { !it.soundElsewhere }
            }

            if (listening.timelineState != TimelineState.PLAYING) {
                withContext(dispatcher) { vm.play() }
                vm.await<DebugScreen.Listening> { it.timelineState == TimelineState.PLAYING }
            }
            val url = kotlinx.coroutines.withTimeoutOrNull(20_000) {
                var s: MediaSource? = null
                while (s == null) {
                    s = synchronized(players) { players.firstNotNullOfOrNull { it.source } }
                    if (s == null) kotlinx.coroutines.delay(50)
                }
                s as MediaSource.Url
            } ?: error("no media loaded: ${vm.state.value}")
            assertTrue(url.url.startsWith("$base/media/"), url.url)
            assertEquals("Bearer $token", url.headers["Authorization"])
            withContext(dispatcher) { vm.pause() }
            vm.await<DebugScreen.Listening> { it.timelineState == TimelineState.PAUSED }
            withContext(dispatcher) { vm.play() }
            vm.await<DebugScreen.Listening> { it.timelineState == TimelineState.PLAYING }

            withContext(dispatcher) { vm.leave() }
            vm.await<DebugScreen.Rooms> { !it.loading && it.rooms.any { r -> r.slug == roomSlug } }
        } finally {
            adder.close()
            withContext(dispatcher) { vm.close() }
            sessions.close()
            scope.cancel()
            dir.toFile().deleteRecursively()
        }
    }
}
