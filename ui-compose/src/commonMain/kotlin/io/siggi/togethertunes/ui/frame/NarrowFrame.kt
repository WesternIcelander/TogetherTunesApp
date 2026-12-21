package io.siggi.togethertunes.ui.frame

import androidx.compose.runtime.CompositionLocalProvider
import io.siggi.togethertunes.ui.LocalPlayingSong
import io.siggi.togethertunes.ui.LocalTTColours
import io.siggi.togethertunes.ui.icons.TTIcon
import io.siggi.togethertunes.ui.icons.playSize
import io.siggi.togethertunes.shared.viewmodel.IconName
import io.siggi.togethertunes.shared.viewmodel.heartIcon
import io.siggi.togethertunes.shared.viewmodel.playIcon
import io.siggi.togethertunes.shared.viewmodel.speakerIcon
import io.siggi.togethertunes.shared.viewmodel.tabIcon
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel.Companion as T
import io.siggi.togethertunes.shared.viewmodel.LibraryListState
import io.siggi.togethertunes.shared.viewmodel.LibraryListViewModel
import io.siggi.togethertunes.shared.viewmodel.ItemLoad
import io.siggi.togethertunes.shared.viewmodel.ItemPageViewModel
import io.siggi.togethertunes.shared.viewmodel.ItemPages
import io.siggi.togethertunes.shared.viewmodel.ManageLoad
import io.siggi.togethertunes.shared.viewmodel.ManageRoomViewModel
import io.siggi.togethertunes.shared.viewmodel.ManageRooms
import io.siggi.togethertunes.shared.viewmodel.LibraryLists
import io.siggi.togethertunes.ui.library.ItemPageContent
import io.siggi.togethertunes.ui.rooms.ManageRoomContent
import io.siggi.togethertunes.shared.viewmodel.SongInteractionState
import io.siggi.togethertunes.ui.library.ListHeader
import io.siggi.togethertunes.ui.library.LibraryPlaylistRow
import io.siggi.togethertunes.ui.library.FrameExtraDialogs
import io.siggi.togethertunes.ui.library.UploadDialogs
import io.siggi.togethertunes.ui.library.UploadsBox
import io.siggi.togethertunes.ui.library.PlaylistDialogs
import io.siggi.togethertunes.ui.library.ReorderState
import io.siggi.togethertunes.ui.library.playlistItems
import io.siggi.togethertunes.ui.library.rememberEntryReorder
import io.siggi.togethertunes.ui.library.rememberPlaylistReorder
import io.siggi.togethertunes.ui.library.reorderContainer
import io.siggi.togethertunes.ui.library.SongDialogs
import io.siggi.togethertunes.ui.library.SongSelectionBar
import io.siggi.togethertunes.ui.library.libraryListActions
import io.siggi.togethertunes.ui.library.libraryListItems
import io.siggi.togethertunes.ui.library.SearchFieldWithDrop
import io.siggi.togethertunes.shared.viewmodel.MobilePane
import io.siggi.togethertunes.ui.rooms.LeaveDialog
import io.siggi.togethertunes.ui.rooms.roomListItems
import io.siggi.togethertunes.ui.rooms.roomsScreenItems
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.NavEntry
import io.siggi.togethertunes.shared.viewmodel.NavState
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PanelTab
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.RoomSubTab
import io.siggi.togethertunes.shared.viewmodel.isNarrow
import io.siggi.togethertunes.shared.viewmodel.mobileBack
import io.siggi.togethertunes.shared.viewmodel.roomSubTab
import io.siggi.togethertunes.shared.viewmodel.showBarTitle

// The narrow layout (ui.md "Mobile (narrow windows)"; Android phones and desktop windows below 800 dp): the
// top bar with the back button and the screen's title, faded in once the screen's own large title has
// scrolled under the bar (the Search tab's bar holds the search field); the screen of the shown tab (its back
// stack's top, the shared Navigator's); the mini player above the bottom tabs (hidden on Now Playing), whose
// ⋯ menu opens as a bottom sheet; the bottom tabs Library, Now Playing, Room, Search and Account.

/**
 * The frame in the layout the window's width calls for: [WideFrame] from [io.siggi.togethertunes.shared.viewmodel.NARROW_MAX_WIDTH],
 * [NarrowFrame] below; [onNarrow] tells the view model when that changes (the layout coming in catches up
 * with the other one's place). The player's picture ([video]) is one movable piece of the tree that moves
 * between the wide right panel and the narrow Now Playing screen: the players belong to the view model's
 * room, not to the layout, so playback isn't interrupted.
 */
@Composable
fun Frame(
    state: FrameState,
    progress: ProgressReader,
    nav: NavState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    onNarrow: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    cover: CoverImage = noCover,
    lists: LibraryLists? = null,
    items: ItemPages? = null,
    manage: ManageRooms? = null,
) {
    val currentVideo by rememberUpdatedState(video)
    val movableVideo = remember { movableContentOf { m: Modifier -> currentVideo(m) } }
    // The playback keys work wherever nothing inside used the key (Space in a field stays a space). The wide layout's
    // Back and Forward: Alt+← / Alt+→ and the mouse's back and forward buttons (4 / 5).
    val narrowNow by rememberUpdatedState(nav.narrow)
    val actionsNow by rememberUpdatedState(actions)
    val historyKey: (Boolean) -> Boolean = remember {
        { fwd -> !narrowNow && (if (fwd) actionsNow.historyForward() else actionsNow.historyBack()) }
    }
    KeyboardRoot(actions::playbackKey, modifier.fillMaxSize(), onHistoryKey = historyKey) {
    BoxWithConstraints(Modifier.fillMaxSize().historyMouseButtons(historyKey)) {
        // The frames draw behind the system bars (status bar, navigation bar, cutouts: Android's edge to edge) and keep
        // their content inside (safeDrawing); wide or narrow goes by the width inside.
        val narrow = isNarrow(maxWidth.value - safeHorizontalDp())
        val currentOnNarrow by rememberUpdatedState(onNarrow)
        LaunchedEffect(narrow) { currentOnNarrow(narrow) }
        if (narrow) {
            NarrowFrame(state, progress, nav, actions, movableVideo, Modifier.fillMaxSize(), cover, lists, items, manage)
        } else {
            WideFrame(state, progress, nav.route, actions, movableVideo, Modifier.fillMaxSize(), cover, lists, items, manage)
        }
        state.notice?.let {
            FrameNotice(it, actions, Modifier.align(Alignment.BottomCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = if (narrow) 136.dp else 96.dp))
        }
    }
    }
}

/** The system's insets at the window's left and right (cutouts, a side navigation bar), in dp. */
@Composable
private fun safeHorizontalDp(): Float {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    val insets = WindowInsets.safeDrawing
    return with(density) { (insets.getLeft(this, dir) + insets.getRight(this, dir)).toDp().value }
}

/** How long (ms) the frame's notice shows. */
private const val NOTICE_MS = 6_000L

/**
 * The frame's short notice ([FrameState.notice], e.g. the headphones went away): a snackbar above the player, gone
 * after [NOTICE_MS] or when tapped.
 */
@Composable
private fun FrameNotice(text: String, actions: FrameActions, modifier: Modifier = Modifier) {
    LaunchedEffect(text) {
        kotlinx.coroutines.delay(NOTICE_MS)
        actions.dismissNotice()
    }
    androidx.compose.material3.Snackbar(
        modifier = modifier.padding(horizontal = 16.dp).widthIn(max = 560.dp).clickable { actions.dismissNotice() }.testTag("frame.notice"),
    ) { Text(text) }
}

/**
 * The frame for [state] on the narrow layout: [nav]'s shown tab and the top of its back stack. [video] draws
 * the player's picture on the Now Playing screen; [cover] the covers.
 */
@Composable
fun NarrowFrame(
    state: FrameState,
    progress: ProgressReader,
    nav: NavState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    cover: CoverImage = noCover,
    lists: LibraryLists? = null,
    items: ItemPages? = null,
    manage: ManageRooms? = null,
) {
    val availability = actions.availability?.collectAsState()?.value ?: io.siggi.togethertunes.shared.offline.Availability.ONLINE
    CompositionLocalProvider(LocalPlayingSong provides state.playing, io.siggi.togethertunes.ui.LocalDeviceAvailability provides availability) {
        NarrowFrameBody(state, progress, nav, actions, video, modifier, cover, lists, items, manage)
    }
}

@Composable
private fun NarrowFrameBody(
    state: FrameState,
    progress: ProgressReader,
    nav: NavState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    cover: CoverImage = noCover,
    lists: LibraryLists? = null,
    items: ItemPages? = null,
    manage: ManageRooms? = null,
) {
    Surface(modifier.fillMaxSize()) {
        // Edge to edge: each screen draws behind the status bar (NarrowPageContent), the bottom tabs behind the
        // navigation bar (and the keyboard, so the tabs stay above it).
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // The screens slide; the mini player and the bottom tabs below stay put.
                NarrowPages(nav, actions) { page ->
                    NarrowPageContent(page, nav, state, progress, actions, video, cover, lists, items, manage)
                }
                // The uploads' box, above the mini player.
                UploadsBox(actions.uploads, Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth())
            }
            if (nav.tab != MobileTab.NOW) {
                HorizontalDivider()
                MiniPlayer(state.player, actions, cover, Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)))
            }
            BottomTabs(nav.tab, actions)
        }
    }
    PlaylistDialogs(state.sidebar.playlistDialog, actions.playlists)
    FrameExtraDialogs(actions.frameExtras)
    UploadDialogs(actions.uploads)
    LeaveDialog(state.leave, actions::leaveAnswer)
    PersonDialogs(state.panel?.personDialog, actions.panel)
}

/** The view models a page got while it was the navigator's screen (it keeps showing them while it slides away). */
private class PageModels {
    var list: LibraryListViewModel? = null
    var item: ItemPageViewModel? = null
    var manage: ManageRoomViewModel? = null
}

/**
 * One screen of the narrow layout ([page]): its top bar, the connection banner, the Room tab's sub-tabs and the screen.
 * The library lists, item pages and Manage Room keep one view model at a time ([LibraryLists] and the others), so only
 * the navigator's screen asks for one; a page sliding out (or the one under a back gesture) shows what it had.
 */
@Composable
private fun NarrowPageContent(
    page: NarrowPage,
    nav: NavState,
    state: FrameState,
    progress: ProgressReader,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
    lists: LibraryLists?,
    items: ItemPages?,
    manage: ManageRooms?,
) {
    val top = page.entry
    val current = page.tab == nav.tab && top == nav.top
    val route = (top as? NavEntry.Screen)?.route
    val kept = remember { PageModels() }
    // A library list: its view model (kept while it shows) and its title once loaded (a playlist's name).
    val listVm = route?.let { r ->
        if (current) lists?.list(r).also { kept.list = it } else kept.list?.takeIf { it.route == r } ?: lists?.shown(r)
    }
    val listState = listVm?.let { it.state.collectAsState().value }
    // An item page: its view model and its title once loaded.
    val itemVm = if (listVm == null && route != null) {
        if (current) items?.page(route).also { kept.item = it } else kept.item
    } else null
    val itemTitle = itemVm?.let { vm -> vm.state.collectAsState().value.takeIf { it.load == ItemLoad.READY }?.title }
    // Manage Room: its view model and the room's name once loaded.
    val manageVm = if (listVm == null && itemVm == null && route != null) {
        if (current) manage?.page(route).also { kept.manage = it } else kept.manage
    } else null
    val manageTitle = manageVm?.let { vm -> vm.state.collectAsState().value.takeIf { it.load != ManageLoad.LOADING && it.load != ManageLoad.FAILED }?.title }
    val title = listState?.title ?: itemTitle ?: manageTitle ?: screenTitle(top, actions)
    // A fresh scroll position per screen; the bar's title follows the large title (item LARGE_TITLE).
    val list = remember(top) { LazyListState() }
    val searchBar = route is Route.Search
    val largeTitle = !(top is NavEntry.Pane && top.pane == MobilePane.NOW)
    val titleShown by remember(list, largeTitle) {
        derivedStateOf { showBarTitle(if (largeTitle) largeTitleBottom(list) else null, 0f) }
    }
    Surface(Modifier.fillMaxSize()) {
        // The screen's background goes behind the status bar; its content starts below it.
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            TopBar(top, title, titleShown, searchBar, actions, cover)
            HorizontalDivider()
            ConnectionBanner(state.connection, actions::switchToAlone)
            RoomSubTabs(if (page.tab == MobileTab.ROOM) roomSubTab(top) else null, state, actions)
            Box(Modifier.weight(1f).fillMaxWidth().testTag("narrow.screen")) {
                NarrowScreen(top, title, state, progress, list, actions, video, cover, listVm, listState, itemVm, manageVm)
            }
        }
    }
}

/** The large title's bottom edge, from the top of the list (the bar's bottom edge); scrolled away: above it. */
private fun largeTitleBottom(list: LazyListState): Float? {
    val info = list.layoutInfo
    if (info.visibleItemsInfo.isEmpty()) return Float.MAX_VALUE
    val item = info.visibleItemsInfo.firstOrNull { it.key == LARGE_TITLE } ?: return -1f
    return (item.offset + item.size).toFloat()
}

private const val LARGE_TITLE = "largeTitle"

/** The title of the narrow screen [top]: the pane's, or the route's. */
private fun screenTitle(top: NavEntry, actions: FrameActions): String = when (top) {
    is NavEntry.Pane -> top.pane.title
    is NavEntry.Screen -> actions.title(top.route)
}

// ---- Top bar ----

@Composable
private fun TopBar(entry: NavEntry, title: String, titleShown: Boolean, searchBar: Boolean, actions: FrameActions, cover: CoverImage) {
    val alpha by animateFloatAsState(if (titleShown) 1f else 0f, motion(androidx.compose.animation.core.spring()))
    Row(
        Modifier.testTag("narrow.topbar").fillMaxWidth().textHeight(56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val back = mobileBack(entry)
        // The back button keeps its place (and the title its centre) whether or not there is one.
        Box(Modifier.width(BACK_WIDTH), contentAlignment = Alignment.CenterStart) {
            if (back != null) {
                TextButton(onClick = actions::up, modifier = Modifier.testTag("narrow.back")) {
                    Icon(FrameIcons.ArrowBack, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(back.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (searchBar) {
                NarrowSearchField(entry, actions, cover)
            } else {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.alpha(alpha).testTag("narrow.title"),
                )
            }
        }
        Spacer(Modifier.width(if (searchBar) 8.dp else BACK_WIDTH))
    }
}

private val BACK_WIDTH = 112.dp

@Composable
private fun NarrowSearchField(entry: NavEntry, actions: FrameActions, cover: CoverImage) {
    SearchFieldWithDrop(actions.searchDrop, ((entry as? NavEntry.Screen)?.route as? Route.Search)?.query.orEmpty(), actions::search,
        cover, wide = false, tag = "narrow.search", modifier = Modifier.fillMaxWidth())
}

/** The Room tab's sub-tabs Rooms | This Room (This Room only while a room is open here). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomSubTabs(sub: RoomSubTab?, state: FrameState, actions: FrameActions) {
    sub ?: return
    PrimaryTabRow(selectedTabIndex = sub.ordinal, modifier = Modifier.testTag("narrow.subtabs")) {
        for (t in RoomSubTab.entries) {
            Tab(
                selected = sub == t,
                onClick = { actions.selectRoomSubTab(t) },
                enabled = t == RoomSubTab.ROOMS || state.panel != null,
                text = { Text(t.label) },
                modifier = Modifier.testTag("narrow.subtab." + t.name),
            )
        }
    }
}

// ---- The screens ----

@Composable
private fun NarrowScreen(
    top: NavEntry,
    title: String,
    state: FrameState,
    progress: ProgressReader,
    list: LazyListState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
    listVm: LibraryListViewModel?,
    listState: LibraryListState?,
    itemVm: ItemPageViewModel? = null,
    manageVm: ManageRoomViewModel? = null,
) {
    if (top is NavEntry.Pane && top.pane == MobilePane.NOW) {
        NowPlayingScreen(state, progress, actions, video, cover)
        return
    }
    val songState = listVm?.songs?.state?.collectAsState()?.value ?: SongInteractionState()
    // The search screen's Online results section.
    val extraItems = io.siggi.togethertunes.ui.library.rememberListExtraItems(listVm, wide = false)
    // Remembered: a new actions object would make every row recompose (the rows' lambdas capture it).
    val listActions = remember(listVm, actions) { listVm?.let { vm -> libraryListActions(vm, actions::navigate) } }
    // A playlist's rows or, on the Library pane, the playlists drag into a new order.
    val entryReorder = if (listState != null && listActions != null) rememberEntryReorder(listState, songState, listActions, list) else null
    val libraryPane = top is NavEntry.Pane && top.pane == MobilePane.LIBRARY
    val playlistReorder = if (libraryPane) rememberPlaylistReorder(state.sidebar, actions.playlists, list) else null
    val reorder = entryReorder ?: playlistReorder
    // This Room's queue drags where the control mode allows.
    val roomScreen = top is NavEntry.Screen && top.route is Route.Room
    val panelDrag = if (roomScreen) rememberPanelDrag(state.panel, actions.panel, list) else null
    val roomsVm = actions.rooms
    val roomsState = roomsVm?.state?.collectAsState()?.value
    // This Room (the room view): the video area stays at the top and everything scrolls under it.
    val roomView = top is NavEntry.Screen && roomViewShown(state, top.route, actions)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stageMax = maxHeight * 0.4f
        Column(Modifier.fillMaxSize()) {
            if (roomView) {
                RoomStageView(state.roomView!!, state.panel!!, actions, video, cover, stageMax, Modifier.padding(horizontal = 8.dp).padding(top = 8.dp))
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().let { m -> reorder?.let { m.reorderContainer(it) } ?: m }.panelDragContainer(panelDrag).testTag("narrow.list"),
                state = list,
            ) {
                item(key = LARGE_TITLE) {
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp).testTag("narrow.largeTitle"),
                    )
                }
                if (listActions != null && listState != null) {
                    item(key = "list.header") { ListHeader(listState, listActions, cover, wide = false, showTitle = false, songState) }
                    libraryListItems(listState, listActions, cover, wide = false, songState, entryReorder)
                    extraItems()
                    return@LazyColumn
                }
                if (itemVm != null) {
                    item(key = "item.page") { ItemPageContent(itemVm, actions::navigate, cover, wide = false, showTitle = false) }
                    return@LazyColumn
                }
                if (manageVm != null) {
                    item(key = "manage.page") { ManageRoomContent(manageVm, actions::navigate, wide = false, showTitle = false) }
                    return@LazyColumn
                }
                when (top) {
                    is NavEntry.Pane -> when (top.pane) {
                        MobilePane.LIBRARY -> libraryList(state, actions, playlistReorder)
                        MobilePane.ROOMS -> if (roomsVm != null && roomsState != null) {
                            roomListItems(roomsState, roomsVm, "narrow.rooms") { r ->
                                Link(r.name, badge = r.listeners.toString(), tag = "narrow.room." + r.id) { actions.navigate(r.route) }
                            }
                        } else {
                            roomList(state, actions)
                        }
                        MobilePane.ACCOUNT -> accountList(state, actions, cover)
                        MobilePane.NOW -> Unit
                    }
                    is NavEntry.Screen -> if (top.route is Route.Rooms && roomsVm != null && roomsState != null) {
                        roomsScreenItems(roomsState, roomsVm, actions::navigate)
                    } else {
                        routeScreen(top.route, state, actions, cover, panelDrag)
                    }
                }
            }
            listVm?.let { SongSelectionBar(songState, it.songs) }
        }
    }
    listVm?.let { SongDialogs(songState, it.songs) }
}

private fun LazyListScope.libraryList(state: FrameState, actions: FrameActions, reorder: ReorderState?) {
    items(state.sidebar.library, key = { "lib:" + it.route.path }) { e ->
        val p = e.playlist
        if (p != null && actions.playlists != null) {
            LibraryPlaylistRow(p, state.sidebar, actions.playlists, narrow = true, navigate = actions::navigate)
        } else {
            Link(e.label, badge = e.count?.toString(), tag = "narrow.lib." + e.route.path) { actions.navigate(e.route) }
        }
    }
    if (actions.playlists == null) {
        items(state.sidebar.playlists, key = { "pl:" + it.id }) { p ->
            Link(p.name, tag = "narrow.playlist." + p.id) { actions.navigate(p.route) }
        }
        return
    }
    playlistItems(state.sidebar, actions.playlists, reorder, narrow = true, navigate = actions::navigate)
}

private fun LazyListScope.roomList(state: FrameState, actions: FrameActions) {
    state.sidebar.roomsStatus?.let { s -> item(key = "status") { Muted(s) } }
    items(state.sidebar.rooms, key = { "room:" + it.id }) { r ->
        Link(r.name, badge = r.listeners?.toString(), tag = "narrow.room." + r.id) { actions.navigate(r.route) }
    }
}

private fun LazyListScope.accountList(state: FrameState, actions: FrameActions, cover: CoverImage) {
    state.user?.let { u ->
        item(key = "user") {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                UserAvatar(u.pictureUrl, u.letter, u.colour, cover, 40.dp, "narrow.account.avatar")
                Spacer(Modifier.width(12.dp))
                Text(u.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    items(state.accountMenu, key = { "acct:" + it.name }) { a ->
        Link(a.label, tag = "narrow.account." + a.name) { actions.account(a) }
    }
}

private fun LazyListScope.routeScreen(route: Route, state: FrameState, actions: FrameActions, cover: CoverImage, drag: PanelDrag?) {
    // The screens themselves come with A5 (library), A6 (rooms), A7 (search) and A8 (account).
    val settings = actions.settings
    if (route is Route.Account && settings != null) {
        item(key = "settings") { io.siggi.togethertunes.ui.settings.SettingsContent(settings, cover, wide = false) }
        return
    }
    val encodes = actions.encodes
    if (route is Route.Encodes && encodes != null) {
        item(key = "encodes") { io.siggi.togethertunes.ui.encodes.EncodesContent(encodes, actions::navigate, wide = false) }
        return
    }
    val admin = actions.admin
    if (route is Route.Admin && admin != null) {
        item(key = "admin") { io.siggi.togethertunes.ui.admin.AdminContent(admin, cover, wide = false, onOpen = actions::navigate) }
        return
    }
    when (route) {
        is Route.Rooms -> roomList(state, actions)
        is Route.Room -> {
            val panel = state.panel
            if (!actions.isThisRoom(route.ref) || panel == null) {
                item(key = "join") {
                    Button(onClick = { actions.join(route.ref) }, modifier = Modifier.padding(16.dp).testTag("narrow.join")) { Text(T.JOIN) }
                }
            } else {
                // This Room, the room view (its video area is above the list): Leave, the request parts (quick
                // output buttons, Request Link, the viewer URL) right under the video, the queue, the people, Earlier.
                if (panel.canLeave) {
                    item(key = "leave") {
                        TextButton(onClick = actions::leave, modifier = Modifier.padding(horizontal = 8.dp).testTag("narrow.leave")) { Text(T.LEAVE) }
                    }
                }
                state.roomView?.let { rv ->
                    item(key = "request") { RequestParts(rv, actions, Modifier.padding(horizontal = 16.dp)) }
                }
                panelItems(panel, PanelTab.QUEUE, cover, actions, drag, prefix = "q.", nowButtons = state.roomView == null)
                item(key = "h:people") { SectionTitle(PanelTab.ROOM.label) }
                panelItems(panel, PanelTab.ROOM, cover, actions, prefix = "r.", header = false)
                earlierItems(panel, cover, actions, prefix = "e.")
                state.error?.let { e ->
                    item(key = "error") {
                        Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(16.dp).testTag("narrow.error"))
                    }
                }
            }
        }
        else -> Unit
    }
}

@Composable
private fun Link(label: String, badge: String? = null, tag: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = badge?.let { b -> { Text(b, style = MaterialTheme.typography.labelMedium) } },
        modifier = Modifier.clickable(onClick = onClick).testTag(tag),
    )
}

// ---- Mini player ----

/**
 * The mini player: cover, title and artist (a tap there opens Now Playing), play/pause with control or the
 * mute without, the heart, and the ⋯ menu as a bottom sheet (with the mute's choices).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MiniPlayer(player: PlayerBarState, actions: FrameActions, cover: CoverImage, modifier: Modifier = Modifier) {
    var sheet by remember { mutableStateOf(false) }
    Row(
        modifier.testTag("mini.player").fillMaxWidth().clickable(onClick = actions::openNowPlaying).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        cover(player.coverThumbUrl ?: player.coverUrl, 44.dp, player.coverKind)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium, modifier = Modifier.testTag("mini.title"))
            Text(player.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (player.controls == PlayerControls.CONTROLS) {
            // Siggi's play / pause is a circle: 2.56 times its neighbours (as on the web).
            IconButton(onClick = actions::playPause, modifier = Modifier.size(playSize(MINI_ICON) + 4.dp).testTag("mini.play")) {
                TTIcon(playIcon(player.playing), contentDescription = player.playLabel, size = playSize(MINI_ICON))
            }
        } else {
            IconButton(onClick = actions::toggleMute, modifier = Modifier.testTag("mini.mute")) {
                TTIcon(speakerIcon(player.muted), contentDescription = player.muteLabel, size = MINI_ICON,
                    tint = if (player.muted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
        }
        if (player.heart) {
            IconButton(onClick = actions::toggleLike, modifier = Modifier.testTag("mini.heart")) {
                TTIcon(
                    heartIcon(player.liked),
                    contentDescription = player.heartLabel,
                    size = MINI_ICON,
                    tint = LocalTTColours.current.heart(player.liked),
                )
            }
        }
        IconButton(onClick = { sheet = true }, modifier = Modifier.testTag("mini.menu")) {
            TTIcon(IconName.MORE, contentDescription = T.MORE, size = MINI_ICON)
        }
    }
    if (sheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { sheet = false }, sheetState = sheetState, modifier = Modifier.testTag("mini.sheet")) {
            PlayerSheet(player, actions) { sheet = false }
        }
    }
}

/** The ⋯ menu's items in the sheet: the player bar's, then Mute player and Mute only until end of song. */
@Composable
internal fun PlayerSheet(player: PlayerBarState, actions: FrameActions, close: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
        for (item in player.menu) {
            val checked = item.checked
            ListItem(
                headlineContent = { Text(item.label) },
                supportingContent = item.hint?.takeIf { !item.enabled }?.let { h -> { Text(h) } },
                leadingContent = checked?.let { c -> { Checkbox(checked = c, onCheckedChange = null, enabled = item.enabled) } },
                modifier = Modifier
                    .clickable(enabled = item.enabled) {
                        close()
                        actions.menu(item.kind, checked?.let { !it })
                    }
                    .alpha(if (item.enabled) 1f else 0.5f)
                    .testTag("sheet." + item.kind.name),
            )
        }
        HorizontalDivider()
        for (k in player.muteMenu) {
            ListItem(
                headlineContent = { Text(k.label) },
                modifier = Modifier
                    .clickable {
                        close()
                        actions.muteMenu(k)
                    }
                    .testTag("sheet.mute." + k.name),
            )
        }
    }
}

// ---- Bottom tabs ----

@Composable
private fun BottomTabs(tab: MobileTab, actions: FrameActions) {
    // Behind the navigation bar (gesture handle or buttons) and the keyboard, with the tabs above them.
    NavigationBar(Modifier.testTag("narrow.tabs"), windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)) {
        for (t in MobileTab.entries) {
            NavigationBarItem(
                selected = tab == t,
                onClick = { actions.selectTab(t) },
                icon = {
                    val icon = tabIcon(t)
                    if (icon != null) TTIcon(icon, contentDescription = null) else Icon(FrameIcons.AccountCircle, contentDescription = null)
                },
                label = { Text(t.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag("narrow.tab." + t.name),
            )
        }
    }
}

/** The mini player's icons (mute, heart, ⋯); play / pause is [playSize] of it. */
private val MINI_ICON = 20.dp

/** The mouse's back and forward buttons (4 / 5) anywhere in the frame: [onHistory] (true: forward). */
internal fun Modifier.historyMouseButtons(onHistory: (forward: Boolean) -> Boolean): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
        if (event.type != androidx.compose.ui.input.pointer.PointerEventType.Press) return@awaitEachGesture
        val forward = when {
            event.buttons.isBackPressed -> false
            event.buttons.isForwardPressed -> true
            else -> return@awaitEachGesture
        }
        if (onHistory(forward)) event.changes.forEach { it.consume() }
    }
}
