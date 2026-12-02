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
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.TokenStorageKind
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.TimeRange
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.room.RoomClient
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerChecker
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
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The app frame against the live test server: a signed-in account opens the frame at once, with alice's
 * name, the fixture playlist and the Library entries; a link to the fixture room joins it over the real
 * socket with this install's window id, the panel and the player bar follow the room, the heart likes and
 * unlikes the song on the server, and pause / play reach the room.
 */
class FrameViewModelLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val roomSlug = manifest.getValue("room").jsonObject.getValue("slug").jsonPrimitive.content
    private val roomName = manifest.getValue("room").jsonObject.getValue("name").jsonPrimitive.content
    private val playlistName = manifest.getValue("playlist").jsonObject.getValue("name").jsonPrimitive.content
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

    private suspend fun token(user: String): String = TestServer.token(user)

    private suspend fun FrameViewModel.await(ok: (FrameState) -> Boolean): FrameState =
        withTimeout(20_000) { state.first(ok) }

    @Test
    fun theFrameOfASignedInAccountFollowsTheFixtureRoom(): Unit = runBlocking {
        val dir = Files.createTempDirectory("framevm")
        val tokens = MemoryTokens()
        val list = ServerList(FileServerListStorage(dir.resolve("servers.json").toString()), tokens)
        val factory = PlatformPlayerFactory { NullPlayer() }
        val dispatcher = Dispatchers.Default.limitedParallelism(1)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val sessions = SessionManager(list, tokens)
        val playback = DebugPlayback(factory, prefs = MemoryKeyValueStore())
        val token = token("A")
        val adder = RoomClient(base, roomSlug, "remote", null, BearerTokenSource { token })
        val checker = ServerChecker()
        val app = AppViewModel(list, tokens, sessions, playback, scope, newDebug = { error("not used") }, windowId = "frame-live-test")
        try {
            // Signed in already (as after a sign-in on an earlier start).
            val server = list.add(checker.check(base))
            sessions.signedIn(server.id, AppLoginResult(token, 2_592_000, Me(kind = "user", id = aliceId, username = "alice")))
            withContext(dispatcher) { app.start() }
            val screen = withTimeout(20_000) { app.screen.first { it is AppScreen.Frame } }
            val frame = assertIs<AppScreen.Frame>(screen).frame
            val s = frame.await { it.user?.username == "alice" && it.sidebar.playlists.isNotEmpty() && it.sidebar.rooms.isNotEmpty() }
            assertTrue(s.sidebar.playlists.any { it.name == playlistName }, s.sidebar.playlists.toString())
            assertTrue(s.sidebar.rooms.any { it.route == Route.Room(roomSlug) }, s.sidebar.rooms.toString())
            // The saved session's `Me` has no permissions; `GET /api/me` may answer after the sidebar is filled.
            val withMe = frame.await { AccountAction.ADMINISTRATION in it.accountMenu }
            assertTrue(AccountAction.ADMINISTRATION in withMe.accountMenu, "alice is the fixture's admin")

            // Something to play: alice adds an item from a second (requests-only) socket.
            adder.connect()
            val roomState = withTimeout(20_000) { adder.state.filterNotNull().first() }
            if (roomState.current == null) {
                val recent = (roomState.history.map { it.item.id } + roomState.queue.map { it.item.id }).toSet()
                val itemId = manifest.getValue("items").jsonObject.values
                    .map { it.jsonObject.getValue("id").jsonPrimitive.content }.first { it !in recent }
                adder.request(buildJsonObject { put("type", "queue.add"); put("itemId", itemId) })
            }

            // A link copied from the web joins the room.
            assertTrue(withContext(dispatcher) { frame.openLink("$base/rooms/$roomSlug", base) })
            val inRoom = frame.await { it.panel?.title == roomName && it.player.heart }
            assertTrue(frame.isThisRoom(roomSlug))
            assertEquals(Route.Room(roomSlug), inRoom.panel?.roomRoute)
            assertEquals(PlayerControls.CONTROLS, inRoom.player.controls, "alice owns the fixture room")
            assertTrue(inRoom.player.coverUrl == null || inRoom.player.coverUrl!!.startsWith("$base/media/"), inRoom.player.coverUrl)
            assertTrue(frame.imageHeaders()["Authorization"] == "Bearer $token")

            // The heart likes and unlikes on the server.
            val wasLiked = inRoom.player.liked
            withContext(dispatcher) { frame.toggleLike() }
            frame.await { it.player.liked != wasLiked && it.error == null }
            withContext(dispatcher) { frame.toggleLike() }
            frame.await { it.player.liked == wasLiked && it.error == null }

            // Pause and play reach the room.
            withContext(dispatcher) { if (!frame.state.value.player.playing) frame.playPause() }
            frame.await { it.player.playing }
            withContext(dispatcher) { frame.playPause() }
            frame.await { !it.player.playing }
            withContext(dispatcher) { frame.playPause() }
            frame.await { it.player.playing }

            // Leave asks fork or restore; restore plays the local alone state again.
            withContext(dispatcher) { frame.leave() }
            frame.await { it.leave != null }
            withContext(dispatcher) { frame.leaveAnswer(io.siggi.togethertunes.shared.alone.LeaveChoice.RESTORE) }
            frame.await { it.panel?.title == FrameViewModel.ON_YOUR_OWN && it.leave == null }
        } finally {
            adder.close()
            withContext(dispatcher) { app.close() }
            checker.close()
            sessions.close()
            scope.cancel()
            dir.toFile().deleteRecursively()
        }
    }
}
