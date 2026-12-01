package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.signIn
import io.siggi.togethertunes.shared.servers.SavedAccount
import io.siggi.togethertunes.shared.servers.SavedServer
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.ServerListState
import io.siggi.togethertunes.shared.session.AccountSession
import io.siggi.togethertunes.shared.session.SessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** An account (signed in now or once) on a server, the way the servers screen lists it. */
data class ServerAccountRow(
    val serverId: String,
    val userId: String,
    /** The display name, else the username. */
    val name: String,
    val username: String,
    /** The account the app shows now (its frame). */
    val inUse: Boolean,
    /** Signed in (else it needs "Sign in again": refused, expired or its token lost). */
    val signedIn: Boolean,
    /** "In use", "Signed in" or "Signed out". */
    val status: String,
) {
    /** The letter avatar ([avatarLetter]) and its colour ([avatarColourIndex]). */
    val letter: String get() = avatarLetter(name)
    val colour: Int get() = avatarColourIndex(userId)
}

/** A server on the servers screen, with its accounts. */
data class ServerRow(
    val id: String,
    val name: String,
    /** Its address without the scheme (`tunes.example`, `example.com:8443/tunes`). */
    val address: String,
    val baseUrl: String,
    /** The server's icon (its site logo), or null. */
    val iconUrl: String?,
    /** The account in use is on this server. */
    val inUse: Boolean,
    val accounts: List<ServerAccountRow>,
)

/** Signing in to [server]: the two ways in, or the code screen ([code]) once chosen. */
data class ServersSignIn(
    val server: ServerRow,
    val choices: SignInChoices,
    /** Signing in again as this account (its "Sign in again"), or null for any account. */
    val again: ServerAccountRow? = null,
    val code: DeviceLoginViewModel? = null,
    val busy: Boolean = false,
    val error: String? = null,
) {
    /** The line under the server's name. */
    val hint: String
        get() = when {
            again != null -> ServersViewModel.SIGN_IN_AGAIN_AS + again.name + " (" + again.username + ")."
            server.accounts.any { it.signedIn } -> ServersViewModel.ANOTHER_ACCOUNT_HINT
            else -> ServersViewModel.SIGN_IN_HINT
        }
}

/** What the servers screen shows. */
data class ServersState(
    /** The server list is still being read. */
    val loading: Boolean = true,
    val servers: List<ServerRow> = emptyList(),
    /** Signing in to a server (shown instead of the list), or null. */
    val signIn: ServersSignIn? = null,
    /** "Add server" is checking an address. */
    val adding: Boolean = false,
    /** Why the address couldn't be added. */
    val addError: String? = null,
    /** A server or account change is running (the buttons wait). */
    val busy: Boolean = false,
    /** Why the last change failed. */
    val error: String? = null,
    /** How the last change went, when there's something to say (e.g. logged out only on this device). */
    val notice: String? = null,
) {
    /** Some account is signed in on some server (the screen can be closed to it, or it lists one to switch to). */
    val anySignedIn: Boolean get() = servers.any { s -> s.accounts.any { it.signedIn } }
}

/** The account the app shows (its frame): a server's id and the user's. */
data class AccountKey(val serverId: String, val userId: String)

/** What the servers screen asks of the app. */
interface ServersHost {
    /** Show [userId] on [serverId] now (its frame), without restarting: the account in use changes. */
    fun switchTo(serverId: String, userId: String)

    /** [serverId] was removed (the app leaves it if it was in use). */
    fun serverRemoved(serverId: String)
}

/**
 * The servers and accounts screen: every server added with the accounts signed in (or once signed in) on it and
 * which one the app shows ([inUse]); add a server, sign in on one (the browser, a code, or again for an account the
 * server signed out), switch to another account ([ServersHost.switchTo], no restart), log an account out, rename and
 * remove a server. It is the sign-in screen when no account is in use, and opens from the account menu otherwise.
 *
 * Runs on [scope] (the main thread). Texts are the screen's wording (no service names).
 */
class ServersViewModel(
    private val serverList: ServerList,
    private val sessions: SessionManager,
    private val scope: CoroutineScope,
    private val deviceName: String?,
    private val choices: SignInChoices,
    private val host: ServersHost,
    private val inUse: StateFlow<AccountKey?>,
    private val checker: ServerChecker = ServerChecker(),
    private val appLogin: () -> AppLogin = { AppLogin() },
    /** The HTTP engine of [signInWithToken]'s `/api/me` (null: the platform's). */
    private val apiEngine: HttpClientEngine? = null,
    /** Epoch ms (an account whose token certainly expired shows as signed out). */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutableState = MutableStateFlow(ServersState())

    /** What to show. */
    val state: StateFlow<ServersState> = mutableState.asStateFlow()

    private var signInJob: Job? = null
    private val watchJob: Job = scope.launch {
        combine(serverList.state, inUse) { list, key -> list to key }.collect { (list, key) ->
            val servers = rows(list, key)
            mutableState.value = mutableState.value.let { s ->
                s.copy(
                    loading = false,
                    servers = servers,
                    // The server or the account signing in again stays current (renamed, signed in meanwhile).
                    signIn = s.signIn?.let { si ->
                        val server = servers.firstOrNull { it.id == si.server.id }
                        if (server == null) {
                            si.code?.close()
                            null
                        } else {
                            si.copy(server = server, again = si.again?.let { a -> server.accounts.firstOrNull { it.userId == a.userId } ?: a })
                        }
                    },
                )
            }
        }
    }

    // ---- The list ----

    /** Back to the list as it is (the screen opens again): no sign-in, no messages. */
    fun reset() {
        cancelSignIn()
        mutableState.value = mutableState.value.copy(signIn = null, addError = null, error = null, notice = null)
    }

    /** "Add server": checks what was typed, adds it, and opens its sign-in. */
    fun addServer(input: String) {
        val s = mutableState.value
        if (s.adding || input.isBlank()) return
        mutableState.value = s.copy(adding = true, addError = null, error = null, notice = null)
        scope.launch {
            val saved = try {
                // Not made the one in use: that changes when an account on it is.
                serverList.add(checker.check(input.trim()), makeActive = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value = mutableState.value.copy(adding = false, addError = message(e))
                return@launch
            }
            mutableState.value = mutableState.value.copy(adding = false)
            openSignIn(saved.id, null)
        }
    }

    /** An account's row: switches to it, or signs in again when the server signed it out. */
    fun choose(serverId: String, userId: String) {
        val account = row(serverId, userId) ?: return
        if (!account.signedIn) {
            openSignIn(serverId, account)
            return
        }
        mutableState.value = mutableState.value.copy(error = null, notice = null)
        if (inUse.value != AccountKey(serverId, userId)) host.switchTo(serverId, userId)
    }

    /** "Sign in" on a server (another account, or the first). */
    fun signIn(serverId: String) = openSignIn(serverId, null)

    /** Log out [userId] on [serverId]: its token is revoked on the server and it leaves the list. */
    fun logOut(serverId: String, userId: String) {
        if (mutableState.value.busy) return
        busy {
            val result = session(serverId, userId)?.signOut()
            if (result != null && !result.revokedOnServer) mutableState.value = mutableState.value.copy(notice = NOT_REVOKED)
        }
    }

    /** Renames a server (a blank name goes back to its address). */
    fun rename(serverId: String, name: String) {
        if (mutableState.value.busy) return
        busy { serverList.rename(serverId, name) }
    }

    /**
     * Removes a server: each account signed in on it is logged out on the server first (where it can be reached),
     * then the server and its tokens leave the list.
     */
    fun removeServer(serverId: String) {
        if (mutableState.value.busy) return
        busy {
            val server = serverList.state.value.server(serverId) ?: return@busy
            var unrevoked = false
            for (a in server.accounts) {
                val session = session(serverId, a.userId) ?: continue
                if (!session.isSignedIn) continue
                try {
                    if (!session.signOut().revokedOnServer) unrevoked = true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    unrevoked = true
                }
            }
            serverList.remove(serverId)
            sessions.forgetServer(serverId)
            if (unrevoked) mutableState.value = mutableState.value.copy(notice = NOT_REVOKED)
            host.serverRemoved(serverId)
        }
    }

    // ---- Sign in ----

    /** Back from signing in to the list. */
    fun closeSignIn() {
        cancelSignIn()
        mutableState.value = mutableState.value.copy(signIn = null)
    }

    /** "Sign in" in the browser through [launcher] (Android's Custom Tabs, the desktop's loopback). */
    fun signInWithBrowser(launcher: AppLoginLauncher) {
        val si = mutableState.value.signIn ?: return
        if (si.busy) return
        val server = serverList.state.value.server(si.server.id) ?: return
        mutableState.value = mutableState.value.copy(signIn = si.copy(busy = true, error = null))
        signInJob?.cancel()
        signInJob = scope.launch {
            val result = try {
                val login = appLogin()
                try {
                    login.signIn(launcher, server.baseUrl, server.appLogin, deviceName)
                } finally {
                    login.close()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                signInFailed(message(e))
                return@launch
            }
            finishSignInNow(server.id, result)
        }
    }

    /** The server being signed in to, for a platform's own browser sign-in (Apple's `ASWebAuthenticationSession`). */
    fun signInServer(): SavedServer? = mutableState.value.signIn?.let { serverList.state.value.server(it.server.id) }

    /** The platform's own browser sign-in started (the page waits). */
    fun signInStarted() {
        val si = mutableState.value.signIn ?: return
        mutableState.value = mutableState.value.copy(signIn = si.copy(busy = true, error = null))
    }

    /** The browser sign-in done by the platform itself. */
    fun finishSignIn(result: AppLoginResult) {
        val si = mutableState.value.signIn ?: return
        scope.launch { finishSignInNow(si.server.id, result) }
    }

    /** The platform's browser sign-in failed or was cancelled. */
    fun signInFailed(message: String) {
        val si = mutableState.value.signIn ?: return
        mutableState.value = mutableState.value.copy(signIn = si.copy(busy = false, error = message))
    }

    /** "Sign in with a code": shows the code screen ([ServersSignIn.code]). */
    fun signInWithCode() {
        val si = mutableState.value.signIn ?: return
        val server = serverList.state.value.server(si.server.id) ?: return
        si.code?.close()
        val code = DeviceLoginViewModel(server.baseUrl, server.appLogin, deviceName, scope, onSignedIn = { result ->
            // Not inside the code screen's own job: finishing closes it.
            scope.launch { finishSignInNow(server.id, result) }
        })
        mutableState.value = mutableState.value.copy(signIn = si.copy(code = code, error = null))
        code.start()
    }

    /** Leaves the code screen (back to the two ways in). */
    fun cancelCode() {
        val si = mutableState.value.signIn ?: return
        si.code?.close()
        mutableState.value = mutableState.value.copy(signIn = si.copy(code = null))
    }

    /**
     * Debug scaffolding for agents' checks (the apps call it only in debug builds, from a launch argument): signs in
     * to the server being signed in to with an existing [token] (one the test server handed out), after
     * `GET /api/me` with it, as a browser sign-in would. The token is stored like any other and never shown.
     */
    fun signInWithToken(token: String) {
        val si = mutableState.value.signIn ?: return
        val server = serverList.state.value.server(si.server.id) ?: return
        mutableState.value = mutableState.value.copy(signIn = si.copy(busy = true, error = null))
        scope.launch {
            val me = try {
                ApiClient(server.baseUrl, { token }, apiEngine).use { it.request(HttpMethod.Get, ME_PATH, Me.serializer()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                signInFailed(message(e))
                return@launch
            }
            finishSignInNow(server.id, AppLoginResult(token, TOKEN_SECONDS, me))
        }
    }

    /** Stops everything (the app closes). */
    fun close() {
        cancelSignIn()
        watchJob.cancel()
    }

    // ---- Inside ----

    private fun openSignIn(serverId: String, again: ServerAccountRow?) {
        cancelSignIn()
        val server = mutableState.value.servers.firstOrNull { it.id == serverId }
            ?: rows(serverList.state.value, inUse.value).firstOrNull { it.id == serverId }
            ?: return
        mutableState.value = mutableState.value.copy(
            signIn = ServersSignIn(server, choices, again = again),
            addError = null,
            error = null,
            notice = null,
        )
    }

    private suspend fun finishSignInNow(serverId: String, result: AppLoginResult) {
        val session = try {
            sessions.signedIn(serverId, result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            signInFailed(message(e))
            return
        }
        val si = mutableState.value.signIn
        si?.code?.close()
        signInJob = null
        mutableState.value = mutableState.value.copy(signIn = null)
        host.switchTo(serverId, session.userId)
    }

    private fun cancelSignIn() {
        signInJob?.cancel()
        signInJob = null
        mutableState.value.signIn?.code?.close()
    }

    private fun busy(block: suspend () -> Unit) {
        mutableState.value = mutableState.value.copy(busy = true, error = null, notice = null)
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                mutableState.value = mutableState.value.copy(error = message(e))
            } finally {
                mutableState.value = mutableState.value.copy(busy = false)
            }
        }
    }

    private suspend fun session(serverId: String, userId: String): AccountSession? = try {
        sessions.session(serverId, userId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IllegalArgumentException) {
        null // Not in the list (any more).
    }

    private fun row(serverId: String, userId: String): ServerAccountRow? =
        mutableState.value.servers.firstOrNull { it.id == serverId }?.accounts?.firstOrNull { it.userId == userId }

    private fun rows(list: ServerListState, key: AccountKey?): List<ServerRow> = list.servers.map { s ->
        val accounts = s.accounts.map { a -> accountRow(s, a, key) }
        ServerRow(
            id = s.id,
            name = s.name,
            address = ServerList.defaultName(s.baseUrl),
            baseUrl = s.baseUrl,
            iconUrl = s.iconUrl,
            inUse = key?.serverId == s.id,
            accounts = accounts,
        )
    }

    private fun accountRow(s: SavedServer, a: SavedAccount, key: AccountKey?): ServerAccountRow {
        val expired = a.tokenExpiresAt != null && now() >= a.tokenExpiresAt + AccountSession.TOUCH_SLACK_MS
        val signedIn = a.signedOut == null && !expired
        val inUse = key == AccountKey(s.id, a.userId)
        return ServerAccountRow(
            serverId = s.id,
            userId = a.userId,
            name = a.displayName.ifEmpty { a.username }.ifEmpty { a.userId },
            username = a.username.ifEmpty { a.userId },
            inUse = inUse && signedIn,
            signedIn = signedIn,
            status = when {
                !signedIn -> SIGNED_OUT
                inUse -> IN_USE
                else -> SIGNED_IN
            },
        )
    }

    private fun message(e: Exception): String = e.message ?: ERROR

    companion object {
        const val ME_PATH = "/api/me" // not-ui

        /** [signInWithToken]'s token lifetime (the server's sliding idle time; only shown, never enforced here). */
        const val TOKEN_SECONDS = 2_592_000L

        const val TITLE = "Servers and accounts"
        const val ADD_SERVER = "Add server"
        const val SERVER_ADDRESS = "Server address"
        const val ADDRESS_HINT = "The address of a TogetherTunes server, or a link to one of its rooms."
        const val NO_SERVERS = "Add a server to start."
        const val NO_ACCOUNTS = "No account is signed in on this server."
        const val IN_USE = "In use"
        const val SIGNED_IN = "Signed in"
        const val SIGNED_OUT = "Signed out"
        const val SWITCH = "Switch"
        const val SIGN_IN = "Sign in"
        const val SIGN_IN_AGAIN = "Sign in again"
        const val SIGN_IN_ANOTHER = "Sign in to another account"
        const val LOG_OUT = "Log out"
        const val RENAME = "Rename"
        const val RENAME_SERVER = "Rename server"
        const val SERVER_NAME = "Name"
        const val SAVE = "Save"
        const val REMOVE_SERVER = "Remove server"
        const val REMOVE = "Remove"
        const val CANCEL = "Cancel"
        const val BACK = "Back"
        const val DONE = "Done"
        const val SIGN_IN_HINT = "Sign in with your account on this server."
        const val SIGN_IN_AGAIN_AS = "This account was signed out. Sign in again as "
        const val ANOTHER_ACCOUNT_HINT =
            "To sign in as someone else while the browser is signed in, choose \"Not you? Log out\" there first."
        const val NOT_REVOKED =
            "Logged out on this device. The server couldn't be reached, so the session may still be listed in its Settings, under Sessions."
        const val ERROR = "Something went wrong."

        /** "Log out alice on tunes.example?" */
        fun logOutQuestion(account: ServerAccountRow, server: ServerRow): String = "Log out " + account.name + " on " + server.name + "?"

        /** "Remove tunes.example?…" */
        fun removeQuestion(server: ServerRow): String =
            "Remove " + server.name + "? " + if (server.accounts.any { it.signedIn }) "Its accounts are logged out." else "You can add it again later."
    }
}
