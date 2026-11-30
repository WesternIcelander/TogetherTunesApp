package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.UuidV7Generator
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.auth.AppLoginLauncher
import io.siggi.togethertunes.shared.auth.AppLoginResult
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.auth.signIn
import io.siggi.togethertunes.shared.listen.ListenController
import io.siggi.togethertunes.shared.listen.ListenRoom
import io.siggi.togethertunes.shared.listen.SignedMediaUrls
import io.siggi.togethertunes.shared.listen.bearerMedia
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.room.RoomClient
import io.siggi.togethertunes.shared.room.RoomKick
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.servers.SavedServer
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.session.AccountSession
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.session.SessionState
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile

// The A3 debug screen (temporary scaffolding: A4's frame replaces it and keeps it in a debug menu): add
// a server, sign in, pick a room from `GET /api/rooms`, listen with the debug overlay, and play / pause /
// next where allowed. Every platform draws [DebugScreen]; the logic is here so it's the same everywhere.

/** A saved server on the debug screen. */
data class DebugServer(
    val id: String,
    val name: String,
    val baseUrl: String,
    /** The account in use (display name or username), or null when none signed in. */
    val account: String?,
    /** The account in use is signed in (else the server opens on "Sign in"). */
    val signedIn: Boolean,
)

/** A room from `GET /api/rooms`. */
data class DebugRoom(
    val id: String,
    val slug: String,
    val name: String,
    /** "public · 2 listening" and the like. */
    val details: String,
)

/** What the debug screen shows. */
sealed class DebugScreen {
    /** Starting (the server list is being read). */
    data object Loading : DebugScreen()

    /** The saved servers and "Add server". */
    data class Servers(
        val servers: List<DebugServer>,
        val busy: Boolean = false,
        val error: String? = null,
    ) : DebugScreen()

    /** Signing in to [server]: the two ways in, or the code screen ([code]) once chosen. */
    data class SignIn(
        val server: DebugServer,
        val choices: SignInChoices,
        val code: DeviceLoginViewModel? = null,
        val busy: Boolean = false,
        val error: String? = null,
    ) : DebugScreen()

    /** The rooms of [server]. */
    data class Rooms(
        val server: DebugServer,
        val rooms: List<DebugRoom>,
        val loading: Boolean = false,
        val error: String? = null,
    ) : DebugScreen()

    /** Listening in a room, with the debug overlay ([debugLines]). */
    data class Listening(
        val server: DebugServer,
        val roomName: String,
        val connected: Boolean,
        /** The current entry ("Title – Artist"), or null when idle. */
        val title: String?,
        /** The timeline's state ([TimelineState]). */
        val timelineState: String,
        /** May play, pause and skip (`you.canSkip`, not restricted). */
        val canControl: Boolean,
        /** Another window of this person holds the sound ("Move player here"). */
        val soundElsewhere: Boolean,
        val audioOnly: Boolean,
        /** The audio-only toggle is shown (not in an audio-only room). */
        val audioOnlyToggle: Boolean,
        val debugLines: List<String>,
        /** Why the room connection stopped for good, or a refused control. */
        val error: String? = null,
    ) : DebugScreen() {
        val playing: Boolean get() = timelineState == TimelineState.PLAYING
    }
}

/**
 * The room connection the debug screen listens on ([RoomClient] in the apps; tests pass a fake).
 */
interface DebugRoomConnection : ListenRoom {
    val kicked: StateFlow<RoomKick?>

    fun connect()

    /** Sends a message without waiting for a reply; `false` when not connected. */
    suspend fun send(msg: JsonObject): Boolean

    fun close()
}

/** Opens a [DebugRoomConnection] for an account: [room] (slug or id) with this window's [windowId]. */
fun interface DebugRoomOpener {
    fun open(session: AccountSession, room: String, windowId: String): DebugRoomConnection
}

/** How the platform plays: its players and what they can do. */
class DebugPlayback(
    val players: PlatformPlayerFactory,
    /**
     * The players' thread (every [ListenController] call runs there): null means the view model's own
     * scope (the main thread on Apple and Android); desktop passes the mpv player thread.
     */
    val dispatcher: CoroutineDispatcher? = null,
    /** The players can't send headers (AVPlayer): signed media URLs ([SignedMediaUrls]). */
    val signedUrls: Boolean = false,
    val maxGain: Double = 1.0,
    val canPlay: (mimeType: String) -> Boolean = { true },
    /** Where the listen choices (audio only, mode per room) are remembered. */
    val prefs: KeyValueStore? = null,
)

/**
 * The debug screen ([DebugScreen]): servers ([ServerList], [ServerChecker]), sign-in (the browser through
 * [signInWithBrowser] / [finishSignIn], or a code through [DeviceLoginViewModel]), the rooms of
 * `GET /api/rooms`, and a [ListenController] on the platform's players for the room joined.
 *
 * Call [start] once. Everything runs on [scope] (the main thread); the listen controller runs on
 * [DebugPlayback.dispatcher]. The texts are debug scaffolding (English, no service names).
 */
class DebugViewModel(
    private val serverList: ServerList,
    private val tokens: TokenStore,
    private val sessions: SessionManager,
    private val playback: DebugPlayback,
    private val scope: CoroutineScope,
    private val deviceName: String?,
    private val choices: SignInChoices = SignInChoices(leadWithCode = false),
    private val checker: ServerChecker = ServerChecker(),
    private val appLogin: () -> AppLogin = { AppLogin() },
    private val openRoom: DebugRoomOpener = DebugRoomOpener { session, room, windowId ->
        RoomClientConnection(session.roomClient(room, windowId = windowId))
    },
    /** The HTTP engine of [signInWithToken]'s `/api/me` (null: the platform's). */
    private val apiEngine: HttpClientEngine? = null,
) {
    private var ownsScope = false

    /**
     * For Swift: the server list in the file [serverListPath], [tokens] (the Keychain), and its own
     * main-thread scope ([MainScope]), which [close] ends. Players run on the main thread.
     */
    constructor(
        serverListPath: String,
        tokens: TokenStore,
        players: PlatformPlayerFactory,
        signedUrls: Boolean,
        canPlay: (String) -> Boolean,
        prefs: KeyValueStore?,
        deviceName: String?,
    ) : this(
        serverList = ServerList(FileServerListStorage(serverListPath), tokens),
        tokens = tokens,
        playback = DebugPlayback(players, null, signedUrls, 1.0, canPlay, prefs),
        scope = MainScope(),
        deviceName = deviceName,
    ) {
        ownsScope = true
    }

    private constructor(
        serverList: ServerList,
        tokens: TokenStore,
        playback: DebugPlayback,
        scope: CoroutineScope,
        deviceName: String?,
    ) : this(serverList, tokens, SessionManager(serverList, tokens), playback, scope, deviceName)

    private val _state = MutableStateFlow<DebugScreen>(DebugScreen.Loading)

    /** What to show. */
    val state: StateFlow<DebugScreen> = _state.asStateFlow()

    private val windowId = UuidV7Generator().next()
    private var signInJob: Job? = null
    private var sessionJob: Job? = null
    private var listening: Listening? = null

    private class Listening(
        val room: DebugRoomConnection,
        val playerScope: CoroutineScope,
        val jobs: MutableList<Job> = mutableListOf(),
        var controller: ListenController? = null,
        var signed: SignedMediaUrls? = null,
    )

    @Volatile
    private var mediaToken: String? = null

    /** Reads the server list; opens the server in use when its account is signed in. */
    fun start() {
        scope.launch {
            try {
                serverList.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = DebugScreen.Servers(servers(), error = message(e))
                return@launch
            }
            val active = serverList.state.value.activeServer
            val account = active?.activeAccount
            if (active != null && account != null && account.signedOut == null) {
                openServerNow(active.id)
            } else {
                showServers()
            }
        }
    }

    // ---- Servers ----

    /** "Add server": checks what was typed and opens the server (sign in). */
    fun addServer(input: String) {
        val current = _state.value as? DebugScreen.Servers ?: return
        if (current.busy) return
        _state.value = current.copy(busy = true, error = null)
        scope.launch {
            val saved = try {
                serverList.add(checker.check(input.trim()))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = DebugScreen.Servers(servers(), error = message(e))
                return@launch
            }
            openServerNow(saved.id)
        }
    }

    /** Opens a saved server: its rooms when signed in, else "Sign in". */
    fun openServer(serverId: String) {
        scope.launch { openServerNow(serverId) }
    }

    /** Removes a saved server (and its tokens). */
    fun removeServer(serverId: String) {
        scope.launch {
            try {
                serverList.remove(serverId)
                showServers()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = DebugScreen.Servers(servers(), error = message(e))
            }
        }
    }

    /** Back: from listening to the rooms, from anything else to the servers. */
    fun back() {
        when (_state.value) {
            is DebugScreen.Listening -> leave()
            is DebugScreen.SignIn, is DebugScreen.Rooms -> {
                cancelSignIn()
                sessionJob?.cancel()
                showServers()
            }
            else -> Unit
        }
    }

    // ---- Sign in ----

    /** "Sign in" in the browser through [launcher] (Android's Custom Tabs, the desktop's loopback). */
    fun signInWithBrowser(launcher: AppLoginLauncher) {
        val s = _state.value as? DebugScreen.SignIn ?: return
        if (s.busy) return
        val server = serverList.state.value.server(s.server.id) ?: return
        _state.value = s.copy(busy = true, error = null)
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

    /** The browser sign-in done by the platform itself (Apple's `ASWebAuthenticationSession`). */
    fun finishSignIn(result: AppLoginResult) {
        val s = _state.value as? DebugScreen.SignIn ?: return
        scope.launch { finishSignInNow(s.server.id, result) }
    }

    /** The platform's browser sign-in failed or was cancelled. */
    fun signInFailed(message: String) {
        val s = _state.value as? DebugScreen.SignIn ?: return
        _state.value = s.copy(busy = false, error = message)
    }

    /**
     * Debug scaffolding for agents' checks (the apps call it only in debug builds, from a launch argument): signs
     * in to the server on the sign-in screen with an existing [token] (e.g. one the test server handed out),
     * after `GET /api/me` with it, as a browser sign-in would. The token is stored like any other and never shown.
     */
    fun signInWithToken(token: String) {
        val s = _state.value as? DebugScreen.SignIn ?: return
        val server = serverList.state.value.server(s.server.id) ?: return
        _state.value = s.copy(busy = true, error = null)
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

    /** The server in sign-in, for a platform's own browser sign-in. */
    fun signInServer(): SavedServer? = (_state.value as? DebugScreen.SignIn)?.let { serverList.state.value.server(it.server.id) }

    /** "Sign in with a code": shows the code screen ([DebugScreen.SignIn.code]). */
    fun signInWithCode() {
        val s = _state.value as? DebugScreen.SignIn ?: return
        val server = serverList.state.value.server(s.server.id) ?: return
        s.code?.close()
        val code = DeviceLoginViewModel(server.baseUrl, server.appLogin, deviceName, scope, onSignedIn = { result ->
            // Not inside the code screen's own job: finishing closes it.
            scope.launch { finishSignInNow(server.id, result) }
        })
        _state.value = s.copy(code = code, error = null)
        code.start()
    }

    /** Leaves the code screen (back to the two ways in). */
    fun cancelCode() {
        val s = _state.value as? DebugScreen.SignIn ?: return
        s.code?.close()
        _state.value = s.copy(code = null)
    }

    // ---- Rooms ----

    /** Loads the rooms again. */
    fun refreshRooms() {
        val s = _state.value as? DebugScreen.Rooms ?: return
        scope.launch { loadRooms(s.server.id) }
    }

    /** Signs the account in use out (the token is revoked) and goes back to the servers. */
    fun signOut() {
        val s = _state.value as? DebugScreen.Rooms ?: return
        scope.launch {
            sessionJob?.cancel()
            try {
                session(s.server.id)?.signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Removed from the list anyway where possible.
            }
            showServers()
        }
    }

    /** Joins [room] (slug or id) and listens. */
    fun join(room: DebugRoom) {
        val s = _state.value as? DebugScreen.Rooms ?: return
        scope.launch {
            val session = session(s.server.id) ?: return@launch
            mediaToken = readToken(session)
            val connection = openRoom.open(session, room.slug.ifEmpty { room.id }, windowId)
            val playerScope = playback.dispatcher?.let { CoroutineScope(SupervisorJob() + it) } ?: scope
            val l = Listening(connection, playerScope)
            listening = l
            _state.value = DebugScreen.Listening(
                server = s.server, roomName = room.name, connected = false, title = null,
                timelineState = TimelineState.IDLE, canControl = false, soundElsewhere = false,
                audioOnly = false, audioOnlyToggle = false, debugLines = emptyList(),
            )
            onPlayerThread(l) { startController(l, session) }
            connection.connect()
        }
    }

    // ---- Listening ----

    /** Play (where allowed; the server enforces it). */
    fun play() = control("play")

    /** Pause. */
    fun pause() = control("pause")

    /** Next (skip the current entry). */
    fun next() = control("next")

    /** "Move player here": this window takes the person's sound. */
    fun moveSoundHere() {
        val l = listening ?: return
        onPlayerThread(l) { l.controller?.moveSoundHere() }
    }

    /** The video / audio-only switch. */
    fun setAudioOnly(on: Boolean) {
        val l = listening ?: return
        onPlayerThread(l) { l.controller?.setAudioOnly(on) }
    }

    /** The app came to the foreground: measure the clock again. */
    fun onForeground() {
        val l = listening ?: return
        onPlayerThread(l) { l.controller?.onForeground() }
    }

    /** Leaves the room (back to the rooms). */
    fun leave() {
        val s = _state.value as? DebugScreen.Listening
        stopListening()
        if (s != null) {
            _state.value = DebugScreen.Rooms(s.server, emptyList(), loading = true)
            scope.launch { loadRooms(s.server.id) }
        }
    }

    /** Stops everything (the screen goes away); with the Swift constructor also ends its scope. */
    fun close() {
        stopListening()
        cancelSignIn()
        sessionJob?.cancel()
        checker.close()
        if (ownsScope) {
            sessions.close()
            scope.cancel()
        }
    }

    // ---- Internals ----

    private fun control(type: String) {
        val l = listening ?: return
        scope.launch {
            val sent = try {
                l.room.send(buildJsonObject { put("type", type) })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!sent) updateListening { it.copy(error = NOT_CONNECTED) }
        }
    }

    /** On the players' thread: the controller, then its flows into [state]. */
    private fun startController(l: Listening, session: AccountSession) {
        if (listening !== l) return
        val signed = if (playback.signedUrls) session.signedMedia(l.playerScope) else null
        val controller = ListenController(
            room = l.room,
            players = playback.players,
            media = signed?.let { it::media } ?: bearerMedia(session.baseUrl) { mediaToken },
            scope = l.playerScope,
            prefs = playback.prefs,
            canPlay = playback.canPlay,
            maxGain = playback.maxGain,
            mediaFailed = signed?.let { it::failed },
        )
        signed?.onChange = controller::refreshSources
        l.signed = signed
        l.controller = controller
        controller.start()
        l.jobs += scope.launch {
            combine(l.room.state, l.room.kicked, controller.debug, controller.audioOnly, controller.audioOnlyToggle) { state, kicked, debug, audioOnly, toggle ->
                Snapshot(state, kicked, debug.lines(), debug.connected, audioOnly, toggle)
            }.collect { snap -> applySnapshot(l, snap) }
        }
        // A new token after signing in again (or none after a 401): the media follow it.
        l.jobs += scope.launch {
            session.state.drop(1).collect { st ->
                mediaToken = if (st is SessionState.SignedIn) readToken(session) else null
                if (st is SessionState.SignedOut) {
                    updateListening { it.copy(error = SIGNED_OUT) }
                }
            }
        }
    }

    private class Snapshot(
        val state: RoomState?,
        val kicked: RoomKick?,
        val lines: List<String>,
        val connected: Boolean,
        val audioOnly: Boolean,
        val toggle: AudioOnlyToggle,
    )

    private fun applySnapshot(l: Listening, snap: Snapshot) {
        if (listening !== l) return
        val st = snap.state
        val you = st?.room?.you
        val item = st?.current?.item
        updateListening { cur ->
            cur.copy(
                roomName = st?.room?.name ?: cur.roomName,
                connected = snap.connected,
                title = item?.let { i -> if (i.artist.isNullOrEmpty()) i.title else i.title + " – " + i.artist },
                timelineState = st?.timeline?.state ?: cur.timelineState,
                canControl = you != null && you.canSkip && you.restriction == null,
                soundElsewhere = l.room.soundHolder.value == SoundHolder.ELSEWHERE,
                audioOnly = snap.audioOnly,
                audioOnlyToggle = snap.toggle.shown && snap.toggle.enabled,
                debugLines = snap.lines,
                error = snap.kicked?.let { KICKED_PREFIX + it.reason } ?: cur.error?.takeIf { it == SIGNED_OUT },
            )
        }
    }

    private inline fun updateListening(transform: (DebugScreen.Listening) -> DebugScreen.Listening) {
        val cur = _state.value as? DebugScreen.Listening ?: return
        _state.value = transform(cur)
    }

    private fun stopListening() {
        val l = listening ?: return
        listening = null
        for (j in l.jobs) j.cancel()
        onPlayerThread(l) {
            l.controller?.close()
            l.signed?.clear()
            l.room.close()
            if (l.playerScope !== scope) l.playerScope.cancel()
        }
    }

    private fun onPlayerThread(l: Listening, block: () -> Unit) {
        if (l.playerScope === scope) {
            block()
        } else {
            l.playerScope.launch { block() }
        }
    }

    private suspend fun openServerNow(serverId: String) {
        cancelSignIn()
        sessionJob?.cancel()
        val server = serverList.state.value.server(serverId) ?: return showServers()
        try {
            serverList.setActiveServer(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Only which one is in use; the screen opens anyway.
        }
        val session = session(serverId)
        if (session != null && session.isSignedIn) {
            _state.value = DebugScreen.Rooms(row(server), emptyList(), loading = true)
            watchSession(session)
            loadRooms(serverId)
        } else {
            val error = (session?.state?.value as? SessionState.SignedOut)?.let { SIGN_IN_AGAIN }
            _state.value = DebugScreen.SignIn(row(server), choices, error = error)
        }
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
        (_state.value as? DebugScreen.SignIn)?.code?.close()
        val server = serverList.state.value.server(serverId) ?: return showServers()
        _state.value = DebugScreen.Rooms(row(server), emptyList(), loading = true)
        watchSession(session)
        loadRooms(serverId)
    }

    /** While the rooms show: a session signed out (a `401`) goes back to "Sign in". */
    private fun watchSession(session: AccountSession) {
        sessionJob?.cancel()
        sessionJob = scope.launch {
            session.state.collect { st ->
                if (st is SessionState.SignedOut && _state.value is DebugScreen.Rooms) {
                    val server = serverList.state.value.server(session.serverId)
                    if (server != null) _state.value = DebugScreen.SignIn(row(server), choices, error = SIGN_IN_AGAIN)
                }
            }
        }
    }

    private suspend fun loadRooms(serverId: String) {
        val session = session(serverId) ?: return
        val server = serverList.state.value.server(serverId) ?: return
        (_state.value as? DebugScreen.Rooms)?.let { _state.value = it.copy(loading = true, error = null) }
        try {
            val page = session.api.page(ROOMS_PATH, Room.serializer(), limit = ROOMS_LIMIT)
            val rooms = page.items.map { r ->
                DebugRoom(r.id, r.slug, r.name, r.visibility + (r.listeners?.let { n -> " · $n listening" } ?: ""))
            }
            if (_state.value is DebugScreen.Rooms) _state.value = DebugScreen.Rooms(row(server), rooms)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            (_state.value as? DebugScreen.Rooms)?.let { _state.value = it.copy(loading = false, error = message(e)) }
        }
    }

    private suspend fun session(serverId: String): AccountSession? {
        val server = serverList.state.value.server(serverId) ?: return null
        val account = server.activeAccount ?: return null
        return try {
            sessions.session(serverId, account.userId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun readToken(session: AccountSession): String? = try {
        tokens.get(session.serverId, session.userId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun cancelSignIn() {
        signInJob?.cancel()
        signInJob = null
        (_state.value as? DebugScreen.SignIn)?.code?.close()
    }

    private fun showServers() {
        _state.value = DebugScreen.Servers(servers())
    }

    private fun servers(): List<DebugServer> = serverList.state.value.servers.map(::row)

    private fun row(s: SavedServer): DebugServer {
        val account = s.activeAccount
        return DebugServer(
            id = s.id,
            name = s.name,
            baseUrl = s.baseUrl,
            account = account?.let { a -> a.displayName.ifEmpty { a.username }.ifEmpty { a.userId } },
            signedIn = account != null && account.signedOut == null,
        )
    }

    private fun message(e: Exception): String = e.message ?: e::class.simpleName ?: ERROR

    companion object {
        const val ME_PATH = "/api/me"

        /** [signInWithToken]'s token lifetime (the server's sliding idle time; it is only shown, never enforced here). */
        const val TOKEN_SECONDS = 2_592_000L

        const val ROOMS_PATH = "/api/rooms"
        const val ROOMS_LIMIT = 200

        const val TITLE = "Debug"
        const val SERVERS = "Servers"
        const val ADD_SERVER = "Add server"
        const val SERVER_ADDRESS = "Server address"
        const val REMOVE = "Remove"
        const val NO_SERVERS = "No servers yet."
        const val NOT_SIGNED_IN = "not signed in"
        const val ROOMS = "Rooms"
        const val NO_ROOMS = "No rooms."
        const val REFRESH = "Refresh"
        const val SIGN_OUT = "Sign out"
        const val BACK = "Back"
        const val LEAVE = "Leave"
        const val PLAY = "Play"
        const val PAUSE = "Pause"
        const val NEXT = "Next"
        const val MOVE_PLAYER_HERE = "Move player here"
        const val AUDIO_ONLY = "Audio only"
        const val NOTHING_PLAYING = "Nothing is playing"
        const val CONNECTING = "Connecting…"
        const val SIGN_IN_AGAIN = "Signed out. Sign in again."
        const val SIGNED_OUT = "Signed out."
        const val NOT_CONNECTED = "Not connected."
        const val KICKED_PREFIX = "Left the room: "
        const val ERROR = "Error"
    }
}

/** A [RoomClient] as the debug screen's [DebugRoomConnection]. */
class RoomClientConnection(private val client: RoomClient) : DebugRoomConnection, ListenRoom by client {
    override val kicked: StateFlow<RoomKick?> get() = client.kicked

    override fun connect() = client.connect()

    override suspend fun send(msg: JsonObject): Boolean = client.send(msg)

    override fun close() = client.close()
}
