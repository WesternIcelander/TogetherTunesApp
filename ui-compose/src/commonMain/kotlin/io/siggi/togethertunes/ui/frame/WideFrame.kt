package io.siggi.togethertunes.ui.frame

import io.siggi.togethertunes.ui.icons.AppLogo
import androidx.compose.runtime.CompositionLocalProvider
import io.siggi.togethertunes.ui.LocalPlayingSong
import io.siggi.togethertunes.ui.LocalDeviceAvailability
import io.siggi.togethertunes.ui.LocalTTColours
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.ui.icons.MissingCover
import io.siggi.togethertunes.ui.icons.playSize
import io.siggi.togethertunes.shared.viewmodel.CoverKind
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.heartIcon
import io.siggi.togethertunes.shared.viewmodel.playIcon
import io.siggi.togethertunes.shared.viewmodel.speakerIcon
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.AccountAction
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel.Companion as T
import io.siggi.togethertunes.shared.alone.LeaveChoice
import io.siggi.togethertunes.shared.viewmodel.RoomsViewModel
import io.siggi.togethertunes.ui.rooms.LeaveDialog
import io.siggi.togethertunes.ui.rooms.roomListItems
import io.siggi.togethertunes.ui.rooms.roomsScreenItems
import io.siggi.togethertunes.shared.viewmodel.ItemPages
import io.siggi.togethertunes.shared.viewmodel.ManageRooms
import io.siggi.togethertunes.shared.viewmodel.LibraryLists
import io.siggi.togethertunes.ui.library.ItemPageScreen
import io.siggi.togethertunes.ui.rooms.ManageRoomScreen
import io.siggi.togethertunes.ui.library.LibraryListScreen
import io.siggi.togethertunes.ui.library.LibraryPlaylistRow
import io.siggi.togethertunes.ui.library.FrameExtraDialogs
import io.siggi.togethertunes.ui.library.UploadDialogs
import io.siggi.togethertunes.ui.library.UploadsBox
import io.siggi.togethertunes.ui.library.PlaylistDialogs
import io.siggi.togethertunes.ui.library.ReorderState
import io.siggi.togethertunes.ui.dnd.AppDragLabel
import io.siggi.togethertunes.shared.viewmodel.DropTarget
import io.siggi.togethertunes.shared.viewmodel.LibraryTarget
import io.siggi.togethertunes.shared.viewmodel.libraryTargetOf
import io.siggi.togethertunes.ui.dnd.LocalAppDrag
import io.siggi.togethertunes.ui.dnd.appDragRoot
import io.siggi.togethertunes.ui.dnd.rememberAppDrag
import io.siggi.togethertunes.ui.dnd.rememberDropZone
import io.siggi.togethertunes.ui.dnd.dropPart
import io.siggi.togethertunes.ui.library.playlistItems
import io.siggi.togethertunes.ui.library.rememberPlaylistReorder
import io.siggi.togethertunes.ui.library.reorderContainer
import io.siggi.togethertunes.shared.viewmodel.FrameExtras
import io.siggi.togethertunes.shared.viewmodel.PlaylistManager
import androidx.compose.foundation.lazy.rememberLazyListState
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.MuteMenuKind
import io.siggi.togethertunes.shared.viewmodel.NARROW_MAX_WIDTH
import io.siggi.togethertunes.shared.viewmodel.RoomPanel
import io.siggi.togethertunes.shared.viewmodel.RoomViewModel
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PanelTab
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuKind
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.RoomSubTab
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.SidebarTab
import io.siggi.togethertunes.shared.viewmodel.SearchDropViewModel
import io.siggi.togethertunes.ui.library.SearchFieldWithDrop

// The wide layout (ui.md "Layout (desktop)"; desktop windows and Android tablets from 800 dp): the header
// with the logo, the search field and the account menu; the left sidebar (Library | Rooms); the middle,
// which scrolls on its own; the right panel against the window's right edge (Queue | Recents | Room) with
// the video pane fixed at its bottom; the player bar at the bottom. The window-filling layout: nothing but
// the middle and the two sidebars scrolls. What it shows is the shared FrameViewModel's.

/** What the frame's controls do ([FrameViewModel] in the apps; tests record the calls). */
interface FrameActions {
    fun navigate(route: Route)
    fun search(q: String)
    fun account(action: AccountAction)
    fun selectSidebarTab(tab: SidebarTab)
    fun selectPanelTab(tab: PanelTab)
    fun leave()
    fun join(ref: String)
    fun previous()
    fun playPause()
    fun next()
    fun seek(positionMs: Double)
    fun toggleLike()
    fun setVolume(slider: Int)
    fun toggleMute()
    fun muteMenu(kind: MuteMenuKind)
    fun menu(kind: PlayerMenuKind, on: Boolean?)

    // The narrow layout's.
    fun selectTab(tab: MobileTab)
    fun up()
    fun selectRoomSubTab(sub: RoomSubTab)
    fun openNowPlaying()

    /** The system's back (gesture or button) on the narrow layout: one screen back in the shown tab. */
    fun narrowBack() {}

    /** The title of a screen. */
    fun title(route: Route): String

    // The wide header's Back and Forward (and Alt+← / Alt+→, the mouse's back and forward buttons).

    /** Back on the wide layout; true: it went. */
    fun historyBack(): Boolean = false

    /** Forward on the wide layout; true: it went. */
    fun historyForward(): Boolean = false

    /** [steps] screens back (negative) or forward: an entry of the buttons' menus. */
    fun historyGo(steps: Int) {}

    /** The Back button's menu (or Forward's with [forward]): the screens it can go to, the nearest first. */
    fun historyMenu(forward: Boolean): List<io.siggi.togethertunes.shared.viewmodel.HistoryMenuEntry> = emptyList()

    /** Whether [ref] is the room open here. */
    fun isThisRoom(ref: String): Boolean

    /** The Library tab's playlist management (null: the playlists only open). */
    val playlists: PlaylistManager? get() = null

    /** The Add from link dialog (null: none). */
    val frameExtras: FrameExtras? get() = null

    /** The room list and New Room (null: the sidebar's rooms only). */
    val rooms: RoomsViewModel? get() = null

    /** The answer to Leave's fork / restore question (null: Cancel). */
    fun leaveAnswer(choice: LeaveChoice?) {}

    /** The right panel's queue, Recents and people actions (null: the rows only show). */
    val panel: RoomPanel? get() = null

    /** A heart in the panel: likes or unlikes [itemId]. */
    fun toggleLikeOf(itemId: String) {}

    /** A panel tab's heading double-clicked: the room view. */
    fun openRoomView() {}

    /** The room view's Request Link and quick output buttons (null: they only show). */
    val roomView: RoomViewModel? get() = null

    /** The Now Playing View's Close button or Escape. */
    fun exitNowPlaying() {}

    /** Move player here (over the card while another window of the same account has the sound). */
    fun moveSoundHere() {}

    /** The frame's notice ([FrameState.notice]) was shown long enough or closed. */
    fun dismissNotice() {}

    /** The devices list's "Play on several devices at once" (play on several devices). */
    fun setMultiOutput(on: Boolean) {}

    /** A device's row in the devices list tapped. */
    fun tapDevice(deviceId: String) {}

    /** The search field's results dropdown (null: Enter opens the search screen, nothing more). */
    val searchDrop: SearchDropViewModel? get() = null

    /** The uploads' box and questions (null: none). */
    val uploads: io.siggi.togethertunes.shared.viewmodel.UploadsViewModel? get() = null

    /** The drop targets and what a drop does (null: no drag and drop across the frame). */
    val dragDrop: io.siggi.togethertunes.shared.viewmodel.DragDrop? get() = null

    /** The user settings (null: the settings screen shows only its title). */
    val settings: io.siggi.togethertunes.shared.viewmodel.SettingsViewModel? get() = null

    /** The Encodes screen (null: it shows only its title). */
    val encodes: io.siggi.togethertunes.shared.viewmodel.EncodesViewModel? get() = null

    /** Administration (null: it shows only its title). */
    val admin: io.siggi.togethertunes.shared.viewmodel.AdminViewModel? get() = null

    /** A playback key nobody inside used ([io.siggi.togethertunes.shared.viewmodel.PlaybackKeys]); true: it did something. */
    fun playbackKey(key: io.siggi.togethertunes.shared.viewmodel.PlaybackKey): Boolean = false

    /** What can play on this device now (PLAN.md A10; null: everything, always online). */
    val availability: kotlinx.coroutines.flow.StateFlow<io.siggi.togethertunes.shared.offline.Availability>? get() = null

    /** "Switch to alone mode" while the room plays its fork (the connection lost). */
    fun switchToAlone() {}
}

/** [vm]'s actions. */
fun frameActions(vm: FrameViewModel): FrameActions = object : FrameActions {
    override fun navigate(route: Route) = vm.navigate(route)
    override fun search(q: String) = vm.search(q)
    override fun account(action: AccountAction) = vm.account(action)
    override fun selectSidebarTab(tab: SidebarTab) = vm.selectSidebarTab(tab)
    override fun selectPanelTab(tab: PanelTab) = vm.selectPanelTab(tab)
    override fun leave() = vm.leave()
    override fun join(ref: String) = vm.join(ref)
    override fun previous() = vm.previous()
    override fun playPause() = vm.playPause()
    override fun next() = vm.next()
    override fun seek(positionMs: Double) = vm.seek(positionMs)
    override fun toggleLike() = vm.toggleLike()
    override fun setVolume(slider: Int) = vm.setVolume(slider)
    override fun toggleMute() = vm.toggleMute()
    override fun muteMenu(kind: MuteMenuKind) = vm.muteMenu(kind)
    override fun menu(kind: PlayerMenuKind, on: Boolean?) = vm.menu(kind, on)
    override fun selectTab(tab: MobileTab) = vm.selectTab(tab)
    override fun up() {
        vm.up()
    }
    override fun selectRoomSubTab(sub: RoomSubTab) = vm.selectRoomSubTab(sub)
    override fun openNowPlaying() = vm.openNowPlaying()
    override fun narrowBack() {
        vm.back(narrow = true)
    }
    override fun title(route: Route): String = vm.title(route)
    override fun historyBack(): Boolean = vm.back(narrow = false)
    override fun historyForward(): Boolean = vm.forward()
    override fun historyGo(steps: Int) {
        vm.go(steps)
    }
    override fun historyMenu(forward: Boolean) = vm.historyMenu(forward)
    override fun isThisRoom(ref: String): Boolean = vm.isThisRoom(ref)
    override val playlists: PlaylistManager get() = vm.playlistManager
    override val frameExtras: FrameExtras get() = vm.extras
    override val rooms: RoomsViewModel get() = vm.roomsList
    override fun leaveAnswer(choice: LeaveChoice?) = vm.leaveAnswer(choice)
    override val panel: RoomPanel get() = vm.panel
    override fun toggleLikeOf(itemId: String) = vm.toggleLike(itemId)
    override fun openRoomView() = vm.openRoomView()
    override val roomView: RoomViewModel get() = vm.roomView
    override fun exitNowPlaying() = vm.exitNowPlaying()
    override fun moveSoundHere() = vm.moveSoundHere()
    override fun dismissNotice() = vm.dismissNotice()
    override fun setMultiOutput(on: Boolean) = vm.setMultiOutput(on)
    override fun tapDevice(deviceId: String) = vm.tapDevice(deviceId)
    override val searchDrop: SearchDropViewModel? get() = vm.searchDrop
    override val uploads: io.siggi.togethertunes.shared.viewmodel.UploadsViewModel? get() = vm.uploads
    override val dragDrop: io.siggi.togethertunes.shared.viewmodel.DragDrop get() = vm.dragDrop
    override val settings: io.siggi.togethertunes.shared.viewmodel.SettingsViewModel? get() = vm.settings
    override val encodes: io.siggi.togethertunes.shared.viewmodel.EncodesViewModel? get() = vm.encodes
    override val admin: io.siggi.togethertunes.shared.viewmodel.AdminViewModel? get() = vm.admin
    override fun playbackKey(key: io.siggi.togethertunes.shared.viewmodel.PlaybackKey): Boolean = vm.playbackKey(key)
    override val availability get() = vm.availability
    override fun switchToAlone() = vm.switchToAlone()
}

/**
 * Reads the seek bar's position and times. Passed down as a function so that only the seek bar reads it (and
 * recomposes when it moves, several times a second while playing), never the frame or the lists around it.
 */
typealias ProgressReader = () -> PlayerProgress

/** The player bar's icons (prev, next, heart, mute, ⋯); play / pause is [playSize] of it. */
internal val PB_ICON = 20.dp

/**
 * Draws a cover ([url] absolute, null: none) in a [size] square; [kind] is the missing-cover picture shown while
 * there is none or it loads.
 */
typealias CoverImage = @Composable (url: String?, size: Dp, kind: CoverKind) -> Unit

/** The placeholder cover (no picture, or while none loads): Siggi's picture for [kind], light or dark by the theme. */
@Composable
fun CoverPlaceholder(size: Dp, kind: CoverKind = CoverKind.MUSIC) {
    MissingCover(kind, Modifier.size(size).clip(RoundedCornerShape(4.dp)).testTag("cover.none." + kind.file))
}

internal val noCover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }

/**
 * The frame for [state] on the wide layout. [route] is the screen in the middle; [video] draws the
 * platform's player picture in the video pane; [cover] the covers; [lists] the library lists in the middle. [Frame] shows [NarrowFrame] instead below
 * [NARROW_MAX_WIDTH]; drawn that narrow by itself, the sidebars stay out.
 */
@Composable
fun WideFrame(
    state: FrameState,
    progress: ProgressReader,
    route: Route,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    cover: CoverImage = noCover,
    lists: LibraryLists? = null,
    items: ItemPages? = null,
    manage: ManageRooms? = null,
) {
    val availability = actions.availability?.collectAsState()?.value ?: io.siggi.togethertunes.shared.offline.Availability.ONLINE
    CompositionLocalProvider(LocalPlayingSong provides state.playing, LocalDeviceAvailability provides availability) {
        WideFrameBody(state, progress, route, actions, video, modifier, cover, lists, items, manage)
    }
}

@Composable
private fun WideFrameBody(
    state: FrameState,
    progress: ProgressReader,
    route: Route,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    cover: CoverImage = noCover,
    lists: LibraryLists? = null,
    items: ItemPages? = null,
    manage: ManageRooms? = null,
) {
    val now = state.nowView
    // Drag and drop across the frame (rows to playlists, the queue and other apps; files and links from outside).
    val drag = rememberAppDrag(actions.dragDrop)
    if (now != null) {
        // The Now Playing View fills the window (no header, sidebars or panel); the picture moves into it.
        NowPlayingView(state, now, progress, actions, video, cover, modifier.fillMaxSize())
    } else Surface(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalAppDrag provides drag) {
        // Edge to edge: the background goes behind the system bars, the frame inside them.
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing).appDragRoot(drag).panelSelectionClears(actions.panel)) {
            val wide = maxWidth >= NARROW_MAX_WIDTH.dp
            val windowHeight = maxHeight
            // The room view of the room open here hides the right panel; its video moves into the view.
            val roomView = roomViewShown(state, route, actions)
            Column(Modifier.fillMaxSize()) {
                Header(state, route, actions, cover)
                HorizontalDivider()
                ConnectionBanner(state.connection, actions::switchToAlone)
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (wide) {
                        Sidebar(state.sidebar, actions, Modifier.width(SIDEBAR_WIDTH).fillMaxHeight())
                        VerticalDivider()
                    }
                    if (roomView) {
                        RoomViewScreen(state, state.roomView!!, state.panel!!, actions, video, cover, windowHeight,
                            Modifier.weight(1f).fillMaxHeight().testTag("frame.middle"))
                    } else {
                        Middle(state, route, actions, lists, items, manage, cover, Modifier.weight(1f).fillMaxHeight())
                    }
                    val panel = state.panel
                    if (wide && panel != null && !roomView) {
                        VerticalDivider()
                        RightPanel(panel, state.error, actions, video, cover, Modifier.width(PANEL_WIDTH).fillMaxHeight())
                    }
                }
                HorizontalDivider()
                PlayerBar(state.player, progress, actions, cover)
            }
            // The uploads' box, at the bottom right above the player bar.
            UploadsBox(actions.uploads, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 136.dp))
            AppDragLabel(drag)
        }
        }
    }
    PlaylistDialogs(state.sidebar.playlistDialog, actions.playlists)
    FrameExtraDialogs(actions.frameExtras)
    UploadDialogs(actions.uploads)
    LeaveDialog(state.leave, actions::leaveAnswer)
    PersonDialogs(state.panel?.personDialog, actions.panel)
}

/** Whether [route] is the room view of the room open here (shown once its state is there). */
internal fun roomViewShown(state: FrameState, route: Route, actions: FrameActions): Boolean =
    route is Route.Room && state.panel != null && state.roomView != null && actions.isThisRoom(route.ref)

private val SIDEBAR_WIDTH = 256.dp
private val PANEL_WIDTH = 320.dp

// ---- Header ----

@Composable
private fun Header(state: FrameState, route: Route, actions: FrameActions, cover: CoverImage) {
    Row(
        Modifier.testTag("frame.header").fillMaxWidth().textHeight(64.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Back and Forward, like a browser's (the app has no browser around it).
        Row(Modifier.testTag("frame.history")) {
            HistoryButton(forward = false, state.history, actions)
            HistoryButton(forward = true, state.history, actions)
        }
        Row(
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { actions.navigate(Route.Songs) }.padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppLogo(28.dp)
            Spacer(Modifier.width(6.dp))
            Text(T.APP_NAME, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        SearchField(route, actions, cover, Modifier.weight(1f).widthIn(max = 480.dp))
        AccountButton(state, actions, cover)
    }
}

/**
 * The header's Back (or Forward with [forward]) button: a click goes one screen; right-click (long press on touch) opens
 * the menu of the screens it can go to, as a browser's does. Disabled when there's nowhere to go.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryButton(forward: Boolean, history: io.siggi.togethertunes.shared.viewmodel.HistoryButtons, actions: FrameActions) {
    val enabled = if (forward) history.canGoForward else history.canGoBack
    val label = if (forward) history.forwardLabel else history.backLabel
    var menu by remember { mutableStateOf<List<io.siggi.togethertunes.shared.viewmodel.HistoryMenuEntry>>(emptyList()) }
    val openMenu = { if (enabled) menu = actions.historyMenu(forward) }
    Box {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(20.dp))
                .onSecondaryClick { openMenu() }
                .combinedClickable(
                    enabled = enabled,
                    role = androidx.compose.ui.semantics.Role.Button,
                    onClick = { if (forward) actions.historyForward() else actions.historyBack() },
                    onLongClick = { openMenu() },
                )
                .semantics { contentDescription = label }
                .testTag(if (forward) "frame.forward" else "frame.back"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (forward) FrameIcons.ArrowForward else FrameIcons.ArrowBack,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f),
            )
        }
        DropdownMenu(expanded = menu.isNotEmpty(), onDismissRequest = { menu = emptyList() }) {
            for (e in menu) {
                DropdownMenuItem(
                    text = { Text(e.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = {
                        menu = emptyList()
                        actions.historyGo(e.steps)
                    },
                    modifier = Modifier.testTag("frame.history." + e.steps),
                )
            }
        }
    }
}

@Composable
private fun SearchField(route: Route, actions: FrameActions, cover: CoverImage, modifier: Modifier) {
    SearchFieldWithDrop(actions.searchDrop, (route as? Route.Search)?.query.orEmpty(), actions::search, cover, wide = true,
        tag = "frame.search", modifier = modifier)
}

@Composable
private fun AccountButton(state: FrameState, actions: FrameActions, cover: CoverImage) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.testTag("frame.account")) {
            val u = state.user
            if (u != null) {
                UserAvatar(u.pictureUrl, u.letter, u.colour, cover, 28.dp, "frame.account.avatar")
            } else {
                Icon(FrameIcons.AccountCircle, contentDescription = null)
            }
            Spacer(Modifier.width(6.dp))
            Text(state.user?.name ?: T.ACCOUNT, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (a in state.accountMenu) {
                DropdownMenuItem(
                    text = { Text(a.label) },
                    onClick = {
                        open = false
                        actions.account(a)
                    },
                    modifier = Modifier.testTag("account." + a.name),
                )
            }
        }
    }
}

// ---- Left sidebar ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sidebar(sidebar: SidebarState, actions: FrameActions, modifier: Modifier) {
    Column(modifier.testTag("frame.sidebar")) {
        PrimaryTabRow(selectedTabIndex = sidebar.tab.ordinal) {
            for (t in SidebarTab.entries) {
                Tab(
                    selected = sidebar.tab == t,
                    onClick = { actions.selectSidebarTab(t) },
                    text = { Text(t.label) },
                    modifier = Modifier.testTag("sidebar.tab." + t.name),
                )
            }
        }
        val list = rememberLazyListState()
        val reorder = rememberPlaylistReorder(sidebar, actions.playlists, list)
        val roomsState = actions.rooms?.state?.collectAsState()?.value
        // The user's playlists drag up and down among themselves (the whole list is where they land).
        val playlistsZone = rememberDropZone(LocalAppDrag.current.takeIf { sidebar.tab == SidebarTab.LIBRARY }, DropTarget.SidebarPlaylists, reorder)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp).let { m -> reorder?.let { m.reorderContainer(it) } ?: m }
                .dropPart(playlistsZone),
            state = list,
        ) {
            when (sidebar.tab) {
                SidebarTab.LIBRARY -> libraryItems(sidebar, actions, reorder)
                SidebarTab.ROOMS -> {
                    val vm = actions.rooms
                    if (vm != null && roomsState != null) {
                        roomListItems(roomsState, vm, "sidebar.rooms") { r ->
                            SideLink(r.name, r.current, badge = r.listeners.toString(), tag = "sidebar.room." + r.id) { actions.navigate(r.route) }
                        }
                    } else {
                        roomItems(sidebar, actions)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.libraryItems(sidebar: SidebarState, actions: FrameActions, reorder: ReorderState?) {
    items(sidebar.library, key = { "lib:" + it.route.path }) { e ->
        val p = e.playlist
        if (p != null && actions.playlists != null) {
            LibraryPlaylistRow(p, sidebar, actions.playlists, narrow = false, navigate = actions::navigate)
        } else {
            // All My Songs, Movies, Shows, Videos and Uncategorized Items take files and links from outside.
            val target = libraryTargetOf(e.route)
            val zone = rememberDropZone(LocalAppDrag.current.takeIf { target != null }, DropTarget.SidebarLibrary(target ?: LibraryTarget.SONGS))
            SideLink(e.label, e.selected, badge = e.count?.toString(), tag = "sidebar." + e.route.path, modifier = Modifier.dropPart(zone)) {
                actions.navigate(e.route)
            }
        }
    }
    playlistItems(sidebar, actions.playlists, reorder, narrow = false, navigate = actions::navigate)
}

private fun LazyListScope.roomItems(sidebar: SidebarState, actions: FrameActions) {
    sidebar.roomsStatus?.let { s ->
        item(key = "status") { Text(s, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(16.dp)) }
    }
    items(sidebar.rooms, key = { "room:" + it.id }) { r ->
        SideLink(r.name, r.current, badge = r.listeners?.toString(), tag = "sidebar.room." + r.id) { actions.navigate(r.route) }
    }
}

@Composable
private fun SideLink(label: String, selected: Boolean, badge: String? = null, tag: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    NavigationDrawerItem(
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        selected = selected,
        onClick = onClick,
        badge = badge?.let { b -> { Text(b, style = MaterialTheme.typography.labelSmall) } },
        // The open room: the accent at 30 % over the background (ui.md, Accent colour).
        colors = NavigationDrawerItemDefaults.colors(selectedContainerColor = LocalTTColours.current.sidebarMark),
        modifier = modifier.textHeight(40.dp).testTag(tag),
    )
}

// ---- Middle ----

@Composable
private fun Middle(
    state: FrameState,
    route: Route,
    actions: FrameActions,
    lists: LibraryLists?,
    items: ItemPages?,
    manage: ManageRooms?,
    cover: CoverImage,
    modifier: Modifier,
) {
    lists?.list(route)?.let { vm ->
        LibraryListScreen(vm, actions::navigate, cover, modifier.testTag("frame.middle"))
        return
    }
    items?.page(route)?.let { vm ->
        ItemPageScreen(vm, actions::navigate, cover, modifier.testTag("frame.middle"))
        return
    }
    val settings = actions.settings
    if (route is Route.Account && settings != null) {
        io.siggi.togethertunes.ui.settings.SettingsScreen(settings, actions.title(route), cover, modifier.testTag("frame.middle"))
        return
    }
    val encodes = actions.encodes
    if (route is Route.Encodes && encodes != null) {
        io.siggi.togethertunes.ui.encodes.EncodesScreen(encodes, actions.title(route), actions::navigate, modifier.testTag("frame.middle"))
        return
    }
    val admin = actions.admin
    if (route is Route.Admin && admin != null) {
        io.siggi.togethertunes.ui.admin.AdminScreen(admin, actions.title(route), cover, modifier.testTag("frame.middle"), onOpen = actions::navigate)
        return
    }
    manage?.page(route)?.let { vm ->
        ManageRoomScreen(vm, actions::navigate, modifier.testTag("frame.middle"))
        return
    }
    val roomsVm = actions.rooms
    if (route is Route.Rooms && roomsVm != null) {
        val roomsState by roomsVm.state.collectAsState()
        LazyColumn(modifier.testTag("frame.middle"), contentPadding = PaddingValues(vertical = 16.dp)) {
            item(key = "title") {
                Text(actions.title(route), style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(horizontal = 16.dp).testTag("middle.title"))
            }
            roomsScreenItems(roomsState, roomsVm, actions::navigate)
        }
        return
    }
    // The other screens come with A6 (the room view), A7 (search) and A8 (account): their titles here.
    Column(modifier.verticalScroll(rememberScrollState()).padding(24.dp).testTag("frame.middle")) {
        Text(actions.title(route), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.testTag("middle.title"))
        Spacer(Modifier.height(16.dp))
        when (route) {
            is Route.Rooms -> for (r in state.sidebar.rooms) {
                TextButton(onClick = { actions.navigate(r.route) }) { Text(r.name) }
            }
            is Route.Room -> if (!actions.isThisRoom(route.ref)) {
                Button(onClick = { actions.join(route.ref) }, modifier = Modifier.testTag("middle.join")) { Text(T.JOIN) }
            }
            else -> Unit
        }
    }
}

// ---- Right panel ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RightPanel(
    panel: PanelState,
    error: String?,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
    modifier: Modifier,
) {
    Column(modifier.testTag("frame.panel")) {
        PrimaryTabRow(selectedTabIndex = panel.tabs.indexOf(panel.tab).coerceAtLeast(0)) {
            for (t in panel.tabs) {
                Tab(
                    selected = panel.tab == t,
                    onClick = { actions.selectPanelTab(t) },
                    text = { Text(t.label) },
                    // A double-click on a tab heading opens the room view (ui.md).
                    modifier = Modifier.onDoubleClickSeen(actions::openRoomView).testTag("panel.tab." + t.name),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { actions.navigate(panel.roomRoute) }, modifier = Modifier.weight(1f, fill = false).testTag("panel.room")) {
                Text(panel.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (panel.canLeave) {
                TextButton(onClick = actions::leave, modifier = Modifier.testTag("panel.leave")) { Text(T.LEAVE) }
            }
        }
        val list = rememberLazyListState()
        val drag = rememberPanelDrag(panel, actions.panel, list)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp).panelDragContainer(drag).testTag("panel.list"), state = list) {
            panelItems(panel, panel.tab, cover, actions, drag)
        }
        if (error != null) {
            Text(
                error,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("panel.error"),
            )
        }
        // The video pane: fixed at the bottom, outside the tabs' scroll area; collapsed for audio and Audio Only.
        if (panel.video) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("panel.video").semantics { contentDescription = T.VIDEO }) {
                video(Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleSmall, modifier = modifier.fillMaxWidth().padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier.padding(8.dp))
}

// ---- Player bar ----

@Composable
fun PlayerBar(
    player: PlayerBarState,
    progress: ProgressReader,
    actions: FrameActions,
    cover: CoverImage,
    modifier: Modifier = Modifier,
    /** One of its menus (⋯, mute) opened or closed (the Now Playing View keeps the bar shown meanwhile). */
    onMenuOpen: (Boolean) -> Unit = {},
) {
    Row(
        modifier.testTag("frame.player").fillMaxWidth().heightIn(min = 80.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The song: cover, title (a link to the item, or the room), artist.
        Row(Modifier.weight(0.3f), verticalAlignment = Alignment.CenterVertically) {
            cover(player.coverThumbUrl ?: player.coverUrl, 56.dp, player.coverKind)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    player.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { actions.navigate(player.titleRoute) }.testTag("pb.title"),
                )
                Text(player.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("pb.artist"))
            }
        }
        // The middle: the controls by rights and the heart, the seek bar with its times.
        Column(Modifier.weight(0.4f), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (player.controls == PlayerControls.CONTROLS) {
                    IconButton(onClick = actions::previous, modifier = Modifier.testTag("pb.prev")) {
                        TTIcon(IconName.PREV, contentDescription = T.PREVIOUS, size = PB_ICON)
                    }
                    // Siggi's play / pause is a circle: 2.56 times its neighbours (as on the web).
                    IconButton(onClick = actions::playPause, modifier = Modifier.size(playSize(PB_ICON) + 4.dp).testTag("pb.play")) {
                        TTIcon(playIcon(player.playing), contentDescription = player.playLabel, size = playSize(PB_ICON))
                    }
                    IconButton(onClick = actions::next, modifier = Modifier.testTag("pb.next")) {
                        TTIcon(IconName.NEXT, contentDescription = T.NEXT, size = PB_ICON)
                    }
                }
                if (player.heart) {
                    IconButton(onClick = actions::toggleLike, modifier = Modifier.testTag("pb.heart")) {
                        TTIcon(
                            heartIcon(player.liked),
                            contentDescription = player.heartLabel,
                            size = PB_ICON,
                            tint = LocalTTColours.current.heart(player.liked),
                        )
                    }
                }
            }
            SeekBar(player, progress, actions)
        }
        // The right: the devices button (play on several devices), mute (with its context menu), volume, the ⋯ menu.
        Row(Modifier.weight(0.3f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
            DevicesButton(player.devices, actions, sheet = false, tag = "pb.devices", size = PB_ICON, onMenuOpen = onMenuOpen)
            MuteButton(player, actions, onMenuOpen)
            Slider(
                value = player.volume.toFloat(),
                onValueChange = { actions.setVolume(it.toInt()) },
                valueRange = 0f..100f,
                modifier = Modifier.widthIn(max = 140.dp).weight(1f, fill = false).testTag("pb.volume")
                    .semantics { contentDescription = T.VOLUME },
            )
            PlayerMenu(player, actions, onMenuOpen)
        }
    }
}

@Composable
private fun SeekBar(player: PlayerBarState, progressOf: ProgressReader, actions: FrameActions) {
    val progress = progressOf()
    var dragging by remember { mutableStateOf<Float?>(null) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(progress.position, style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("pb.pos"))
        Slider(
            value = dragging ?: progress.positionMs.toFloat().coerceIn(0f, progress.durationMs.toFloat()),
            onValueChange = { dragging = it },
            onValueChangeFinished = {
                dragging?.let { actions.seek(it.toDouble()) }
                dragging = null
            },
            valueRange = 0f..progress.durationMs.toFloat().coerceAtLeast(1f),
            enabled = player.canSeek,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).testTag("pb.seek").semantics { contentDescription = T.POSITION },
        )
        Text(progress.duration, style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("pb.dur"))
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MuteButton(player: PlayerBarState, actions: FrameActions, onMenuOpen: (Boolean) -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(menu) { onMenuOpen(menu) }
    Box {
        // A click mutes or unmutes; right-click (long press on touch) opens Mute player / Mute only until end of song.
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(20.dp))
                .onSecondaryClick { menu = true }
                .combinedClickable(onClick = actions::toggleMute, onLongClick = { menu = true })
                .semantics { contentDescription = player.muteLabel }
                .testTag("pb.mute"),
            contentAlignment = Alignment.Center,
        ) {
            TTIcon(
                speakerIcon(player.muted),
                contentDescription = null,
                size = PB_ICON,
                tint = if (player.muted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            for (k in player.muteMenu) {
                DropdownMenuItem(
                    text = { Text(k.label) },
                    onClick = {
                        menu = false
                        actions.muteMenu(k)
                    },
                    modifier = Modifier.testTag("pb.mute." + k.name),
                )
            }
        }
    }
}

@Composable
private fun PlayerMenu(player: PlayerBarState, actions: FrameActions, onMenuOpen: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(open) { onMenuOpen(open) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("pb.menu")) {
            TTIcon(IconName.MORE, contentDescription = T.MORE, size = PB_ICON)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (item in player.menu) {
                val checked = item.checked
                DropdownMenuItem(
                    text = { Text(item.label) },
                    onClick = {
                        open = false
                        actions.menu(item.kind, checked?.let { !it })
                    },
                    enabled = item.enabled,
                    leadingIcon = checked?.let { c -> { Checkbox(checked = c, onCheckedChange = null, enabled = item.enabled) } },
                    modifier = Modifier.testTag("pb.menu." + item.kind.name),
                )
            }
        }
    }
}

/** Right-click (the secondary mouse button) on desktop and on Android with a mouse. */
internal fun Modifier.onSecondaryClick(action: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val event = awaitPointerEvent()
        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
            event.changes.forEach { it.consume() }
            action()
        }
    }
}

/**
 * A plain click (or tap) anywhere ends the panel's multi-select, as Escape does (the web's document listeners); a
 * click with Shift, Ctrl or Cmd, and a drag, leave it.
 */
internal fun Modifier.panelSelectionClears(panel: io.siggi.togethertunes.shared.viewmodel.RoomPanel?): Modifier {
    if (panel == null) return this
    return this
        .onPreviewKeyEvent { e ->
            if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.Escape && panel.hasSelection) {
                panel.clearSelection()
                true
            } else {
                false
            }
        }
        .pointerInput(panel) {
            awaitEachGesture {
                val down = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                if (down.type != androidx.compose.ui.input.pointer.PointerEventType.Press) return@awaitEachGesture
                val k = down.keyboardModifiers
                if (k.isShiftPressed || k.isCtrlPressed || k.isMetaPressed) return@awaitEachGesture
                val start = down.changes.firstOrNull() ?: return@awaitEachGesture
                var moved = false
                while (true) {
                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == start.id } ?: return@awaitEachGesture
                    if ((c.position - start.position).getDistance() > viewConfiguration.touchSlop) moved = true
                    if (!c.pressed) break
                }
                if (!moved && panel.hasSelection) panel.clearSelection()
            }
        }
}
