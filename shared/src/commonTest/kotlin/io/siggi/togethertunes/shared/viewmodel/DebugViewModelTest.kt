package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.auth.AppLoginRequest
import io.siggi.togethertunes.shared.auth.RecordingStore
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.room.RoomKick
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListTest
import io.siggi.togethertunes.shared.session.AccountSession
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The debug screen's flow on a fake network and a fake room: add a server, sign in (browser and the
 * platform's own result), the rooms of `GET /api/rooms`, listening with the debug lines and the bearer
 * header, the controls where allowed, leaving, signing out, and a `401` going back to "Sign in".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DebugViewModelTest {
    private val base = "https://tunes.example"

    private val infoJson = """
        {"name":"TogetherTunes","version":"1.0","apiVersion":1,"publicBaseUrl":"$base","appLogin":{"authorize":"$base/authorize",
         "token":"$base/api/oauth/token","deviceAuthorization":"$base/api/oauth/device","tokenIdleSeconds":2592000}}
    """.trimIndent()
    private val tokenJson = """
        {"access_token":"tok-secret","token_type":"Bearer","expires_in":2592000,"user":{"kind":"user","id":"u1","username":"alice","displayName":"Alice"}}
    """.trimIndent()
    private val meJson = """{"kind":"user","id":"u1","username":"alice","displayName":"Alice"}"""
    private val roomsJson = """
        {"items":[{"id":"r1","slug":"testroom","name":"Test Room","owner":{"kind":"user","id":"u1","name":"Alice"},"visibility":"public",
                   "controlMode":"open","createdAt":1,"you":{"role":"owner"},"listeners":2},
                  {"id":"r2","slug":"quiet","name":"Quiet","owner":{"kind":"user","id":"u2","name":"Bob"},"visibility":"unlisted",
                   "controlMode":"owner","createdAt":1,"you":{}}]}
    """.trimIndent()

    private class FakeConnection(val name: String) : DebugRoomConnection {
        override val state = MutableStateFlow<RoomState?>(null)
        override val connected = MutableStateFlow(false)
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val clockEstimate = MutableStateFlow<ClockEstimate?>(ClockEstimate(0.0, 12.0))
        override val kicked = MutableStateFlow<RoomKick?>(null)
        val sent = mutableListOf<String>()
        var connects = 0
        var closed = false
        override fun serverNow(): Double = 1_800_000_000_000.0
        override suspend fun setMode(mode: RoomMode) {
            this.mode.value = mode
        }
        override fun moveSoundHere() {
            soundHolder.value = SoundHolder.HERE
        }
        override fun checkConnection() = Unit
        override fun connect() {
            connects++
            connected.value = true
        }
        override suspend fun send(msg: JsonObject): Boolean {
            sent += msg["type"]!!.jsonPrimitive.content
            return connected.value
        }
        override fun close() {
            closed = true
        }
    }

    private inner class Fixture {
        var meStatus = HttpStatusCode.OK
        val requests = mutableListOf<String>()
        val engine = MockEngine { request -> answer(request) }
        val tokens = RecordingStore()
        val storage = ServerListTest.MemoryStorage()
        val list = ServerList(storage, tokens)
        val sessions = SessionManager(list, tokens, engine = engine)
        val factory = FakePlayerFactory(VirtualClock(0.0))
        val dispatcher = Dispatchers.Default.limitedParallelism(1)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val connections = mutableListOf<FakeConnection>()
        var openedWith: Triple<AccountSession, String, String>? = null
        val vm = DebugViewModel(
            serverList = list,
            tokens = tokens,
            sessions = sessions,
            playback = DebugPlayback(factory),
            scope = scope,
            deviceName = "Test device",
            checker = ServerChecker(engine),
            appLogin = { AppLogin(engine) },
            openRoom = { session, room, windowId ->
                openedWith = Triple(session, room, windowId)
                FakeConnection(room).also { connections += it }
            },
            apiEngine = engine,
        )

        private fun MockRequestHandleScope.answer(request: HttpRequestData) = synchronizedAdd(request).let {
            when (request.url.encodedPath) {
                "/api/server-info" -> json(infoJson)
                "/api/oauth/token" -> json(tokenJson)
                "/api/me" -> if (meStatus == HttpStatusCode.OK) {
                    json(meJson)
                } else {
                    json("""{"error":{"code":"not_authenticated","message":"Sign in first"}}""", meStatus)
                }
                "/api/rooms" -> if (meStatus == HttpStatusCode.OK) {
                    json(roomsJson)
                } else {
                    json("""{"error":{"code":"not_authenticated","message":"Sign in first"}}""", meStatus)
                }
                "/api/auth/logout" -> respond("", HttpStatusCode.NoContent)
                else -> json("""{"error":{"code":"not_found","message":"Not found"}}""", HttpStatusCode.NotFound)
            }
        }

        private fun synchronizedAdd(request: HttpRequestData) {
            requests += request.method.value + " " + request.url.encodedPath + (request.url.encodedQuery.takeIf { it.isNotEmpty() }?.let { "?$it" } ?: "") +
                (if (request.headers[HttpHeaders.Authorization] != null) " (bearer)" else "")
        }

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

        suspend inline fun <reified T : DebugScreen> await(crossinline ok: (T) -> Boolean = { true }): T =
            withContext(Dispatchers.Default) {
                withTimeout(5_000) { vm.state.first { it is T && ok(it) } as T }
            }

        /** Runs [block] on the view model's thread (it isn't thread-safe). */
        suspend fun onVm(block: () -> Unit) = withContext(dispatcher) { block() }

        suspend fun signedInToRooms(): DebugScreen.Rooms {
            vm.start()
            await<DebugScreen.Servers>()
            onVm { vm.addServer("tunes.example") }
            await<DebugScreen.SignIn>()
            onVm { vm.signInWithBrowser(BrowserFake()) }
            return await { !it.loading }
        }

        fun close() {
            vm.close()
            scope.cancel()
        }
    }

    private class BrowserFake : AppLoginLauncher {
        override suspend fun authorize(start: (redirectUri: String) -> AppLoginRequest): String {
            val request = start(AppLogin.APP_SCHEME_REDIRECT)
            return "${request.redirectUri}?code=abc&state=${request.state}"
        }
    }

    private fun playing(canSkip: Boolean, restricted: Boolean = false, state: String = TimelineState.PLAYING) = RoomState(
        version = 1,
        room = RoomInfo(
            id = "r1", slug = "testroom", name = "Test Room (live)", controlMode = "open",
            you = RoomStateYou(canSkip = canSkip, restriction = if (restricted) RoomRestriction("timeout") else null),
        ),
        timeline = Timeline(state, "e1", 1_800_000_000_000L - 5_000, 0),
        current = CurrentEntry(
            entryId = "e1",
            item = RoomItem(id = "i1", kind = "audio", status = "ready", durationMs = 120_000, title = "Song", artist = "Band", audioUrl = "/media/i1/v/1/audio.m4a"),
        ),
    )

    @Test
    fun signsInWithAnExistingToken() = runTest {
        val f = Fixture()
        try {
            f.vm.start()
            f.await<DebugScreen.Servers>()
            f.onVm { f.vm.addServer("tunes.example") }
            f.await<DebugScreen.SignIn>()
            f.onVm { f.vm.signInWithToken("tok-given") }
            val rooms = f.await<DebugScreen.Rooms> { !it.loading }
            assertEquals("Alice", rooms.server.account)
            assertEquals("tok-given", f.tokens.tokens.values.single())
            assertTrue("GET /api/me (bearer)" in f.requests, f.requests.toString())
            assertTrue(f.requests.none { it.startsWith("POST /api/oauth") }, f.requests.toString())
        } finally {
            f.close()
        }
    }

    @Test
    fun aRefusedTokenStaysOnTheSignInScreen() = runTest {
        val f = Fixture()
        try {
            f.vm.start()
            f.await<DebugScreen.Servers>()
            f.onVm { f.vm.addServer("tunes.example") }
            f.await<DebugScreen.SignIn>()
            f.meStatus = HttpStatusCode.Unauthorized
            f.onVm { f.vm.signInWithToken("tok-bad") }
            val s = f.await<DebugScreen.SignIn> { it.error != null }
            assertFalse(s.busy)
            assertTrue(f.tokens.tokens.isEmpty())
        } finally {
            f.close()
        }
    }

    @Test
    fun addsAServerSignsInListsRoomsAndListens() = runTest {
        val f = Fixture()
        try {
            val rooms = f.signedInToRooms()
            assertEquals("Alice", rooms.server.account)
            assertTrue(rooms.server.signedIn)
            assertEquals(listOf("testroom", "quiet"), rooms.rooms.map { it.slug })
            assertEquals("public · 2 listening", rooms.rooms[0].details)
            assertEquals("unlisted", rooms.rooms[1].details)
            assertTrue("GET /api/rooms?limit=200 (bearer)" in f.requests, f.requests.toString())
            assertEquals("tok-secret", f.tokens.tokens.values.single())

            f.onVm { f.vm.join(rooms.rooms[0]) }
            val joined = f.await<DebugScreen.Listening> { it.connected }
            assertEquals("Test Room", joined.roomName)
            val conn = f.connections.single()
            assertEquals(1, conn.connects)
            assertEquals("testroom", f.openedWith!!.second)
            assertTrue(f.openedWith!!.third.isNotEmpty())

            conn.state.value = playing(canSkip = true)
            val listening = f.await<DebugScreen.Listening> { it.title != null && it.debugLines.any { l -> l.startsWith("Source") } }
            assertEquals("Song – Band", listening.title)
            assertEquals("Test Room (live)", listening.roomName)
            assertTrue(listening.playing)
            assertTrue(listening.canControl)
            assertTrue(listening.audioOnlyToggle)
            assertFalse(listening.soundElsewhere)
            assertTrue(listening.debugLines.first().startsWith("Connected"), listening.debugLines.toString())
            assertTrue(listening.debugLines.none { "tok-secret" in it })

            // The player got the absolute URL with the bearer header.
            val source = f.onVmResult { f.factory.players.firstNotNullOfOrNull { it.source } }
            val url = assertIs<MediaSource.Url>(source)
            assertEquals("$base/media/i1/v/1/audio.m4a", url.url)
            assertEquals("Bearer tok-secret", url.headers["Authorization"])

            f.onVm { f.vm.pause() }
            f.onVm { f.vm.next() }
            f.onVm { f.vm.play() }
            f.await<DebugScreen.Listening>()
            waitUntil { conn.sent.size == 3 }
            assertEquals(listOf("pause", "next", "play"), conn.sent)

            conn.soundHolder.value = SoundHolder.ELSEWHERE
            f.await<DebugScreen.Listening> { it.soundElsewhere }
            f.onVm { f.vm.moveSoundHere() }
            f.await<DebugScreen.Listening> { !it.soundElsewhere }

            f.onVm { f.vm.setAudioOnly(true) }
            f.await<DebugScreen.Listening> { it.audioOnly }

            f.onVm { f.vm.leave() }
            f.await<DebugScreen.Rooms> { !it.loading && it.rooms.size == 2 }
            assertTrue(conn.closed)
        } finally {
            f.close()
        }
    }

    @Test
    fun controlsOnlyWhereAllowedAndKicksShown() = runTest {
        val f = Fixture()
        try {
            val rooms = f.signedInToRooms()
            f.onVm { f.vm.join(rooms.rooms[1]) }
            f.await<DebugScreen.Listening> { it.connected }
            val conn = f.connections.single()
            conn.state.value = playing(canSkip = false)
            assertFalse(f.await<DebugScreen.Listening> { it.title != null }.canControl)
            conn.state.value = playing(canSkip = true, restricted = true, state = TimelineState.PAUSED)
            val paused = f.await<DebugScreen.Listening> { !it.playing }
            assertFalse(paused.canControl)

            conn.connected.value = false
            f.onVm { f.vm.play() }
            assertEquals(DebugViewModel.NOT_CONNECTED, f.await<DebugScreen.Listening> { it.error != null }.error)

            conn.kicked.value = RoomKick("room_deleted")
            conn.state.value = null
            assertEquals(DebugViewModel.KICKED_PREFIX + "room_deleted", f.await<DebugScreen.Listening> { it.error?.startsWith(DebugViewModel.KICKED_PREFIX) == true }.error)

            f.onVm { f.vm.back() }
            f.await<DebugScreen.Rooms>()
            assertTrue(conn.closed)
        } finally {
            f.close()
        }
    }

    @Test
    fun opensTheSignedInServerAtStartAndSignsOut() = runTest {
        val f = Fixture()
        try {
            f.signedInToRooms()
            // A new screen on the same stores (the app started again): straight to the rooms.
            val again = DebugViewModel(f.list, f.tokens, f.sessions, DebugPlayback(f.factory), f.scope, null, checker = ServerChecker(f.engine))
            again.start()
            withContext(Dispatchers.Default) { withTimeout(5_000) { again.state.first { it is DebugScreen.Rooms && !it.loading } } }

            f.onVm { f.vm.signOut() }
            val servers = f.await<DebugScreen.Servers>()
            val row = servers.servers.single()
            assertNull(row.account)
            assertFalse(row.signedIn)
            assertTrue("POST /api/auth/logout (bearer)" in f.requests, f.requests.toString())
            assertTrue(f.tokens.tokens.isEmpty())

            f.onVm { f.vm.openServer(row.id) }
            assertNull(f.await<DebugScreen.SignIn>().error)
            again.close()
        } finally {
            f.close()
        }
    }

    @Test
    fun theFinishedPlatformSignInAndA401() = runTest {
        val f = Fixture()
        try {
            f.vm.start()
            f.await<DebugScreen.Servers>()
            f.onVm { f.vm.addServer("") }
            assertNotNull(f.await<DebugScreen.Servers> { it.error != null }.error)
            f.onVm { f.vm.addServer("tunes.example") }
            val signIn = f.await<DebugScreen.SignIn>()
            assertEquals("tunes.example", signIn.server.name)
            assertEquals(base, f.vm.signInServer()?.baseUrl)

            f.onVm { f.vm.signInFailed("Signing in was cancelled.") }
            assertEquals("Signing in was cancelled.", f.await<DebugScreen.SignIn> { it.error != null }.error)

            f.onVm { f.vm.signInWithCode() }
            assertNotNull(f.await<DebugScreen.SignIn> { it.code != null }.code)
            f.onVm { f.vm.cancelCode() }
            f.await<DebugScreen.SignIn> { it.code == null }

            // Apple's browser sign-in hands its result over; then the server refuses the token.
            f.meStatus = HttpStatusCode.Unauthorized
            f.onVm {
                f.vm.finishSignIn(
                    io.siggi.togethertunes.shared.auth.AppLoginResult(
                        "tok-2", 2_592_000,
                        io.siggi.togethertunes.shared.api.model.Me(kind = "user", id = "u1", username = "alice"),
                    ),
                )
            }
            val again = f.await<DebugScreen.SignIn> { it.error != null }
            assertTrue(again.error!!.isNotEmpty())
            assertTrue(f.tokens.tokens.isEmpty())
        } finally {
            f.close()
        }
    }

    private suspend fun <T> Fixture.onVmResult(block: () -> T): T = withContext(dispatcher) { block() }

    private suspend fun waitUntil(condition: () -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) {
            while (!condition()) delay(10)
        }
    }
}
