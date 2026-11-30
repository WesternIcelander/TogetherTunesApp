package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.FrameRoomOpener
import io.siggi.togethertunes.shared.library.ItemApi
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.LinkImportApi
import io.siggi.togethertunes.shared.library.PlaylistApi
import io.siggi.togethertunes.shared.time.MonotonicClock
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.room.QueueSections
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// The app frame around the screens (the web's `frame.ts` with the rules of `panels.ts`; ui.md "Layout
// (desktop)"): who is signed in and the header's account menu, the left sidebar (Library | Rooms), the
// right panel (Queue | Recents | Room) of the room open here, and the player bar. Every platform draws
// [FrameState]; the logic is here so it is the same everywhere. The server enforces every rule.

/** Who is signed in, for the header's account button. */
data class FrameUser(val id: String, val name: String, val username: String, val avatarUrl: String? = null)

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
    /** "Loading…", "No rooms." or why the list couldn't be loaded; null while it shows rooms. */
    val roomsStatus: String? = null,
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

/** The right panel's tabs; [narrowLabel] is the Now Playing tab's name for the queue ("Up Next"). */
enum class PanelTab(val label: String, val narrowLabel: String) {
    QUEUE("Queue", "Up Next"),
    RECENTS("Recents", "Recents"),
    ROOM("Room", "Room"),
}

/** A song in the right panel (Now Playing, a queued entry, a play in Recents). */
data class PanelRow(
    val key: String,
    val itemId: String,
    val title: String,
    val artist: String,
    val coverUrl: String?,
    /** Skipped (Recents). */
    val skipped: Boolean = false,
)

/** A person in the Room tab. */
data class PanelPerson(val key: String, val name: String, val modeText: String)

/** The right panel of the room open here. */
data class PanelState(
    /** The room's name, or "On your own" in local alone mode. */
    val title: String,
    /** The room view (the title is its link). */
    val roomRoute: Route,
    /** Leave is offered (not in local alone mode: there is nothing to leave). */
    val canLeave: Boolean,
    val tabs: List<PanelTab> = PanelTab.entries,
    val tab: PanelTab = PanelTab.QUEUE,
    /** "Connecting…" until the first state, or why the room stopped. */
    val status: String? = null,
    val nowPlaying: PanelRow? = null,
    val requests: List<PanelRow> = emptyList(),
    val fromPlaylist: List<PanelRow> = emptyList(),
    val earlier: List<PanelRow> = emptyList(),
    val people: List<PanelPerson> = emptyList(),
    /** "3 listening · 5 requests-only". */
    val presence: String = "",
    /** The video pane shows (a video plays here and isn't in Audio Only); it collapses otherwise. */
    val video: Boolean = false,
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
) {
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
)

/**
 * The frame's state ([state], [progress], [nav]) and actions, for one signed-in account.
 *
 * - **Navigation** through [navigate] (links, the sidebar, the search field, the account menu); a room's
 *   view or Now Playing View opens that room here unless it is the one open (by slug or id), like the web
 *   shell. [leave] leaves it (A6 adds the fork / restore choice and local alone mode).
 * - **Sidebar:** the Library entries with the Uncategorized count and the user's playlists (loaded at
 *   [start] and again after a like, [refreshLibrary]), and the rooms of `GET /api/rooms`.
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
    /** Add from link's import (null: no "+ Add from link"). */
    linkImportApi: LinkImportApi? = null,
    /** The item page's server calls (null: the item page shows only its title). */
    itemApi: ItemApi? = null,
    /** Makes the item page's player (the trim preview; null: no player on the page). */
    private val previewPlayers: (() -> io.siggi.togethertunes.shared.player.PreviewPlayer)? = null,
    nowMs: () -> Double = MonotonicClock::nowMs,
) {
    /** The library lists in the middle ([LibraryLists.list] for a list route), or null without [libraryApi]. */
    val library: LibraryLists? = libraryApi?.let { LibraryLists(it, scope, prefs, titleOf = ::title, host = songHost()) }

    private var me: Me? = null
    private var user: FrameUser? = initialUser

    /** The Add from link dialog (with its classify question), or null without a [LinkImportApi]. */
    val addLink: AddFromLinkViewModel? = linkImportApi?.let { AddFromLinkViewModel(it, scope, onAdded = { _, text, _ -> linkAdded(text) }, nowMs = nowMs) }

    /** The item pages in the middle ([ItemPages.page] for an item route), or null without an [ItemApi]. */
    val items: ItemPages? = itemApi?.let { ItemPages(it, scope, itemHost()) }

    /** The Library tab's playlists: their dots, menus, questions, order and the others' autoplay playlists. */
    val playlistManager: PlaylistManager = PlaylistManager(playlistApi, scope, playlistHost(), nowMs)
    private var uncategorized = 0
    private var roomList: List<Room>? = null
    private var roomsError: String? = null
    private var sidebarTab = SidebarTab.LIBRARY
    private var panelTab = PanelTab.QUEUE
    private val likes = HashMap<String, Boolean>()
    private val likesAsked = HashSet<String>()
    private val mute = MuteState()
    private var volume = parseVolume(prefs?.get(VOLUME_KEY))
    private var showQr = prefs?.get(SHOW_QR_KEY) == "1"

    /** The item page's player plays: the room is silent meanwhile (not the listener's mute). */
    private var previewDucked = false
    private var error: String? = null

    private var room: FrameRoom? = null
    private var roomJob: Job? = null
    private var tickJob: Job? = null
    private var snap: RoomSnapshot? = null
    private var started = false
    private var closed = false

    private val mutableState = MutableStateFlow(build())
    private val mutableProgress = MutableStateFlow(PlayerProgress())

    /** What the frame shows. */
    val state: StateFlow<FrameState> = mutableState.asStateFlow()

    /** The seek bar and its times. */
    val progress: StateFlow<PlayerProgress> = mutableProgress.asStateFlow()

    /** The room open here (for the platform's video and the system media controls). */
    val currentRoom: FrameRoom? get() = room

    /** Loads the account, the sidebar and the rooms; opens the room of the start route, if any. */
    fun start() {
        if (started) return
        started = true
        roomOf(nav.state.value.route)?.let { openRoom(it) }
        scope.launch { loadMe() }
        scope.launch { loadLibrary() }
        scope.launch { loadRooms() }
        scope.launch { nav.state.collect { redraw() } }
    }

    /** Stops the room and everything else. */
    fun close() {
        if (closed) return
        closed = true
        closeRoom()
        addLink?.cancel()
        library?.close()
        items?.close()
    }

    // ---- Navigation ----

    /** Shows [route]; a room's view or Now Playing View opens that room here unless it is open already. */
    fun navigate(route: Route) {
        nav.navigate(route)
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
    fun back(narrow: Boolean = nav.state.value.narrow): Boolean = nav.back(narrow).also { if (it) redraw() }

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
        nav.selectTab(tab, room?.ref)
        if (tab == MobileTab.ROOM) scope.launch { loadRooms() }
        error = null
        redraw()
    }

    /** The top bar's back button ([Navigator.up]). */
    fun up(): Boolean = nav.up().also { if (it) redraw() }

    /** The Room tab's sub-tabs: Rooms (the room list) or This Room (the room view of the room open here). */
    fun selectRoomSubTab(sub: RoomSubTab) {
        val s = nav.state.value
        if (s.tab != MobileTab.ROOM || s.roomSubTab == sub) return
        if (sub == RoomSubTab.THIS_ROOM && room == null) return
        // Choosing the Room tab again switches between the two (Navigator.selectTab with the room open here).
        if (sub == RoomSubTab.ROOMS && room == null) nav.selectTab(MobileTab.ROOM) else nav.selectTab(MobileTab.ROOM, room?.ref)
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
            else -> action.route?.let { navigate(it) }
        }
    }

    /** Joins [ref] again after leaving (the room view's Join). */
    fun join(ref: String) {
        if (!isThisRoom(ref)) openRoom(ref)
    }

    /** Whether [ref] (slug or id) is the room open here. */
    fun isThisRoom(ref: String): Boolean {
        val r = room ?: return false
        if (r.ref == ref) return true
        val info = r.state.value?.room ?: return false
        return info.id == ref || (info.slug.isNotEmpty() && info.slug == ref)
    }

    // ---- Sidebar and panel ----

    fun selectSidebarTab(tab: SidebarTab) {
        sidebarTab = tab
        if (tab == SidebarTab.ROOMS) scope.launch { loadRooms() }
        redraw()
    }

    fun selectPanelTab(tab: PanelTab) {
        panelTab = tab
        redraw()
    }

    /** Loads the playlists and the Uncategorized count again. */
    fun refreshLibrary() {
        scope.launch { loadLibrary() }
    }

    fun refreshRooms() {
        scope.launch { loadRooms() }
    }

    /** Leaves the room open here (the panel's Leave). */
    fun leave() {
        closeRoom()
        redraw()
    }

    // ---- Player bar ----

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

    /** The heart: likes or unlikes the current song. */
    fun toggleLike() {
        val item = snap?.state?.current?.item ?: return
        if (!canHeartNow()) return
        val liked = likes[item.id] == true
        scope.launch {
            try {
                api.setLiked(item.id, !liked)
                likes[item.id] = !liked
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

    /** The app came to the foreground. */
    fun onForeground() {
        room?.onForeground()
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
            val roomName = name ?: roomList?.firstOrNull { it.id == ref || it.slug == ref }?.name ?: ref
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
        }
    }

    // ---- Internals ----

    /** The song interactions' view of the frame: the room open here, the account's rights, the refreshes. */
    private fun songHost(): SongHost = object : SongHost {
        override val room: FrameRoom? get() = this@FrameViewModel.room
        override val signedIn: Boolean get() = (me?.kind?.ifEmpty { null } ?: ActorKind.USER) == ActorKind.USER
        override val canImportLinks: Boolean get() = me?.permissions?.contains(IMPORT_LINKS_PERMISSION) == true

        override fun libraryChanged() = refreshLibrary()

        override fun unliked(itemId: String) {
            likes[itemId] = false
            redraw()
        }

        override val canAddFromLink: Boolean get() = addLink != null && canImportLinks

        override fun addFromLink(options: AddLinkOptions) {
            addLink?.open(options)
        }

        override fun findVideo(itemId: String) {
            items?.findVideoNext(itemId)
        }
    }

    /** The item page's view of the frame: the user's playlists, and the sidebar's refresh. */
    private fun itemHost(): ItemHost = object : ItemHost {
        override val playlists get() = playlistManager.playlists

        override fun libraryChanged() = refreshLibrary()

        override val canImportLinks: Boolean get() = me?.permissions?.contains(IMPORT_LINKS_PERMISSION) == true

        override val canPreview: Boolean get() = previewPlayers != null

        override fun previewPlayer() = previewPlayers?.invoke()

        override val previewGain: Double get() = if (mute.muted) 0.0 else volumeGain(volume.toDouble())

        override fun duckRoom(on: Boolean) {
            if (previewDucked == on) return
            previewDucked = on
            applyVolume()
        }
    }

    /** A link was added: the list shown loads again with the notice, and the sidebar's counts follow. */
    private fun linkAdded(text: String) {
        library?.linkAdded(text)
        refreshLibrary()
    }

    /** The playlist management's view of the frame. */
    private fun playlistHost(): PlaylistHost = object : PlaylistHost {
        override val roomId: String? get() = room?.state?.value?.room?.id?.ifEmpty { null }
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

    private class RoomSnapshot(
        val state: RoomState?,
        val stopped: String?,
        val mode: RoomMode,
        val forced: Boolean,
        val audioOnly: Boolean,
        val toggle: AudioOnlyToggle,
        val loadsMedia: Boolean,
    )

    private fun roomOf(route: Route): String? = when (route) {
        is Route.Room -> route.ref
        is Route.NowPlaying -> route.ref
        else -> null
    }

    private fun openRoom(ref: String) {
        if (closed) return
        closeRoom()
        val r = rooms.open(ref)
        room = r
        applyVolume()
        roomJob = scope.launch {
            combine(
                combine(r.state, r.stopped, r.mode, r.forcedRequestsOnly) { st, stopped, mode, forced -> listOf(st, stopped, mode, forced) },
                combine(r.audioOnly, r.audioOnlyToggle, r.loadsMedia) { a, t, l -> Triple(a, t, l) },
            ) { a, b ->
                RoomSnapshot(
                    state = a[0] as RoomState?,
                    stopped = a[1] as String?,
                    mode = a[2] as RoomMode,
                    forced = a[3] as Boolean,
                    audioOnly = b.first,
                    toggle = b.second,
                    loadsMedia = b.third,
                )
            }.collect { s ->
                if (room !== r) return@collect
                snap = s
                playlistManager.roomChanged()
                s.state?.current?.item?.let { loadLike(it) }
                tick()
                redraw()
            }
        }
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
        roomJob?.cancel()
        tickJob?.cancel()
        roomJob = null
        tickJob = null
        room?.close()
        room = null
        snap = null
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
    }

    private fun canHeartNow(): Boolean = canHeart(me?.kind?.ifEmpty { null } ?: ActorKind.USER)

    private fun loadLike(item: RoomItem) {
        if (!canHeartNow() || !likesAsked.add(item.id)) return
        scope.launch {
            try {
                likes[item.id] = api.liked(item.id)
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
            user = FrameUser(m.id, m.name.ifEmpty { m.displayName }.ifEmpty { m.username }, m.username, m.avatarUrl)
            library?.hostChanged()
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

    private suspend fun loadRooms() {
        if (roomList == null) {
            roomsError = null
            redraw()
        }
        try {
            roomList = api.rooms()
            roomsError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            roomsError = message(e)
        }
        redraw()
    }

    private fun showError(text: String) {
        error = text
        redraw()
    }

    private fun redraw() {
        if (closed) return
        mutableState.value = build()
    }

    private fun build(): FrameState {
        val route = nav.state.value.route
        val s = snap
        val r = room
        return FrameState(
            user = user,
            accountMenu = accountMenu(me, debugMenu),
            sidebar = buildSidebar(route),
            panel = if (r != null) buildPanel(r, s) else null,
            player = buildPlayer(r, s, route),
            error = error,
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
        val list = roomList
        val roomsRows = list.orEmpty().map { rm ->
            SidebarRoom(
                id = rm.id,
                name = rm.name,
                route = Route.Room(rm.slug.ifEmpty { rm.id }),
                listeners = rm.listeners,
                current = isThisRoom(rm.id) || (rm.slug.isNotEmpty() && isThisRoom(rm.slug)),
            )
        }
        val status = when {
            roomsError != null -> roomsError
            list == null -> LOADING
            list.isEmpty() -> NO_ROOMS
            else -> null
        }
        return SidebarState(
            tab = sidebarTab,
            library = library,
            playlists = own,
            rooms = roomsRows,
            roomsStatus = status,
            newPlaylist = pm.manages,
            others = pm.othersRows(),
            playlistMenu = pm.openMenu,
            playlistDialog = pm.openDialog,
            playlistError = pm.lastError,
        )
    }

    private fun buildPanel(r: FrameRoom, s: RoomSnapshot?): PanelState {
        val st = s?.state
        val alone = st?.room?.alone == true
        val title = if (alone) ON_YOUR_OWN else st?.room?.name ?: r.ref
        val roomRoute = Route.Room(st?.room?.slug?.takeIf { it.isNotEmpty() } ?: r.ref)
        if (st == null) {
            return PanelState(title, roomRoute, canLeave = !alone, tab = panelTab, status = s?.stopped ?: CONNECTING)
        }
        val sections = QueueSections.of(st.queue)
        val c = st.current
        val item = c?.item
        val video = item != null && item.kind == "video" && !item.presentAsAudio && item.videoUrl != null &&
            !(s.audioOnly && s.toggle.shown) && s.mode == RoomMode.LISTEN && s.loadsMedia
        return PanelState(
            title = title,
            roomRoute = roomRoute,
            canLeave = !alone,
            tab = panelTab,
            status = s.stopped,
            nowPlaying = c?.let { row("now:" + it.entryId, it.item) },
            requests = sections.requests.map { row("q:" + it.entryId, it.item) },
            fromPlaylist = sections.fromPlaylist.map { row("q:" + it.entryId, it.item) },
            earlier = st.history.map { row("h:" + it.entryId, it.item, skipped = it.state == "skipped") },
            people = st.presence.people.map { p ->
                PanelPerson(p.actor.kind + ":" + p.actor.id, p.actor.name, personModeText(p))
            },
            presence = presenceText(st.presence.listening, st.presence.remote, st.presence.anonymous),
            video = video,
        )
    }

    private fun row(key: String, item: RoomItem, skipped: Boolean = false) = PanelRow(
        key = key,
        itemId = item.id,
        title = item.title.ifEmpty { UNKNOWN_ITEM },
        artist = item.artist.orEmpty(),
        coverUrl = item.coverUrl?.let { api.absoluteUrl(it) },
        skipped = skipped,
    )

    private fun buildPlayer(r: FrameRoom?, s: RoomSnapshot?, route: Route): PlayerBarState {
        val st = s?.state
        val c = st?.current
        val you = st?.room?.you
        val controls = playerControls(you)
        // The wide Now Playing View (a phone's Now Playing pane has no Exit and no QR code, as on the web).
        val nowView = !nav.state.value.narrow && route is Route.NowPlaying && r != null && isThisRoom(route.ref)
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
            val qrAvailable = st != null && !st.room.alone && st.room.settings.overlay.mode != "off"
            if (nowView && qrAvailable) add(PlayerMenuItem(PlayerMenuKind.SHOW_QR, SHOW_QR, checked = showQr))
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
        )
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: ERROR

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
        const val NO_ROOMS = "No rooms."
        const val LEAVE = "Leave"
        const val JOIN = "Join"
        const val NOW_PLAYING = "Now Playing"
        const val REQUESTS = "Requests"
        const val FROM_PLAYLIST = "From Playlist"
        const val EARLIER = "Earlier"
        const val NOTHING_QUEUED = "Nothing queued."
        const val VIDEO = "Video"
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
        const val NOT_FOUND = "Not found"
        const val PLAYLIST = "Playlist"
        const val MANAGE_ROOM = "Manage Room"
        const val ERROR = "Error"
        /** The permission to import links (`library.youtube`): Find a music video… in the song menu. */
        const val IMPORT_LINKS_PERMISSION = "library.youtube" // not-ui
    }
}
