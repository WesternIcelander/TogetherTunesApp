package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.AloneSession
import io.siggi.togethertunes.shared.colour.ApiSettingsSource
import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.AppearanceStore
import io.siggi.togethertunes.shared.colour.SettingsSource
import io.siggi.togethertunes.shared.alone.ApiPlaysSender
import io.siggi.togethertunes.shared.alone.KeyValuePlayQueueStorage
import io.siggi.togethertunes.shared.alone.PlayReporter
import io.siggi.togethertunes.shared.api.MediaTransport
import io.siggi.togethertunes.shared.offline.Availability
import io.siggi.togethertunes.shared.offline.BackOnline
import io.siggi.togethertunes.shared.offline.FixedNetworkMonitor
import io.siggi.togethertunes.shared.offline.LocalAvailability
import io.siggi.togethertunes.shared.offline.OfflineFrameApi
import io.siggi.togethertunes.shared.offline.OfflineLibraryApi
import io.siggi.togethertunes.shared.offline.OfflineReads
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaStore
import io.siggi.togethertunes.shared.offline.NetworkMonitor
import io.siggi.togethertunes.shared.offline.ServerMediaDownloadSource
import io.siggi.togethertunes.shared.offline.MediaStores
import io.siggi.togethertunes.shared.offline.OfflineDatabases
import io.siggi.togethertunes.shared.offline.OfflinePlayQueueStorage
import io.siggi.togethertunes.shared.offline.OfflinePlaylists
import io.siggi.togethertunes.shared.offline.OfflineStore
import io.siggi.togethertunes.shared.offline.OfflineSync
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
import io.siggi.togethertunes.shared.listen.PlaybackCache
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
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.player.PreviewPlayer
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.ktor.client.engine.HttpClientEngine
import io.ktor.http.HttpMethod
import io.siggi.togethertunes.shared.auth.AppLogin
import io.siggi.togethertunes.shared.servers.FileServerListStorage
import io.siggi.togethertunes.shared.servers.ServerChecker
import io.siggi.togethertunes.shared.servers.ServerList
import io.siggi.togethertunes.shared.nav.AppLinks
import io.siggi.togethertunes.shared.nav.LinkServer
import io.siggi.togethertunes.shared.nav.LinkTarget
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.session.AccountSession
import io.siggi.togethertunes.shared.session.SessionManager
import io.siggi.togethertunes.shared.session.SessionState
import io.siggi.togethertunes.shared.getPlatform
import io.siggi.togethertunes.shared.room.DeviceIdentity
import io.siggi.togethertunes.shared.room.Devices
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the app's window shows. */
sealed class AppScreen {
    /** Starting (the server list is being read). */
    data object Loading : AppScreen()

    /**
     * No account is in use: the servers and accounts screen ([servers]) to add a server, sign in, or pick an
     * account signed in on another server (the app can't be used signed out).
     */
    data class SignIn(val servers: ServersViewModel) : AppScreen()

    /** The app frame of the signed-in account. */
    data class Frame(val frame: FrameViewModel, val serverName: String) : AppScreen()

    /** The A3 debug screen, opened from the account menu (the frame's room is left while it shows). */
    data class Debug(val debug: DebugViewModel) : AppScreen()
}

/**
 * The app's window ([screen]): the frame of the account in use on the server in use, or signing in when
 * there is none (or it was signed out: a `401`, Log out), and the debug screen from the account menu.
 * The servers and accounts screen ([servers]) is the sign-in, and opens over the frame from the account menu
 * ([serversOpen]); switching to another account there closes the frame and opens that account's, without a restart.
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
    /** More server calls, for the parts only some builds have (tests pass fakes). */
    private val extraApis: (AccountSession) -> io.siggi.togethertunes.shared.ExtraApis = { io.siggi.togethertunes.shared.sessionExtraApis(it) },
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
    /** Administration's server calls (tests pass fakes). */
    private val adminApi: (AccountSession) -> io.siggi.togethertunes.shared.admin.AdminApi = { io.siggi.togethertunes.shared.admin.SessionAdminApi(it) },
    /** Administration's server half: settings, fonts, card images (tests pass fakes; null: only the people half). */
    private val serverAdminApi: ((AccountSession) -> io.siggi.togethertunes.shared.admin.ServerAdminApi)? = { io.siggi.togethertunes.shared.admin.SessionServerAdminApi(it) },
    /** Administration's Jobs (tests pass fakes; null: no Jobs). */
    private val adminJobsApi: ((AccountSession) -> io.siggi.togethertunes.shared.jobs.AdminJobsApi)? = {
        io.siggi.togethertunes.shared.jobs.SessionJobsApi(it.api, io.siggi.togethertunes.shared.jobs.SessionJobsApi.ADMIN_JOBS)
    },
    /** This device's name for the sessions signed in here (Settings → Sessions). */
    deviceName: String? = null,
    /** The OS's name for the device in the devices list (play on several devices); null: [deviceName]. */
    deviceListName: String? = null,
    /** The sign-in's two ways in (headsets and TVs lead with the code). */
    signInChoices: SignInChoices = SignInChoices(leadWithCode = false),
    /** Checks the servers added (tests pass one on a fake network). */
    checker: ServerChecker = ServerChecker(),
    /** The browser sign-in (tests pass one on a fake network). */
    appLogin: () -> AppLogin = { AppLogin() },
    /** The HTTP engine of the debug token sign-in (null: the platform's). */
    apiEngine: HttpClientEngine? = null,
    /** The offline databases, one per server and account (PLAN.md A10); null: none (the plays to report stay in the prefs). */
    private val offlineDatabases: OfflineDatabases? = null,
    /**
     * The accounts' media stores, pinned and cached (PLAN.md A10); null: none. Signing out or removing a server deletes
     * the account's stores with its offline database.
     */
    private val offlineMedia: MediaStores? = null,
    /**
     * The device's network for the downloads (metered or not; PLAN.md A10 "Shared download manager"); null: always
     * online and unmetered (desktop).
     */
    networkMonitor: NetworkMonitor? = null,
    /** The offline playlists' downloads go over this (iOS: the background session); null: the API client's connection. */
    private val mediaTransport: MediaTransport? = null,
) {
    private var ownsScope = false
    private val network: NetworkMonitor = networkMonitor ?: FixedNetworkMonitor()

    /**
     * For Swift (iOS, iPadOS, macOS): the server list in the file [serverListPath], [tokens] (the Keychain),
     * [players] (AVPlayer, which can't send headers: media play from signed URLs), the listen choices and the
     * volume in [prefs], and its own main-thread scope ([MainScope]), which [close] ends. Covers load with
     * the account's bearer header (URLSession sends headers), so [FrameViewModel.imageHeaders] gives it.
     * [onFullscreen] is the player bar's Fullscreen (the window on macOS). [previews] makes the item page's own
     * player (the trim preview; apart from [players], so its picture is never the room's), used on the main
     * thread; null: no page player. [uploadTransport] sends the uploads' chunks (the background session on iOS).
     * [offlineDatabases]: the accounts' offline databases (Application Support, `NativeOfflineDriverFactory`);
     * [offlineMedia]: their media stores (`MediaStores.forPlatform`).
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
        offlineDatabases: OfflineDatabases?,
        offlineMedia: MediaStores?,
        networkMonitor: NetworkMonitor?,
        mediaTransport: MediaTransport?,
    ) : this(
        ServerList(FileServerListStorage(serverListPath), tokens),
        tokens,
        DebugPlayback(players, null, true, 1.0, canPlay, prefs),
        MainScope(),
        deviceName,
        onFullscreen,
        previews,
        uploadTransport,
        offlineDatabases,
        offlineMedia,
        networkMonitor,
        mediaTransport,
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
        offlineDatabases: OfflineDatabases?,
        offlineMedia: MediaStores?,
        networkMonitor: NetworkMonitor?,
        mediaTransport: MediaTransport?,
    ) : this(serverList, tokens, SessionManager(serverList, tokens), playback, scope, deviceName, onFullscreen, previews, uploadTransport, offlineDatabases, offlineMedia, networkMonitor, mediaTransport)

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
        offlineDatabases: OfflineDatabases?,
        offlineMedia: MediaStores?,
        networkMonitor: NetworkMonitor?,
        mediaTransport: MediaTransport?,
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
        deviceName = deviceName,
        offlineDatabases = offlineDatabases,
        offlineMedia = offlineMedia,
        networkMonitor = networkMonitor,
        mediaTransport = mediaTransport,
    )

    private val windowId: String = windowId ?: stableWindowId()

    /**
     * This install as one of the person's devices (play on several devices): its id kept in the device-wide prefs (not
     * an account's part, so signing out keeps it), the platform's kind and the OS's name for the device.
     */
    private val device: DeviceIdentity = DeviceIdentity(
        stableDeviceId(),
        getPlatform().deviceKind,
        (deviceListName ?: deviceName)?.takeIf { it.isNotBlank() },
    )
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

    /** What can play on the device for the frame shown (PLAN.md A10 "Alone mode offline"); replaced with the frame. */
    private var availability: LocalAvailability? = null

    /** The offline databases opened (one per account, kept open while the app runs) and the sync of the account in use. */
    private val offlineStores = HashMap<AccountKey, OfflineStore>()

    /** The accounts' media stores opened (on their offline databases). */
    private val mediaStores = HashMap<AccountKey, MediaStore>()

    /** The accounts in the server list, as last seen ([watchAccounts]): one gone has its offline data deleted. */
    private var knownAccounts: Set<AccountKey>? = null
    private var accountsJob: Job? = null
    private var offlineSync: OfflineSync? = null
    private var offlineSyncJob: Job? = null

    /** Whose database [offlineSync] keeps. */
    private var offlineSyncAccount: AccountKey? = null

    private val mutableDownloads = MutableStateFlow<MediaDownloads?>(null)

    /**
     * The download manager of the account in use (PLAN.md A10 "Shared download manager"), started once its media
     * store is checked; null before, signed out, or without offline storage. Android keeps the app in the foreground
     * while its [MediaDownloads.backgroundCount] isn't 0.
     */
    val downloads: StateFlow<MediaDownloads?> = mutableDownloads.asStateFlow()

    /** Whose downloads [downloads] are. */
    @kotlin.concurrent.Volatile
    private var downloadsAccount: AccountKey? = null

    private val mutableOfflinePlaylists = MutableStateFlow<OfflinePlaylists?>(null)

    /**
     * "Available offline" of the account in use (PLAN.md A10): its offline playlists pinned and downloaded, started
     * with [downloads] and following each offline sync; null before, signed out, or without offline storage.
     */
    val offlinePlaylists: StateFlow<OfflinePlaylists?> = mutableOfflinePlaylists.asStateFlow()

    /** Each account's place in the app (the frame's history), kept while switching between accounts. */
    private val navigators = HashMap<AccountKey, Navigator>()

    /** The screen a link leads to on an account being switched to ([openLink]); its frame opens there. */
    private val pendingRoutes = HashMap<AccountKey, Route>()

    /**
     * The start ([start]) has shown its first screen: links open at once from then on. Until then a link waits, also
     * after the server list was read: opened while the start still looks up the account (the Keychain), it would make a
     * frame that the start's own frame replaces right after (Gate A9: an item link that started the app showed its
     * route, but the page stayed on its first frame's closed view model, "Loading…").
     */
    private var startDone = false

    /** A link the system handed over before the start showed its first screen; opened then. */
    private var pendingLink: String? = null

    private val mutableLinkMessage = MutableStateFlow<String?>(null)

    /** Why a link the system handed over ([openExternalLink]) couldn't be opened; an alert until [dismissLinkMessage]. */
    val linkMessage: StateFlow<String?> = mutableLinkMessage.asStateFlow()

    private val mutableInUse = MutableStateFlow<AccountKey?>(null)

    /** The account the frame shows, or null while signing in. */
    val inUse: StateFlow<AccountKey?> = mutableInUse.asStateFlow()

    private val mutableServersOpen = MutableStateFlow(false)

    /** The servers and accounts screen shows over the frame (a sheet or a dialog). */
    val serversOpen: StateFlow<Boolean> = mutableServersOpen.asStateFlow()

    /** The servers and accounts screen: the sign-in ([AppScreen.SignIn]) and the account menu's Servers and accounts. */
    val servers: ServersViewModel = ServersViewModel(
        serverList = serverList,
        sessions = sessions,
        scope = scope,
        deviceName = deviceName,
        choices = signInChoices,
        host = object : ServersHost {
            override fun switchTo(serverId: String, userId: String) = this@AppViewModel.switchTo(serverId, userId)

            override fun serverRemoved(serverId: String) {
                if (mutableInUse.value?.serverId == serverId) leave()
            }
        },
        inUse = inUse,
        checker = checker,
        appLogin = appLogin,
        apiEngine = apiEngine,
    )

    /** Opens the servers and accounts screen over the frame (the account menu's Servers and accounts). */
    fun openServers() {
        if (mutableScreen.value !is AppScreen.Frame) return
        servers.reset()
        mutableServersOpen.value = true
    }

    /** Closes the servers and accounts screen over the frame. */
    fun closeServers() {
        if (!mutableServersOpen.value) return
        mutableServersOpen.value = false
        servers.reset()
    }

    /**
     * Shows [userId] on [serverId] (it must be signed in there): the frame shown is closed (its room left, its
     * players stopped) and that account's opens, at the place it was last time in this run. No restart.
     */
    fun switchTo(serverId: String, userId: String) {
        mutableServersOpen.value = false
        val key = AccountKey(serverId, userId)
        if (mutableInUse.value == key && mutableScreen.value is AppScreen.Frame) return
        switchJob = scope.launch {
            try {
                serverList.setActiveServer(serverId)
                serverList.setActiveAccount(serverId, userId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Not saved: this run still switches.
            }
            showActive(key)
        }
    }

    /** The last [switchTo]'s work (the start waits for a link's switch before it counts as done). */
    private var switchJob: Job? = null

    /**
     * A link the system handed over (a `togethertunes://` link opened in another app, the desktop app started with
     * one): opened as [openLink], also when it comes before the server list was read (it waits for it); a problem
     * shows in [linkMessage].
     */
    fun openExternalLink(link: String) {
        if (!startDone) {
            pendingLink = link
            return
        }
        openLink(link)?.let { mutableLinkMessage.value = it }
    }

    /** The link alert's OK. */
    fun dismissLinkMessage() {
        mutableLinkMessage.value = null
    }

    /**
     * Opens [link] (a `togethertunes://` link, a web URL of a server added here, or a path on the server in use;
     * [AppLinks.resolve]): on the account in use its screen shows at once; on another server (or another account
     * of it) the app switches to that server's account in use, whose frame opens on that screen (a room's link
     * joins the room there). Null when it opened (or was the sign-in's redirect), else why it couldn't: not a
     * link to a screen, a server that isn't added here, or one with no account signed in.
     */
    fun openLink(link: String): String? {
        val list = serverList.state.value
        val current = mutableInUse.value?.serverId ?: list.activeServerId
        return when (val target = AppLinks.resolve(link, list.servers.map { LinkServer(it.id, it.baseUrl) }, current)) {
            LinkTarget.Ignored -> null
            LinkTarget.NotAScreen -> NOT_A_LINK
            is LinkTarget.UnknownServer -> unknownServer(target.address)
            is LinkTarget.Screen -> {
                val server = list.server(target.serverId) ?: return NOT_A_LINK
                val account = server.activeAccount?.takeIf { it.signedOut == null }
                    ?: server.accounts.firstOrNull { it.signedOut == null }
                    ?: return signInFirst(server.name)
                val key = AccountKey(server.id, account.userId)
                val frame = (mutableScreen.value as? AppScreen.Frame)?.frame
                if (frame != null && mutableInUse.value == key) {
                    closeServers()
                    frame.navigate(target.route)
                } else {
                    pendingRoutes[key] = target.route
                    switching = true
                    switchTo(server.id, account.userId)
                }
                null
            }
        }
    }

    /** [openLink] started a switch to another account (the start doesn't show the active one then). */
    private var switching = false

    /** The account in use is gone (its server was removed): back to the servers and accounts screen. */
    private fun leave() {
        mutableServersOpen.value = false
        val frame = (mutableScreen.value as? AppScreen.Frame)?.frame
        watchJob?.cancel()
        frame?.close()
        mutableInUse.value?.let { navigators.remove(it) }
        showSignIn()
    }

    /** Reads the server list and shows the frame or the sign-in. */
    fun start() {
        scope.launch {
            val loaded = try {
                serverList.load()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The sign-in screen shows the list's problem.
                false
            }
            watchAccounts(sweep = loaded)
            switching = false
            pendingLink?.let { link ->
                pendingLink = null
                openLink(link)?.let { mutableLinkMessage.value = it }
            }
            // A link to an account: that switch shows its frame (waited for, so a later link opens in it).
            if (switching) switchJob?.join() else showActive()
            startDone = true
            // A link handed over while the start looked up the account: in the frame it showed.
            pendingLink?.let { link ->
                pendingLink = null
                openLink(link)?.let { mutableLinkMessage.value = it }
            }
        }
    }

    /** Back from the debug screen to the frame (or the sign-in). */
    fun closeDebug() {
        if (mutableScreen.value !is AppScreen.Debug) return
        scope.launch { showActive() }
    }

    /**
     * The app came to the foreground: the room's socket is checked (a dead one is replaced), the clock measured
     * again and the sync redone ([FrameViewModel.onForeground]); the appearance is asked for again.
     */
    fun onForeground() {
        cameBack()
        refreshAppearance()
        windowFocused()
    }

    /**
     * The app's window got focus (desktop; on the phones and the Mac also [onForeground]): the frame's room tells the
     * server this is the window its device plays in when activated (`sound.focus`, play on several devices).
     */
    fun windowFocused() {
        (mutableScreen.value as? AppScreen.Frame)?.frame?.windowFocused()
    }

    /**
     * The device's network changed (Wi-Fi ↔ mobile data, another Wi-Fi, back online): the room's socket may be bound
     * to the network that's gone, so it is checked and the clock measured again, as on [onForeground].
     */
    fun onNetworkChanged() {
        mutableDownloads.value?.networkChanged()
        cameBack()
    }

    /**
     * The sound output changed (the phones: Android's "becoming noisy", iOS's route changes): the frame decides
     * ([FrameViewModel.audioRouteChanged], [OutputLossRules]). Call on the main thread.
     */
    fun audioRouteChanged(change: AudioRouteChange) {
        (mutableScreen.value as? AppScreen.Frame)?.frame?.audioRouteChanged(change)
    }

    /** The computer woke from sleep (desktop): the socket is checked and the clock (which may have stepped) measured again. */
    fun onWake() = cameBack()

    private fun cameBack() {
        syncOffline()
        when (val s = mutableScreen.value) {
            is AppScreen.Frame -> s.frame.onForeground()
            is AppScreen.Debug -> s.debug.onForeground()
            else -> Unit
        }
    }

    /**
     * The settings screen changed the appearance preferences ([prefs]; also the server's answer, and the old values
     * again after a failed save): they apply at once and are kept for the account in use.
     */
    fun appearanceChanged(prefs: AppearancePrefs) {
        appearanceStore?.set(prefs)
        mutableAppearance.value = prefs
    }

    /**
     * Brings the offline database of the account in use up to date with the server ([OfflineSync]): when the frame
     * opens, back in the foreground, on a network change, and for pull-to-refresh. A sync already running isn't
     * started again; a failure (offline) waits for the next.
     */
    fun syncOffline() {
        val sync = offlineSync ?: return
        if (offlineSyncJob?.isActive == true) return
        offlineSyncJob = scope.launch {
            try {
                sync.sync()
                // New or removed entries, new media versions: the offline playlists follow.
                mutableOfflinePlaylists.value?.reconcile()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline or refused: the stored copy stays; the next sync tries again.
            }
        }
    }

    /** [session]'s offline database, opened on first use; null without databases or when it can't be opened. */
    private suspend fun offlineStore(session: AccountSession): OfflineStore? {
        val databases = offlineDatabases ?: return null
        val key = AccountKey(session.serverId, session.userId)
        offlineStores[key]?.let { return it }
        val opened = try {
            withContext(Dispatchers.IO) { databases.open(session.serverId, session.userId) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        offlineStores[key]?.let { existing ->
            opened?.close()
            return existing
        }
        if (opened != null) offlineStores[key] = opened
        return opened
    }

    /** [session]'s media store on its offline database [offline], opened on first use; null without either. */
    private fun mediaStore(session: AccountSession, offline: OfflineStore?): MediaStore? {
        val stores = offlineMedia ?: return null
        if (offline == null) return null
        val key = AccountKey(session.serverId, session.userId)
        return mediaStores.getOrPut(key) { stores.open(session.serverId, session.userId, offline) }
    }

    /**
     * The media store's index and folders brought together (files the OS deleted behind the app's back, leftovers of
     * a crash) and the cache kept under its limit, in the background when the account's frame opens.
     */
    private fun checkMedia(media: MediaStore, then: () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    media.check()
                    media.evict()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Checked again next time.
            }
            then()
        }
    }

    /**
     * Starts [account]'s download manager on its checked media store (after [MediaStore.check], which deletes the
     * temporary files the block maps are saved through), unless another account is in use by now.
     */
    private fun startDownloads(session: AccountSession, account: AccountKey, media: MediaStore, offline: OfflineStore) {
        if (downloadsAccount != account || mutableDownloads.value != null) return
        if (mediaStores[account] !== media) return
        val manager = MediaDownloads(
            store = media,
            index = offline,
            source = ServerMediaDownloadSource(session.api, offline, mediaTransport),
            network = network,
            parentScope = scope,
        )
        mutableDownloads.value = manager
        manager.start()
        val playlists = OfflinePlaylists(media, offline, manager, network, scope)
        mutableOfflinePlaylists.value = playlists
        playlists.start()
    }

    /** Stops the download manager of the account that was in use (its queue stays for next time). */
    private fun stopDownloads() {
        mutableOfflinePlaylists.value?.close()
        mutableOfflinePlaylists.value = null
        mutableDownloads.value?.close()
        mutableDownloads.value = null
        downloadsAccount = null
    }

    /**
     * Follows the server list once it is read: an account that leaves it (signed out, its server removed) has its
     * part of the prefs (local alone mode's state, the plays to report, the appearance, the uploads and admin
     * remembered), its offline database and both media stores deleted. With [sweep] (the list was read), prefs of
     * accounts not in it (left behind by an earlier run) are deleted at once. A `401` keeps the account in the list (signed out,
     * to sign in again), so its data stay for it; another account has its own and starts empty.
     */
    private fun watchAccounts(sweep: Boolean) {
        accountsJob?.cancel()
        accountsJob = scope.launch {
            serverList.state.collect { st ->
                val now = st.servers.flatMap { s -> s.accounts.map { AccountKey(s.id, it.userId) } }.toSet()
                val before = knownAccounts
                knownAccounts = now
                if (before == null) {
                    if (sweep) deleteAccountPrefs(except = now)
                } else {
                    for (gone in before - now) deleteAccountData(gone)
                }
            }
        }
    }

    /** Deletes [key]'s part of the prefs, its offline database and its media. */
    private suspend fun deleteAccountData(key: AccountKey) {
        reporters.remove(key)
        deleteAccountPrefs(only = key)
        deleteOfflineData(key)
    }

    /**
     * Deletes the prefs of [only] (null: of every account except those in [except]). On the caller's thread, like
     * every other use of the prefs (a few small files).
     */
    private fun deleteAccountPrefs(only: AccountKey? = null, except: Set<AccountKey> = emptySet()) {
        val prefs = playback.prefs ?: memoryPrefs
        try {
            if (only != null) {
                prefs.removeAll(accountPrefix(only.serverId, only.userId))
            } else {
                prefs.removeAll(ACCOUNT_PREFIX, except.map { accountPrefix(it.serverId, it.userId) })
            }
        } catch (_: Exception) {
            // What couldn't be deleted now goes on the next start (no account in the list owns it).
        }
    }

    /** Deletes [key]'s offline database and media (its store closed first). */
    private suspend fun deleteOfflineData(key: AccountKey) {
        if (offlineDatabases == null && offlineMedia == null) return
        if (downloadsAccount == key) stopDownloads()
        mediaStores.remove(key)
        val store = offlineStores.remove(key)
        if (offlineSyncAccount == key) {
            offlineSyncJob?.cancel()
            offlineSync = null
            offlineSyncAccount = null
        }
        try {
            withContext(Dispatchers.IO) {
                store?.let { runCatching { it.close() } }
                offlineDatabases?.delete(key.serverId, key.userId)
                offlineMedia?.delete(key.serverId, key.userId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // What couldn't be deleted now stays; nothing opens it for another account.
        }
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
        availability?.close()
        availability = null
        offlineSyncJob?.cancel()
        offlineSync = null
        accountsJob?.cancel()
        stopDownloads()
        mediaStores.clear()
        offlineStores.values.forEach { runCatching { it.close() } }
        offlineStores.clear()
        appearanceJob?.cancel()
        servers.close()
        (mutableScreen.value as? AppScreen.Frame)?.frame?.close()
        if (ownsScope) {
            sessions.close()
            scope.cancel()
        }
    }

    /** Shows the frame of [key] (else the account in use on the server in use), or the sign-in when it isn't signed in. */
    private suspend fun showActive(key: AccountKey? = null) {
        watchJob?.cancel()
        closeFrame()
        val session = if (key != null) session(key) else activeSession()
        if (session == null || !session.isSignedIn) {
            showSignIn()
            return
        }
        val server = serverList.state.value.server(session.serverId)
        val account = server?.accounts?.firstOrNull { it.userId == session.userId }
        useAppearance(session)
        val offline = offlineStore(session)
        offlineSyncJob?.cancel()
        offlineSync = offline?.let { OfflineSync(session.api, it) }
        offlineSyncAccount = AccountKey(session.serverId, session.userId).takeIf { offline != null }
        val accountKey = AccountKey(session.serverId, session.userId)
        if (downloadsAccount != accountKey) stopDownloads()
        val media = mediaStore(session, offline)
        if (media != null && offline != null) {
            val running = mutableDownloads.value
            when {
                // The same account again: what a 401 stopped goes on. (No new check: it would delete the
                // temporary files the running downloads save their maps through.)
                running != null -> running.signedIn()
                downloadsAccount == accountKey -> Unit // being checked; the downloads start after it
                else -> {
                    downloadsAccount = accountKey
                    checkMedia(media) { startDownloads(session, accountKey, media, offline) }
                }
            }
        }
        val shown = AccountKey(session.serverId, session.userId)
        val nav = navigators.getOrPut(shown) { Navigator() }
        // A link's screen (openLink): the frame starts there, so a room's link joins that room.
        pendingRoutes.remove(shown)?.let { nav.navigate(it) }
        pendingRoutes.clear()
        lateinit var frame: FrameViewModel
        val opener = FrameRoomOpener { ref -> openRoom?.invoke(session, ref) ?: defaultRoom(session, ref) }
        // Offline, the lists and the sidebar are read from the offline database, and only local songs play alone.
        availability?.close()
        val avail = LocalAvailability(session.reachability.offline, { offline?.allMediaFiles() }, scope)
        availability = avail
        avail.start()
        val reads = OfflineReads(session.reachability.offline, { offline })
        val library = OfflineLibraryApi(libraryApi(session), reads)
        frame = FrameViewModel(
            api = OfflineFrameApi(frameApi(session), reads),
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
            libraryApi = library,
            playlistApi = playlistApi(session),
            extraApis = extraApis(session),
            itemApi = itemApi(session),
            previewPlayers = previewPlayers,
            roomsApi = roomsApi(session),
            panelApi = panelApi(session),
            outputsApi = outputsApi(session),
            overlayApi = overlayApi(session),
            manageApi = manageApi(session),
            searchApi = searchApi(session),
            uploadsApi = uploadsApi?.invoke(session) ?: SessionUploadsApi(session.api, accountStore(session), uploadTransport),
            localRooms = localRooms(session, account?.displayName?.ifEmpty { account.username }.orEmpty(), opener, offline, avail.state),
            settingsApi = settingsApi(session),
            onPrefs = { p -> appearanceChanged(p.appearance) },
            jobsApi = jobsApi(session),
            adminApi = adminApi(session),
            adminStore = accountStore(session),
            serverAdminApi = serverAdminApi?.invoke(session),
            adminJobsApi = adminJobsApi?.invoke(session),
            onServers = { if ((mutableScreen.value as? AppScreen.Frame)?.frame === frame) openServers() },
            onOpenLink = { link -> openLink(link) },
            offlinePlaylists = offlinePlaylists,
            offline = session.reachability.offline,
            availability = avail.state,
            downloads = if (media != null && offline != null) downloads else null,
            onCacheCleared = { avail.refresh() },
            tokenStorage = { tokens.kind },
            deviceId = device.id,
        )
        mutableInUse.value = shown
        mutableScreen.value = AppScreen.Frame(frame, server?.name.orEmpty())
        frame.start()
        syncOffline()
        watchJob = scope.launch {
            // No network on the device: the server can't be reached (PLAN.md A10 "Offline detection").
            launch { network.state.collect { n -> session.reachability.deviceNetwork(n.online) } }
            // Back online (PLAN.md A10): the plays queued meanwhile are reported and the offline database synced again;
            // while offline with a network, the server is tried now and then so alone mode notices it coming back.
            BackOnline(
                session.reachability,
                this,
                probe = { session.api.send(HttpMethod.Get, AccountSession.ME_PATH) },
                cameBack = {
                    syncOffline()
                    reporters[accountKey]?.flush()
                },
            ).start()
            // Downloads completing count as local at once.
            launch { mutableDownloads.collect { d -> avail.watch(d?.takeIf { downloadsAccount == accountKey }) } }
            session.state.collect { st ->
                if (st is SessionState.SignedOut && (mutableScreen.value as? AppScreen.Frame)?.frame === frame) {
                    frame.close()
                    scope.launch { showSignIn() }
                }
            }
        }
    }

    private fun showSignIn() {
        watchJob?.cancel()
        pendingRoutes.clear()
        mutableServersOpen.value = false
        mutableInUse.value = null
        servers.reset()
        // Signing in there (or picking an account) switches to it (ServersHost.switchTo).
        mutableScreen.value = AppScreen.SignIn(servers)
    }

    private fun openDebug(frame: FrameViewModel) {
        if ((mutableScreen.value as? AppScreen.Frame)?.frame !== frame) return
        watchJob?.cancel()
        mutableServersOpen.value = false
        mutableInUse.value = null
        frame.close()
        mutableScreen.value = AppScreen.Debug(newDebug())
    }

    private fun logOut(session: AccountSession, frame: FrameViewModel) {
        if ((mutableScreen.value as? AppScreen.Frame)?.frame !== frame) return
        watchJob?.cancel()
        mutableServersOpen.value = false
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
            navigators.remove(AccountKey(session.serverId, session.userId))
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

    private suspend fun session(key: AccountKey): AccountSession? = try {
        sessions.session(key.serverId, key.userId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /**
     * Local alone mode and room switching for [session]'s account: its alone state, the room it was in and the
     * plays still to report are kept in the prefs under the server and account (the plays in its [offline] database
     * when there is one); finished alone plays are sent to `POST /api/me/plays` (and whatever is left from earlier
     * runs at once).
     */
    private fun localRooms(
        session: AccountSession,
        name: String,
        opener: FrameRoomOpener,
        offline: OfflineStore?,
        availability: StateFlow<Availability>,
    ): LocalFrameRooms {
        val store = accountStore(session)
        val plays = if (offline != null) OfflinePlayQueueStorage(offline, store) else KeyValuePlayQueueStorage(store)
        val reporter = PlayReporter(plays, ApiPlaysSender(session.api))
        reporters[AccountKey(session.serverId, session.userId)] = reporter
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
        val alone = AloneSession(
            store,
            user = Actor(ActorKind.USER, session.userId, name),
            // Plays made while the server can't be reached are reported later as `offline`.
            online = { !session.reachability.offline.value },
            onPlayFinished = { p -> reporter.enqueue(p); flush() },
            playableHere = { item -> availability.value.playable(item.id) },
        )
        flush()
        return LocalFrameRooms(alone, store, opener, windowId, scope, playback.dispatcher) { s ->
            AloneFrameRoom(s, playback.players, aloneMedia(session), scope, playback.dispatcher, availability = availability).also { it.start() }
        }
    }

    /**
     * Local alone mode's media for [session] on the players' scope: read through the account's range cache once its
     * download manager runs (PLAN.md A10 "Play while downloading"); before that (or without offline storage) signed
     * URLs where the players can't send headers (an entry waits while they are fetched), otherwise the bearer header
     * (nothing loads until the token is read).
     */
    private fun aloneMedia(session: AccountSession): (CoroutineScope) -> AloneMedia = { playerScope ->
        val maxGainDb = maxGainDbOf(playback.maxGain)
        val downloads = downloadsOf(session)
        val cache = PlaybackCache(session.baseUrl, downloads, playerScope)
        if (playback.signedUrls) {
            val signed = session.signedMedia(playerScope)
            val media = cache.media(signed::media)
            val resolver = ChosenSourceResolver(playback.canPlay, maxGainDb, media).also { it.onFailed = signed::failed }
            AloneMedia(
                resolver,
                waitForSource = { _, item ->
                    cache.waiting(item.id) || downloads() == null && signedPending(signed.status(item.id, item.audioUrl ?: item.videoUrl ?: ""))
                },
                clear = signed::clear,
                cache = cache,
            )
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
            val media = cache.media { item: RoomItem, chosen -> if (token.read) bearer(item, chosen) else null }
            val resolver = ChosenSourceResolver(playback.canPlay, maxGainDb, media)
            AloneMedia(resolver, waitForSource = { _, item -> cache.waiting(item.id) || downloads() == null && !token.read }, cache = cache)
        }
    }

    /** [session]'s account's part of the prefs (its alone state, plays to report, appearance). */
    private fun accountStore(session: AccountSession): KeyValueStore =
        PrefixedKeyValueStore(playback.prefs ?: memoryPrefs, accountPrefix(session.serverId, session.userId))

    /** The keys of an account's part of the prefs start with this. */
    private fun accountPrefix(serverId: String, userId: String): String = ACCOUNT_PREFIX + serverId + "." + userId + "."

    /** The prefs without a platform store (tests): in memory for this run. */
    private val memoryPrefs = MemoryKeyValueStore()

    private class TokenHolder {
        @Volatile var value: String? = null

        @Volatile var read = false
    }

    private fun signedPending(status: SignedUrlsStatus): Boolean =
        status == SignedUrlsStatus.NONE || status == SignedUrlsStatus.FETCHING || status == SignedUrlsStatus.RETRYING

    private fun defaultRoom(session: AccountSession, ref: String): FrameRoom {
        val key = AccountKey(session.serverId, session.userId)
        // The room fork's songs (the connection lost) are queued as offline plays with the account's alone plays.
        return ListenFrameRoom(session, tokens, ref, windowId, playback, scope, downloadsOf(session), { p -> reporters[key]?.enqueue(p) }, device)
            .also { it.start() }
    }

    /** Each account's queue of plays to report (made with its local alone mode). */
    private val reporters = HashMap<AccountKey, PlayReporter>()

    /** [session]'s account's download manager while it is the one in use (read on every source), else null. */
    private fun downloadsOf(session: AccountSession): () -> MediaDownloads? {
        val key = AccountKey(session.serverId, session.userId)
        return { mutableDownloads.value?.takeIf { downloadsAccount == key } }
    }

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

    /** This install's device id, kept in the device-wide prefs (a new one each start without them). */
    private fun stableDeviceId(): String {
        val prefs = playback.prefs
        val saved = try {
            prefs?.get(DEVICE_ID_KEY)
        } catch (_: Exception) {
            null
        }
        if (saved != null && Devices.validId(saved)) return saved
        val id = UuidV7Generator().next()
        try {
            prefs?.set(DEVICE_ID_KEY, id)
        } catch (_: Exception) {
            // A new one next time.
        }
        return id
    }

    companion object {
        /** Where this install's window id is kept. */
        const val WINDOW_ID_KEY = "togethertunes.windowId"

        /** Where this install's device id is kept (play on several devices; never deleted at sign-out). */
        const val DEVICE_ID_KEY = "togethertunes.deviceId"

        /** Every account's part of the prefs starts with this (then `<server>.<user>.`). */
        const val ACCOUNT_PREFIX = "account." // not-ui

        /** The debug screen's way back to the app. */
        const val CLOSE_DEBUG = "Close debug screen"

        /** A link that names no screen of the app. */
        const val NOT_A_LINK = "That isn't a link to a room or an item."

        /** The heading of the alert for a link the system handed over that couldn't be opened. */
        const val LINK_TITLE = "Couldn't open the link"

        const val OK = "OK"

        /** A link to a server that isn't added here. */
        fun unknownServer(address: String): String =
            "That link is for $address, which isn't added here. Add it in Servers and accounts, then open the link again."

        /** A link to a server added here where no account is signed in. */
        fun signInFirst(server: String): String = "Sign in on $server first, then open the link again."
    }
}
