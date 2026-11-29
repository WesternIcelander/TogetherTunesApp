package io.siggi.togethertunes.shared.session

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.hostWithPort
import io.siggi.togethertunes.shared.api.NotAuthenticatedException
import io.siggi.togethertunes.shared.api.model.ServerInfo
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.TokenStorageKind
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListStorage
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The session lifecycle against the live test server: sign in through the app login (consent played by a
 * cookie session of fixture user A), `GET /api/me`, the sliding expiry next to the server's own,
 * revocation from Settings → Sessions (`401` → "Sign in again"), signing in again, and signing out.
 */
class SessionLiveTest {
    private val base = TestServer.baseUrl

    private class MemoryStorage : ServerListStorage {
        var text: String? = null
        override suspend fun read() = text
        override suspend fun write(text: String) { this.text = text }
    }

    private class MemoryTokens : TokenStore {
        val tokens = HashMap<Pair<String, String>, String>()
        override val kind = TokenStorageKind.SYSTEM
        override suspend fun get(serverId: String, userId: String) = tokens[serverId to userId]
        override suspend fun put(serverId: String, userId: String, token: String) { tokens[serverId to userId] = token }
        override suspend fun delete(serverId: String, userId: String) { tokens.remove(serverId to userId) }
        override suspend fun deleteServer(serverId: String) { tokens.keys.removeAll { it.first == serverId } }
    }

    private fun origin(): String = Url(base).let { u -> "${u.protocol.name}://${u.hostWithPort}" }

    private suspend fun HttpClient.cookieSession(): String {
        val (username, password) = TestServer.user("A")
        val response = post("$base/api/auth/login") {
            header(HttpHeaders.Origin, origin())
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject { put("username", username); put("password", password) }.toString())
        }
        assertEquals(200, response.status.value, response.bodyAsText())
        return response.headers.getAll(HttpHeaders.SetCookie).orEmpty().map { it.substringBefore(';') }
            .single { it.startsWith("sid=") }
    }

    /** A whole app login as user A: Allow on the consent page, then the code exchange. */
    private suspend fun HttpClient.appLogin(cookie: String, info: ServerInfo, deviceName: String): AppLoginResult =
        AppLogin(OkHttp.create()).use { login ->
            val request = login.start(base, info.appLogin, AppLogin.APP_SCHEME_REDIRECT, deviceName)
            val params = Url(request.authorizeUrl).parameters
            val response = post("$base/api/oauth/authorize") {
                header(HttpHeaders.Origin, origin())
                header(HttpHeaders.Cookie, cookie)
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject {
                    for (name in params.names()) put(name, params[name])
                    put("decision", "allow")
                }.toString())
            }
            assertEquals(200, response.status.value, response.bodyAsText())
            val redirect = Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("redirect").jsonPrimitive.content
            login.finish(request, redirect)
        }

    /** The token's own entry in `GET /api/me/sessions` (the one marked `current`). */
    private suspend fun AccountSession.currentServerSession(): JsonObject =
        api.get<JsonObject>("/api/me/sessions").getValue("items").jsonArray.map { it.jsonObject }
            .single { it["current"]?.jsonPrimitive?.content == "true" }

    @Test
    fun lifecycle() = runBlocking {
        val checked = ServerChecker(OkHttp.create()).use { it.check(base) }
        val info = checked.info
        assertTrue(info.appLogin.tokenIdleSeconds > 0)
        val tokens = MemoryTokens()
        val list = ServerList(MemoryStorage(), tokens).apply { load() }
        val serverId = list.add(checked).id

        HttpClient(OkHttp) { followRedirects = false }.use { browser ->
            SessionManager(list, tokens, engine = OkHttp.create()).use { manager ->
                val cookie = browser.cookieSession()

                // Sign in: token stored, account added, GET /api/me loaded.
                val first = browser.appLogin(cookie, info, "Session test 1")
                assertEquals(info.appLogin.tokenIdleSeconds, first.expiresInSeconds)
                val session = manager.signedIn(serverId, first)
                val signedIn = assertIs<SessionState.SignedIn>(session.state.value)
                assertEquals(TestServer.user("A").first, signedIn.me?.username)
                val account = assertNotNull(list.state.value.server(serverId)?.activeAccount)
                assertEquals(first.user.id, account.userId)
                assertEquals(first.accessToken, tokens.tokens[serverId to account.userId])

                // The sliding expiry: our estimate is at most a minute before the server's, never after it.
                Thread.sleep(1100)
                val server = session.currentServerSession()
                assertEquals("Session test 1", server["label"]?.jsonPrimitive?.content)
                val serverExpiresAt = server.getValue("expiresAt").jsonPrimitive.long
                val ours = assertNotNull((session.state.value as SessionState.SignedIn).expiresAt)
                assertTrue(ours > signedIn.expiresAt!!, "slid: $ours > ${signedIn.expiresAt}")
                assertTrue(ours <= serverExpiresAt + 1000, "ours $ours, server's $serverExpiresAt")
                assertTrue(ours >= serverExpiresAt - AccountSession.TOUCH_SLACK_MS - 5000, "ours $ours, server's $serverExpiresAt")

                // Revoked in Settings → Sessions (the web, cookie session): the next request is a 401.
                val revoke = browser.delete("$base/api/me/sessions/${server.getValue("id").jsonPrimitive.content}") {
                    header(HttpHeaders.Origin, origin())
                    header(HttpHeaders.Cookie, cookie)
                }
                assertEquals(204, revoke.status.value, revoke.bodyAsText())
                assertFailsWith<NotAuthenticatedException> { session.refreshMe() }
                assertEquals(SessionState.SignedOut(SignedOutReason.REJECTED), session.state.value)
                assertNull(tokens.tokens[serverId to account.userId])
                assertEquals("REJECTED", list.state.value.server(serverId)?.activeAccount?.signedOut)

                // Sign in again: the same session, signed in with the new token.
                val second = browser.appLogin(cookie, info, "Session test 2")
                assertSame(session, manager.signedIn(serverId, second))
                assertIs<SessionState.SignedIn>(session.state.value)
                assertNull(list.state.value.server(serverId)?.activeAccount?.signedOut)
                assertEquals(first.user.id, session.refreshMe().id)

                // Sign out: the server revokes the token, then it and the account are gone here.
                assertEquals(SignOutResult(revokedOnServer = true), session.signOut())
                assertEquals(SessionState.SignedOut(SignedOutReason.SIGNED_OUT), session.state.value)
                assertTrue(tokens.tokens.isEmpty())
                assertNull(list.state.value.server(serverId)?.activeAccount)
                val old = browser.get("$base/api/me/sessions") { header(HttpHeaders.Authorization, "Bearer ${second.accessToken}") }
                assertEquals(401, old.status.value)
            }
        }
    }
}
