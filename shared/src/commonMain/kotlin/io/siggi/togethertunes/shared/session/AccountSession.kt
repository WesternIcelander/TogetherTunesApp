package io.siggi.togethertunes.shared.session

import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiAnswerObserver
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.BearerTokenSource
import io.siggi.togethertunes.shared.api.NotAuthenticatedException
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.listen.MEDIA_URLS_DEFAULT_TTL_SECONDS
import io.siggi.togethertunes.shared.listen.MediaUrlsFetcher
import io.siggi.togethertunes.shared.listen.SignedMediaUrls
import io.siggi.togethertunes.shared.listen.mediaUrls
import io.siggi.togethertunes.shared.offline.ServerReachability
import io.siggi.togethertunes.shared.room.RoomClient
import io.siggi.togethertunes.shared.auth.TokenStoreException
import io.siggi.togethertunes.shared.servers.SavedAccount
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListStorageException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Why an account is signed out. */
enum class SignedOutReason {
    /** The user signed out ([AccountSession.signOut]); the account is gone from the server list. */
    SIGNED_OUT,

    /** The server answered `401` with the token: it was revoked (Settings → Sessions) or expired there. */
    REJECTED,

    /** The token went unused for longer than its lifetime (known without asking the server, e.g. offline). */
    EXPIRED,

    /** The secure store has no token for the account (deleted, or its key is gone). */
    NO_TOKEN,
    ;

    companion object {
        /** The stored form ([SavedAccount.signedOut]); an unknown name counts as [REJECTED]. */
        fun of(name: String): SignedOutReason = entries.firstOrNull { it.name == name } ?: REJECTED
    }
}

/** Where an account's session stands. */
sealed interface SessionState {
    /**
     * Signed in. [me] is the last `GET /api/me` (`null` until it was loaded in this run of the app).
     * [expiresAt]: when the token expires if it isn't used again (epoch ms, the app's clock; the earliest
     * the server may expire it), or `null` when unknown.
     */
    data class SignedIn(val me: Me?, val expiresAt: Long?) : SessionState

    /** Signed out: the app offers "Sign in again" (except after [SignedOutReason.SIGNED_OUT]). */
    data class SignedOut(val reason: SignedOutReason) : SessionState
}

/** What [AccountSession.signOut] managed. */
data class SignOutResult(
    /**
     * The server revoked the token (or already had). `false`: it couldn't be reached or refused; the token
     * was deleted from this device anyway and stays listed in Settings → Sessions until it expires or is
     * revoked there.
     */
    val revokedOnServer: Boolean,
)

/**
 * The session of one signed-in account on one server (`../plan/docs/apps.md#logging-in`): its [api]
 * client, and the token's life.
 *
 * - **Expiry:** a bearer token expires after `expires_in` / `tokenIdleSeconds` seconds without use
 *   (sliding). Every answer the server gives to a request with the token (anything but `401`: the server
 *   accepted the token, and moved its expiry) slides [SessionState.SignedIn.expiresAt]; it is saved in
 *   the server list ([SavedAccount.tokenExpiresAt]) at most about once a minute, so an offline app knows it
 *   too. The server writes a token's last use at most once a minute, so the estimate is a minute early.
 * - **`401`** with the current token: the token is deleted and the account is marked signed out in the
 *   server list ([SavedAccount.signedOut]), but stays there for "Sign in again". So does a token that is
 *   certainly expired when the session opens or a request is about to go out ([SignedOutReason.EXPIRED]).
 * - **[signOut]:** `POST /api/auth/logout` with the token, then the token and the account are deleted.
 *
 * Get sessions from [SessionManager] (one per account). Nothing here logs; tokens stay out of every
 * `toString` and message (CLAUDE.md "Secrets").
 */
class AccountSession internal constructor(
    val serverId: String,
    val baseUrl: String,
    val userId: String,
    private val tokens: TokenStore,
    private val serverList: ServerList,
    /** The token's idle lifetime in seconds. */
    private val idleSeconds: Long,
    private val clock: () -> Long,
    private val engine: HttpClientEngine?,
    initial: SessionState,
) : AutoCloseable {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(initial)

    /** Where the session stands; platforms show "Sign in again" on [SessionState.SignedOut]. */
    val state: StateFlow<SessionState> = mutableState.asStateFlow()

    /** The expiry last saved in the server list (to save it only when it moved enough). */
    private var savedExpiresAt: Long? = (initial as? SessionState.SignedIn)?.expiresAt

    /**
     * Whether the server can be reached (PLAN.md A10 "Offline detection"): told by [api]'s requests and the room
     * sockets of [roomClient]; the app adds the device's network.
     */
    val reachability: ServerReachability = ServerReachability()

    /** The API client for this account; its requests carry the token while signed in. */
    val api: ApiClient = ApiClient(
        baseUrl,
        BearerTokenSource { currentToken() },
        engine,
        ApiAnswerObserver { status, sentToken -> onAnswer(status, sentToken) },
        reachability,
    )

    /** Whether [state] is signed in. */
    val isSignedIn: Boolean get() = state.value is SessionState.SignedIn

    /**
     * Whether the token expires within [seconds] if unused (for a warning while offline). `false` when
     * signed out or the expiry is unknown.
     */
    fun expiresWithin(seconds: Long): Boolean {
        val expiresAt = (state.value as? SessionState.SignedIn)?.expiresAt ?: return false
        return expiresAt - clock() <= seconds * 1000
    }

    /**
     * Loads `GET /api/me` and keeps it in [state] and the account's details (name, avatar) in the server
     * list. A `401` signs the account out (and is thrown, like every other [ApiException]).
     */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun refreshMe(): Me {
        val me = api.get<Me>(ME_PATH)
        mutex.withLock {
            val current = mutableState.value
            if (current is SessionState.SignedIn) mutableState.value = current.copy(me = me)
        }
        try {
            serverList.updateAccount(serverId, userId) {
                it.copy(username = me.username, displayName = me.displayName.ifEmpty { me.name }, avatarUrl = me.avatarUrl)
            }
        } catch (_: ServerListStorageException) {
            // The details are shown from [state]; the list gets them next time.
        }
        return me
    }

    /**
     * Signs out: `POST /api/auth/logout` with the token (which revokes exactly that token), then deletes the
     * token and removes the account from the server list. The account is removed even when the server
     * couldn't be reached ([SignOutResult.revokedOnServer] says so). Media and offline data of the account
     * are deleted by the offline stores (A10), which hook in here.
     */
    @Throws(TokenStoreException::class, ServerListStorageException::class, CancellationException::class)
    suspend fun signOut(): SignOutResult {
        val revoked = if (state.value is SessionState.SignedIn && tokens.get(serverId, userId) != null) {
            try {
                api.send(HttpMethod.Post, LOGOUT_PATH)
                true
            } catch (_: NotAuthenticatedException) {
                true // Already revoked or expired there.
            } catch (_: ApiException) {
                false
            }
        } else {
            true
        }
        mutex.withLock {
            serverList.removeAccount(serverId, userId)
            savedExpiresAt = null
            mutableState.value = SessionState.SignedOut(SignedOutReason.SIGNED_OUT)
        }
        return SignOutResult(revoked)
    }

    /**
     * A room socket for this account ([RoomClient]): authenticated with the token, and signed out
     * ([SignedOutReason.REJECTED]) when the socket's session ends (`kicked` `session_ended`, or the
     * token refused). Call [RoomClient.connect] to join; [RoomClient.close] to leave.
     */
    fun roomClient(
        room: String,
        mode: String = "listen",
        windowId: String? = null,
        device: io.siggi.togethertunes.shared.room.DeviceIdentity? = null,
    ): RoomClient =
        RoomClient(
            baseUrl = baseUrl,
            room = room,
            mode = mode,
            windowId = windowId,
            tokens = BearerTokenSource { currentToken() },
            engine = engine,
            onSessionEnded = { token -> signOutLocally(SignedOutReason.REJECTED, token) },
            reachability = reachability,
            device = device,
        )

    /**
     * Signed media URLs for this account's players that can't send headers (AVPlayer): the
     * [SignedMediaUrls] that fetch them with this session's token. When they are refused twice in a row
     * the session counts as refused ([mediaRefused]). [scope] must run on the players' thread.
     */
    fun signedMedia(scope: CoroutineScope, ttlSeconds: Int = MEDIA_URLS_DEFAULT_TTL_SECONDS): SignedMediaUrls =
        SignedMediaUrls(
            baseUrl = baseUrl,
            fetcher = MediaUrlsFetcher { itemId, ttl -> api.mediaUrls(itemId, ttl) },
            scope = scope,
            ttlSeconds = ttlSeconds,
            onRejected = { scope.launch { mediaRefused() } },
        )

    /**
     * The server refused this session somewhere other than the API (signed media URLs refused again after
     * new ones were fetched, `apps.md#signed-media-urls`): signed out like after a `401`
     * ([SignedOutReason.REJECTED]).
     */
    suspend fun mediaRefused() {
        try {
            signOutLocally(SignedOutReason.REJECTED, sentToken = null)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The state is updated even when the stores fail.
        }
    }

    /** After a new sign-in of this account ([SessionManager.signedIn]): signed in again. */
    internal suspend fun signedInAgain(me: Me, expiresAt: Long) = mutex.withLock {
        savedExpiresAt = expiresAt
        mutableState.value = SessionState.SignedIn(me, expiresAt)
    }

    /** The token for the next request: none while signed out, or once it certainly expired. */
    private suspend fun currentToken(): String? {
        val current = state.value as? SessionState.SignedIn ?: return null
        if (isCertainlyExpired(current.expiresAt)) {
            signOutLocally(SignedOutReason.EXPIRED, sentToken = null)
            return null
        }
        return tokens.get(serverId, userId)
    }

    private fun isCertainlyExpired(expiresAt: Long?): Boolean =
        expiresAt != null && clock() >= expiresAt + TOUCH_SLACK_MS

    private suspend fun onAnswer(status: Int, sentToken: String?) {
        if (sentToken == null) return
        try {
            if (status == 401) signOutLocally(SignedOutReason.REJECTED, sentToken) else slide()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Must not throw into the request (ApiAnswerObserver); the state is already updated.
        }
    }

    /** The server accepted the token just now: its expiry moved. */
    private suspend fun slide() {
        val expiresAt = clock() + idleSeconds * 1000 - TOUCH_SLACK_MS
        val save = mutex.withLock {
            val current = mutableState.value as? SessionState.SignedIn ?: return
            if (current.expiresAt == null || expiresAt > current.expiresAt) mutableState.value = current.copy(expiresAt = expiresAt)
            val saved = savedExpiresAt
            (saved == null || expiresAt - saved >= SAVE_EVERY_MS).also { if (it) savedExpiresAt = expiresAt }
        }
        if (save) {
            try {
                serverList.updateAccount(serverId, userId) { it.copy(tokenExpiresAt = expiresAt) }
            } catch (_: ServerListStorageException) {
                mutex.withLock { savedExpiresAt = null } // Try again on the next answer.
            }
        }
    }

    /**
     * Signs the account out without the server: deletes the token and marks the account for "Sign in again".
     * [sentToken]: the token a `401` came back for; only when it is still the stored one (not one a sign-in
     * stored meanwhile) does anything change.
     */
    private suspend fun signOutLocally(reason: SignedOutReason, sentToken: String?) = mutex.withLock {
        if (mutableState.value !is SessionState.SignedIn) return@withLock
        val stored = try {
            tokens.get(serverId, userId)
        } catch (_: TokenStoreException) {
            null
        }
        if (sentToken != null && stored != null && stored != sentToken) return@withLock
        mutableState.value = SessionState.SignedOut(reason)
        savedExpiresAt = null
        try {
            tokens.delete(serverId, userId)
        } catch (_: TokenStoreException) {
            // The token is useless anyway; the state says signed out.
        }
        try {
            serverList.updateAccount(serverId, userId) { it.copy(signedOut = reason.name, tokenExpiresAt = null) }
        } catch (_: ServerListStorageException) {
            // Shown from [state]; on the next start the token is missing, which signs out again.
        }
    }

    override fun close() = api.close()

    override fun toString(): String = "AccountSession(serverId=$serverId, userId=$userId, state=${state.value})"

    companion object {
        const val ME_PATH = "/api/me"
        const val LOGOUT_PATH = "/api/auth/logout"

        /** The server writes a token's last use at most once a minute, so its expiry may be this much earlier. */
        const val TOUCH_SLACK_MS = 60_000L

        /** How far the expiry must move before it is saved in the server list again. */
        const val SAVE_EVERY_MS = 60_000L

        /** A bearer token's idle lifetime when the server didn't say (30 days, the server's). */
        const val DEFAULT_IDLE_SECONDS = 30L * 24 * 60 * 60
    }
}
