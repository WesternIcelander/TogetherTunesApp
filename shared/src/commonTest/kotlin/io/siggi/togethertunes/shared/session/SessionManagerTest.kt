package io.siggi.togethertunes.shared.session

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.NotAuthenticatedException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.ServerInfo
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.RecordingStore
import io.siggi.togethertunes.shared.servers.CheckedServer
import io.siggi.togethertunes.shared.servers.SavedAccount
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListTest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SessionManagerTest {
    private val base = "https://tt.example"
    private val idle = 2_592_000L
    private val day = 86_400_000L
    private val minute = 60_000L

    private val meJson = """{"kind":"user","id":"u1","username":"alice","displayName":"Alice A","roles":["admin"],"name":"Alice A","avatarUrl":"/avatars/u1.jpg?v=2"}"""

    private inner class Fixture(
        val handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { ok(it) },
    ) {
        var now = 1_000_000_000_000L
        val tokens = RecordingStore()
        val storage = ServerListTest.MemoryStorage()
        val list = ServerList(storage, tokens)
        val requests = mutableListOf<HttpRequestData>()
        val engine = MockEngine { request ->
            requests += request
            handler(request)
        }
        val manager = SessionManager(list, tokens, { now }, engine)
        lateinit var serverId: String

        suspend fun setUp(): Fixture {
            list.load()
            val info = ServerInfo("TogetherTunes", "1.0", 1, base, null, AppLoginInfo(tokenIdleSeconds = idle))
            serverId = list.add(CheckedServer(base, info, null)).id
            return this
        }

        fun account(userId: String = "u1"): SavedAccount? =
            list.state.value.server(serverId)?.accounts?.firstOrNull { it.userId == userId }
    }

    private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
        respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

    private fun MockRequestHandleScope.ok(request: HttpRequestData): HttpResponseData = when (request.url.encodedPath) {
        "/api/me" -> json(meJson)
        "/api/auth/logout" -> respond("", HttpStatusCode.NoContent)
        "/api/missing" -> json("""{"error":{"code":"item_not_found","message":"No such item"}}""", HttpStatusCode.NotFound)
        else -> json("{}")
    }

    private fun MockRequestHandleScope.unauthorized() =
        json("""{"error":{"code":"not_authenticated","message":"Sign in first"}}""", HttpStatusCode.Unauthorized)

    private fun result(token: String = "tok-1", user: Me = Me(kind = "user", id = "u1", username = "alice0", displayName = "Old name")) =
        AppLoginResult(token, idle, user)

    private val HttpRequestData.bearer: String? get() = headers[HttpHeaders.Authorization]

    // ---- After login ----

    @Test
    fun signedInStoresTokenAndLoadsMe() = runTest {
        val f = Fixture().setUp()
        val session = f.manager.signedIn(f.serverId, result())

        assertEquals("tok-1", f.tokens.tokens[f.serverId to "u1"])
        val request = f.requests.single()
        assertEquals("/api/me", request.url.encodedPath)
        assertEquals("Bearer tok-1", request.bearer)

        val state = assertIs<SessionState.SignedIn>(session.state.value)
        assertEquals("alice", state.me?.username)
        assertEquals(f.now + idle * 1000 - AccountSession.TOUCH_SLACK_MS, state.expiresAt)

        val account = f.account()!!
        assertEquals("alice", account.username)
        assertEquals("Alice A", account.displayName)
        assertEquals("/avatars/u1.jpg?v=2", account.avatarUrl)
        assertEquals(state.expiresAt, account.tokenExpiresAt)
        assertNull(account.signedOut)
        assertEquals("u1", f.list.state.value.server(f.serverId)?.activeAccountId)
        assertSame(session, f.manager.session(f.serverId, "u1"))
        assertSame(session, f.manager.activeSession())
    }

    @Test
    fun signedInOfflineUsesTheTokenResponsesUser() = runTest {
        val f = Fixture { throw RuntimeException("offline") }.setUp()
        val session = f.manager.signedIn(f.serverId, result())
        val state = assertIs<SessionState.SignedIn>(session.state.value)
        assertEquals("alice0", state.me?.username)
        assertEquals("Old name", f.account()?.displayName)
    }

    @Test
    fun signedInWithATokenRejectedAtOnce() = runTest {
        val f = Fixture { unauthorized() }.setUp()
        val e = assertFailsWith<NotAuthenticatedException> { f.manager.signedIn(f.serverId, result()) }
        assertEquals("not_authenticated", e.code)
        val session = f.manager.session(f.serverId, "u1")
        assertEquals(SessionState.SignedOut(SignedOutReason.REJECTED), session.state.value)
    }

    // ---- Sliding expiry ----

    @Test
    fun everyAcceptedAnswerSlidesTheExpiry() = runTest {
        val f = Fixture().setUp()
        val session = f.manager.signedIn(f.serverId, result())
        val first = (session.state.value as SessionState.SignedIn).expiresAt!!

        // A day later: a 200 slides it, and it is saved.
        f.now += day
        session.api.get<JsonObject>("/api/library")
        val slid = (session.state.value as SessionState.SignedIn).expiresAt!!
        assertEquals(first + day, slid)
        assertEquals(slid, f.account()?.tokenExpiresAt)

        // An error answer with the token still counts (the server accepted the token).
        f.now += day
        assertFailsWith<NotFoundException> { session.api.get<JsonObject>("/api/missing") }
        assertEquals(slid + day, (session.state.value as SessionState.SignedIn).expiresAt)

        // Saved at most about once a minute.
        val saved = f.account()?.tokenExpiresAt
        f.now += 10_000
        session.api.get<JsonObject>("/api/library")
        assertEquals(saved, f.account()?.tokenExpiresAt)
        assertEquals(saved!! + 10_000, (session.state.value as SessionState.SignedIn).expiresAt)
        f.now += minute
        session.api.get<JsonObject>("/api/library")
        assertEquals(saved + 10_000 + minute, f.account()?.tokenExpiresAt)
    }

    @Test
    fun requestsWithoutTokenOrAnswerDontSlide() = runTest {
        var fail = false
        val f = Fixture { if (fail) throw RuntimeException("offline") else ok(it) }.setUp()
        val session = f.manager.signedIn(f.serverId, result())
        val first = (session.state.value as SessionState.SignedIn).expiresAt
        f.now += day
        session.api.get<JsonObject>("/api/server-info", authenticated = false)
        fail = true
        assertFailsWith<NetworkException> { session.api.get<JsonObject>("/api/library") }
        assertEquals(first, (session.state.value as SessionState.SignedIn).expiresAt)
    }

    @Test
    fun expiresWithin() = runTest {
        val f = Fixture().setUp()
        val session = f.manager.signedIn(f.serverId, result())
        assertFalse(session.expiresWithin(7 * 86_400))
        f.now += 25 * day
        assertTrue(session.expiresWithin(7 * 86_400))
        assertFalse(session.expiresWithin(86_400))
    }

    // ---- 401 ----

    @Test
    fun unauthorizedSignsOutAndKeepsTheAccount() = runTest {
        var reject = false
        val f = Fixture { if (reject) unauthorized() else ok(it) }.setUp()
        val session = f.manager.signedIn(f.serverId, result())
        reject = true
        assertFailsWith<NotAuthenticatedException> { session.api.get<JsonObject>("/api/library") }

        assertEquals(SessionState.SignedOut(SignedOutReason.REJECTED), session.state.value)
        assertNull(f.tokens.tokens[f.serverId to "u1"])
        val account = f.account()!!
        assertEquals("REJECTED", account.signedOut)
        assertNull(account.tokenExpiresAt)

        // Nothing goes out with a token any more.
        assertFailsWith<NotAuthenticatedException> { session.api.get<JsonObject>("/api/library") }
        assertNull(f.requests.last().bearer)

        // Sign in again: the same session is signed in again with the new token.
        reject = false
        val again = f.manager.signedIn(f.serverId, result("tok-2"))
        assertSame(session, again)
        assertIs<SessionState.SignedIn>(session.state.value)
        assertNull(f.account()?.signedOut)
        assertEquals("Bearer tok-2", f.requests.last().bearer)
    }

    @Test
    fun unauthorizedForAnOlderTokenIsIgnored() = runTest {
        lateinit var f: Fixture
        var replace = false
        f = Fixture { request ->
            if (replace) {
                // A new sign-in stored another token while this request was out.
                f.tokens.put(f.serverId, "u1", "tok-new")
                unauthorized()
            } else {
                ok(request)
            }
        }.setUp()
        val session = f.manager.signedIn(f.serverId, result())
        replace = true
        assertFailsWith<NotAuthenticatedException> { session.api.get<JsonObject>("/api/library") }
        assertIs<SessionState.SignedIn>(session.state.value)
        assertEquals("tok-new", f.tokens.tokens[f.serverId to "u1"])
        assertNull(f.account()?.signedOut)
    }

    @Test
    fun unauthorizedWithoutTokenChangesNothing() = runTest {
        val f = Fixture { unauthorized() }.setUp()
        f.list.putAccount(f.serverId, SavedAccount("u1"))
        f.tokens.put(f.serverId, "u1", "tok-1")
        val session = f.manager.session(f.serverId, "u1")
        assertFailsWith<NotAuthenticatedException> { session.api.get<JsonObject>("/api/server-info", authenticated = false) }
        assertIs<SessionState.SignedIn>(session.state.value)
    }

    // ---- Opening a stored account ----

    @Test
    fun openingStoredAccounts() = runTest {
        val f = Fixture().setUp()
        val expiresAt = f.now + day
        f.list.putAccount(f.serverId, SavedAccount("ok", tokenExpiresAt = expiresAt))
        f.list.putAccount(f.serverId, SavedAccount("old", tokenExpiresAt = f.now - AccountSession.TOUCH_SLACK_MS))
        f.list.putAccount(f.serverId, SavedAccount("lost"))
        f.list.putAccount(f.serverId, SavedAccount("marked", signedOut = "REJECTED"))
        f.list.putAccount(f.serverId, SavedAccount("unknownExpiry"))
        for (u in listOf("ok", "old", "marked", "unknownExpiry")) f.tokens.put(f.serverId, u, "t-$u")

        assertEquals(SessionState.SignedIn(null, expiresAt), f.manager.session(f.serverId, "ok").state.value)
        assertEquals(SessionState.SignedIn(null, null), f.manager.session(f.serverId, "unknownExpiry").state.value)

        assertEquals(SessionState.SignedOut(SignedOutReason.EXPIRED), f.manager.session(f.serverId, "old").state.value)
        assertNull(f.tokens.tokens[f.serverId to "old"])
        assertEquals("EXPIRED", f.account("old")?.signedOut)

        assertEquals(SessionState.SignedOut(SignedOutReason.NO_TOKEN), f.manager.session(f.serverId, "lost").state.value)
        assertEquals("NO_TOKEN", f.account("lost")?.signedOut)

        assertEquals(SessionState.SignedOut(SignedOutReason.REJECTED), f.manager.session(f.serverId, "marked").state.value)

        assertFailsWith<IllegalArgumentException> { f.manager.session(f.serverId, "nobody") }
        assertTrue(f.requests.isEmpty())
    }

    @Test
    fun aTokenThatCertainlyExpiredIsNotSent() = runTest {
        val f = Fixture().setUp()
        val session = f.manager.signedIn(f.serverId, result())
        val expiresAt = (session.state.value as SessionState.SignedIn).expiresAt!!
        f.now = expiresAt + AccountSession.TOUCH_SLACK_MS
        session.api.get<JsonObject>("/api/library")
        assertNull(f.requests.last().bearer)
        assertEquals(SessionState.SignedOut(SignedOutReason.EXPIRED), session.state.value)
        assertNull(f.tokens.tokens[f.serverId to "u1"])
        assertEquals("EXPIRED", f.account()?.signedOut)
    }

    // ---- Sign-out ----

    @Test
    fun signOutRevokesThenDeletes() = runTest {
        val f = Fixture().setUp()
        val session = f.manager.signedIn(f.serverId, result())
        f.tokens.calls.clear()
        val requestsBefore = f.requests.size

        assertEquals(SignOutResult(revokedOnServer = true), session.signOut())

        val logout = f.requests.drop(requestsBefore).single()
        assertEquals(HttpMethod.Post, logout.method)
        assertEquals("/api/auth/logout", logout.url.encodedPath)
        assertEquals("Bearer tok-1", logout.bearer)
        assertEquals("delete ${f.serverId} u1", f.tokens.calls.last())
        assertNull(f.tokens.tokens[f.serverId to "u1"])
        assertNull(f.account())
        assertNull(f.list.state.value.server(f.serverId)?.activeAccountId)
        assertEquals(SessionState.SignedOut(SignedOutReason.SIGNED_OUT), session.state.value)
    }

    @Test
    fun signOutOfflineStillDeletes() = runTest {
        var offline = false
        val f = Fixture { if (offline) throw RuntimeException("offline") else ok(it) }.setUp()
        val session = f.manager.signedIn(f.serverId, result())
        offline = true
        assertEquals(SignOutResult(revokedOnServer = false), session.signOut())
        assertNull(f.tokens.tokens[f.serverId to "u1"])
        assertNull(f.account())
    }

    @Test
    fun signOutWithARevokedToken() = runTest {
        var reject = false
        val f = Fixture { if (reject) unauthorized() else ok(it) }.setUp()
        val session = f.manager.signedIn(f.serverId, result())
        reject = true
        assertEquals(SignOutResult(revokedOnServer = true), session.signOut())
        assertNull(f.account())
        assertEquals(SessionState.SignedOut(SignedOutReason.SIGNED_OUT), session.state.value)

        // A signed-out account ("Sign in again") is removed without asking the server.
        val f2 = Fixture().setUp()
        f2.list.putAccount(f2.serverId, SavedAccount("u1", signedOut = "REJECTED"))
        assertEquals(SignOutResult(true), f2.manager.session(f2.serverId, "u1").signOut())
        assertTrue(f2.requests.isEmpty())
        assertNull(f2.account())
    }
}
