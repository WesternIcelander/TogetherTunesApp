package io.siggi.togethertunes.shared.session

import io.ktor.client.engine.HttpClientEngine
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NotAuthenticatedException
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.auth.TokenStoreException
import io.siggi.togethertunes.shared.servers.SavedAccount
import io.siggi.togethertunes.shared.servers.SavedServer
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListStorageException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/**
 * The sessions of the accounts in the [serverList], one [AccountSession] per account (so every part of
 * the app sees the same state and expiry).
 *
 * - [signedIn] finishes a sign-in (browser or code): stores the token, adds the account (or clears its
 *   "Sign in again" mark), and loads `GET /api/me`.
 * - [session] opens the session of an account already in the list, e.g. at app start.
 *
 * [clock]: epoch ms (tests pass their own). [engine]: tests pass Ktor's `MockEngine`; without one the
 * platform's engine is used.
 */
class SessionManager(
    private val serverList: ServerList,
    private val tokens: TokenStore,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val engine: HttpClientEngine? = null,
) : AutoCloseable {
    /** For Swift: the system clock and the platform's HTTP engine. */
    constructor(serverList: ServerList, tokens: TokenStore) : this(serverList, tokens, { Clock.System.now().toEpochMilliseconds() }, null)

    private val mutex = Mutex()
    private val sessions = HashMap<Pair<String, String>, AccountSession>()

    /**
     * Finishes signing in to the server [serverId] with [result] (from the app login or the device code
     * login): stores the token, puts the account in the server list as the one in use (signed in, with the
     * token's expiry from `expires_in`), and loads `GET /api/me`. Returns the account's session.
     *
     * When `GET /api/me` can't be loaded (no connection), the token response's `user` stands in for it; a
     * `401` there (the token was revoked at once) is thrown, with the session signed out.
     */
    @Throws(TokenStoreException::class, ServerListStorageException::class, ApiException::class, CancellationException::class)
    suspend fun signedIn(serverId: String, result: AppLoginResult): AccountSession {
        val server = server(serverId)
        val user = result.user
        require(user.id.isNotEmpty()) { "No user id" }
        val idle = result.expiresInSeconds.takeIf { it > 0 } ?: idleSeconds(server)
        val expiresAt = clock() + idle * 1000 - AccountSession.TOUCH_SLACK_MS
        val session = mutex.withLock {
            tokens.put(serverId, user.id, result.accessToken)
            val existing = server.accounts.firstOrNull { it.userId == user.id }
            serverList.putAccount(
                serverId,
                (existing ?: SavedAccount(user.id)).copy(
                    username = user.username,
                    displayName = user.displayName.ifEmpty { user.name },
                    avatarUrl = user.avatarUrl,
                    tokenExpiresAt = expiresAt,
                    signedOut = null,
                ),
            )
            val key = serverId to user.id
            val open = sessions[key]
            if (open != null && open.baseUrl == server.baseUrl) {
                open.signedInAgain(user, expiresAt)
                open
            } else {
                open?.close()
                newSession(server, user.id, idle, SessionState.SignedIn(user, expiresAt)).also { sessions[key] = it }
            }
        }
        try {
            session.refreshMe()
        } catch (e: NotAuthenticatedException) {
            throw e
        } catch (_: ApiException) {
            // Offline or a passing error: the token response's user stands in until the next refresh.
        }
        return session
    }

    /**
     * The session of the account [userId] on [serverId] (it must be in the server list). Opened once and
     * kept; signed out at once when the account is marked for "Sign in again", has no token in the store,
     * or its token certainly expired. Doesn't contact the server: call [AccountSession.refreshMe] for that.
     */
    @Throws(TokenStoreException::class, ServerListStorageException::class, CancellationException::class)
    suspend fun session(serverId: String, userId: String): AccountSession = mutex.withLock {
        val server = server(serverId)
        val account = server.accounts.firstOrNull { it.userId == userId }
            ?: throw IllegalArgumentException("No account $userId on $serverId")
        val key = serverId to userId
        sessions[key]?.let { if (it.baseUrl == server.baseUrl) return@withLock it else it.close() }

        val reason = when {
            account.signedOut != null -> SignedOutReason.of(account.signedOut)
            account.tokenExpiresAt != null && clock() >= account.tokenExpiresAt + AccountSession.TOUCH_SLACK_MS -> SignedOutReason.EXPIRED
            tokens.get(serverId, userId) == null -> SignedOutReason.NO_TOKEN
            else -> null
        }
        if (reason != null && account.signedOut == null) {
            tokens.delete(serverId, userId)
            serverList.updateAccount(serverId, userId) { it.copy(signedOut = reason.name, tokenExpiresAt = null) }
        }
        val initial = if (reason != null) SessionState.SignedOut(reason) else SessionState.SignedIn(null, account.tokenExpiresAt)
        newSession(server, userId, idleSeconds(server), initial).also { sessions[key] = it }
    }

    /** The session of the account in use on the server in use, or `null` when there is none. */
    @Throws(TokenStoreException::class, ServerListStorageException::class, CancellationException::class)
    suspend fun activeSession(): AccountSession? {
        val server = serverList.state.value.activeServer ?: return null
        val account = server.activeAccount ?: return null
        return session(server.id, account.userId)
    }

    /** Closes the sessions of a server that left the list (their HTTP clients); a server added again gets new ones. */
    suspend fun forgetServer(serverId: String) = mutex.withLock {
        val gone = sessions.keys.filter { it.first == serverId }
        for (key in gone) sessions.remove(key)?.close()
    }

    /** Closes every open session's HTTP client. */
    override fun close() {
        sessions.values.forEach { it.close() }
        sessions.clear()
    }

    private fun server(serverId: String): SavedServer =
        serverList.state.value.server(serverId) ?: throw IllegalArgumentException("No server $serverId")

    private fun idleSeconds(server: SavedServer): Long =
        server.appLogin.tokenIdleSeconds.takeIf { it > 0 } ?: AccountSession.DEFAULT_IDLE_SECONDS

    private fun newSession(server: SavedServer, userId: String, idle: Long, initial: SessionState) =
        AccountSession(server.id, server.baseUrl, userId, tokens, serverList, idle, clock, engine, initial)
}
