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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import io.siggi.togethertunes.shared.auth.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import io.siggi.togethertunes.shared.nav.Route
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

    /** Every host answers as its own server (`https://<host>`). */
    private fun infoJson(host: String) = "https://$host".let { b ->
        """
        {"name":"TogetherTunes","version":"1.0","apiVersion":1,"publicBaseUrl":"$b","appLogin":{"authorize":"$b/authorize",
         "token":"$b/api/oauth/token","deviceAuthorization":"$b/api/oauth/device","tokenIdleSeconds":2592000}}
        """.trimIndent()
    }

    /** The users a sign-in may give: their id, username and display name. */
    private val users = mapOf("alice" to Triple("u1", "alice", "Alice"), "bob" to Triple("u2", "bob", "Bob"))

    private fun meJson(user: String, permissions: String = "") = users.getValue(user).let { (id, name, display) ->
        """{"kind":"user","id":"$id","username":"$name","displayName":"$display","name":"$display","permissions":[$permissions]}"""
    }

    private inner class Fixture {
        @kotlin.concurrent.Volatile
        var meStatus = HttpStatusCode.OK

        /** Who the next browser sign-in signs in as. */
        @kotlin.concurrent.Volatile
        var nextUser = "alice"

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

        fun app(
            sessions: SessionManager = this.sessions,
            offline: io.siggi.togethertunes.shared.offline.OfflineDatabases? = null,
            media: io.siggi.togethertunes.shared.offline.MediaStores? = null,
        ) = AppViewModel(
            serverList = list,
            tokens = tokens,
            sessions = sessions,
            playback = playback,
            scope = scope,
            newDebug = {
                DebugViewModel(list, tokens, sessions, playback, scope, "Test device", checker = ServerChecker(engine),
                    appLogin = { AppLogin(engine) })
            },
            deviceName = "Test device",
            checker = ServerChecker(engine),
            appLogin = { AppLogin(engine) },
            apiEngine = engine,
            offlineDatabases = offline,
            offlineMedia = media,
        )

        private fun MockRequestHandleScope.answer(request: HttpRequestData) = run {
            requests += request.method.value + " " + request.url.encodedPath
            val refused = """{"error":{"code":"not_authenticated","message":"Sign in first"}}"""
            // The token names its user ("tok-alice").
            val user = request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer tok-")
            when (request.url.encodedPath) {
                "/api/server-info" -> json(infoJson(request.url.host))
                "/api/oauth/token" -> json(
                    """{"access_token":"tok-$nextUser","token_type":"Bearer","expires_in":2592000,"user":${meJson(nextUser)}}""",
                )
                "/api/me" -> if (meStatus == HttpStatusCode.OK && user != null && user in users) {
                    json(meJson(user, if (user == "alice") "\"admin.users\"" else ""))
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

        suspend fun signIn(app: AppViewModel, address: String = "tunes.example", user: String = "alice"): AppScreen.Frame {
            val previous = (app.screen.value as? AppScreen.Frame)?.frame
            val servers = if (app.serversOpen.value) app.servers else await<AppScreen.SignIn>(app).servers
            awaitServers(servers) { !it.loading }
            nextUser = user
            onVm { servers.addServer(address) }
            awaitServers(servers) { it.signIn != null && !it.adding }
            onVm { servers.signInWithBrowser(BrowserFake()) }
            return await<AppScreen.Frame>(app) { it.frame !== previous }
        }

        suspend fun awaitServers(servers: ServersViewModel, ok: (ServersState) -> Boolean): ServersState =
            withContext(Dispatchers.Default) { withTimeout(5_000) { servers.state.first(ok) } }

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

    /** The offline database and both media stores of [userId] on [serverId] exist (on the real file system). */
    private class OfflineData(
        val dbs: io.siggi.togethertunes.shared.offline.OfflineDatabases,
        val stores: io.siggi.togethertunes.shared.offline.MediaStores,
    ) {
        private val files = stores.files

        /** Puts a file in each of the account's stores. */
        fun fill(serverId: String, userId: String) {
            for (kind in io.siggi.togethertunes.shared.offline.MediaStoreKind.entries) {
                // Another item in each store (the same file in both would be a duplicate, which the media check deletes).
                val dir = stores.accountDir(kind, serverId, userId) + "/item-" + kind.wire + "/1"
                files.createDirectories(dir)
                // Not through a temporary file: the frame's media check (running now) deletes those as leftovers.
                files.createSparse("$dir/audio.m4a", 3)
            }
        }

        /**
         * The database and each item's file. The pinned store's item may have been moved to the cache by then
         * (nothing pins it, so "Available offline" puts it where it belongs), so both stores count for it.
         */
        fun present(serverId: String, userId: String): List<Boolean> =
            listOf(files.exists(dbs.path(serverId, userId))) +
                io.siggi.togethertunes.shared.offline.MediaStoreKind.entries.map { item ->
                    io.siggi.togethertunes.shared.offline.MediaStoreKind.entries.any {
                        files.exists(stores.accountDir(it, serverId, userId) + "/item-" + item.wire + "/1/audio.m4a")
                    }
                }

        suspend fun awaitGone(serverId: String, userId: String) = withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (present(serverId, userId).any { it }) kotlinx.coroutines.delay(10) }
        }

        companion object {
            fun make(): OfflineData {
                val dir = io.siggi.togethertunes.shared.servers.testTempDir() + "/app-offline-" + kotlin.random.Random.nextLong(Long.MAX_VALUE)
                val files = io.siggi.togethertunes.shared.offline.platformMediaFileSystem()
                return OfflineData(
                    io.siggi.togethertunes.shared.offline.OfflineDatabases("$dir/db", io.siggi.togethertunes.shared.offline.testDriverFactory()),
                    io.siggi.togethertunes.shared.offline.MediaStores(io.siggi.togethertunes.shared.offline.MediaRoots("$dir/pinned", "$dir/cache"), files),
                )
            }
        }
    }

    @Test
    fun loggingOutDeletesTheAccountsOfflineDatabaseAndMedia() = runTest {
        val f = Fixture()
        val data = OfflineData.make()
        val app = f.app(offline = data.dbs, media = data.stores)
        f.onVm { app.start() }
        val frame = f.signIn(app).frame
        val s1 = f.list.state.value.servers.single().id
        data.fill(s1, "u1")
        assertEquals(listOf(true, true, true), data.present(s1, "u1"), "the database opened with the frame")
        // The account's download manager starts once its media store is checked, and stops when it logs out.
        withContext(Dispatchers.Default) { kotlinx.coroutines.withTimeout(10_000) { app.downloads.first { it != null } } }
        f.onVm { frame.account(AccountAction.LOG_OUT) }
        f.await<AppScreen.SignIn>(app)
        data.awaitGone(s1, "u1")
        assertEquals(null, app.downloads.value)
        f.onVm { app.close() }
        f.close()
    }

    @Test
    fun loggingOutOrRemovingTheServerDeletesTheAccountsPrefs() = runTest {
        val f = Fixture()
        val prefs = f.playback.prefs as MemoryKeyValueStore
        prefs.set("togethertunes.volume", "0.5")
        prefs.set("account.gone.u9.alone.state", "left behind by an earlier run")
        val app = f.app()
        f.onVm { app.start() }
        f.signIn(app)
        val s1 = f.list.state.value.servers.single().id
        // The start deleted the prefs of an account no longer in the list.
        awaitPrefs(prefs) { k -> k.none { it.startsWith("account.gone.") } }
        for (key in listOf("alone.state", "alone.away", "alone.recent", "alone.autoplay", "plays.queue", "appearance", "tt.upload.x")) {
            prefs.set("account.$s1.u1.$key", "{}")
        }

        // Bob on another server: his frame replaces Alice's.
        f.onVm { app.openServers() }
        f.signIn(app, "other.example", "bob")
        val s2 = f.list.state.value.servers.first { it.baseUrl == "https://other.example" }.id
        prefs.set("account.$s2.u2.alone.state", "{}")
        prefs.set("account.$s2.u2.appearance", "{}")

        // Alice logs out: her prefs go, Bob's and the device's stay.
        f.onVm { app.openServers() }
        f.onVm { app.servers.logOut(s1, "u1") }
        awaitPrefs(prefs) { k -> k.none { it.startsWith("account.$s1.") } }
        assertTrue("account.$s2.u2.alone.state" in prefs.keys)
        assertEquals("0.5", prefs.get("togethertunes.volume"))

        // Bob's server is removed (his frame in use): his prefs go too.
        f.onVm { app.servers.removeServer(s2) }
        f.await<AppScreen.SignIn>(app)
        awaitPrefs(prefs) { k -> k.none { it.startsWith("account.") } }
        withContext(Dispatchers.Default) { kotlinx.coroutines.delay(200) }
        // The device-wide prefs stay, the device id among them (play on several devices: kept across sign-outs).
        assertEquals(setOf("togethertunes.volume", AppViewModel.DEVICE_ID_KEY), prefs.keys.filter { !it.startsWith("togethertunes.window") }.toSet())
        f.onVm { app.close() }
        f.close()
    }

    private suspend fun awaitPrefs(prefs: MemoryKeyValueStore, ok: (Set<String>) -> Boolean) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { while (!ok(prefs.keys)) kotlinx.coroutines.delay(10) }
    }

    @Test
    fun a401KeepsTheOfflineDataAndRemovingTheServerDeletesIt() = runTest {
        val f = Fixture()
        val data = OfflineData.make()
        val app = f.app(offline = data.dbs, media = data.stores)
        f.onVm { app.start() }
        val frame = f.signIn(app).frame
        val s1 = f.list.state.value.servers.single().id
        data.fill(s1, "u1")
        f.meStatus = HttpStatusCode.Unauthorized
        f.onVm { frame.refreshLibrary() }
        val signIn = f.await<AppScreen.SignIn>(app)
        // Signed out by the server: the account stays (to sign in again) and so do its data.
        withContext(Dispatchers.Default) { kotlinx.coroutines.delay(100) }
        assertEquals(listOf(true, true, true), data.present(s1, "u1"))
        assertEquals("u1", f.list.state.value.servers.single().accounts.single().userId)
        f.onVm { signIn.servers.removeServer(s1) }
        data.awaitGone(s1, "u1")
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

    @Test
    fun switchesBetweenAccountsAndServersWithoutARestart() = runTest {
        val f = Fixture()
        val app = f.app()
        f.onVm { app.start() }
        val alice = f.signIn(app).frame
        val s1 = f.list.state.value.servers.single().id
        assertEquals(AccountKey(s1, "u1"), app.inUse.value)
        awaitFrame(alice) { it.user?.name == "Alice" }
        assertTrue(AccountAction.SERVERS in alice.state.value.accountMenu)

        // The account menu opens the screen over the frame: one server, Alice in use.
        f.onVm { alice.account(AccountAction.SERVERS) }
        assertTrue(app.serversOpen.value)
        val listed = f.awaitServers(app.servers) { it.servers.size == 1 && it.servers[0].inUse }
        assertEquals(listOf("Alice" to ServersViewModel.IN_USE), listed.servers.single().accounts.map { it.name to it.status })
        assertTrue(listed.servers.single().inUse)

        // Another server, signed in as Bob: his frame replaces hers, the screen closes.
        val bob = f.signIn(app, "other.example", "bob").frame
        val s2 = f.list.state.value.servers.first { it.baseUrl == "https://other.example" }.id
        assertEquals(AccountKey(s2, "u2"), app.inUse.value)
        assertEquals(false, app.serversOpen.value)
        assertEquals(s2, f.list.state.value.activeServerId)
        awaitFrame(bob) { it.user?.name == "Bob" }
        val both = f.awaitServers(app.servers) { st -> st.servers.size == 2 && st.servers.last().accounts.any { it.inUse } }
        assertEquals(
            listOf(listOf("Alice" to ServersViewModel.SIGNED_IN), listOf("Bob" to ServersViewModel.IN_USE)),
            both.servers.map { srv -> srv.accounts.map { it.name to it.status } },
        )

        // Back to Alice: her frame again, at the place she left it.
        f.onVm { app.openServers() }
        f.onVm { app.servers.choose(s1, "u1") }
        val aliceAgain = f.await<AppScreen.Frame>(app) { it.frame !== bob }.frame
        assertTrue(aliceAgain.nav === alice.nav, "Alice's place is kept")
        assertEquals(AccountKey(s1, "u1"), app.inUse.value)
        assertEquals(s1, f.list.state.value.activeServerId)
        awaitFrame(aliceAgain) { it.user?.name == "Alice" }

        // Log Bob out from the screen: he leaves the list, Alice stays in use.
        val logouts = f.requests.count { it == "POST /api/auth/logout" }
        f.onVm { app.servers.logOut(s2, "u2") }
        f.awaitServers(app.servers) { st -> !st.busy && st.servers.first { it.id == s2 }.accounts.isEmpty() }
        assertEquals(logouts + 1, f.requests.count { it == "POST /api/auth/logout" })
        assertEquals(null, f.tokens.tokens[s2 to "u2"])
        assertTrue(app.screen.value.let { it is AppScreen.Frame && it.frame === aliceAgain })

        // Rename, then remove the server in use: Alice is logged out and the sign-in shows, with the other server.
        f.onVm { app.servers.rename(s2, "  Other place ") }
        f.awaitServers(app.servers) { st -> st.servers.any { it.name == "Other place" } }
        f.onVm { app.servers.removeServer(s1) }
        val signIn = f.await<AppScreen.SignIn>(app)
        val left = f.awaitServers(signIn.servers) { st -> !st.busy && st.servers.size == 1 }
        assertEquals("Other place", left.servers.single().name)
        assertEquals(null, app.inUse.value)
        assertEquals(null, f.tokens.tokens[s1 to "u1"])
        assertEquals(logouts + 2, f.requests.count { it == "POST /api/auth/logout" })
        f.onVm { app.close() }
        f.close()
    }

    @Test
    fun linksOpenTheirScreenOnTheirServersAccountSwitchingWhereNeeded() = runTest {
        val f = Fixture()
        val app = f.app()
        f.onVm { app.start() }
        val alice = f.signIn(app).frame
        val s1 = f.list.state.value.servers.single().id
        f.onVm { app.openServers() }
        val bob = f.signIn(app, "other.example", "bob").frame
        val s2 = f.list.state.value.servers.first { it.baseUrl == "https://other.example" }.id
        assertEquals(AccountKey(s2, "u2"), app.inUse.value)

        // A link to the other server: Alice's frame opens on the item.
        var problem: String? = "not called"
        f.onVm { problem = app.openLink("togethertunes://tunes.example/items/i1") }
        assertEquals(null, problem)
        val aliceAgain = f.await<AppScreen.Frame>(app) { it.frame !== bob }.frame
        assertEquals(AccountKey(s1, "u1"), app.inUse.value)
        assertTrue(aliceAgain.nav === alice.nav, "her own place, with the link's screen on top")
        assertEquals(io.siggi.togethertunes.shared.nav.Route.Item("i1"), aliceAgain.nav.state.value.route)

        // A path, and the web URL of the server in use: the same frame shows it.
        f.onVm { problem = app.openLink("/search?q=road") }
        assertEquals(null, problem)
        assertEquals(io.siggi.togethertunes.shared.nav.Route.Search("road"), aliceAgain.nav.state.value.route)
        f.onVm { problem = app.openLink(" https://TUNES.example/liked ") }
        assertEquals(io.siggi.togethertunes.shared.nav.Route.Liked, aliceAgain.nav.state.value.route)
        assertTrue(app.screen.value.let { it is AppScreen.Frame && it.frame === aliceAgain })

        // What can't be opened says why, and nothing changes.
        f.onVm { problem = app.openLink("https://elsewhere.example/rooms/lounge") }
        assertEquals(AppViewModel.unknownServer("elsewhere.example"), problem)
        f.onVm { problem = app.openLink("https://tunes.example/api/me") }
        assertEquals(AppViewModel.NOT_A_LINK, problem)
        f.onVm { problem = app.openLink("lounge") }
        assertEquals(AppViewModel.NOT_A_LINK, problem)
        // The sign-in's redirect is the login launcher's: ignored.
        f.onVm { problem = app.openLink("togethertunes://auth/callback?code=x&state=y") }
        assertEquals(null, problem)
        assertEquals(io.siggi.togethertunes.shared.nav.Route.Liked, aliceAgain.nav.state.value.route)

        // A link handed over by the system: a problem shows as the alert's text until it is dismissed.
        f.onVm { app.openExternalLink("togethertunes://elsewhere.example/items/i2") }
        assertEquals(AppViewModel.unknownServer("elsewhere.example"), app.linkMessage.value)
        f.onVm { app.dismissLinkMessage() }
        assertEquals(null, app.linkMessage.value)

        // From Alice's Rooms tab, Bob's server: his frame opens on the playlist.
        f.onVm {
            aliceAgain.roomsList.showOpenLink()
            aliceAgain.roomsList.editOpenLink("https://other.example/playlists/p1")
            aliceAgain.roomsList.submitOpenLink()
        }
        assertEquals(null, aliceAgain.roomsList.state.value.openLink, "the dialog closed")
        val bobAgain = f.await<AppScreen.Frame>(app) { it.frame !== aliceAgain }.frame
        assertEquals(AccountKey(s2, "u2"), app.inUse.value)
        assertEquals(io.siggi.togethertunes.shared.nav.Route.Playlist("p1"), bobAgain.nav.state.value.route)
        f.onVm { app.close() }

        // A link the system hands over before the list is read (a cold start): it waits, then opens Alice's frame there.
        val cold = f.app()
        f.onVm {
            cold.openExternalLink("togethertunes://tunes.example/items/i3")
            cold.start()
        }
        val opened = f.await<AppScreen.Frame>(cold)
        assertEquals(AccountKey(s1, "u1"), cold.inUse.value)
        assertEquals(io.siggi.togethertunes.shared.nav.Route.Item("i3"), opened.frame.nav.state.value.route)
        assertEquals(null, cold.linkMessage.value)
        f.onVm { cold.close() }
        f.close()
    }

    @Test
    fun aLinkDuringTheStartOpensInTheOneFrameTheStartShows() = runTest {
        // A cold start by a link (Gate A9): the system hands the link over after the server list was read, while the
        // start still reads the account's token (the Keychain). The start shows one frame, on the link's screen; never
        // a frame that is replaced right after (the iOS item page stayed on the first frame's closed page, Loading…).
        val f = Fixture()
        val first = f.app()
        f.onVm { first.start() }
        f.signIn(first)
        f.onVm { first.close() }
        for (late in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val gated = object : TokenStore by f.tokens {
                override suspend fun get(serverId: String, userId: String): String? {
                    entered.complete(Unit)
                    release.await()
                    return f.tokens.get(serverId, userId)
                }
            }
            val app = f.app(SessionManager(f.list, gated, engine = f.engine))
            val frames = mutableListOf<FrameViewModel>()
            val watch = f.scope.launch(Dispatchers.Unconfined) {
                app.screen.collect { s -> if (s is AppScreen.Frame && frames.none { it === s.frame }) frames += s.frame }
            }
            f.onVm { app.start() }
            withContext(Dispatchers.Default) { withTimeout(5_000) { entered.await() } }
            val link = "togethertunes://tunes.example/items/i-$late"
            if (!late) f.onVm { app.openExternalLink(link) }
            release.complete(Unit)
            if (late) {
                f.await<AppScreen.Frame>(app)
                f.onVm { app.openExternalLink(link) }
            }
            val shown = f.await<AppScreen.Frame>(app).frame
            withContext(Dispatchers.Default) { withTimeout(5_000) { shown.nav.state.first { it.route == Route.Item("i-$late") } } }
            awaitFrame(shown) { it.user?.name == "Alice" }
            repeat(5) { withContext(f.dispatcher) { yield() } }
            assertTrue(app.screen.value.let { it is AppScreen.Frame && it.frame === shown }, "still that frame (late $late)")
            assertEquals(1, frames.size, "one frame (late $late)")
            assertEquals(null, app.linkMessage.value)
            watch.cancel()
            f.onVm { app.close() }
        }
        f.close()
    }

    @Test
    fun aRefusedAccountShowsSignedOutAndSignsInAgain() = runTest {
        val f = Fixture()
        val app = f.app()
        f.onVm { app.start() }
        val frame = f.signIn(app).frame
        awaitFrame(frame) { it.user?.name == "Alice" }
        f.meStatus = HttpStatusCode.Unauthorized
        f.onVm { frame.refreshLibrary() }
        val servers = f.await<AppScreen.SignIn>(app).servers
        val st = f.awaitServers(servers) { s -> s.servers.singleOrNull()?.accounts?.singleOrNull()?.signedIn == false }
        val account = st.servers.single().accounts.single()
        assertEquals(ServersViewModel.SIGNED_OUT, account.status)
        assertEquals(false, st.anySignedIn)

        // Its row signs in again (not a switch).
        f.onVm { servers.choose(account.serverId, account.userId) }
        val again = f.awaitServers(servers) { it.signIn != null }.signIn!!
        assertEquals("u1", again.again?.userId)
        assertTrue(again.hint.startsWith(ServersViewModel.SIGN_IN_AGAIN_AS))
        f.meStatus = HttpStatusCode.OK
        f.onVm { servers.signInWithBrowser(BrowserFake()) }
        val back = f.await<AppScreen.Frame>(app).frame
        awaitFrame(back) { it.user?.name == "Alice" }
        assertEquals(AccountKey(account.serverId, "u1"), app.inUse.value)
        f.onVm { app.close() }
        f.close()
    }

    @Test
    fun aBadAddressStaysOnTheListWithItsProblem() = runTest {
        val f = Fixture()
        val app = f.app()
        f.onVm { app.start() }
        val servers = f.await<AppScreen.SignIn>(app).servers
        f.awaitServers(servers) { !it.loading }
        f.onVm { servers.addServer("ftp://tunes.example") }
        val st = f.awaitServers(servers) { !it.adding && it.addError != null }
        assertEquals(null, st.signIn)
        assertTrue(st.servers.isEmpty())
        f.onVm { app.close() }
        f.close()
    }
}
