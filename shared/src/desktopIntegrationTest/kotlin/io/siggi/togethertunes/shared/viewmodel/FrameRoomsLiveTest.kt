package io.siggi.togethertunes.shared.viewmodel

import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.alone.LeaveChoice
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.ItemStatus
import io.siggi.togethertunes.shared.api.model.LibraryEntry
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
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Rooms in the app frame against the live test server: the frame starts in local alone mode, a song queued
 * alone plays there, New Room creates a room (without `moveAloneSession`) and moves the song into it over the
 * real socket, the room search finds it by its exact link name, and Leave with fork brings the room's song
 * back into local alone mode. The room is deleted at the end.
 */
class FrameRoomsLiveTest {
    private val base = TestServer.baseUrl
    private val aliceId = TestServer.manifest.getValue("users").jsonObject.getValue("A").jsonObject.getValue("id").jsonPrimitive.content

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

    private suspend fun FrameViewModel.await(ok: (FrameState) -> Boolean): FrameState =
        try {
            withTimeout(20_000) { state.first(ok) }
        } catch (e: Exception) {
            throw AssertionError("timed out; last state: " + state.value, e)
        }

    @Test
    fun newRoomMovesTheLocalSongInAndLeaveForksItBack(): Unit = runBlocking {
        val dir = Files.createTempDirectory("framerooms")
        val tokens = MemoryTokens()
        val list = ServerList(FileServerListStorage(dir.resolve("servers.json").toString()), tokens)
        val players = mutableListOf<NullPlayer>()
        val factory = PlatformPlayerFactory { NullPlayer().also { synchronized(players) { players += it } } }
        val dispatcher = Dispatchers.Default.limitedParallelism(1)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val sessions = SessionManager(list, tokens)
        val playback = DebugPlayback(factory, prefs = MemoryKeyValueStore())
        val token = TestServer.token("A")
        val api = ApiClient(base, BearerTokenSource { token })
        val checker = ServerChecker()
        val app = AppViewModel(list, tokens, sessions, playback, scope, newDebug = { error("not used") }, windowId = "frame-rooms-live-test")
        val name = "Live party " + System.nanoTime().toString(36)
        var createdId: String? = null
        try {
            val server = list.add(checker.check(base))
            sessions.signedIn(server.id, AppLoginResult(token, 2_592_000, Me(kind = "user", id = aliceId, username = "alice")))
            withContext(dispatcher) { app.start() }
            val frame = assertIs<AppScreen.Frame>(withTimeout(20_000) { app.screen.first { it is AppScreen.Frame } }).frame
            frame.await { it.panel?.title == FrameViewModel.ON_YOUR_OWN && it.user?.username == "alice" }

            // A song from alice's library, queued alone: it plays on the device.
            val entry = api.page("/api/library", LibraryEntry.serializer(), limit = 50).items
                .first { it.item.status == ItemStatus.READY && it.item.kind == "audio" }
            withContext(dispatcher) { frame.currentRoom!!.queueItem(entry.item, DoubleClickAction.QUEUE) }
            frame.await { it.player.title == entry.item.title && it.panel?.title == FrameViewModel.ON_YOUR_OWN }
            withTimeout(20_000) {
                while (synchronized(players) { players.none { p -> (p.source as? MediaSource.Url)?.url?.contains("/media/${entry.item.id}/") == true } }) {
                    kotlinx.coroutines.delay(50)
                }
            }

            // New Room: created on the server and joined; the local song moves in over the socket.
            frame.await { it.sidebar.newRoom }
            withContext(dispatcher) {
                frame.roomsList.openNewRoom()
                frame.roomsList.editForm(name = name)
                frame.roomsList.create()
            }
            val inRoom = frame.await { it.panel?.title == name && it.player.title == entry.item.title }
            assertTrue(inRoom.panel!!.canLeave)
            val route = frame.nav.state.value.route
            assertIs<Route.Room>(route)
            val slug = route.ref
            createdId = frame.currentRoom!!.state.value!!.room.id
            assertTrue(frame.isThisRoom(slug))

            // The search finds it by its exact link name, first.
            withContext(dispatcher) { frame.roomsList.setQuery(slug) }
            withTimeout(20_000) { frame.roomsList.state.first { it.rows.firstOrNull()?.id == createdId } }

            // Leave with fork: the room's song becomes the local state again.
            withContext(dispatcher) { frame.leave() }
            frame.await { it.leave?.cancellable == true }
            withContext(dispatcher) { frame.leaveAnswer(LeaveChoice.FORK) }
            frame.await { it.panel?.title == FrameViewModel.ON_YOUR_OWN && it.player.title == entry.item.title && it.leave == null }
            assertTrue(!frame.isThisRoom(slug))
        } finally {
            createdId?.let { id -> runCatching { api.send(HttpMethod.Delete, "/api/rooms/$id") } }
            withContext(dispatcher) { app.close() }
            api.close()
            checker.close()
            sessions.close()
            scope.cancel()
            dir.toFile().deleteRecursively()
        }
    }
}
