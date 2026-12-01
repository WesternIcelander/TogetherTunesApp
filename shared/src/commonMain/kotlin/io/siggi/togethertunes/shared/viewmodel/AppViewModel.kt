package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.AloneSession
import io.siggi.togethertunes.shared.colour.ApiSettingsSource
import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.AppearanceStore
import io.siggi.togethertunes.shared.colour.SettingsSource
import io.siggi.togethertunes.shared.alone.ApiPlaysSender
import io.siggi.togethertunes.shared.alone.PlayReporter
import io.siggi.togethertunes.shared.alone.UuidV7Generator
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.frame.AloneFrameRoom
import io.siggi.togethertunes.shared.frame.AloneMedia
import io.siggi.togethertunes.shared.frame.LocalFrameRooms
import io.siggi.togethertunes.shared.frame.RoomsApi
import io.siggi.togethertunes.shared.frame.SessionRoomsApi
import io.siggi.togethertunes.shared.frame.RoomPanelApi
import io.siggi.togethertunes.shared.frame.SessionRoomPanelApi
import io.siggi.togethertunes.shared.frame.RoomOutputsApi
import io.siggi.togethertunes.shared.frame.ManageRoomApi
import io.siggi.togethertunes.shared.frame.OverlayLayoutApi
import io.siggi.togethertunes.shared.frame.SessionManageRoomApi
import io.siggi.togethertunes.shared.frame.SessionOverlayLayoutApi
import io.siggi.togethertunes.shared.frame.SessionRoomOutputsApi
import io.siggi.togethertunes.shared.listen.SignedUrlsStatus
import io.siggi.togethertunes.shared.listen.bearerMedia
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.prefs.PrefixedKeyValueStore
import io.siggi.togethertunes.shared.upload.UploadTransport
import io.siggi.togethertunes.shared.sync.ChosenSourceResolver
import io.siggi.togethertunes.shared.sync.maxGainDbOf
import kotlin.concurrent.Volatile
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.FrameRoomOpener
import io.siggi.togethertunes.shared.frame.ListenFrameRoom
import io.siggi.togethertunes.shared.frame.SessionFrameApi
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.SessionItemApi
import io.siggi.togethertunes.shared.library.SessionLibraryApi
import io.siggi.togethertunes.shared.library.SearchApi
import io.siggi.togethertunes.shared.library.SessionSearchApi
import io.siggi.togethertunes.shared.library.PlaylistApi
import io.siggi.togethertunes.shared.library.SessionPlaylistApi
import io.siggi.togethertunes.shared.library.LinkImportApi
import io.siggi.togethertunes.shared.library.SessionLinkImportApi
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PreviewPlayer
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.session.AccountSession
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.session.SessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the app's window shows. */
sealed class AppScreen {
    /** Starting (the server list is being read). */
    data object Loading : AppScreen()

    /**
     * No account is signed in: add a server and sign in, on the A3 debug screen's server and sign-in
     * screens for now (the app can't be used signed out; A8 builds the real servers and accounts screens).
     */
    data class SignIn(val debug: DebugViewModel) : AppScreen()

    /** The app frame of the signed-in account. */
    data class Frame(val frame: FrameViewModel, val serverName: String) : AppScreen()

    /** The A3 debug screen, opened from the account menu (the frame's room is left while it shows). */
    data class Debug(val debug: DebugViewModel) : AppScreen()
}

/**
 * The app's window ([screen]): the frame of the account in use on the server in use, or signing in when
 * there is none (or it was signed out: a `401`, Log out), and the debug screen from the account menu.
 *
 * [newDebug] makes a fresh debug screen each time one shows (the screen closes its view model when it
 * goes). The frame's room is joined with this install's [windowId] (one window with sound per person).
 * Runs on [scope] (the main thread).
 */
class AppViewModel(
    private val serverList: ServerList,
    private val tokens: TokenStore,
    private val sessions: SessionManager,
    private val playback: DebugPlayback,
    private val scope: CoroutineScope,
    private val newDebug: () -> DebugViewModel,
    windowId: String? = null,
    private val frameApi: (AccountSession) -> FrameApi = { SessionFrameApi(it, tokens, playback.signedUrls) },
    /** Opens a room for the frame (tests pass fakes); null: [ListenFrameRoom] on [playback]. */
    private val openRoom: ((AccountSession, String) -> FrameRoom)? = null,
    private val onFullscreen: () -> Unit = {},
    /** The library lists' server calls (tests pass fakes). */
    private val libraryApi: (AccountSession) -> LibraryApi = { SessionLibraryApi(it) },
    /** The playlist management's server calls (tests pass fakes). */
    private val playlistApi: (AccountSession) -> PlaylistApi = { SessionPlaylistApi(it) },
    /** Add from link's import (tests pass fakes). */
    private val linkImportApi: (AccountSession) -> LinkImportApi = { SessionLinkImportApi(it) },
    /** The item page's server calls (tests pass fakes). */
    private val itemApi: (AccountSession) -> ItemApi = { SessionItemApi(it) },
    /** Makes the item page's own player (the trim preview, apart from the room's players); null: none. */
    private val previewPlayers: (() -> io.siggi.togethertunes.shared.player.PreviewPlayer)? = null,
    /** The room list's server calls (tests pass fakes). */
    private val roomsApi: (AccountSession) -> RoomsApi = { SessionRoomsApi(it) },
    /** The right panel's server calls (tests pass fakes). */
    private val panelApi: (AccountSession) -> RoomPanelApi = { SessionRoomPanelApi(it) },
    /** The room view's output calls (tests pass fakes). */
    private val outputsApi: (AccountSession) -> RoomOutputsApi = { SessionRoomOutputsApi(it) },
    /** The Now Playing View's QR overlay layout (tests pass fakes). */
    private val overlayApi: (AccountSession) -> OverlayLayoutApi = { SessionOverlayLayoutApi(it) },
    /** Manage Room's server calls (tests pass fakes). */
    private val manageApi: (AccountSession) -> ManageRoomApi = { SessionManageRoomApi(it) },
    /** The user's preferences from the server, for the appearance (tests pass fakes). */
    private val settingsSource: (AccountSession) -> SettingsSource = { ApiSettingsSource(it.api) },
    /** The search's server calls (tests pass fakes). */
    private val searchApi: (AccountSession) -> SearchApi = { SessionSearchApi(it) },
    /** The uploads' server calls (tests pass fakes); null: the account's API with its part of the prefs. */
    private val uploadsApi: ((AccountSession) -> UploadsApi)? = null,
    /** Sends the uploads' chunks (iOS: a background session); null: the API client's own connection. */
    private val uploadTransport: UploadTransport? = null,
    /** The user settings' server calls (tests pass fakes). */
    private val settingsApi: (AccountSession) -> io.siggi.togethertunes.shared.settings.SettingsApi = { io.siggi.togethertunes.shared.settings.SessionSettingsApi(it) },
    /** The Encodes screen's server calls (tests pass fakes). */
    private val jobsApi: (AccountSession) -> io.siggi.togethertunes.shared.jobs.JobsApi = { io.siggi.togethertunes.shared.jobs.SessionJobsApi(it) },
) {
    private var ownsScope = false

    /**
     * For Swift (iOS, iPadOS, macOS): the server list in the file [serverListPath], [tokens] (the Keychain),
     * [players] (AVPlayer, which can't send headers: media play from signed URLs), the listen choices and the
     * volume in [prefs], and its own main-thread scope ([MainScope]), which [close] ends. Covers load with
     * the account's bearer header (URLSession sends headers), so [FrameViewModel.imageHeaders] gives it.
     * [onFullscreen] is the player bar's Fullscreen (the window on macOS). [previews] makes the item page's own
     * player (the trim preview; apart from [players], so its picture is never the room's), used on the main
     * thread; null: no page player. [uploadTransport] sends the uploads' chunks (the background session on iOS).
     */
    constructor(
        serverListPath: String,
        tokens: TokenStore,
        players: PlatformPlayerFactory,
        canPlay: (String) -> Boolean,
        prefs: KeyValueStore?,
        deviceName: String?,
        onFullscreen: () -> Unit,
        previews: (() -> PreviewPlayer)?,
        uploadTransport: UploadTransport?,
    ) : this(
        ServerList(FileServerListStorage(serverListPath), tokens),
        tokens,
        DebugPlayback(players, null, true, 1.0, canPlay, prefs),
        MainScope(),
        deviceName,
        onFullscreen,
        previews,
        uploadTransport,
    ) {
        ownsScope = true
    }

    private constructor(
        serverList: ServerList,
        tokens: TokenStore,
        playback: DebugPlayback,
        scope: CoroutineScope,
        deviceName: String?,
        onFullscreen: () -> Unit,
        previews: (() -> PreviewPlayer)?,
        uploadTransport: UploadTransport?,
    ) : this(serverList, tokens, SessionManager(serverList, tokens), playback, scope, deviceName, onFullscreen, previews, uploadTransport)

    private constructor(
        serverList: ServerList,
        tokens: TokenStore,
        sessions: SessionManager,
        playback: DebugPlayback,
        scope: CoroutineScope,
        deviceName: String?,
        onFullscreen: () -> Unit,
        previews: (() -> PreviewPlayer)?,
        uploadTransport: UploadTransport?,
    ) : this(
        serverList = serverList,
        tokens = tokens,
        sessions = sessions,
        playback = playback,
        scope = scope,
        newDebug = { DebugViewModel(serverList, tokens, sessions, playback, scope, deviceName) },
        frameApi = { SessionFrameApi(it, tokens, signedUrls = false) },
        onFullscreen = onFullscreen,
        previewPlayers = previews,
        uploadTransport = uploadTransport,
    )

    private val windowId: String = windowId ?: stableWindowId()
    private val mutableScreen = MutableStateFlow<AppScreen>(AppScreen.Loading)

    /** What to show. */
    val screen: StateFlow<AppScreen> = mutableScreen.asStateFlow()

    private val mutableAppearance = MutableStateFlow(AppearancePrefs.DEFAULT)

    /**
     * The accent colour, heart colours and logo of the account in use (`GET /api/me/settings`): its kept copy at once
     * (offline, and at launch before the server answers), then the server's, asked again whenever the app comes to the
     * foreground. Signed out, the last account's stay. The platforms apply them to everything they draw, for the scheme
     * shown ([AppearancePrefs.colours]).
     */
    val appearance: StateFlow<AppearancePrefs> = mutableAppearance.asStateFlow()

    private var appearanceStore: AppearanceStore? = null
    private var appearanceJob: Job? = null

    private var watchJob: Job? = null
    private var navigator: Pair<String, Navigator>? = null

    /** Reads the server list and shows the frame or the sign-in. */
    fun start() {
        scope.launch {
            try {
                serverList.load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The sign-in screen shows the list's problem.
            }
            showActive()
        }
    }

    /** Back from the debug screen to the frame (or the sign-in). */
    fun closeDebug() {
        if (mutableScreen.value !is AppScreen.Debug) return
        scope.launch { showActive() }
    }

    /** The app came to the foreground. */
    fun onForeground() {
        (mutableScreen.value as? AppScreen.Frame)?.frame?.onForeground()
        refreshAppearance()
    }

    /**
     * The settings screen changed the appearance preferences ([prefs]; also the server's answer, and the old values
     * again after a failed save): they apply at once and are kept for the account in use.
     */
    fun appearanceChanged(prefs: AppearancePrefs) {
        appearanceStore?.set(prefs)
        mutableAppearance.value = prefs
    }

    /** Asks the server for the appearance again (the desktop window got the focus; [onForeground] does it too). */
    fun refreshAppearance() {
        val store = appearanceStore ?: return
        scope.launch { store.refresh() }
    }

    /** [session]'s kept appearance applies now; the server is asked for the current one. */
    private fun useAppearance(session: AccountSession) {
        appearanceJob?.cancel()
        val store = AppearanceStore(accountStore(session), settingsSource(session))
        appearanceStore = store
        mutableAppearance.value = store.prefs.value
        appearanceJob = scope.launch { store.prefs.collect { mutableAppearance.value = it } }
        scope.launch { store.refresh() }
    }

    /** Stops everything (the window closes). */
    fun close() {
        watchJob?.cancel()
        appearanceJob?.cancel()
        (mutableScreen.value as? AppScreen.Frame)?.frame?.close()
        if (ownsScope) {
            sessions.close()
            scope.cancel()
        }
    }

    private suspend fun showActive() {
        watchJob?.cancel()
        closeFrame()
        val session = activeSession()
        if (session == null || !session.isSignedIn) {
            showSignIn()
            return
        }
        val server = serverList.state.value.server(session.serverId)
        val account = server?.accounts?.firstOrNull { it.userId == session.userId }
        useAppearance(session)
        val key = session.serverId + "/" + session.userId
        val nav = navigator?.takeIf { it.first == key }?.second ?: Navigator().also { navigator = key to it }
        lateinit var frame: FrameViewModel
        val opener = FrameRoomOpener { ref -> openRoom?.invoke(session, ref) ?: defaultRoom(session, ref) }
        frame = FrameViewModel(
            api = frameApi(session),
            rooms = opener,
            scope = scope,
            nav = nav,
            prefs = playback.prefs,
            initialUser = account?.let { a ->
                FrameUser(a.userId, a.displayName.ifEmpty { a.username }, a.username, a.avatarUrl)
            },
            onLogOut = { logOut(session, frame) },
            onDebug = { openDebug(frame) },
            onFullscreen = onFullscreen,
            libraryApi = libraryApi(session),
            playlistApi = playlistApi(session),
            linkImportApi = linkImportApi(session),
            itemApi = itemApi(session),
            previewPlayers = previewPlayers,
            roomsApi = roomsApi(session),
            panelApi = panelApi(session),
            outputsApi = outputsApi(session),
            overlayApi = overlayApi(session),
            manageApi = manageApi(session),
            searchApi = searchApi(session),
            uploadsApi = uploadsApi?.invoke(session) ?: SessionUploadsApi(session.api, accountStore(session), uploadTransport),
            localRooms = localRooms(session, account?.displayName?.ifEmpty { account.username }.orEmpty(), opener),
            settingsApi = settingsApi(session),
            onPrefs = { p -> appearanceChanged(p.appearance) },
            jobsApi = jobsApi(session),
        )
        mutableScreen.value = AppScreen.Frame(frame, server?.name.orEmpty())
        frame.start()
        watchJob = scope.launch {
            session.state.collect { st ->
                if (st is SessionState.SignedOut && (mutableScreen.value as? AppScreen.Frame)?.frame === frame) {
                    frame.close()
                    scope.launch { showSignIn() }
                }
            }
        }
    }

    private fun showSignIn() {
        val debug = newDebug()
        mutableScreen.value = AppScreen.SignIn(debug)
        // Signed in on the debug screen: the frame opens.
        watchJob?.cancel()
        watchJob = scope.launch {
            serverList.state.collect { st ->
                val account = st.activeServer?.activeAccount
                if (account != null && account.signedOut == null && (mutableScreen.value as? AppScreen.SignIn)?.debug === debug) {
                    val session = activeSession()
                    // Not inside this watcher: showing the frame ends it.
                    if (session != null && session.isSignedIn) scope.launch { showActive() }
                }
            }
        }
    }

    private fun openDebug(frame: FrameViewModel) {
        if ((mutableScreen.value as? AppScreen.Frame)?.frame !== frame) return
        watchJob?.cancel()
        frame.close()
        mutableScreen.value = AppScreen.Debug(newDebug())
    }

    private fun logOut(session: AccountSession, frame: FrameViewModel) {
        if ((mutableScreen.value as? AppScreen.Frame)?.frame !== frame) return
        watchJob?.cancel()
        frame.close()
        mutableScreen.value = AppScreen.Loading
        scope.launch {
            try {
                session.signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Removed locally anyway where possible.
            }
            navigator = null
            showSignIn()
        }
    }

    private fun closeFrame() {
        (mutableScreen.value as? AppScreen.Frame)?.frame?.close()
    }

    private suspend fun activeSession(): AccountSession? = try {
        sessions.activeSession()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * Local alone mode and room switching for [session]'s account: its alone state, the room it was in and the
     * plays still to report are kept in the prefs under the server and account; finished alone plays are sent
     * to `POST /api/me/plays` (and whatever is left from earlier runs at once).
     */
    private fun localRooms(session: AccountSession, name: String, opener: FrameRoomOpener): LocalFrameRooms {
        val store = accountStore(session)
        val reporter = PlayReporter(store, ApiPlaysSender(session.api))
        val flush = {
            scope.launch {
                try {
                    reporter.flush()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Kept for the next play.
                }
            }
        }
        val alone = AloneSession(store, user = Actor(ActorKind.USER, session.userId, name), onPlayFinished = { p -> reporter.enqueue(p); flush() })
        flush()
        return LocalFrameRooms(alone, store, opener, windowId, scope, playback.dispatcher) { s ->
            AloneFrameRoom(s, playback.players, aloneMedia(session), scope, playback.dispatcher).also { it.start() }
        }
    }

    /**
     * Local alone mode's media for [session] on the players' scope: signed URLs where the players can't send
     * headers (an entry waits while they are fetched), otherwise the bearer header (nothing loads until the
     * token is read).
     */
    private fun aloneMedia(session: AccountSession): (CoroutineScope) -> AloneMedia = { playerScope ->
        val maxGainDb = maxGainDbOf(playback.maxGain)
        if (playback.signedUrls) {
            val signed = session.signedMedia(playerScope)
            val resolver = ChosenSourceResolver(playback.canPlay, maxGainDb, signed::media).also { it.onFailed = signed::failed }
            AloneMedia(resolver, waitForSource = { _, item -> signedPending(signed.status(item.id, item.audioUrl ?: item.videoUrl ?: "")) }, clear = signed::clear)
        } else {
            val token = TokenHolder()
            playerScope.launch {
                token.value = try {
                    tokens.get(session.serverId, session.userId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                token.read = true
            }
            val bearer = bearerMedia(session.baseUrl) { token.value }
            val resolver = ChosenSourceResolver(playback.canPlay, maxGainDb) { item: RoomItem, chosen -> if (token.read) bearer(item, chosen) else null }
            AloneMedia(resolver, waitForSource = { _, _ -> !token.read })
        }
    }

    /** [session]'s account's part of the prefs (its alone state, plays to report, appearance). */
    private fun accountStore(session: AccountSession): KeyValueStore =
        PrefixedKeyValueStore(playback.prefs ?: memoryPrefs, "account." + session.serverId + "." + session.userId + ".") // not-ui

    /** The prefs without a platform store (tests): in memory for this run. */
    private val memoryPrefs = MemoryKeyValueStore()

    private class TokenHolder {
        @Volatile var value: String? = null

        @Volatile var read = false
    }

    private fun signedPending(status: SignedUrlsStatus): Boolean =
        status == SignedUrlsStatus.NONE || status == SignedUrlsStatus.FETCHING || status == SignedUrlsStatus.RETRYING

    private fun defaultRoom(session: AccountSession, ref: String): FrameRoom =
        ListenFrameRoom(session, tokens, ref, windowId, playback, scope).also { it.start() }

    /** This install's window id, kept in the prefs (a new one each start without them). */
    private fun stableWindowId(): String {
        val prefs = playback.prefs
        val saved = try {
            prefs?.get(WINDOW_ID_KEY)
        } catch (_: Exception) {
            null
        }
        if (!saved.isNullOrEmpty()) return saved
        val id = UuidV7Generator().next()
        try {
            prefs?.set(WINDOW_ID_KEY, id)
        } catch (_: Exception) {
            // A new one next time.
        }
        return id
    }

    companion object {
        /** Where this install's window id is kept. */
        const val WINDOW_ID_KEY = "togethertunes.windowId"

        /** The debug screen's way back to the app. */
        const val CLOSE_DEBUG = "Close debug screen"
    }
}
