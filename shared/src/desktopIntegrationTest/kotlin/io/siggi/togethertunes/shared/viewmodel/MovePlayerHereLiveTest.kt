package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.TokenStorageKind
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.frame.ListenFrameRoom
import io.siggi.togethertunes.shared.frame.SessionFrameApi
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
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
 * One window with sound per person in the app frame against the live test server: two app windows of alice (each a
 * frame with its own window id) in the fixture room. The window with the sound loads media; the other loads nothing
 * and its frame offers Move player here over the card. Its click takes the sound: the other window's `loadsMedia`
 * drops and its frame shows the button, and back again.
 */
class MovePlayerHereLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val aliceId = manifest.getValue("users").jsonObject.getValue("A").jsonObject.getValue("id").jsonPrimitive.content
    private val roomSlug = manifest.getValue("room").jsonObject.getValue("slug").jsonPrimitive.content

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

    private suspend fun FrameViewModel.await(what: String, ok: (FrameState) -> Boolean): FrameState =
        try {
            withTimeout(20_000) { state.first(ok) }
        } catch (e: Exception) {
            throw AssertionError("timed out waiting for $what; last state: " + state.value, e)
        }

    private suspend fun <T> StateFlow<T>.await(what: String, ok: (T) -> Boolean): T =
        try {
            withTimeout(20_000) { first(ok) }
        } catch (e: Exception) {
            throw AssertionError("timed out waiting for $what; last: $value", e)
        }

    @Test
    fun movePlayerHereTakesTheSoundFromTheOtherWindow(): Unit = runBlocking {
        val dir = Files.createTempDirectory("moveplayer")
        val tokens = MemoryTokens()
        val list = ServerList(FileServerListStorage(dir.resolve("servers.json").toString()), tokens)
        val dispatcher = Dispatchers.Default.limitedParallelism(1)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val sessions = SessionManager(list, tokens)
        val checker = ServerChecker()
        val token = TestServer.token("A")
        val adder = RoomClient(base, roomSlug, "remote", null, BearerTokenSource { token })
        val suffix = System.nanoTime().toString(36)
        val frames = mutableListOf<FrameViewModel>()
        try {
            val server = list.add(checker.check(base))
            val session = sessions.signedIn(server.id, AppLoginResult(token, 2_592_000, Me(kind = "user", id = aliceId, username = "alice")))

            // Something current in the room: alice adds an item from a requests-only socket without a window id.
            adder.connect()
            val roomState = withTimeout(20_000) { adder.state.filterNotNull().first() }
            if (roomState.current == null) {
                val recent = (roomState.history.map { it.item.id } + roomState.queue.map { it.item.id }).toSet()
                val itemId = manifest.getValue("items").jsonObject.values
                    .map { it.jsonObject.getValue("id").jsonPrimitive.content }.first { it !in recent }
                adder.request(buildJsonObject { put("type", "queue.add"); put("itemId", itemId) })
            }

            // Two windows of alice: each a frame on the room with its own window id and players.
            fun window(name: String): FrameViewModel {
                val playback = DebugPlayback(PlatformPlayerFactory { NullPlayer() }, prefs = MemoryKeyValueStore())
                return FrameViewModel(
                    api = SessionFrameApi(session, tokens),
                    rooms = { ref -> ListenFrameRoom(session, tokens, ref, "move-live-$name-$suffix", playback, scope).also { it.start() } },
                    scope = scope,
                    nav = Navigator(Route.Room(roomSlug)),
                    tickMs = 0,
                ).also { frames += it }
            }
            val first = window("a")
            val second = window("b")
            withContext(dispatcher) { first.start() }
            val a = first.await("the first window's room") { it.roomView != null && it.player.hasRoom }
            assertTrue(a.player.hasRoom)
            val roomA = first.currentRoom!!
            roomA.soundHolder.await("the first window's holder") { it != SoundHolder.UNKNOWN }
            // An earlier live test's alice window may still hold the sound (kept 10 s after it closes): take it.
            if (roomA.soundHolder.value == SoundHolder.ELSEWHERE) {
                first.await("Move player here in the first window") { it.player.moveHere }
                withContext(dispatcher) { first.moveSoundHere() }
            }
            roomA.loadsMedia.await("the first window to load media") { it }
            first.await("no button in the window with the sound") { !it.player.moveHere && it.roomView?.stage?.moveHere == false }

            // The second window joins: the sound stays in the first, so it loads nothing and offers the button.
            withContext(dispatcher) { second.start() }
            second.await("the second window's room") { it.player.hasRoom }
            val roomB = second.currentRoom!!
            // Never here for a moment: the socket's identity before `auth` is anonymous, which isn't passed on.
            val seenB = java.util.Collections.synchronizedList(mutableListOf<SoundHolder>())
            val watch = scope.launch(Dispatchers.Unconfined) { roomB.soundHolder.collect { seenB += it } }
            assertEquals(SoundHolder.ELSEWHERE, roomB.soundHolder.await("the second window's holder") { it != SoundHolder.UNKNOWN })
            watch.cancel()
            assertTrue(SoundHolder.HERE !in seenB, "the second window never held the sound: $seenB")
            assertEquals(false, roomB.loadsMedia.value)
            val b = second.await("Move player here in the second window") { it.player.moveHere && it.roomView?.stage?.moveHere == true }
            assertEquals("Move player here", b.player.moveHereLabel)
            assertEquals(false, b.roomView!!.stage.video)

            // Move player here in the second window: it takes the sound, the first one's loadsMedia drops.
            withContext(dispatcher) { second.moveSoundHere() }
            roomB.loadsMedia.await("the second window to load media") { it }
            second.await("no button once the sound is here") { !it.player.moveHere && it.roomView?.stage?.moveHere == false }
            roomA.soundHolder.await("the first window to be released") { it == SoundHolder.ELSEWHERE }
            roomA.loadsMedia.await("the first window to drop its media") { !it }
            first.await("Move player here in the first window") { it.player.moveHere && it.roomView?.stage?.moveHere == true }

            // And back.
            withContext(dispatcher) { first.moveSoundHere() }
            roomA.loadsMedia.await("the first window to load media again") { it }
            roomB.loadsMedia.await("the second window to drop its media") { !it }
            second.await("Move player here in the second window again") { it.player.moveHere }
        } finally {
            adder.close()
            withContext(dispatcher) { frames.forEach { it.close() } }
            checker.close()
            sessions.close()
            scope.cancel()
            dir.toFile().deleteRecursively()
        }
    }
}
