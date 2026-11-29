package io.siggi.togethertunes.shared.auth

import io.siggi.togethertunes.shared.api.BearerTokenSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Where a token store keeps its tokens. The apps show a notice when it is [ENCRYPTED_FILE]
 * (CLAUDE.md "Secrets"): the desktop app's fallback when the system's credential store can't be used.
 */
enum class TokenStorageKind {
    /** The platform's secure store: Keychain, Android Keystore-backed storage, Credential Manager, libsecret. */
    SYSTEM,

    /**
     * An encrypted file whose key sits next to it in the app's data folder (desktop fallback). It keeps the
     * tokens out of plain sight, but anyone who can read the user's files can read them.
     */
    ENCRYPTED_FILE,
}

/**
 * The bearer tokens of the accounts the app is signed in to, in the platform's secure store (CLAUDE.md
 * "Secrets"). One token per account, keyed by the server list's id for the server
 * ([io.siggi.togethertunes.shared.servers.SavedServer.id]) and the account's user id.
 *
 * Implementations: `KeychainTokenStore` (Apple), `AndroidTokenStore.create` (Android Keystore), and on the
 * desktop `DesktopTokenStore.open` (macOS Keychain, Windows Credential Manager or libsecret, with an encrypted
 * file as the fallback). Tokens are never logged, and they aren't part of any exception message.
 */
interface TokenStore {
    /** Where the tokens are kept (for the notice about the desktop fallback). */
    val kind: TokenStorageKind

    /** The token of an account, or `null` when there is none. */
    @Throws(TokenStoreException::class, CancellationException::class)
    suspend fun get(serverId: String, userId: String): String?

    /** Stores (or replaces) the token of an account. */
    @Throws(TokenStoreException::class, CancellationException::class)
    suspend fun put(serverId: String, userId: String, token: String)

    /** Deletes the token of an account; nothing happens when there is none. */
    @Throws(TokenStoreException::class, CancellationException::class)
    suspend fun delete(serverId: String, userId: String)

    /** Deletes the tokens of every account on a server (the server was removed). */
    @Throws(TokenStoreException::class, CancellationException::class)
    suspend fun deleteServer(serverId: String)
}

/** The secure store failed (locked, unavailable, an OS error). The message never contains a token. */
class TokenStoreException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The token of one account as the [io.siggi.togethertunes.shared.api.ApiClient]'s token source. */
fun TokenStore.bearerTokenSource(serverId: String, userId: String): BearerTokenSource =
    BearerTokenSource { get(serverId, userId) }

/**
 * Keeps what [delegate] returned in memory, so the API client (which asks for the token on every request)
 * doesn't go to the OS store each time. All changes go through this object, so the copy stays right.
 */
class CachingTokenStore(private val delegate: TokenStore) : TokenStore {
    private val mutex = Mutex()
    private val cache = HashMap<Pair<String, String>, String?>()

    override val kind: TokenStorageKind get() = delegate.kind

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun get(serverId: String, userId: String): String? {
        val key = serverId to userId
        return mutex.withLock {
            if (cache.containsKey(key)) {
                cache[key]
            } else {
                delegate.get(serverId, userId).also { cache[key] = it }
            }
        }
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun put(serverId: String, userId: String, token: String) = locked {
        cache.remove(serverId to userId)
        delegate.put(serverId, userId, token)
        cache[serverId to userId] = token
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun delete(serverId: String, userId: String) = locked {
        cache.remove(serverId to userId)
        delegate.delete(serverId, userId)
        cache[serverId to userId] = null
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun deleteServer(serverId: String) = locked {
        cache.keys.removeAll { it.first == serverId }
        delegate.deleteServer(serverId)
    }

    private suspend fun locked(block: suspend () -> Unit) = mutex.withLock { block() }
}

/** Checks a token fits the platform stores (Windows Credential Manager takes at most 2560 bytes). */
internal fun checkTokenArguments(serverId: String, userId: String, token: String? = null) {
    require(serverId.isNotEmpty() && userId.isNotEmpty()) { "serverId and userId must not be empty" }
    require(serverId.none { it == '/' || it == '\n' } && userId.none { it == '\n' }) { "Invalid serverId or userId" }
    if (token != null) {
        require(token.isNotEmpty()) { "Empty token" }
        require(token.encodeToByteArray().size <= MAX_TOKEN_BYTES) { "Token too long" }
    }
}

internal const val MAX_TOKEN_BYTES = 2560
