package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.ExtraApis
import io.siggi.togethertunes.shared.alone.LOCAL_ALONE_ROOM_ID
import io.siggi.togethertunes.shared.alone.LeaveChoice
import io.siggi.togethertunes.shared.room.RoomLink
import io.siggi.togethertunes.shared.alone.LeaveOffer
import io.siggi.togethertunes.shared.alone.leaveOffer
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.smallCoverUrl
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.FrameRoomOpener
import io.siggi.togethertunes.shared.frame.FrameRooms
import io.siggi.togethertunes.shared.frame.LocalAutoplay
import io.siggi.togethertunes.shared.frame.OFFLINE_ACTION
import io.siggi.togethertunes.shared.frame.ManageRoomApi
import io.siggi.togethertunes.shared.frame.OverlayLayoutApi
import io.siggi.togethertunes.shared.api.model.OverlayLayout
import io.siggi.togethertunes.shared.frame.RoomOutputsApi
import io.siggi.togethertunes.shared.frame.RoomPanelApi
import io.siggi.togethertunes.shared.alone.roomItemOf
import io.siggi.togethertunes.shared.api.model.PlaylistBuiltin
import io.siggi.togethertunes.shared.frame.RoomsApi
import io.siggi.togethertunes.shared.frame.displayName
import io.siggi.togethertunes.shared.frame.isAlone
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.SearchApi
import io.siggi.togethertunes.shared.library.PlaylistApi
import io.siggi.togethertunes.shared.time.MonotonicClock
import io.siggi.togethertunes.shared.time.wallClockMs
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.upload.UploadSource
import io.siggi.togethertunes.shared.room.MOVE_PLAYER_TEXT
import io.siggi.togethertunes.shared.room.OverlayInput
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.overlayPlan
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// The app frame around the screens (the web's `frame.ts` with the rules of `panels.ts`; ui.md "Layout
// (desktop)"): who is signed in and the header's account menu, the left sidebar (Library | Rooms), the
// right panel (Queue | Recents | Room) of the room open here, and the player bar. Every platform draws
// [FrameState]; the logic is here so it is the same everywhere. The server enforces every rule.

/**
 * Who is signed in, for the header's account button; [avatarUrl] as the server sends it (relative), [pictureUrl] the
 * absolute one to load (null: the letter avatar).
 */
data class FrameUser(val id: String, val name: String, val username: String, val avatarUrl: String? = null, val pictureUrl: String? = null) {
    /** The letter avatar's letter and colour without a picture (`avatar.ts avatarPlaceholder`). */
    val letter: String get() = avatarLetter(name)
    val colour: Int get() = avatarColourIndex(id)
}

/** The left sidebar's tabs. */
enum class SidebarTab(val label: String) {
    LIBRARY("Library"),
    ROOMS("Rooms"),
}

/**
 * An entry of the Library tab: a library list, with a [count] (Uncategorized Items while there are any). Liked
 * Songs is drawn as its [playlist] row once that exists (its autoplay dot and menu).
 */
data class SidebarEntry(
    val route: Route,
    val label: String,
    val count: Int? = null,
    val selected: Boolean = false,
    val playlist: SidebarPlaylist? = null,
)

/** One of the user's playlists (or Liked Songs, [builtin]) in the Library tab ([PlaylistManager]). */
data class SidebarPlaylist(
    val id: String,
    val name: String,
    val route: Route,
    /** Its screen is the one shown. */
    val selected: Boolean = false,
    /** Liked Songs (never renamed, deleted or dragged). */
    val builtin: Boolean = false,
    /** The autoplay dot: null without a room open here (no dot), else whether it is selected there. */
    val autoplay: Boolean? = null,
    /** It drags up and down in the sidebar (`PUT /api/playlists/order`). */
    val draggable: Boolean = false,
) {
    /** The dot's accessibility label and tooltip, the row's tooltip, the ⋯ button's label. */
    val dotLabel: String get() = PlaylistManager.dotLabel(name, autoplay == true)
    val dotHint: String get() = PlaylistManager.dotHint(autoplay == true)
    val hint: String? get() = PlaylistManager.rowHint(autoplay)
    val moreLabel: String get() = PlaylistManager.moreFor(name)
}

/** A room in the Rooms tab, with its listener count; [current] is the room open here. */
data class SidebarRoom(
    val id: String,
    val name: String,
    val route: Route,
    val listeners: Int?,
    val current: Boolean = false,
)

/** The left sidebar. */
data class SidebarState(
    val tab: SidebarTab = SidebarTab.LIBRARY,
    val library: List<SidebarEntry> = emptyList(),
    val playlists: List<SidebarPlaylist> = emptyList(),
    val rooms: List<SidebarRoom> = emptyList(),
    /** "Loading…", "No rooms yet." / "No room matches." or why the list couldn't be loaded; null while it shows rooms. */
    val roomsStatus: String? = null,
    /** The Rooms tab's search ([RoomsViewModel.setQuery]). */
    val roomsQuery: String = "",
    /** "New Room +" shows (`rooms.create`; [RoomsViewModel.openNewRoom]). */
    val newRoom: Boolean = false,
    /** + New Playlist shows (the playlists can be managed). */
    val newPlaylist: Boolean = false,
    /** Other people's playlists selected for autoplay in the room open here ("Autoplay from others"). */
    val others: List<OthersAutoplayRow> = emptyList(),
    /** The open playlist menu. */
    val playlistMenu: PlaylistMenuState? = null,
    /** A playlist question (New, Rename, Delete) or alert waiting for an answer. */
    val playlistDialog: PlaylistDialog? = null,
    /** Why the last playlist action failed (the line under the playlists). */
    val playlistError: String? = null,
)

/** The player bar's ⋯ menu items (ui.md "Player bar"). */
enum class PlayerMenuKind { AUDIO_ONLY, REQUESTS_ONLY, SHOW_QR, NOW_PLAYING_VIEW, FULLSCREEN }

/** A ⋯ menu item: a toggle when [checked] isn't null. */
data class PlayerMenuItem(
    val kind: PlayerMenuKind,
    val label: String,
    val checked: Boolean? = null,
    val enabled: Boolean = true,
    /** A tooltip, e.g. why it can't be changed. */
    val hint: String? = null,
)

/** What the mute button's context menu offers. */
enum class MuteMenuKind(val label: String) {
    MUTE_PLAYER("Mute player"),
    MUTE_UNTIL_END_OF_SONG("Mute only until end of song"),
}

/** The player bar. */
data class PlayerBarState(
    val title: String,
    /** Where the title leads: the item, the room, or the room list. */
    val titleRoute: Route,
    val artist: String,
    /** The cover's absolute URL (load with [FrameViewModel.imageHeaders]); null: the placeholder. */
    val coverUrl: String? = null,
    /** The small cover's absolute URL (the thumbnail, else the cover) for the player bar and the mini player. */
    val coverThumbUrl: String? = null,
    /** The missing-cover picture: the current item's media type, music when nothing plays. */
    val coverKind: CoverKind = CoverKind.MUSIC,
    /** A room is open here. */
    val hasRoom: Boolean = false,
    /** Previous / play-pause / next and seeking, or the listener's mute and heart only. */
    val controls: PlayerControls = PlayerControls.LISTENER,
    val playing: Boolean = false,
    /** The seek bar may be moved (controls and something current). */
    val canSeek: Boolean = false,
    /** The heart shows (a user and something current). */
    val heart: Boolean = false,
    val liked: Boolean = false,
    /** The volume slider, 0..100 (the gain is its square). */
    val volume: Int = 100,
    val muted: Boolean = false,
    val mutedUntilEndOfSong: Boolean = false,
    val menu: List<PlayerMenuItem> = emptyList(),
    /**
     * Another window of the same account holds the sound and the room has a ready current entry (also paused): the
     * card (the narrow Now Playing tab's artwork) shows **Move player here** ([FrameViewModel.moveSoundHere]).
     */
    val moveHere: Boolean = false,
    /**
     * The devices button and its list (play on several devices, ui.md): shows while the room socket has sent the
     * person's devices; null otherwise (no room, local alone mode, before the socket said).
     */
    val devices: DevicesState? = null,
) {
    /** The Move player here button's label. */
    val moveHereLabel: String get() = FrameViewModel.MOVE_PLAYER_HERE

    val muteMenu: List<MuteMenuKind> get() = MuteMenuKind.entries

    /** The play button's label. */
    val playLabel: String get() = if (playing) FrameViewModel.PAUSE else FrameViewModel.PLAY

    /** The mute button's label and its tooltip. */
    val muteLabel: String get() = if (muted) FrameViewModel.UNMUTE else FrameViewModel.MUTE
    val muteHint: String
        get() = when {
            !muted -> FrameViewModel.MUTE_HINT
            mutedUntilEndOfSong -> FrameViewModel.MUTED_UNTIL_END_HINT
            else -> FrameViewModel.UNMUTE
        }

    val heartLabel: String get() = if (liked) FrameViewModel.UNLIKE else FrameViewModel.LIKE
}

/**
 * The devices list (the devices button beside the media controls; ui.md "Play on several devices"): the switch
 * [multiOutput] at the top, the platform's own picker for a speaker or TV ([playbackTarget]: only while this window
 * plays), then one row per device ([rows], [Devices.rows]). A tap on a row is [FrameViewModel.tapDevice], the switch
 * [FrameViewModel.setMultiOutput].
 */
data class DevicesState(
    val multiOutput: Boolean,
    val rows: List<io.siggi.togethertunes.shared.room.DeviceRow>,
    /** This window plays: the platform's picker (AirPlay, the system output switcher) shows under the switch. */
    val playbackTarget: Boolean,
) {
    /** The button's label and the list's title. */
    val title: String get() = io.siggi.togethertunes.shared.room.Devices.DEVICES_TITLE

    /** The switch's label. */
    val multiLabel: String get() = io.siggi.togethertunes.shared.room.Devices.MULTI_OUTPUT_TEXT

    /** The platform picker's label. */
    val playbackTargetLabel: String get() = io.siggi.togethertunes.shared.room.Devices.PLAYBACK_TARGET_TEXT
}

/** The seek bar and its times, refreshed while something plays. */
data class PlayerProgress(
    val positionMs: Double = 0.0,
    /** At least 1 (the seek bar's maximum). */
    val durationMs: Double = 1.0,
    val position: String = "0:00",
    val duration: String = "0:00",
)

/** What the frame shows. */
data class FrameState(
    val user: FrameUser?,
    val accountMenu: List<AccountAction>,
    val sidebar: SidebarState,
    /** The right panel, or null without a room (it is hidden then, as on the web). */
    val panel: PanelState?,
    val player: PlayerBarState,
    /** A refused action or a failed request, until the next one. */
    val error: String? = null,
    /** Leave's fork / restore question (or a deleted room's, which can't be cancelled), until answered. */
    val leave: LeaveOffer? = null,
    /** The room view's own parts while a room is open here (its queue, people and Earlier are [panel]'s). */
    val roomView: RoomViewState? = null,
    /** The wide Now Playing View of the room open here, while it shows; null otherwise (and on the narrow layout). */
    val nowView: NowViewState? = null,
    /** The song playing for this user, whose title the lists draw in the accent ([PlayingSong.marks]); null: none. */
    val playing: PlayingSong? = null,
    /** The offline banner and the room's connection (PLAN.md A10); null while the server is reachable and the room live. */
    val connection: ConnectionState? = null,
    /**
     * A short notice of something the app did by itself (the headphones went away: [OutputLossRules]), shown for a few
     * seconds over the frame until [FrameViewModel.dismissNotice]; null: none.
     */
    val notice: String? = null,
    /** The wide header's Back and Forward buttons. */
    val history: HistoryButtons = HistoryButtons(),
)

/** The wide header's Back and Forward buttons ([FrameViewModel.back], [FrameViewModel.forward]): enabled or not. */
data class HistoryButtons(val canGoBack: Boolean = false, val canGoForward: Boolean = false) {
    val backLabel: String get() = FrameViewModel.HISTORY_BACK
    val forwardLabel: String get() = FrameViewModel.HISTORY_FORWARD
}

/** One screen of a Back or Forward button's menu: its title, and [steps] to pass to [FrameViewModel.go]. */
data class HistoryMenuEntry(val label: String, val steps: Int)

/**
 * The server can't be reached (PLAN.md A10 "Offline detection"): [banner] once it lasted a few seconds (short blips
 * don't flicker it), and the room open here playing its read-only fork ([room] RECONNECTING or WAITING), with
 * "Switch to alone mode" ([FrameViewModel.switchToAlone]).
 */
data class ConnectionState(
    /** "You're offline. Playing what's on this device." shows. */
    val banner: Boolean,
    /** The room open here: live, reconnecting (its fork plays) or waiting (the fork ran out). */
    val room: RoomLink = RoomLink.LIVE,
) {
    val bannerText: String get() = FrameViewModel.OFFLINE_BANNER

    /** The room's line: "Reconnecting…" or "Waiting for the connection…"; null while live. */
    val roomText: String?
        get() = when (room) {
            RoomLink.LIVE -> null
            RoomLink.RECONNECTING -> FrameViewModel.RECONNECTING
            RoomLink.WAITING -> FrameViewModel.WAITING_FOR_CONNECTION
        }

    /** "Switch to alone mode" shows (the room plays its fork). */
    val switchToAlone: Boolean get() = room != RoomLink.LIVE

    val switchToAloneLabel: String get() = FrameViewModel.SWITCH_TO_ALONE
}

/**
 * The Now Playing View (ui.md): the window filled with the video (letterboxed) or the card for audio ([stage], the
 * room view's), the player bar over it hiding itself ([AutoHide]), and the QR overlay where the stream shows it.
 */
data class NowViewState(
    val stage: RoomStage,
    /** The QR overlay to draw over the video or card (Show QR code on and the stream shows it now), or null. */
    val qr: OverlayLayout? = null,
) {
    /** The Close button's label. */
    val closeLabel: String get() = FrameViewModel.EXIT_NOW_PLAYING_VIEW
}

/**
 * The frame's state ([state], [progress], [nav]) and actions, for one signed-in account.
 *
 * - **Navigation** through [navigate] (links, the sidebar, the search field, the account menu); a room's
 *   view or Now Playing View opens that room here unless it is the one open (by slug or id), like the web
 *   shell.
 * - **Rooms** ([localRooms], A6): local alone mode plays whenever no room is open (the panel says "On your
 *   own"); opening a room joins it and sets the local state aside; [leave] asks fork or restore ([leaveAnswer])
 *   and plays alone again; a room deleted while open asks the same without Cancel; New Room ([roomsList])
 *   joins the new room and moves the local song and queue in. At [start] the room the user was in when the
 *   app last ran is joined again. Without [localRooms] (tests) rooms just open and close.
 * - **Sidebar:** the Library entries with the Uncategorized count and the user's playlists (loaded at
 *   [start] and again after a like, [refreshLibrary]), and the room list ([roomsList]).
 * - **Right panel** while a room is open: its name ("On your own" while alone), Leave, the tabs, and the
 *   rows of the queue, Recents and the people.
 * - **Player bar:** by `you.canSkip` the controls or only the listener's mute and heart; the seek bar; the
 *   volume (squared, remembered in [prefs]) and mute with "Mute only until end of song"; the heart (users);
 *   the ⋯ menu (Audio Only, Requests-only mode, Show QR code in the Now Playing View, Now Playing View,
 *   Fullscreen through [onFullscreen]).
 *
 * Call [start] once and [close] at the end. Runs on [scope] (the main thread); the room's players run on
 * their own thread inside the [FrameRoom]. [tickMs] is how often [progress] moves while a room is open
 * (0: never by itself; tests call [tick]).
 */
class FrameViewModel(
    private val api: FrameApi,
    private val rooms: FrameRoomOpener,
    private val scope: CoroutineScope,
    val nav: Navigator = Navigator(),
    private val prefs: KeyValueStore? = null,
    initialUser: FrameUser? = null,
    private val debugMenu: Boolean = true,
    private val tickMs: Long = TICK_MS,
    /** Log out (the account is signed out by the app). */
    private val onLogOut: () -> Unit = {},
    /** The debug screen. */
    private val onDebug: () -> Unit = {},
    /** Fullscreen toggled (the window, or the system bars on Android). */
    private val onFullscreen: () -> Unit = {},
    /** The library lists' server calls (null: the middle shows only the screens' titles). */
    libraryApi: LibraryApi? = null,
    /** The playlist management's server calls (null: the playlists only open). */
    playlistApi: PlaylistApi? = null,
    /** More server calls, for the parts only some builds have. */
    extraApis: ExtraApis = ExtraApis(),
    /** The item page's server calls (null: the item page shows only its title). */
    itemApi: ItemApi? = null,
    /** Makes the item page's player (the trim preview; null: no player on the page). */
    private val previewPlayers: (() -> io.siggi.togethertunes.shared.player.PreviewPlayer)? = null,
    nowMs: () -> Double = MonotonicClock::nowMs,
    /** The wall clock (epoch ms), for the Discord status's progress bar. */
    private val wallNowMs: () -> Double = ::wallClockMs,
    /** The room list's server calls (null: [FrameApi.rooms], without search or New Room). */
    roomsApi: RoomsApi? = null,
    /** Local alone mode and room switching (null: rooms just open and close, no alone mode). */
    private val localRooms: FrameRooms? = null,
    /** The right panel's server calls: Recents alone and the moderation menu (null: neither). */
    panelApi: RoomPanelApi? = null,
    /** The room view's output calls: the quick output buttons (null: none). */
    outputsApi: RoomOutputsApi? = null,
    /** The room's QR overlay layout for the Now Playing View's Show QR code (null: offered by the room's mode alone, never drawn). */
    private val overlayApi: OverlayLayoutApi? = null,
    /** Manage Room's server calls (null: Manage Room shows only its title). */
    manageApi: ManageRoomApi? = null,
    /** The search's server calls (null: no search results, no dropdown). */
    searchApi: SearchApi? = null,
    /** The uploads' server calls (null: no "+ Upload files"). */
    uploadsApi: UploadsApi? = null,
    /** The user settings' server calls (null: the settings screen shows only its title). */
    settingsApi: io.siggi.togethertunes.shared.settings.SettingsApi? = null,
    /** The user's preferences changed (loaded or chosen in the settings): the app applies the appearance. */
    private val onPrefs: (UserPrefs) -> Unit = {},
    /** The Encodes screen's server calls (null: the Encodes screen shows only its title). */
    jobsApi: io.siggi.togethertunes.shared.jobs.JobsApi? = null,
    /** The servers and accounts screen (null: not in the account menu). */
    private val onServers: (() -> Unit)? = null,
    /**
     * Opens a pasted link across the servers added here (the app's [AppViewModel.openLink]); null when it opened,
     * else why not. Null: only links of this server ([openLink] without a base: paths).
     */
    private val onOpenLink: ((String) -> String?)? = null,
    /** Administration's server calls (null: Administration shows only its title). */
    adminApi: io.siggi.togethertunes.shared.admin.AdminApi? = null,
    /** Where Administration remembers an unfinished zip upload (per account). */
    adminStore: KeyValueStore? = null,
    /** Administration's server half (Settings, Fonts, Card images); with [adminJobsApi], null: only the people half. */
    serverAdminApi: io.siggi.togethertunes.shared.admin.ServerAdminApi? = null,
    /** Administration's Jobs. */
    adminJobsApi: io.siggi.togethertunes.shared.jobs.AdminJobsApi? = null,
    /** The account's "Available offline" (PLAN.md A10; null until its downloads start, or without offline storage). */
    offlinePlaylists: StateFlow<io.siggi.togethertunes.shared.offline.OfflinePlaylists?>? = null,
    /** Whether the server can't be reached now ([io.siggi.togethertunes.shared.offline.ServerReachability.offline]); null: always online. */
    private val offline: StateFlow<Boolean>? = null,
    /** How long the server must be unreachable before the offline banner shows. */
    private val offlineBannerMs: Long = OFFLINE_BANNER_DELAY_MS,
    /** What can play on this device now (PLAN.md A10 "Alone mode offline"); null: everything, always online. */
    availability: StateFlow<io.siggi.togethertunes.shared.offline.Availability>? = null,
    /** The account's download manager, for Settings → Storage (null: no offline storage, no Storage tab). */
    downloads: StateFlow<io.siggi.togethertunes.shared.offline.MediaDownloads?>? = null,
    /** After Clear cache: what can play offline is read again. */
    onCacheCleared: () -> Unit = {},
    /** Where this device keeps the sign-in, read when Settings → Account draws (the desktop's store opens in the background). */
    private val tokenStorage: () -> io.siggi.togethertunes.shared.auth.TokenStorageKind = { io.siggi.togethertunes.shared.auth.TokenStorageKind.SYSTEM },
    /** This install's device id (play on several devices: Settings → This device names it); null: no such setting. */
    private val deviceId: String? = null,
) {
    /**
     * What can play on this device now: while offline, the lists grey out songs without a local copy
     * ([io.siggi.togethertunes.shared.offline.Availability.greyed]) and edits (likes, playlist edits, adding media) are
     * disabled with "You're offline." ([OFFLINE_ACTION]).
     */
    val availability: StateFlow<io.siggi.togethertunes.shared.offline.Availability> =
        availability ?: MutableStateFlow(io.siggi.togethertunes.shared.offline.Availability.ONLINE)

    /** Edits can't be made now (the server can't be reached). */
    internal val editsOffline: Boolean get() = availability.value.offline

    private val libraryApi: LibraryApi? = libraryApi

    /** The library lists in the middle ([LibraryLists.list] for a list route, the search results too), or null without [libraryApi]. */
    val library: LibraryLists? = libraryApi?.let { LibraryLists(it, scope, prefs, titleOf = ::title, host = songHost(), search = searchApi, offline = offlinePlaylists, extraApis = extraApis) }

    /** The search field's dropdown (the wide header, the narrow Search tab's bar), or null without [searchApi]. */
    val searchDrop: SearchDropViewModel? = if (libraryApi != null && searchApi != null) {
        SearchDropViewModel(searchApi, libraryApi, scope, songHost(), { navigate(it) }, nowMs, extraApis = extraApis)
    } else {
        null
    }

    private var me: Me? = null
    private var user: FrameUser? = initialUser

    /** Debug mode (the user's preference): the account menu offers Send diagnostics. */
    private var debugMode = false

    /** The user settings (Preferences, Account, Sessions, Invites), or null without a [SettingsApi]. */
    val settings: SettingsViewModel? = settingsApi?.let {
        SettingsViewModel(it, scope, settingsHost(), storage = downloads?.let { d -> StorageViewModel(d, scope, onCacheCleared) })
    }

    /** The Encodes screen (the encode jobs of the user's library items), or null without a [JobsApi]. */
    val encodes: EncodesViewModel? = jobsApi?.let { EncodesViewModel(it, scope) }

    /** Administration (the people half, and the server half with its calls), or null without an [AdminApi]. */
    val admin: AdminViewModel? = adminApi?.let {
        AdminViewModel(
            it, scope, adminHost(), adminStore ?: io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore(),
            server = serverAdminApi, jobs = adminJobsApi, extraApis = extraApis,
        )
    }

    /** Whether Administration was showing at the last redraw (it opens, loading its section, when it comes up). */
    private var adminShown = false

    /** The settings section last opened (the route's), so a return to the settings reopens the right tab. */
    private var openedSettings: Route.Account? = null

    /** The frame's parts only some builds have. */
    val extras: FrameExtras = frameExtras(this, extraApis, scope, nowMs)

    /**
     * The uploads (the box, the type question, the Show episodes dialog) of picked files, or null without an
     * [UploadsApi]. Kept going while other screens show; stopped by [close].
     */
    val uploads: UploadsViewModel? = uploadsApi?.let {
        UploadsViewModel(
            it, scope,
            onChanged = { t ->
                library?.uploaded(t)
                refreshLibrary()
            },
            onReport = { _, text, error -> library?.uploadReport(text, error) },
        )
    }

    /** The item pages in the middle ([ItemPages.page] for an item route), or null without an [ItemApi]. */
    val items: ItemPages? = itemApi?.let { ItemPages(it, scope, itemHost(), extraApis) }

    /** Manage Room in the middle ([ManageRooms.page] for a Manage Room route), or null without a [ManageRoomApi]. */
    val manage: ManageRooms? = manageApi?.let { ManageRooms(it, scope, manageHost(), if (tickMs > 0) ManageRoomViewModel.LIVE_TICK_MS else 0L) }

    /** The Library tab's playlists: their dots, menus, questions, order and the others' autoplay playlists. */
    val playlistManager: PlaylistManager = PlaylistManager(playlistApi, scope, playlistHost(), nowMs)
    /** The room list (the sidebar's Rooms tab, the Rooms screen) and New Room. */
    val roomsList: RoomsViewModel = RoomsViewModel(roomsApi ?: FrameApiRooms(api), scope, roomsHost())

    private var uncategorized = 0
    private var sidebarTab = SidebarTab.LIBRARY
    /** The right panel's queue, Recents and people, and their actions. */
    val panel: RoomPanel = RoomPanel(panelApi, scope, panelHost())
    /** The room view's video area, Request Link and quick output buttons, and their actions. */
    val roomView: RoomViewModel = RoomViewModel(outputsApi, scope, roomViewHost(), nowMs, if (tickMs > 0) RoomViewModel.LOOKUP_TICK_MS else 0L)

    /** Where adds by drag and drop go (`POST …/entries` with a position); null without [UploadsApi]: the item page's call (at the end). */
    private val dropAddApi: UploadsApi? = uploadsApi
    private val dropItemApi: ItemApi? = itemApi

    /** The drop targets of the frame and what a drop on them does (drag and drop). */
    val dragDrop: DragDrop = DragDrop(dragDropHost(), scope)
    private var autoplayJob: Job? = null
    private var watchJob: Job? = null

    /** The local autoplay playlists whose songs are loaded (or loading). */
    private val autoplayLoaded = HashSet<String>()
    private val likes = HashMap<String, Boolean>()
    private val likesAsked = HashSet<String>()
    private val mute = MuteState()
    private var volume = parseVolume(prefs?.get(VOLUME_KEY))
    private var showQr = prefs?.get(SHOW_QR_KEY) == "1"

    /** The room's overlay layout and the [overlayLayoutKey] it was loaded for (fetched when the Now Playing View opens and the key changes). */
    private var overlayLayout: OverlayLayout? = null
    private var overlayKey: String? = null
    private var overlayJob: Job? = null

    /** The item page's player plays: the room is silent meanwhile (not the listener's mute). */
    private var previewDucked = false
    private var error: String? = null
    private var notice: String? = null

    private var room: FrameRoom? = null

    /** The room being switched to (joined, or alone: [ALONE_PENDING]) while [localRooms] works. */
    private var pendingRef: String? = null
    private val switching = Mutex()
    private var leaveQuestion: LeaveOffer? = null
    private var roomJob: Job? = null
    private var linkJob: Job? = null
    private var tickJob: Job? = null

    /** The room open here: live, or playing its fork while the connection is lost. */
    private var roomLink = RoomLink.LIVE

    /** The offline banner shows (the server unreachable for [offlineBannerMs]). */
    private var offlineBanner = false
    private var snap: RoomSnapshot? = null

    /** The name of the room open here as last seen (for a deleted room's question). */
    private var lastName: String? = null
    private var started = false
    private var closed = false

    private val mutableState = MutableStateFlow(build())
    private val mutableProgress = MutableStateFlow(PlayerProgress())

    /** What the frame shows. */
    val state: StateFlow<FrameState> = mutableState.asStateFlow()

    /** The seek bar and its times. */
    val progress: StateFlow<PlayerProgress> = mutableProgress.asStateFlow()

    private val mutableMediaSession = MutableStateFlow(SessionPlan.EMPTY)

    /**
     * What the system media controls hold (`mediasession.ts` rules, [MediaSessionRules.sessionPlan]): set when
     * anything but the clock changes (the position is that moment's; [SessionPlan.positionKey] says when to send it
     * again). Their buttons come back through [sessionAction].
     */
    val mediaSession: StateFlow<SessionPlan> = mutableMediaSession.asStateFlow()

    private val mutablePresence = MutableStateFlow<io.siggi.togethertunes.shared.presence.PresenceActivity?>(null)

    /**
     * What the Discord status shows (PLAN.md A9; desktop only, [io.siggi.togethertunes.shared.presence.PresenceController]):
     * what this device's player is heard playing, null while nothing is (paused, idle, muted, the sound elsewhere).
     * Set when anything but the clock changes, and on a seek (the progress bar moving by more than
     * [io.siggi.togethertunes.shared.presence.PresenceRules.SEEK_MS]).
     */
    val presence: StateFlow<io.siggi.togethertunes.shared.presence.PresenceActivity?> = mutablePresence.asStateFlow()

    /** The room open here (for the platform's video and the system media controls). */
    val currentRoom: FrameRoom? get() = room

    /** Loads the account, the sidebar and the rooms; opens the room of the start route, if any. */
    fun start() {
        if (started) return
        started = true
        val startRef = roomOf(nav.state.value.route)
        val lr = localRooms
        val away = lr?.away
        when {
            startRef != null -> openRoom(startRef)
            lr == null -> Unit
            away != null -> switchRoom(away.room) { lr.join(away.room, away.name) }
            else -> switchRoom(ALONE_PENDING) { lr.alone() }
        }
        scope.launch { loadMe() }
        settings?.load()
        scope.launch { loadLibrary() }
        loadRooms()
        scope.launch { nav.state.collect { redraw() } }
        scope.launch { roomsList.state.collect { redraw() } }
        watchOffline()
    }

    /** The banner shows once the server was unreachable for [offlineBannerMs] and hides as soon as it is back. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun watchOffline() {
        val source = offline ?: return
        scope.launch {
            source.collectLatest { off ->
                if (off) delay(offlineBannerMs)
                if (offlineBanner != off) {
                    offlineBanner = off
                    redraw()
                }
            }
        }
    }

    /**
     * "Switch to alone mode" while the room plays its fork (the connection lost; PLAN.md A10): the explicit exit.
     * The room is left (not rejoined once the connection is back) and local alone mode plays, starting with the fork's
     * current song and the rest of its queue. Nothing happens while the room is live.
     */
    fun switchToAlone() {
        val r = room ?: return
        val lr = localRooms ?: return
        if (r.isAlone()) return
        val copy = r.forkCopy() ?: return
        switchRoom(ALONE_PENDING) { lr.switchToAlone(copy) }
    }

    /** Stops the room and everything else. */
    fun close() {
        if (closed) return
        closed = true
        closeRoom()
        mutableMediaSession.value = SessionPlan.EMPTY
        mutablePresence.value = null
        roomsList.close()
        settings?.storage?.close()
        extras.close()
        uploads?.stop()
        searchDrop?.stop()
        library?.close()
        items?.close()
        manage?.close()
        encodes?.close()
        admin?.close()
    }

    // ---- Navigation ----

    /** Shows [route]; a room's view or Now Playing View opens that room here unless it is open already. */
    fun navigate(route: Route) = show(route, replace = false)

    /** Shows [route] in place of the screen shown (the web's `history.replaceState`; [Navigator.navigate] with replace). */
    fun replace(route: Route) = show(route, replace = true)

    private fun show(route: Route, replace: Boolean) {
        // The dropdown closes on every screen change, as on the web.
        searchDrop?.close()
        nav.navigate(route, replace)
        roomOf(route)?.let { ref -> if (!isThisRoom(ref)) openRoom(ref) }
        error = null
        redraw()
    }

    /** A link (a web URL on this server, or a path); false when it isn't a screen of the app. */
    fun openLink(link: String, baseUrl: String? = null): Boolean {
        val route = Route.parse(link, baseUrl) ?: return false
        navigate(route)
        return true
    }

    /** The header's search field: the results for [q] (the search screen without a query when blank). */
    fun search(q: String) = navigate(searchRoute(q))

    /** Back (the system's Back): the previous screen of the layout shown ([Navigator.back]). */
    fun back(narrow: Boolean = nav.state.value.narrow): Boolean = moved { nav.back(narrow) }

    /** Forward on the wide layout (the header's Forward button, Alt+→, ⌘], mouse button 5): [Navigator.forward]. */
    fun forward(): Boolean = moved { nav.forward() }

    /** [steps] screens back (negative) or forward on the wide layout (a Back / Forward button's menu): [Navigator.go]. */
    fun go(steps: Int): Boolean = moved { nav.go(steps) }

    /**
     * The menu of the wide header's Back button (or Forward with [forward]): the screens it can go to, the nearest
     * first, at most [HISTORY_MENU_MAX], titled as their screens are ([title]).
     */
    fun historyMenu(forward: Boolean): List<HistoryMenuEntry> {
        val s = nav.state.value
        val routes = if (forward) s.forward else s.backList
        return routes.take(HISTORY_MENU_MAX).mapIndexed { i, r -> HistoryMenuEntry(title(r), if (forward) i + 1 else -(i + 1)) }
    }

    private inline fun moved(move: () -> Boolean): Boolean {
        // The dropdown closes on every screen change, as on the web.
        if (!move()) return false
        searchDrop?.close()
        error = null
        redraw()
        return true
    }

    // ---- Narrow layout ----

    /**
     * The window's layout: narrow below [NARROW_MAX_WIDTH]. The layout coming in catches up with the other
     * one's place ([Navigator.setNarrow]); the room and its players aren't touched, so playback goes on.
     */
    fun setNarrow(narrow: Boolean) {
        nav.setNarrow(narrow, nowPlayingRoute())
        redraw()
    }

    /** A bottom tab chosen (the web's `tabAction`): the Room tab shows This Room while a room is open here. */
    fun selectTab(tab: MobileTab) {
        nav.selectTab(tab, roomRefForTab())
        if (tab == MobileTab.ROOM) loadRooms()
        error = null
        redraw()
    }

    /** The top bar's back button ([Navigator.up]). */
    fun up(): Boolean = nav.up().also { if (it) redraw() }

    /** The Room tab's sub-tabs: Rooms (the room list) or This Room (the room view of the room open here). */
    fun selectRoomSubTab(sub: RoomSubTab) {
        val s = nav.state.value
        if (s.tab != MobileTab.ROOM || s.roomSubTab == sub) return
        if (sub == RoomSubTab.THIS_ROOM && roomRefForTab() == null) return
        // Choosing the Room tab again switches between the two (Navigator.selectTab with the room open here).
        if (sub == RoomSubTab.ROOMS && roomRefForTab() == null) nav.selectTab(MobileTab.ROOM) else nav.selectTab(MobileTab.ROOM, roomRefForTab())
        redraw()
    }

    /**
     * The mini player tapped: Now Playing, on the room's Now Playing View route while a room is open here
     * (so a wide window shows the Now Playing View, as on the web), else the Now Playing tab.
     */
    fun openNowPlaying() {
        val now = nowPlayingRoute()
        if (now != null) navigate(now) else selectTab(MobileTab.NOW)
    }

    /** The Now Playing View route of the room open here (its slug, else the ref it was opened by). */
    private fun nowPlayingRoute(): Route.NowPlaying? {
        val r = room ?: return null
        return Route.NowPlaying(r.state.value?.room?.slug?.takeIf { it.isNotEmpty() } ?: r.ref)
    }

    /** The account menu. */
    fun account(action: AccountAction) {
        when (action) {
            AccountAction.DEBUG -> onDebug()
            AccountAction.LOG_OUT -> onLogOut()
            AccountAction.SERVERS -> onServers?.invoke()
            AccountAction.SEND_DIAGNOSTICS -> {
                navigate(Route.Account())
                settings?.sendDiagnostics()
            }
            else -> action.route?.let { navigate(it) }
        }
    }

    /** Joins [ref] again after leaving (the room view's Join). */
    fun join(ref: String) {
        if (!isThisRoom(ref)) openRoom(ref)
    }

    /** Whether [ref] (slug or id) is the room open here (or being joined). */
    fun isThisRoom(ref: String): Boolean {
        if (pendingRef != null && pendingRef == ref) return true
        val r = room ?: return false
        if (r.ref == ref) return true
        val info = r.state.value?.room ?: return false
        return info.id == ref || (info.slug.isNotEmpty() && info.slug == ref)
    }

    // ---- Sidebar and panel ----

    fun selectSidebarTab(tab: SidebarTab) {
        sidebarTab = tab
        if (tab == SidebarTab.ROOMS) loadRooms()
        redraw()
    }

    fun selectPanelTab(tab: PanelTab) {
        panel.tab = tab
        redraw()
    }

    /** A panel tab's heading double-clicked: the room view of the room open here. */
    fun openRoomView() = panel.openRoomView()

    /** Loads the playlists and the Uncategorized count again (and local autoplay's songs, which may have changed). */
    fun refreshLibrary() {
        scope.launch { loadLibrary() }
        room?.localAutoplay?.let { l ->
            autoplayLoaded.clear()
            loadAutoplaySongs(l, l.playlists.value)
        }
    }

    fun refreshRooms() = loadRooms()

    /**
     * The panel's Leave: asks fork or restore ([state]'s `leave`, answered by [leaveAnswer]); local alone mode
     * has nothing to leave. Without [localRooms] the room just closes.
     */
    fun leave() {
        val r = room ?: return
        if (localRooms == null) {
            closeRoom()
            redraw()
            return
        }
        if (r.isAlone()) return
        leaveQuestion = leaveOffer(r.displayName(), deleted = false)
        redraw()
    }

    /**
     * The answer to the leave question: [choice] leaves the room and plays alone (the room's song and queue,
     * or what played before); null cancels (not possible after the room was deleted).
     */
    fun leaveAnswer(choice: LeaveChoice?) {
        val q = leaveQuestion ?: return
        val lr = localRooms ?: return
        if (choice == null) {
            if (q.cancellable) {
                leaveQuestion = null
                redraw()
            }
            return
        }
        leaveQuestion = null
        switchRoom(ALONE_PENDING) { lr.leave(choice) }
    }

    // ---- Player bar ----

    /**
     * "Move player here" (over the card while another window of the same account holds the sound): this window takes
     * the sound; the server tells the other window, which drops its media and shows the button.
     */
    fun moveSoundHere() {
        room?.moveSoundHere()
    }

    /**
     * "Play on several devices at once" turned on or off (`sound.multi`); the server's answer comes as a new `devices`
     * list, its refusal shows as the error.
     */
    fun setMultiOutput(enabled: Boolean) {
        val r = room ?: return
        if (r.devices.value == null) return
        sendSound(r, io.siggi.togethertunes.shared.room.Devices.multiMessage(enabled))
    }

    /**
     * A device's row in the devices list tapped ([io.siggi.togethertunes.shared.room.Devices.click]): this device's row
     * while this window doesn't play takes the sound here ([moveSoundHere]); others are activated or deactivated
     * (`sound.activate` / `sound.deactivate`; a refusal such as `409 cannot_deactivate` shows as the error).
     */
    fun tapDevice(deviceId: String) {
        val r = room ?: return
        val list = r.devices.value ?: return
        when (val a = io.siggi.togethertunes.shared.room.Devices.click(list, deviceId)) {
            io.siggi.togethertunes.shared.room.DeviceAction.MoveHere -> {
                error = null
                r.moveSoundHere()
                redraw()
            }
            else -> io.siggi.togethertunes.shared.room.Devices.message(a)?.let { sendSound(r, it) }
        }
    }

    private fun sendSound(r: FrameRoom, msg: JsonObject) {
        scope.launch {
            try {
                r.request(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(message(e))
            }
        }
    }

    /**
     * The app came to the foreground or its window got focus: it is the window `sound.activate` picks for this device
     * (`sound.focus`).
     */
    fun windowFocused() {
        room?.focusWindow()
    }

    fun previous() = sendControl(PREVIOUS_MSG)

    fun next() = sendControl(NEXT_MSG)

    /** Play / pause by the timeline's state. */
    fun playPause() = sendControl(if (snap?.state?.timeline?.state == TimelineState.PLAYING) PAUSE_MSG else PLAY_MSG)

    /** The seek bar let go at [positionMs]. */
    fun seek(positionMs: Double) {
        val r = room ?: return
        if (!positionMs.isFinite()) return
        val msg = buildJsonObject {
            put("type", "seek")
            put("positionMs", max(0.0, positionMs).roundToLong())
        }
        scope.launch { if (!r.send(msg)) showError(NOT_CONNECTED) }
    }

    /**
     * A system media control's button (lock screen, notification, headphones): Play / Pause are the listener's own
     * unmute / mute (the room keeps playing), Next skips through the room, only while it is offered. While the sound is
     * elsewhere ([SessionPlan.soundElsewhere]) Play / Pause play and pause the room itself for people who may, and
     * unmute / mute the person's window that has the sound for everybody else ([SessionPlan.remoteMute], `sound.mute`).
     */
    fun sessionAction(action: SessionAction) {
        val plan = mutableMediaSession.value
        if (!plan.offers(action)) return
        if (plan.soundElsewhere && plan.remoteMute) {
            val holderMuted = room?.holderMuted?.value
            when (action) {
                SessionAction.PLAY -> if (holderMuted != false) muteSoundHolder(false)
                SessionAction.PAUSE -> if (holderMuted != true) muteSoundHolder(true)
                SessionAction.NEXT -> next()
            }
            return
        }
        if (plan.soundElsewhere) {
            val roomPlays = snap?.state?.timeline?.state == TimelineState.PLAYING
            when (action) {
                SessionAction.PLAY -> if (!roomPlays) sendControl(PLAY_MSG)
                SessionAction.PAUSE -> if (roomPlays) sendControl(PAUSE_MSG)
                SessionAction.NEXT -> next()
            }
            return
        }
        when (action) {
            SessionAction.PLAY -> if (mute.muted) {
                mute.unmute()
                applyVolume()
                redraw()
            }
            SessionAction.PAUSE -> if (!mute.muted) {
                mute.mute()
                applyVolume()
                redraw()
            }
            SessionAction.NEXT -> next()
        }
    }

    /** Mutes or unmutes the person's window that has the sound (`sound.mute`); the server's refusal shows as an error. */
    private fun muteSoundHolder(muted: Boolean) {
        val r = room ?: return
        val msg = buildJsonObject {
            put("type", "sound.mute")
            put("muted", muted)
        }
        scope.launch {
            try {
                r.request(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(message(e))
            }
        }
    }

    /** `sound.mute` from another window of the person: this window has the sound and mutes or unmutes as told. */
    private fun remoteMute(muted: Boolean) {
        if (muted == mute.muted) return
        if (muted) mute.mute() else mute.unmute()
        applyVolume()
        redraw()
    }

    /** The heart: likes or unlikes the current song. */
    fun toggleLike() {
        val item = snap?.state?.current?.item ?: return
        toggleLike(item.id)
    }

    /** A heart in the panel: likes or unlikes [itemId]. */
    fun toggleLike(itemId: String) {
        if (!canHeartNow()) return
        if (editsOffline) {
            showError(OFFLINE_ACTION)
            return
        }
        val liked = likes[itemId] == true
        scope.launch {
            try {
                api.setLiked(itemId, !liked)
                likes[itemId] = !liked
                error = null
                redraw()
                loadLibrary()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showError(message(e))
            }
        }
    }

    /** The volume slider (0..100); moving it up unmutes. */
    fun setVolume(slider: Int) {
        volume = slider.coerceIn(0, 100)
        prefs?.setSafely(VOLUME_KEY, volume.toString())
        if (volume > 0 && mute.muted) mute.unmute()
        applyVolume()
        redraw()
    }

    /** The mute button. */
    fun toggleMute() {
        mute.toggle()
        applyVolume()
        redraw()
    }

    /** A playback key ([PlaybackKeys]); false when it does nothing now (the key is then left to others). */
    fun playbackKey(key: PlaybackKey): Boolean {
        val player = mutableState.value.player
        if (!PlaybackKeys.enabled(key, player)) return false
        when (key) {
            PlaybackKey.PLAY_PAUSE -> playPause()
            PlaybackKey.NEXT -> next()
            PlaybackKey.PREVIOUS -> previous()
            PlaybackKey.VOLUME_UP, PlaybackKey.VOLUME_DOWN -> setVolume(PlaybackKeys.volumeAfter(key, player.volume))
            PlaybackKey.MUTE -> toggleMute()
        }
        return true
    }

    /** The mute button's context menu. */
    fun muteMenu(kind: MuteMenuKind) {
        when (kind) {
            MuteMenuKind.MUTE_PLAYER -> mute.mute()
            MuteMenuKind.MUTE_UNTIL_END_OF_SONG -> mute.muteUntilEndOf(snap?.state?.current?.entryId)
        }
        applyVolume()
        redraw()
    }

    /** A ⋯ menu item chosen; toggles get their new value in [on]. */
    fun menu(kind: PlayerMenuKind, on: Boolean? = null) {
        val r = room
        when (kind) {
            PlayerMenuKind.AUDIO_ONLY -> r?.setAudioOnly(on ?: !r.audioOnly.value)
            PlayerMenuKind.REQUESTS_ONLY -> r?.setRequestsOnly(on ?: (r.mode.value != RoomMode.REMOTE))
            PlayerMenuKind.SHOW_QR -> {
                showQr = on ?: !showQr
                prefs?.setSafely(SHOW_QR_KEY, if (showQr) "1" else "0")
            }
            PlayerMenuKind.NOW_PLAYING_VIEW -> toggleNowPlayingView()
            PlayerMenuKind.FULLSCREEN -> onFullscreen()
        }
        redraw()
    }

    /** The Now Playing View's Close button or Escape: back to where it was opened from, else the room view. */
    fun exitNowPlaying() {
        val route = nav.state.value.route
        if (route !is Route.NowPlaying || nav.state.value.narrow) return
        nav.exitNowPlaying(route.ref)
        redraw()
    }

    /** The app came back (to the foreground, from sleep, onto another network): see [FrameRoom.onForeground]. */
    fun onForeground() {
        room?.onForeground()
    }

    /**
     * The platform's sound output changed ([AudioRouteChange]; call on the players' thread, the main thread on Android
     * and Apple). When the output went away the app stops sounding here by [OutputLossRules]: local alone mode pauses,
     * a room with several devices playing takes this one out (`sound.deactivate`, silent here at once), any other room
     * switches playback off here (requests-only mode). The room is never paused, seeked or changed, nothing starts the
     * sound again by itself, and [FrameState.notice] says what happened. Anything else is ignored.
     */
    fun audioRouteChanged(change: AudioRouteChange) {
        val r = room ?: return
        val action = OutputLossRules.action(
            change,
            OutputLossInput(
                localAlone = r.localAutoplay != null,
                live = r.link.value == RoomLink.LIVE,
                loadsMedia = r.loadsMedia.value,
                playing = r.state.value?.timeline?.state == TimelineState.PLAYING,
                devices = r.devices.value,
            ),
        )
        when (action) {
            OutputLossAction.None -> return
            // Undispatched: local alone mode's session runs on this thread, so it pauses before this returns.
            OutputLossAction.Pause -> scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { r.send(PAUSE_MSG) }
            OutputLossAction.StopHere -> r.setRequestsOnly(true)
            is OutputLossAction.Deactivate -> {
                r.holdSound()
                val msg = io.siggi.togethertunes.shared.room.Devices.message(io.siggi.togethertunes.shared.room.DeviceAction.Deactivate(action.deviceId))!!
                scope.launch {
                    try {
                        r.request(msg)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Refused (e.g. the others stopped meanwhile: 409 cannot_deactivate) or not sent: off here instead.
                        if (room === r) r.setRequestsOnly(true)
                    }
                }
            }
        }
        notice = OutputLossRules.notice(action)
        redraw()
    }

    /** The notice was shown long enough, or closed. */
    fun dismissNotice() {
        if (notice == null) return
        notice = null
        redraw()
    }

    /**
     * The title of the screen for [route] (its large title, the narrow top bar's title): the list's name, the
     * playlist's or the room's name once known.
     */
    fun title(route: Route): String = when (route) {
        is Route.Playlist -> playlistManager.playlists.firstOrNull { it.id == route.id && route.room == null }?.name ?: library?.loadedTitle(route) ?: PLAYLIST
        is Route.Show -> route.name
        is Route.Item -> items?.loadedTitle(route) ?: screenTitle(route)
        is Route.Room, is Route.NowPlaying, is Route.RoomManage -> {
            val ref = route.roomRef.orEmpty()
            val name = if (isThisRoom(ref)) room?.state?.value?.room?.name else null
            val roomName = name ?: roomsList.state.value.rows.firstOrNull { it.id == ref || it.route == Route.Room(ref) }?.name ?: ref
            when (route) {
                is Route.NowPlaying -> NOW_PLAYING
                is Route.RoomManage -> MANAGE_ROOM
                else -> roomName
            }
        }
        else -> screenTitle(route)
    }

    /** The headers covers of this server need (the bearer header; none with signed URLs). */
    suspend fun imageHeaders(): Map<String, String> = api.imageHeaders()

    /** Moves the seek bar and the times along; ends "Mute only until end of song" when the song does. */
    fun tick() {
        val r = room
        val s = snap?.state
        val c = s?.current
        if (r == null || s == null || c == null) {
            mutableProgress.value = PlayerProgress()
        } else {
            val duration = (c.item.durationMs ?: 0L).toDouble()
            var p = max(0.0, positionAt(s.timeline, r.serverNow()))
            if (duration > 0) p = min(p, duration)
            mutableProgress.value = PlayerProgress(p, max(duration, 1.0), formatDuration(p), formatDuration(duration))
        }
        val wasMuted = mute.muted
        if (mute.current(c?.entryId) != wasMuted) {
            applyVolume()
            redraw()
        } else {
            updateMediaSession()
        }
    }

    /** The system media controls' plan from the room open here, this device's sound and the mute. */
    private fun updateMediaSession() {
        val r = room
        val s = snap
        val heard = r != null && s != null && s.stopped == null && s.mode == RoomMode.LISTEN && s.loadsMedia &&
            s.holder == SoundHolder.HERE
        // Another window of the person plays this room: the controls mirror it (PLAN.md A9).
        val elsewhere = r != null && s != null && s.stopped == null && s.holder == SoundHolder.ELSEWHERE
        val plan = MediaSessionRules.sessionPlan(
            SessionInput(
                state = if (r != null) s?.state else null,
                heard = heard,
                muted = mute.muted,
                serverNow = r?.serverNow() ?: 0.0,
                absoluteUrl = { api.absoluteUrl(it) },
                soundElsewhere = elsewhere,
                holderMuted = if (elsewhere) r?.holderMuted?.value else null,
            ),
        )
        if (plan.withoutPosition() != mutableMediaSession.value.withoutPosition()) mutableMediaSession.value = plan
        val activity = io.siggi.togethertunes.shared.presence.PresenceRules.activity(
            io.siggi.togethertunes.shared.presence.PresenceInput(
                state = if (r != null) s?.state else null,
                heard = heard,
                muted = mute.muted,
                videoShown = s != null && videoShown(s),
                serverNow = r?.serverNow() ?: 0.0,
                wallNow = wallNowMs(),
                absoluteUrl = { api.absoluteUrl(it) },
            ),
        )
        val shown = mutablePresence.value
        if (activity == null) {
            if (shown != null) mutablePresence.value = null
        } else if (!activity.sameAs(shown)) {
            mutablePresence.value = activity
        }
    }

    /** The current item's video is shown (a video item, not audio-only, in listen mode with media loaded). */
    private fun videoShown(s: RoomSnapshot): Boolean {
        val item = s.state?.current?.item ?: return false
        return item.kind == "video" && !item.presentAsAudio && item.videoUrl != null &&
            !(s.audioOnly && s.toggle.shown) && s.mode == RoomMode.LISTEN && s.loadsMedia
    }

    // ---- Internals ----

    /** The signed-in account holds [permission]. */
    internal fun hasPermission(permission: String): Boolean = me?.permissions?.contains(permission) == true

    /** The song interactions' view of the frame: the room open here, the account's rights, the refreshes. */
    private fun songHost(): SongHost = object : SongHost {
        override val room: FrameRoom? get() = this@FrameViewModel.room
        override val availability: io.siggi.togethertunes.shared.offline.Availability get() = this@FrameViewModel.availability.value
        override val signedIn: Boolean get() = (me?.kind?.ifEmpty { null } ?: ActorKind.USER) == ActorKind.USER
        override fun hasPermission(permission: String): Boolean = this@FrameViewModel.hasPermission(permission)

        override fun libraryChanged() = refreshLibrary()

        override fun unliked(itemId: String) {
            likes[itemId] = false
            redraw()
        }

        override val frameExtras: FrameExtras get() = extras

        override fun whenItemShown(itemId: String, action: (ItemPageViewModel) -> Unit) {
            items?.whenShown(itemId, action)
        }

        override val canUpload: Boolean get() = canUploadFiles()

        override fun upload(target: UploadTarget, files: List<UploadSource>) {
            if (editsOffline) {
                files.forEach { it.close() }
                showError(OFFLINE_ACTION)
            } else if (canUploadFiles()) {
                uploads?.upload(target, files)
            }
        }
    }

    /** Uploads [files] (picked for a list's "+ Upload files") to [target], where the account may upload files. */
    fun upload(target: UploadTarget, files: List<UploadSource>) {
        if (editsOffline) {
            files.forEach { it.close() }
            showError(OFFLINE_ACTION)
            return
        }
        if (canUploadFiles() && files.isNotEmpty() && target !is UploadTarget.Room) uploads?.upload(target, files)
    }

    /** The account may upload files (`library.upload`) and the frame has uploads. */
    private fun canUploadFiles(): Boolean = uploads != null && me?.permissions?.contains(UPLOAD_PERMISSION) == true

    /** The item page's view of the frame: the user's playlists, and the sidebar's refresh. */
    private fun itemHost(): ItemHost = object : ItemHost {
        override val playlists get() = playlistManager.playlists

        override fun libraryChanged() = refreshLibrary()

        override fun hasPermission(permission: String): Boolean = this@FrameViewModel.hasPermission(permission)

        override val canPreview: Boolean get() = previewPlayers != null

        override fun previewPlayer() = previewPlayers?.invoke()

        override val previewGain: Double get() = if (mute.muted) 0.0 else volumeGain(volume.toDouble())

        override fun duckRoom(on: Boolean) {
            if (previewDucked == on) return
            previewDucked = on
            applyVolume()
        }
    }

    /** Manage Room's view of the frame. */
    private fun manageHost(): ManageRoomHost = object : ManageRoomHost {
        override val myUserId: String get() = me?.id?.ifEmpty { null } ?: user?.id.orEmpty()

        override fun navigate(route: Route) = this@FrameViewModel.navigate(route)

        override fun replace(route: Route) = this@FrameViewModel.replace(route)

        override fun roomsChanged() = refreshRooms()

        override fun liveOutputs(roomId: String): List<OutputView>? =
            room?.state?.value?.takeIf { it.room.id == roomId && !it.room.alone }?.outputs
    }

    /** Something was added: the list shown loads again with the notice, and the sidebar's counts follow. */
    internal fun addedWithNotice(text: String) {
        library?.addedWithNotice(text)
        refreshLibrary()
    }

    /** The playlist management's view of the frame. */
    private fun playlistHost(): PlaylistHost = object : PlaylistHost {
        // Local alone mode has no server autoplay selection: its dots are on the device.
        override val roomId: String? get() = room?.takeIf { !it.isAlone() }?.state?.value?.room?.id?.ifEmpty { null }
        override val localAutoplay: LocalAutoplay? get() = room?.localAutoplay
        override val offline: Boolean get() = editsOffline
        override val myId: String? get() = me?.id ?: user?.id
        override val route: Route get() = nav.state.value.route

        override fun navigate(route: Route) = this@FrameViewModel.navigate(route)

        override fun forget(route: Route) {
            nav.forget(route, Route.Songs)
            redraw()
        }

        override suspend fun reloadLibrary() = loadLibrary()

        override fun reloadList(route: Route) {
            library?.reload()
        }

        override fun changed() = redraw()
    }

    /** The room view's view of the frame. */
    private fun roomViewHost(): RoomViewHost = object : RoomViewHost {
        override val room: FrameRoom? get() = this@FrameViewModel.room
        override fun absoluteUrl(path: String): String = api.absoluteUrl(path)
        override fun changed() = redraw()
        override val canUploadRequests: Boolean get() = uploads != null

        override fun uploadRequests(files: List<UploadSource>) {
            val r = this@FrameViewModel.room ?: return
            val st = r.state.value ?: return
            if (st.room.alone) return
            uploads?.upload(UploadTarget.Room(st.room.id.ifEmpty { r.ref }), files) { msg -> r.request(msg) }
        }
    }

    /** The drops' view of the frame. */
    private fun dragDropHost(): DragDropHost = object : DragDropHost {
        override val roomState: RoomState? get() = room?.state?.value
        override val canUpload: Boolean get() = canUploadFiles()
        override val frameExtras: FrameExtras get() = extras

        override fun list(route: Route): LibraryListViewModel? = library?.shown(route)

        override fun upload(target: UploadTarget, files: List<UploadSource>) {
            if (canUploadFiles()) this@FrameViewModel.upload(target, files) else files.forEach { it.close() }
        }

        override fun uploadRequests(files: List<UploadSource>) {
            val r = this@FrameViewModel.room
            val st = r?.state?.value
            val u = uploads
            if (r == null || st == null || st.room.alone || u == null) {
                files.forEach { it.close() }
                return
            }
            u.upload(UploadTarget.Room(st.room.id.ifEmpty { r.ref }), files) { msg -> r.request(msg) }
        }

        override fun movePlaylist(id: String, before: String?) = playlistManager.move(id, before)

        override fun moveQueue(entryIds: List<String>, before: String?, section: String) = panel.moveQueue(entryIds, before, section)

        override suspend fun request(msg: JsonObject): JsonObject = (room ?: throw IllegalStateException(ERROR)).request(msg)

        override suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?) {
            if (editsOffline) throw ApiException(0, io.siggi.togethertunes.shared.offline.OFFLINE_CODE, OFFLINE_ACTION)
            val a = dropAddApi
            if (a != null) {
                a.addToPlaylist(playlistId, itemId, beforeEntryId, choice)
            } else {
                (dropItemApi ?: throw IllegalStateException(ERROR)).addToPlaylist(playlistId, itemId, choice?.mediaType, choice?.show)
            }
        }

        override suspend fun addItemsToPlaylist(playlistId: String, itemIds: List<String>, beforeEntryId: String?) =
            if (editsOffline) throw ApiException(0, io.siggi.togethertunes.shared.offline.OFFLINE_CODE, OFFLINE_ACTION) else (dropAddApi ?: throw UnsupportedOperationException("itemIds")).addItemsToPlaylist(playlistId, itemIds, beforeEntryId)

        override suspend fun askClassify(title: String?, suggested: io.siggi.togethertunes.shared.api.model.ClassificationSuggestion?): MediaTypeChoice? =
            uploads?.askClassify(title.orEmpty(), suggested)

        override fun playlistChanged(id: String) {
            library?.playlistChanged(id)
            refreshLibrary()
        }

        override fun report(text: String, error: Boolean) {
            library?.uploadReport(text, error)
        }

        override fun showError(text: String?) {
            error = text
            redraw()
        }
    }

    /** The right panel's view of the frame. */
    private fun panelHost(): PanelHost = object : PanelHost {
        override val room: FrameRoom? get() = this@FrameViewModel.room
        override val me: Me? get() = this@FrameViewModel.me
        override fun absoluteUrl(path: String): String = api.absoluteUrl(path)
        override val canHeart: Boolean get() = canHeartNow()

        // Unknown ones are asked after the state is drawn (redraw).
        override fun liked(itemId: String): Boolean = likes[itemId] == true

        override fun navigate(route: Route) = this@FrameViewModel.navigate(route)

        override fun showError(text: String?) {
            error = text
            redraw()
        }

        override fun changed() = redraw()
    }

    private class RoomSnapshot(
        val state: RoomState?,
        val stopped: String?,
        val mode: RoomMode,
        val forced: Boolean,
        val audioOnly: Boolean,
        val toggle: AudioOnlyToggle,
        val loadsMedia: Boolean,
        val holder: SoundHolder,
    )

    /** The room a route opens: a room's view or Now Playing View (never local alone mode's own ref). */
    private fun roomOf(route: Route): String? = when (route) {
        is Route.Room -> route.ref
        is Route.NowPlaying -> route.ref
        else -> null
    }?.takeIf { it != LOCAL_ALONE_ROOM_ID }

    /** The room list's view of the frame. */
    private fun roomsHost(): RoomsHost = object : RoomsHost {
        override val me: Me? get() = this@FrameViewModel.me
        override fun isThisRoom(ref: String): Boolean = this@FrameViewModel.isThisRoom(ref)
        override fun navigate(route: Route) = this@FrameViewModel.navigate(route)
        override fun created(room: Room) = newRoom(room)
        override fun openLink(link: String): String? {
            onOpenLink?.let { return it(link) }
            return if (this@FrameViewModel.openLink(link)) null else AppViewModel.NOT_A_LINK
        }
    }

    /** The ref the Room tab's This Room shows: the room open here or being joined (not local alone mode). */
    private fun roomRefForTab(): String? {
        pendingRef?.let { return if (it == ALONE_PENDING) null else it }
        val r = room ?: return null
        return if (r.isAlone()) null else r.ref
    }

    private fun openRoom(ref: String) {
        if (closed) return
        val lr = localRooms
        if (lr == null) {
            closeRoom()
            attach(rooms.open(ref))
            return
        }
        val name = roomsList.state.value.rows.firstOrNull { it.id == ref || it.route == Route.Room(ref) }?.name.orEmpty()
        switchRoom(ref) { lr.join(ref, name) }
    }

    /**
     * Closes the room shown (local playback stops first) and shows what [op] gives once it is there; one
     * switch at a time, in the order asked. [target] counts as the room open here meanwhile.
     */
    private fun switchRoom(target: String, op: suspend () -> FrameRoom) {
        if (closed) return
        closeRoom()
        leaveQuestion = null
        pendingRef = target
        redraw()
        scope.launch {
            switching.withLock {
                if (closed) return@withLock
                val r = try {
                    op()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showError(message(e))
                    null
                }
                if (pendingRef == target) pendingRef = null
                if (r == null) return@withLock
                if (closed) r.close() else attach(r)
            }
        }
    }

    /**
     * New Room: the room was created on the server; join it (its view shows) and move the local current song
     * and queue in through the room's messages. Songs the room refuses are named in the error line.
     */
    private fun newRoom(created: Room) {
        val ref = created.slug.ifEmpty { created.id }
        val lr = localRooms
        if (lr == null || closed) {
            navigate(Route.Room(ref))
            return
        }
        closeRoom()
        leaveQuestion = null
        pendingRef = ref
        nav.navigate(Route.Room(ref))
        error = null
        redraw()
        scope.launch {
            switching.withLock {
                if (closed) return@withLock
                try {
                    val moved = lr.newRoom(ref, created.name) { r -> scope.launch { if (closed) r.close() else attach(r) } }
                    if (moved.refused.isNotEmpty()) showError(NOT_ALL_MOVED)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showError(message(e))
                } finally {
                    if (pendingRef == ref) pendingRef = null
                    redraw()
                }
            }
        }
    }

    /** Shows [r] as the room open here. */
    private fun attach(r: FrameRoom) {
        if (room === r) return
        closeRoom()
        room = r
        roomsList.redraw()
        applyVolume()
        roomJob = scope.launch {
            combine(
                combine(r.state, r.stopped, r.mode, r.forcedRequestsOnly) { st, stopped, mode, forced -> listOf(st, stopped, mode, forced) },
                combine(r.audioOnly, r.audioOnlyToggle, r.loadsMedia, r.soundHolder) { a, t, l, h -> listOf(a, t, l, h) },
            ) { a, b ->
                RoomSnapshot(
                    state = a[0] as RoomState?,
                    stopped = a[1] as String?,
                    mode = a[2] as RoomMode,
                    forced = a[3] as Boolean,
                    audioOnly = b[0] as Boolean,
                    toggle = b[1] as AudioOnlyToggle,
                    loadsMedia = b[2] as Boolean,
                    holder = b[3] as SoundHolder,
                )
            }.collect { s ->
                if (room !== r) return@collect
                snap = s
                if (s.stopped == ROOM_DELETED && localRooms != null && !r.isAlone() && leaveQuestion?.cancellable != false) {
                    // The room is gone: fork or restore, without Cancel (the web asks the same).
                    leaveQuestion = leaveOffer(lastName ?: r.ref, deleted = true)
                }
                s.state?.room?.name?.let { lastName = it }
                playlistManager.roomChanged()
                s.state?.current?.item?.let { loadLike(it.id) }
                tick()
                redraw()
            }
        }
        // What the panel shows besides the state: the socket's identity, the ingest of entries that aren't ready.
        // The sound holder's mute (the system media controls' remote mute) too.
        watchJob = scope.launch {
            launch { combine(r.actor, r.ingest, r.holderMuted) { a, i, m -> Triple(a, i, m) }.collect { if (room === r) redraw() } }
            // The person's devices (play on several devices): the devices button and its list, Settings → This device.
            launch {
                r.devices.collect {
                    if (room !== r) return@collect
                    settings?.hostChanged()
                    redraw()
                }
            }
            // This window has the sound: another window of the person mutes or unmutes it (`sound.mute`).
            launch { r.remoteMutes.collect { m -> if (room === r) remoteMute(m) } }
        }
        roomLink = r.link.value
        linkJob = scope.launch {
            r.link.collect { l ->
                if (room !== r || l == roomLink) return@collect
                roomLink = l
                redraw()
            }
        }
        watchLocalAutoplay(r)
        if (tickMs > 0) {
            tickJob = scope.launch {
                while (isActive) {
                    delay(tickMs)
                    if (room === r) tick()
                }
            }
        }
        redraw()
    }

    private fun closeRoom() {
        lastName = null
        roomJob?.cancel()
        linkJob?.cancel()
        linkJob = null
        roomLink = RoomLink.LIVE
        tickJob?.cancel()
        watchJob?.cancel()
        autoplayJob?.cancel()
        roomJob = null
        tickJob = null
        watchJob = null
        autoplayJob = null
        autoplayLoaded.clear()
        panel.roomChanged()
        roomView.roomChanged()
        overlayJob?.cancel()
        overlayJob = null
        overlayLayout = null
        overlayKey = null
        room?.close()
        room = null
        snap = null
        roomsList.redraw()
        playlistManager.roomChanged()
        mute.current(null)
        mutableProgress.value = PlayerProgress()
    }

    private fun toggleNowPlayingView() {
        if (room == null) return
        val s = nav.state.value
        if (s.narrow) {
            // On a phone the Now Playing View is the Now Playing pane (the web: nothing on the pane itself).
            if (s.top != NavEntry.Pane(MobilePane.NOW)) openNowPlaying()
            return
        }
        val route = s.route
        if (route is Route.NowPlaying) {
            nav.exitNowPlaying(route.ref)
        } else {
            nav.navigate(nowPlayingRoute() ?: return)
        }
    }

    private fun sendControl(msg: kotlinx.serialization.json.JsonObject) {
        val r = room ?: return
        scope.launch { if (!r.send(msg)) showError(NOT_CONNECTED) }
    }

    private fun applyVolume() {
        room?.setVolume(volumeGain(volume.toDouble()), mute.muted || previewDucked)
        // While this window has the sound, the person's other windows are told its mute (`sound.muted`).
        room?.reportMuted(mute.muted)
    }

    private fun canHeartNow(): Boolean = canHeart(me?.kind?.ifEmpty { null } ?: ActorKind.USER)

    /**
     * Local alone mode's autoplay (PLAN.md A6): the dots' playlists are watched, and the songs of each picked one are
     * loaded into the session (`GET /api/playlists/{id}`, Liked Songs by `GET /api/me/likes`).
     */
    private fun watchLocalAutoplay(r: FrameRoom) {
        val l = r.localAutoplay ?: return
        autoplayLoaded.clear()
        autoplayJob = scope.launch {
            l.playlists.collect { ids ->
                if (room !== r) return@collect
                autoplayLoaded.retainAll(ids)
                loadAutoplaySongs(l, ids)
                redraw()
            }
        }
    }

    private fun loadAutoplaySongs(l: LocalAutoplay, ids: Set<String>) {
        val lib = libraryApi ?: return
        for (id in ids) {
            if (!autoplayLoaded.add(id)) continue
            scope.launch {
                try {
                    val likes = playlistManager.playlists.firstOrNull { it.id == id }?.builtin == PlaylistBuiltin.LIKES
                    val p = if (likes) lib.likes() else lib.playlist(id)
                    if (room?.localAutoplay === l) l.setSongs(id, p.entries.map { roomItemOf(it.item) })
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Tried again with the next change or library refresh.
                    autoplayLoaded.remove(id)
                }
            }
        }
    }

    private fun loadLike(itemId: String) {
        if (!canHeartNow() || !likesAsked.add(itemId)) return
        scope.launch {
            try {
                likes[itemId] = api.liked(itemId)
                redraw()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Unknown: shown as not liked.
            }
        }
    }

    private suspend fun loadMe() {
        try {
            val m = api.me()
            me = m
            user = frameUserOf(m)
            settings?.hostChanged()
            if (adminShown) admin?.hostChanged()
            library?.hostChanged()
            roomsList.redraw()
            redraw()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The saved name stays; the menu without the permission-bound items.
        }
    }

    private suspend fun loadLibrary() {
        try {
            val lists = api.playlists()
            val count = api.uncategorizedCount()
            playlistManager.setPlaylists(lists)
            items?.playlistsChanged()
            uncategorized = count
            redraw()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Shown as it was; the next refresh tries again.
        }
        playlistManager.loadSelections(force = true)
    }

    private fun loadRooms() = roomsList.load()

    internal fun showError(text: String) {
        error = text
        redraw()
    }

    private fun redraw() {
        if (closed) return
        openSettings()
        openAdmin()
        val s = build()
        mutableState.value = s
        updateMediaSession()
        // The room open here and the account's rights decide the search's actions.
        searchDrop?.hostChanged()
        library?.hostChanged()
        // The room view's outputs load after drawing (an answer draws again).
        room?.let { roomView.afterDraw(it, snap?.state) }
        loadOverlayLayout()
        // The panel's hearts: whether each song is liked is asked once (a redraw follows the answer).
        val p = s.panel ?: return
        if (!canHeartNow()) return
        for (row in listOfNotNull(p.nowPlaying) + p.earlier) if (row.heart) loadLike(row.itemId)
    }

    private fun build(): FrameState {
        val route = nav.state.value.route
        val s = snap
        val r = room
        val panelState = if (r != null) buildPanel(r, s) else null
        val roomViewState = if (r != null) roomView.build(r, s?.state, panelState?.video == true, moveHere(s)) else null
        return FrameState(
            user = user?.let { u -> u.copy(pictureUrl = u.avatarUrl?.let { api.absoluteUrl(it) }) },
            accountMenu = accountMenu(me, debugMenu, diagnostics = debugMode && settings != null, servers = onServers != null),
            sidebar = buildSidebar(route),
            panel = panelState,
            player = buildPlayer(r, s, route),
            error = error,
            leave = leaveQuestion,
            roomView = roomViewState,
            nowView = if (roomViewState != null && isNowView(route)) {
                val layout = overlayLayout?.takeIf { showQr && qrAvailable(s?.state) && overlayShown(s?.state, it) }
                NowViewState(roomViewState.stage, layout)
            } else {
                null
            },
            playing = if (r != null) PlayingSong.of(s?.state?.current?.item?.id, s?.state?.current?.entryId, s?.stopped != null) else null,
            connection = if (offlineBanner || roomLink != RoomLink.LIVE) ConnectionState(offlineBanner, roomLink) else null,
            notice = notice,
            history = nav.state.value.let { n -> HistoryButtons(n.canGoBack, n.canGoForward) },
        )
    }

    private fun buildSidebar(route: Route): SidebarState {
        val pm = playlistManager
        val likes = pm.likesRow(route)
        val library = LIBRARY_LINKS.map { l ->
            SidebarEntry(
                route = l.route,
                label = l.label,
                count = if (l.route == Route.Uncategorized && uncategorized > 0) uncategorized else null,
                selected = route == l.route || (route is Route.Show && l.route == Route.Shows),
                playlist = if (l.route == Route.Liked) likes else null,
            )
        }
        val own = pm.ownRows(route)
        val rs = roomsList.state.value
        val roomsRows = rs.rows.map { rm -> SidebarRoom(id = rm.id, name = rm.name, route = rm.route, listeners = rm.listeners, current = rm.current) }
        val status = rs.status
        return SidebarState(
            tab = sidebarTab,
            library = library,
            playlists = own,
            rooms = roomsRows,
            roomsStatus = status,
            roomsQuery = rs.query,
            newRoom = rs.canCreate,
            newPlaylist = pm.manages,
            others = pm.othersRows(),
            playlistMenu = pm.openMenu,
            playlistDialog = pm.openDialog,
            playlistError = pm.lastError,
        )
    }

    private fun buildPanel(r: FrameRoom, s: RoomSnapshot?): PanelState {
        val st = s?.state
        return panel.build(r, st, s?.stopped, s != null && videoShown(s))
    }

    private fun buildPlayer(r: FrameRoom?, s: RoomSnapshot?, route: Route): PlayerBarState {
        val st = s?.state
        val c = st?.current
        val you = st?.room?.you
        val controls = playerControls(you)
        // The wide Now Playing View (a phone's Now Playing pane has no Exit and no QR code, as on the web).
        val nowView = r != null && isNowView(route)
        val remote = s?.mode == RoomMode.REMOTE
        val menu = buildList {
            val toggle = s?.toggle
            if (toggle == null || toggle.shown) {
                add(PlayerMenuItem(PlayerMenuKind.AUDIO_ONLY, AUDIO_ONLY, checked = s?.audioOnly == true, enabled = r != null && !remote))
            }
            add(
                PlayerMenuItem(
                    PlayerMenuKind.REQUESTS_ONLY, REQUESTS_ONLY, checked = remote,
                    enabled = r != null && s?.forced != true,
                    hint = if (s?.forced == true) REQUESTS_ONLY_FORCED_HINT else REQUESTS_ONLY_HINT,
                ),
            )
            if (nowView && qrAvailable(st)) add(PlayerMenuItem(PlayerMenuKind.SHOW_QR, SHOW_QR, checked = showQr))
            add(PlayerMenuItem(PlayerMenuKind.NOW_PLAYING_VIEW, if (nowView) EXIT_NOW_PLAYING_VIEW else NOW_PLAYING_VIEW, enabled = r != null))
            add(PlayerMenuItem(PlayerMenuKind.FULLSCREEN, FULLSCREEN))
        }
        val heart = c != null && canHeartNow()
        val roomRef = st?.room?.slug?.takeIf { it.isNotEmpty() } ?: r?.ref
        return PlayerBarState(
            title = when {
                c != null -> c.item.title.ifEmpty { UNKNOWN_ITEM }
                r == null -> NOT_IN_A_ROOM
                else -> s?.stopped ?: NOTHING_PLAYING
            },
            titleRoute = when {
                c != null -> Route.Item(c.item.id)
                roomRef != null -> Route.Room(roomRef)
                else -> Route.Rooms
            },
            artist = when {
                c != null -> c.item.artist.orEmpty()
                r == null -> JOIN_A_ROOM
                else -> if (st?.room?.alone == true) ON_YOUR_OWN else st?.room?.name ?: r.ref
            },
            coverUrl = c?.item?.coverUrl?.let { api.absoluteUrl(it) },
            coverThumbUrl = c?.item?.smallCoverUrl?.let { api.absoluteUrl(it) },
            coverKind = coverKind(c?.item?.mediaType),
            hasRoom = r != null,
            controls = controls,
            playing = st?.timeline?.state == TimelineState.PLAYING,
            canSeek = controls == PlayerControls.CONTROLS && c != null,
            heart = heart,
            liked = heart && likes[c?.item?.id] == true,
            volume = volume,
            muted = mute.muted,
            mutedUntilEndOfSong = mute.untilEndOfSong,
            menu = menu,
            moveHere = moveHere(s),
            devices = r?.devices?.value?.let { list ->
                DevicesState(list.multiOutput, io.siggi.togethertunes.shared.room.Devices.rows(list), io.siggi.togethertunes.shared.room.Devices.thisWindowPlays(list))
            },
        )
    }

    /**
     * Move player here shows (`soundwindow.ts overlayPlan`): listening here, another window of the same account holds
     * the sound, and the room has a current entry that is ready to play, also paused (the web's `#playable`).
     */
    private fun moveHere(s: RoomSnapshot?): Boolean {
        val st = s?.state ?: return false
        if (s.stopped != null || s.mode != RoomMode.LISTEN) return false
        val c = st.current
        val ready = c != null && c.status == EntryStatus.READY && st.timeline.entryId == c.entryId
        return s.holder == SoundHolder.ELSEWHERE && overlayPlan(OverlayInput(s.holder, hasEntry = ready, playing = false)).shown
    }

    /** [route] is the wide Now Playing View of the room open here. */
    private fun isNowView(route: Route): Boolean =
        !nav.state.value.narrow && route is Route.NowPlaying && room != null && isThisRoom(route.ref)

    /**
     * Show QR code is offered (`available` in the room's layout: the server's switch on, the mode not `off`, not an
     * alone room); the room state's mode answers at once when it changes. Without an [overlayApi], by the mode alone.
     */
    private fun qrAvailable(st: RoomState?): Boolean {
        if (st == null || st.room.alone || st.room.settings.overlay.mode == "off") return false
        if (overlayApi == null) return true
        return overlayLayout?.available == true
    }

    /**
     * The overlay layout for the Now Playing View: loaded when the view opens and again when the room's slug or
     * overlay settings change (`GET /api/rooms/{id}/overlay/layout`); after a failure the earlier layout (if any) stays.
     */
    private fun loadOverlayLayout() {
        val api = overlayApi ?: return
        val r = room
        val info = snap?.state?.room
        if (r == null || info == null || r.isAlone() || !isNowView(nav.state.value.route)) {
            // Loaded again the next time the view opens.
            overlayKey = null
            return
        }
        val key = overlayLayoutKey(info.id, info.slug, info.settings.overlay)
        if (key == overlayKey) return
        overlayKey = key
        overlayJob?.cancel()
        overlayJob = scope.launch {
            val layout = try {
                api.layout(info.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The layout loaded before stays; a later change of the room's overlay settings tries again (as the web).
                return@launch
            }
            if (room !== r || overlayKey != key) return@launch
            overlayLayout = layout
            redraw()
        }
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: ERROR

    private fun frameUserOf(m: Me) = FrameUser(m.id, m.name.ifEmpty { m.displayName }.ifEmpty { m.username }, m.username, m.avatarUrl)

    /** The settings show the tab of the route's section whenever a settings route comes up. */
    private fun openSettings() {
        val vm = settings ?: return
        val route = nav.state.value.route as? Route.Account
        if (route == null) {
            openedSettings = null
            return
        }
        if (route == openedSettings) return
        openedSettings = route
        vm.open(route.section)
    }

    /** Administration opens (its sections from the user's permissions, the open one loading) when its route comes up. */
    private fun openAdmin() {
        val vm = admin ?: return
        val shown = nav.state.value.route is Route.Admin
        if (shown && !adminShown) vm.open()
        adminShown = shown
    }

    /** Administration's view of the frame. */
    private fun adminHost(): AdminHost = object : AdminHost {
        override val me: Me? get() = this@FrameViewModel.me

        override fun meChanged() {
            scope.launch { loadMe() }
        }

        override fun signedOut() = onLogOut()
    }

    /** The settings' view of the frame. */
    private fun settingsHost(): SettingsHost = object : SettingsHost {
        override val me: Me? get() = this@FrameViewModel.me

        override fun meChanged(me: Me) {
            // `PATCH /api/me` answers the whole user; a picture change keeps everything else.
            this@FrameViewModel.me = me
            user = frameUserOf(me)
            settings?.hostChanged()
            redraw()
        }

        override fun prefsChanged(prefs: UserPrefs) {
            debugMode = prefs.debug
            onPrefs(prefs)
            redraw()
        }

        override fun signedOut() = onLogOut()

        override val tokenStorage: io.siggi.togethertunes.shared.auth.TokenStorageKind get() = this@FrameViewModel.tokenStorage()

        override val deviceId: String? get() = this@FrameViewModel.deviceId

        override fun deviceName(): String? = room?.devices?.value?.let { io.siggi.togethertunes.shared.room.Devices.thisDeviceName(it) }

        override fun diagnostics(): JsonObject = buildJsonObject {
            put("client", "app") // not-ui
            put("platform", io.siggi.togethertunes.shared.getPlatform().name)
            room?.let { r ->
                put("room", if (r.isAlone()) "alone" else r.ref) // not-ui
                put("lines", kotlinx.serialization.json.JsonArray(r.diagnostics().map { kotlinx.serialization.json.JsonPrimitive(it) }))
            }
        }
    }

    private fun KeyValueStore.setSafely(key: String, value: String) {
        try {
            set(key, value)
        } catch (_: Exception) {
            // Not remembered.
        }
    }

    companion object {
        /** How often the seek bar moves (ms), like the web's 250 ms tick. */
        const val TICK_MS = 250L

        /** Where the volume is remembered (the web's key). */
        const val VOLUME_KEY = "togethertunes.volume"

        /** Where Show QR code is remembered (the web's key). */
        const val SHOW_QR_KEY = "togethertunes.showQr"

        private val PLAY_MSG = buildJsonObject { put("type", "play") }
        private val PAUSE_MSG = buildJsonObject { put("type", "pause") }
        private val NEXT_MSG = buildJsonObject { put("type", "next") }
        private val PREVIOUS_MSG = buildJsonObject { put("type", "previous") }

        const val APP_NAME = "TogetherTunes"
        const val SEARCH = "Search"
        const val ACCOUNT = "Account"
        const val NOT_IN_A_ROOM = "Not in a room"
        const val JOIN_A_ROOM = "Join a room from the Rooms tab"
        const val NOTHING_PLAYING = "Nothing playing"
        const val UNKNOWN_ITEM = "(unknown item)"
        const val ON_YOUR_OWN = "On your own"
        const val CONNECTING = "Connecting…"
        const val LOADING = "Loading…"
        const val NO_ROOMS = RoomListRules.NO_ROOMS_YET
        const val NOT_ALL_MOVED = "Some songs couldn't be moved into the new room."
        const val ROOM_DELETED = "room_deleted" // not-ui

        /** [pendingRef] while switching to local alone mode. */
        private const val ALONE_PENDING = "(alone)" // not-ui
        const val LEAVE = "Leave"
        const val LEAVE_TITLE = "Leave the room"
        const val CANCEL = "Cancel"
        const val JOIN = "Join"
        const val NOW_PLAYING = "Now Playing"
        const val HISTORY_BACK = "Back"
        const val HISTORY_FORWARD = "Forward"

        /** The menu holding Back and Forward (the Mac's menu bar, an iPad's keyboard menu), like Finder's. */
        const val GO_MENU = "Go"

        /** The most screens a Back or Forward button's menu lists (a browser's are about as long). */
        const val HISTORY_MENU_MAX = 15
        const val REQUESTS = "Requests"
        const val FROM_PLAYLIST = "From Playlist"
        const val EARLIER = "Earlier"
        const val NOTHING_QUEUED = "Nothing queued."
        const val VIDEO = "Video"
        const val MOVE_PLAYER_HERE = MOVE_PLAYER_TEXT
        const val PREVIOUS = "Previous"
        const val PLAY = "Play"
        const val PAUSE = "Pause"
        const val NEXT = "Next"
        const val POSITION = "Position"
        const val VOLUME = "Volume"
        const val MUTE = "Mute"
        const val UNMUTE = "Unmute"
        const val MUTE_HINT = "Mute (right-click for more)"
        const val MUTED_UNTIL_END_HINT = "Muted until the end of this song (click to unmute)"
        const val LIKE = "Add to Liked Songs"
        const val UNLIKE = "Remove from Liked Songs"
        const val MORE = "More"
        const val AUDIO_ONLY = "Audio Only"
        const val REQUESTS_ONLY = "Requests-only mode"
        const val REQUESTS_ONLY_HINT = "Play nothing here; just request and vote"
        const val REQUESTS_ONLY_FORCED_HINT = "Set by the room: nothing plays here"
        const val SHOW_QR = "Show QR code"
        const val NOW_PLAYING_VIEW = "Now Playing View"
        const val EXIT_NOW_PLAYING_VIEW = "Exit Now Playing View"
        const val FULLSCREEN = "Fullscreen"
        const val NOT_CONNECTED = "Not connected."
        const val OFFLINE_BANNER = "You're offline. Playing what's on this device."
        const val RECONNECTING = "Reconnecting…"
        const val WAITING_FOR_CONNECTION = "Waiting for the connection…"
        const val SWITCH_TO_ALONE = "Switch to alone mode"

        /** How long the server must be unreachable before the offline banner shows (short blips don't flicker it). */
        const val OFFLINE_BANNER_DELAY_MS = 5_000L
        const val NOT_FOUND = "Not found"
        const val PLAYLIST = "Playlist"
        const val MANAGE_ROOM = "Manage Room"
        const val ERROR = "Error"
        const val UPLOAD_PERMISSION = "library.upload" // not-ui
    }
}

/** The room list over [FrameApi.rooms] (no search, no New Room): frames made without a [RoomsApi]. */
private class FrameApiRooms(private val api: FrameApi) : RoomsApi {
    override suspend fun rooms(q: String?, cursor: String?, limit: Int): CursorPage<Room> = CursorPage(api.rooms())

    override suspend fun create(body: CreateRoomBody): Room = throw ApiException(0, "not_supported", FrameViewModel.ERROR)
}
