package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.HeartPref
import io.siggi.togethertunes.shared.colour.LogoPref
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.auth.AppLoginRequest
import io.siggi.togethertunes.shared.auth.RecordingStore
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListTest
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.time.VirtualClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

/**
 * The app's window on a fake network: no account → signing in (the debug screen's sign-in) → the frame,
 * with the server's account and lists; the debug screen from the account menu and back; Log out; a start
 * with a signed-in account opens the frame at once; a `401` goes back to signing in.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppViewModelTest {
    private val base = "https://tunes.example"

    private val infoJson = """
        {"name":"TogetherTunes","version":"1.0","apiVersion":1,"publicBaseUrl":"$base","appLogin":{"authorize":"$base/authorize",
         "token":"$base/api/oauth/token","deviceAuthorization":"$base/api/oauth/device","tokenIdleSeconds":2592000}}
    """.trimIndent()
    private val tokenJson = """
        {"access_token":"tok-secret","token_type":"Bearer","expires_in":2592000,"user":{"kind":"user","id":"u1","username":"alice","displayName":"Alice"}}
    """.trimIndent()

    private inner class Fixture {
        @kotlin.concurrent.Volatile
        var meStatus = HttpStatusCode.OK

        @kotlin.concurrent.Volatile
        var settingsJson = """{"doubleClickAlone":"play","accent":"default","heartLiked":"pink","heartUnliked":"text","logo":"default"}"""
        val requests = mutableListOf<String>()
        val engine = MockEngine { request -> answer(request) }
        val tokens = RecordingStore()
        val storage = ServerListTest.MemoryStorage()
        val list = ServerList(storage, tokens)
        val sessions = SessionManager(list, tokens, engine = engine)
        val playback = DebugPlayback(FakePlayerFactory(VirtualClock(0.0)), prefs = MemoryKeyValueStore())
        val dispatcher = Dispatchers.Default.limitedParallelism(1)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)

        fun app() = AppViewModel(
            serverList = list,
            tokens = tokens,
            sessions = sessions,
            playback = playback,
            scope = scope,
            newDebug = {
                DebugViewModel(list, tokens, sessions, playback, scope, "Test device", checker = ServerChecker(engine),
                    appLogin = { AppLogin(engine) })
            },
        )

        private fun MockRequestHandleScope.answer(request: HttpRequestData) = run {
            requests += request.method.value + " " + request.url.encodedPath
            val refused = """{"error":{"code":"not_authenticated","message":"Sign in first"}}"""
            when (request.url.encodedPath) {
                "/api/server-info" -> json(infoJson)
                "/api/oauth/token" -> json(tokenJson)
                "/api/me" -> if (meStatus == HttpStatusCode.OK) {
                    json("""{"kind":"user","id":"u1","username":"alice","displayName":"Alice","name":"Alice","permissions":["admin.users"]}""")
                } else {
                    json(refused, meStatus)
                }
                "/api/playlists" -> if (meStatus == HttpStatusCode.OK) json("""{"items":[{"id":"p1","name":"Road trip"}]}""") else json(refused, meStatus)
                "/api/library/uncategorized" -> json("""{"items":[],"total":4}""")
                "/api/rooms" -> json("""{"items":[]}""")
                "/api/auth/logout" -> respond("", HttpStatusCode.NoContent)
                "/api/me/settings" -> json(settingsJson)
                else -> json("""{"error":{"code":"not_found","message":"Not found"}}""", HttpStatusCode.NotFound)
            }
        }

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

        suspend inline fun <reified T : AppScreen> await(app: AppViewModel, crossinline ok: (T) -> Boolean = { true }): T =
            withContext(Dispatchers.Default) { withTimeout(5_000) { app.screen.first { it is T && ok(it) } as T } }

        suspend fun onVm(block: () -> Unit) = withContext(dispatcher) { block() }

        suspend fun signIn(app: AppViewModel): AppScreen.Frame {
            val signIn = await<AppScreen.SignIn>(app)
            val debug = signIn.debug
            onVm { debug.start() }
            withContext(Dispatchers.Default) { withTimeout(5_000) { debug.state.first { it is DebugScreen.Servers } } }
            onVm { debug.addServer("tunes.example") }
            withContext(Dispatchers.Default) { withTimeout(5_000) { debug.state.first { it is DebugScreen.SignIn } } }
            onVm { debug.signInWithBrowser(BrowserFake()) }
            val frame = await<AppScreen.Frame>(app)
            onVm { debug.close() } // the screen goes, as the platform's would close it
            return frame
        }

        fun close() {
            scope.cancel()
        }
    }

    private class BrowserFake : AppLoginLauncher {
        override suspend fun authorize(start: (redirectUri: String) -> AppLoginRequest): String {
            val request = start(AppLogin.APP_SCHEME_REDIRECT)
            return "${request.redirectUri}?code=abc&state=${request.state}"
        }
    }

    private suspend fun awaitFrame(frame: FrameViewModel, ok: (FrameState) -> Boolean): FrameState =
        withContext(Dispatchers.Default) { withTimeout(5_000) { frame.state.first(ok) } }

    @Test
    fun signsInShowsTheFrameOpensDebugAndLogsOut() = runTest {
        val f = Fixture()
        val app = f.app()
        f.onVm { app.start() }
        val frame = f.signIn(app).frame
        assertEquals("tunes.example", f.await<AppScreen.Frame>(app).serverName)
        val s = awaitFrame(frame) { it.user?.name == "Alice" && it.sidebar.playlists.isNotEmpty() }
        assertEquals(listOf("Road trip"), s.sidebar.playlists.map { it.name })
        assertEquals(4, s.sidebar.library.first { it.label == "Uncategorized Items" }.count)
        assertTrue(AccountAction.INVITES in s.accountMenu, "admin.users may see everyone's invites")

        // the debug screen from the account menu, and back to a new frame
        f.onVm { frame.account(AccountAction.DEBUG) }
        f.await<AppScreen.Debug>(app)
        f.onVm { app.closeDebug() }
        val again = f.await<AppScreen.Frame>(app).frame
        assertNotSame(frame, again)
        assertTrue(again.nav === frame.nav, "the place is kept for the same account")

        // Log out: the token is revoked and signing in shows again
        f.onVm { again.account(AccountAction.LOG_OUT) }
        f.await<AppScreen.SignIn>(app)
        assertTrue("POST /api/auth/logout" in f.requests)
        assertEquals(null, f.list.state.value.activeServer?.activeAccount)
        f.onVm { app.close() }
        f.close()
    }

    @Test
    fun aSignedInAccountOpensTheFrameAtOnceAndA401SignsOut() = runTest {
        val f = Fixture()
        val first = f.app()
        f.onVm { first.start() }
        f.signIn(first)
        f.onVm { first.close() }

        val app = f.app()
        f.onVm { app.start() }
        val frame = f.await<AppScreen.Frame>(app).frame
        awaitFrame(frame) { it.user?.name == "Alice" }
        // the token is refused: back to signing in
        f.meStatus = HttpStatusCode.Unauthorized
        f.onVm { frame.refreshLibrary() }
        val signIn = f.await<AppScreen.SignIn>(app)
        assertIs<AppScreen.SignIn>(signIn)
        f.onVm { app.close() }
        f.close()
    }

    @Test
    fun theAppearanceIsKeptPerAccountAndRefreshedInTheForeground() = runTest {
        val f = Fixture()
        f.settingsJson = """{"accent":{"mode":"simple","h":60,"s":100},"heartLiked":"accent","heartUnliked":"text","logo":"flat"}"""
        val first = f.app()
        assertEquals(AppearancePrefs.DEFAULT, first.appearance.value)
        f.onVm { first.start() }
        f.signIn(first)
        val custom = AppearancePrefs(ColourPref.Simple(60, 100), HeartPref.Accent, HeartPref.Text, LogoPref.FLAT)
        withContext(Dispatchers.Default) { withTimeout(5_000) { first.appearance.first { it == custom } } }
        f.onVm { first.close() }

        // The next start: the kept copy applies before the server answers (here: it can't).
        f.settingsJson = "{"
        val app = f.app()
        f.onVm { app.start() }
        f.await<AppScreen.Frame>(app)
        assertEquals(custom, app.appearance.value)

        // Changed elsewhere: the foreground asks again.
        f.settingsJson = """{"accent":"default","heartLiked":"pink","heartUnliked":"text","logo":"default"}"""
        f.onVm { app.onForeground() }
        withContext(Dispatchers.Default) { withTimeout(5_000) { app.appearance.first { it == AppearancePrefs.DEFAULT } } }

        // The settings saved a change: it applies at once.
        f.onVm { app.appearanceChanged(custom) }
        assertEquals(custom, app.appearance.value)
        f.onVm { app.close() }
        f.close()
    }
}
