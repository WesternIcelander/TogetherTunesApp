package io.siggi.togethertunes.shared.servers

import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.AppLoginInfo
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.auth.TokenStoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlin.random.Random

/**
 * An account signed in on a server. The token itself is never here: it lives in the platform's
 * secure store ([io.siggi.togethertunes.shared.auth.TokenStore]), keyed by the server's [SavedServer.id] and [userId].
 */
@Serializable
data class SavedAccount(
    val userId: String,
    val username: String = "",
    val displayName: String = "",
    val avatarUrl: String? = null,
    /**
     * When the token expires if it isn't used again (epoch ms, the app's clock; the earliest the server
     * may expire it), slid forward by the session on every request the server accepts. `null`: unknown.
     */
    val tokenExpiresAt: Long? = null,
    /**
     * Why the account needs to sign in again (a [io.siggi.togethertunes.shared.session.SignedOutReason]
     * name: the server rejected the token, it expired, or it was lost), or `null` while signed in.
     * The account stays in the list so the app can offer "Sign in again".
     */
    val signedOut: String? = null,
)

/** A server the user added. */
@Serializable
data class SavedServer(
    /** The app's own id for this entry (random; stays when the server's address changes). */
    val id: String,
    /** What the app shows for it: the address's host at first; the user may rename it. */
    val name: String,
    /** The server's `publicBaseUrl` (normalised). */
    val baseUrl: String,
    /** The server's icon (its site logo). */
    val iconUrl: String? = null,
    /** The server's version and `apiVersion` when last checked. */
    val version: String = "",
    val apiVersion: Int = 0,
    val appLogin: AppLoginInfo = AppLoginInfo(),
    /** The accounts signed in (or once signed in) on this server. */
    val accounts: List<SavedAccount> = emptyList(),
    /** The account in use on this server (one of [accounts]), or `null` (none signed in). */
    val activeAccountId: String? = null,
) {
    val activeAccount: SavedAccount? get() = accounts.firstOrNull { it.userId == activeAccountId }
}

/** Every server added, in the order they were added, and the one in use. */
@Serializable
data class ServerListState(
    val servers: List<SavedServer> = emptyList(),
    val activeServerId: String? = null,
) {
    val activeServer: SavedServer? get() = servers.firstOrNull { it.id == activeServerId }

    fun server(id: String): SavedServer? = servers.firstOrNull { it.id == id }
}

/** Where [ServerList] keeps its JSON: a file per platform ([FileServerListStorage]) or memory in tests. */
interface ServerListStorage {
    /** The stored text, or `null` when nothing was stored yet. */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun read(): String?

    /** Replaces the stored text (all or nothing). */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun write(text: String)
}

/** The server list couldn't be read or written. */
class ServerListStorageException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The servers the user added (several, each with its name, icon and accounts) and which one is in
 * use. Changes are saved through [storage] at once; [state] always shows the saved list.
 *
 * Call [load] once before anything else. A stored list that can't be read starts empty (the user adds
 * the server again) rather than keeping the app from starting.
 */
class ServerList(
    private val storage: ServerListStorage,
    /** When given, a removed server's or account's tokens are deleted from it first. */
    private val tokens: TokenStore? = null,
) {
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(ServerListState())

    val state: StateFlow<ServerListState> = mutableState.asStateFlow()

    /** Reads the stored list. */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun load() = mutex.withLock {
        val text = storage.read()
        val stored = if (text == null) {
            ServerListState()
        } else {
            try {
                ApiJson.decodeFromString(StoredServerList.serializer(), text).toState()
            } catch (_: SerializationException) {
                ServerListState()
            } catch (_: IllegalArgumentException) {
                ServerListState()
            }
        }
        mutableState.value = stored.withValidActive()
    }

    /**
     * Adds a checked server and makes it the one in use ([makeActive]; else it becomes the one in use only when
     * there is none). A server already in the list (same `publicBaseUrl`) isn't added twice: its details are
     * refreshed (and it becomes the one in use when [makeActive]).
     * [name]: the name to show; blank keeps an existing entry's name, or uses the address's host.
     */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun add(server: CheckedServer, name: String? = null, makeActive: Boolean = true): SavedServer = update { state ->
        val existing = state.servers.firstOrNull { it.baseUrl == server.baseUrl }
        val chosenName = name?.trim()?.takeIf { it.isNotEmpty() }
        val saved = (existing ?: SavedServer(id = newId(), name = "", baseUrl = server.baseUrl)).copy(
            name = chosenName ?: existing?.name ?: defaultName(server.baseUrl),
            iconUrl = server.info.iconUrl,
            version = server.info.version,
            apiVersion = server.info.apiVersion,
            appLogin = server.info.appLogin,
        )
        val servers = if (existing == null) state.servers + saved else state.servers.map { if (it.id == saved.id) saved else it }
        ServerListState(servers, if (makeActive) saved.id else state.activeServerId).withValidActive() to saved
    }

    /** Renames a server; a blank name goes back to the address's host. */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun rename(serverId: String, name: String) = change(serverId) {
        it.copy(name = name.trim().ifEmpty { defaultName(it.baseUrl) })
    }

    /**
     * Removes a server. When it was the one in use, the first remaining one is used. Its tokens are deleted
     * from [tokens] first (if that fails, nothing changes); its stored media are deleted by the offline stores.
     * (Signing out on the server is the session's job, before this.)
     */
    @Throws(ServerListStorageException::class, TokenStoreException::class, CancellationException::class)
    suspend fun remove(serverId: String) = update(beforeSave = { tokens?.deleteServer(serverId) }) { state ->
        val servers = state.servers.filter { it.id != serverId }
        ServerListState(servers, state.activeServerId).withValidActive() to Unit
    }

    /** Makes a server the one in use. */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun setActiveServer(serverId: String) = update { state ->
        require(state.server(serverId) != null) { "No server $serverId" }
        state.copy(activeServerId = serverId) to Unit
    }

    /**
     * Adds or refreshes an account on a server (after signing in, or a newer `GET /api/me`), and makes
     * it the account in use there when [makeActive].
     */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun putAccount(serverId: String, account: SavedAccount, makeActive: Boolean = true) = change(serverId) { server ->
        val accounts = if (server.accounts.any { it.userId == account.userId }) {
            server.accounts.map { if (it.userId == account.userId) account else it }
        } else {
            server.accounts + account
        }
        server.copy(accounts = accounts, activeAccountId = if (makeActive) account.userId else server.activeAccountId)
    }

    /**
     * Changes an account on a server with [transform] (the session's expiry and signed-out state, details
     * from `GET /api/me`). Returns the changed account, or `null` (nothing changed) when it isn't there.
     */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun updateAccount(serverId: String, userId: String, transform: (SavedAccount) -> SavedAccount): SavedAccount? = update { state ->
        val server = state.server(serverId)
        val account = server?.accounts?.firstOrNull { it.userId == userId }
        if (server == null || account == null) return@update state to null
        val changed = transform(account).copy(userId = userId)
        val servers = state.servers.map { s ->
            if (s.id != serverId) s else s.copy(accounts = s.accounts.map { if (it.userId == userId) changed else it })
        }
        state.copy(servers = servers) to changed
    }

    /** Removes an account from a server (signed out); when it was in use, none is. Its token is deleted from [tokens] first. */
    @Throws(ServerListStorageException::class, TokenStoreException::class, CancellationException::class)
    suspend fun removeAccount(serverId: String, userId: String) = change(serverId, beforeSave = { tokens?.delete(serverId, userId) }) { server ->
        server.copy(
            accounts = server.accounts.filter { it.userId != userId },
            activeAccountId = server.activeAccountId.takeIf { it != userId },
        )
    }

    /** Sets the account in use on a server (one of its accounts), or `null` for none. */
    @Throws(ServerListStorageException::class, CancellationException::class)
    suspend fun setActiveAccount(serverId: String, userId: String?) = change(serverId) { server ->
        require(userId == null || server.accounts.any { it.userId == userId }) { "No account $userId on $serverId" }
        server.copy(activeAccountId = userId)
    }

    private suspend fun change(
        serverId: String,
        beforeSave: suspend () -> Unit = {},
        transform: (SavedServer) -> SavedServer,
    ) = update(beforeSave) { state ->
        val server = state.server(serverId) ?: throw IllegalArgumentException("No server $serverId")
        val changed = transform(server)
        state.copy(servers = state.servers.map { if (it.id == serverId) changed else it }) to Unit
    }

    /** Applies [transform], runs [beforeSave], saves the result, and only then shows it in [state]. */
    private suspend fun <R> update(
        beforeSave: suspend () -> Unit = {},
        transform: (ServerListState) -> Pair<ServerListState, R>,
    ): R = mutex.withLock {
        val (next, result) = transform(mutableState.value)
        beforeSave()
        storage.write(ApiJson.encodeToString(StoredServerList.serializer(), StoredServerList.of(next)))
        mutableState.value = next
        result
    }

    private fun ServerListState.withValidActive(): ServerListState =
        if (activeServer != null) this else copy(activeServerId = servers.firstOrNull()?.id)

    /** The stored form; [version] leaves room for changes to it. */
    @Serializable
    private data class StoredServerList(
        val version: Int = 1,
        val servers: List<SavedServer> = emptyList(),
        val activeServerId: String? = null,
    ) {
        fun toState() = ServerListState(servers, activeServerId)

        companion object {
            fun of(state: ServerListState) = StoredServerList(servers = state.servers, activeServerId = state.activeServerId)
        }
    }

    companion object {
        /** The file name the apps keep the list under, in their own data folder. */
        const val FILE_NAME = "servers.json"

        /** A server's name before the user picks one: its host, with the port and path when it has them. */
        fun defaultName(baseUrl: String): String = baseUrl.substringAfter("://")

        private fun newId(): String = Random.nextBytes(16).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    }
}
