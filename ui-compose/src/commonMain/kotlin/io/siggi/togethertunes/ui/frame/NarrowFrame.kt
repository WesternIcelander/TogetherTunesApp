package io.siggi.togethertunes.ui.frame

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
import io.siggi.togethertunes.shared.viewmodel.LibraryLists
import io.siggi.togethertunes.ui.library.ItemPageContent
import io.siggi.togethertunes.shared.viewmodel.SongInteractionState
import io.siggi.togethertunes.ui.library.ListHeader
import io.siggi.togethertunes.ui.library.LibraryPlaylistRow
import io.siggi.togethertunes.ui.library.AddFromLinkDialogs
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
    progress: PlayerProgress,
    nav: NavState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    onNarrow: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    cover: CoverImage = noCover,
    lists: LibraryLists? = null,
    items: ItemPages? = null,
) {
    val currentVideo by rememberUpdatedState(video)
    val movableVideo = remember { movableContentOf { m: Modifier -> currentVideo(m) } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val narrow = isNarrow(maxWidth.value)
        val currentOnNarrow by rememberUpdatedState(onNarrow)
        LaunchedEffect(narrow) { currentOnNarrow(narrow) }
        if (narrow) {
            NarrowFrame(state, progress, nav, actions, movableVideo, Modifier.fillMaxSize(), cover, lists, items)
        } else {
            WideFrame(state, progress, nav.route, actions, movableVideo, Modifier.fillMaxSize(), cover, lists, items)
        }
    }
}

/**
 * The frame for [state] on the narrow layout: [nav]'s shown tab and the top of its back stack. [video] draws
 * the player's picture on the Now Playing screen; [cover] the covers.
 */
@Composable
fun NarrowFrame(
    state: FrameState,
    progress: PlayerProgress,
    nav: NavState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    cover: CoverImage = noCover,
    lists: LibraryLists? = null,
    items: ItemPages? = null,
) {
    val top = nav.top
    // A library list: its view model (kept while it shows) and its title once loaded (a playlist's name).
    val listVm = (top as? NavEntry.Screen)?.route?.let { lists?.list(it) }
    val listState = listVm?.let { it.state.collectAsState().value }
    // An item page: its view model and its title once loaded.
    val itemVm = if (listVm == null) (top as? NavEntry.Screen)?.route?.let { items?.page(it) } else null
    val itemTitle = itemVm?.let { vm -> vm.state.collectAsState().value.takeIf { it.load == ItemLoad.READY }?.title }
    val title = listState?.title ?: itemTitle ?: screenTitle(top, actions)
    // A fresh scroll position per screen; the bar's title follows the large title (item LARGE_TITLE).
    val list = remember(top) { LazyListState() }
    val searchBar = top is NavEntry.Screen && top.route is Route.Search
    val largeTitle = !(top is NavEntry.Pane && top.pane == MobilePane.NOW)
    val titleShown by remember(list, largeTitle) {
        derivedStateOf { showBarTitle(if (largeTitle) largeTitleBottom(list) else null, 0f) }
    }
    Surface(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(nav, title, titleShown, searchBar, actions)
            HorizontalDivider()
            RoomSubTabs(nav, state, actions)
            Box(Modifier.weight(1f).fillMaxWidth().testTag("narrow.screen")) {
                NarrowScreen(top, title, state, progress, list, actions, video, cover, listVm, listState, itemVm)
            }
            if (nav.tab != MobileTab.NOW) {
                HorizontalDivider()
                MiniPlayer(state.player, actions, cover)
            }
            BottomTabs(nav.tab, actions)
        }
    }
    PlaylistDialogs(state.sidebar.playlistDialog, actions.playlists)
    AddFromLinkDialogs(actions.addLink)
    LeaveDialog(state.leave, actions::leaveAnswer)
    PersonDialogs(state.panel?.personDialog, actions.panel)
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
private fun TopBar(nav: NavState, title: String, titleShown: Boolean, searchBar: Boolean, actions: FrameActions) {
    val alpha by animateFloatAsState(if (titleShown) 1f else 0f)
    Row(
        Modifier.testTag("narrow.topbar").fillMaxWidth().height(56.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val back = nav.back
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
                NarrowSearchField(nav, actions)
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
private fun NarrowSearchField(nav: NavState, actions: FrameActions) {
    val shown = ((nav.top as? NavEntry.Screen)?.route as? Route.Search)?.query.orEmpty()
    var text by remember(shown) { mutableStateOf(shown) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(200) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("narrow.search").onPreviewKeyEvent { e ->
            if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                actions.search(text)
                true
            } else {
                false
            }
        },
        singleLine = true,
        placeholder = { Text(T.SEARCH) },
        leadingIcon = { Icon(FrameIcons.Search, contentDescription = null) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { actions.search(text) }),
        shape = RoundedCornerShape(24.dp),
    )
}

/** The Room tab's sub-tabs Rooms | This Room (This Room only while a room is open here). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoomSubTabs(nav: NavState, state: FrameState, actions: FrameActions) {
    val sub = nav.roomSubTab ?: return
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
    progress: PlayerProgress,
    list: LazyListState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
    listVm: LibraryListViewModel?,
    listState: LibraryListState?,
    itemVm: ItemPageViewModel? = null,
) {
    if (top is NavEntry.Pane && top.pane == MobilePane.NOW) {
        NowPlayingScreen(state, progress, list, actions, video, cover)
        return
    }
    val songState = listVm?.songs?.state?.collectAsState()?.value ?: SongInteractionState()
    val listActions = listVm?.let { libraryListActions(it, actions::navigate) }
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
                    return@LazyColumn
                }
                if (itemVm != null) {
                    item(key = "item.page") { ItemPageContent(itemVm, actions::navigate, cover, wide = false, showTitle = false) }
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
                        MobilePane.ACCOUNT -> accountList(state, actions)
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

private fun LazyListScope.accountList(state: FrameState, actions: FrameActions) {
    state.user?.let { u ->
        item(key = "user") {
            Text(u.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        }
    }
    items(state.accountMenu, key = { "acct:" + it.name }) { a ->
        Link(a.label, tag = "narrow.account." + a.name) { actions.account(a) }
    }
}

private fun LazyListScope.routeScreen(route: Route, state: FrameState, actions: FrameActions, cover: CoverImage, drag: PanelDrag?) {
    // The screens themselves come with A5 (library), A6 (rooms), A7 (search) and A8 (account).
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

/**
 * Now Playing: the player's picture (or the cover for audio), the song, then Up Next | Recents. A6 turns it
 * into the full-screen player (`ui.md`, the Now Playing tab); until then the queue is reached here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NowPlayingScreen(
    state: FrameState,
    progress: PlayerProgress,
    list: LazyListState,
    actions: FrameActions,
    video: @Composable (Modifier) -> Unit,
    cover: CoverImage,
) {
    val panel = state.panel
    val player = state.player
    Column(Modifier.fillMaxSize().testTag("narrow.now")) {
        // The picture stays at the top (outside the list, so the same player surface moves here from the wide
        // layout's right panel); the cover for audio.
        if (panel?.video == true) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).testTag("narrow.video").semantics { contentDescription = T.VIDEO }) {
                video(Modifier.fillMaxSize())
            }
        }
        NowPlayingList(state, panel, player, progress, list, actions, cover, Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NowPlayingList(
    state: FrameState,
    panel: PanelState?,
    player: PlayerBarState,
    progress: PlayerProgress,
    list: LazyListState,
    actions: FrameActions,
    cover: CoverImage,
    modifier: Modifier,
) {
    val drag = rememberPanelDrag(panel, actions.panel, list)
    LazyColumn(modifier.fillMaxWidth().panelDragContainer(drag), state = list) {
        if (panel?.video != true) {
            item(key = "cover") {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    cover(player.coverUrl, minOf(maxWidth, 320.dp))
                }
            }
        }
        item(key = "song") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(player.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("narrow.np.title"))
                Text(player.artist, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (player.hasRoom) {
                    Text("${progress.position} / ${progress.duration}", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        if (panel != null) {
            val tab = if (panel.tab == PanelTab.ROOM) PanelTab.QUEUE else panel.tab
            item(key = "tabs") {
                PrimaryTabRow(selectedTabIndex = NOW_TABS.indexOf(tab)) {
                    for (t in NOW_TABS) {
                        Tab(
                            selected = tab == t,
                            onClick = { actions.selectPanelTab(t) },
                            text = { Text(t.narrowLabel) },
                            modifier = Modifier.testTag("narrow.np.tab." + t.name),
                        )
                    }
                }
            }
            panelItems(panel, tab, cover, actions, drag)
        }
        state.error?.let { e ->
            item(key = "error") {
                Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(16.dp).testTag("narrow.error"))
            }
        }
    }
}

/** Now Playing's tabs (the people are on This Room, as on the web). */
private val NOW_TABS = listOf(PanelTab.QUEUE, PanelTab.RECENTS)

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
        cover(player.coverUrl, 44.dp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium, modifier = Modifier.testTag("mini.title"))
            Text(player.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (player.controls == PlayerControls.CONTROLS) {
            IconButton(onClick = actions::playPause, modifier = Modifier.testTag("mini.play")) {
                Icon(if (player.playing) FrameIcons.Pause else FrameIcons.PlayArrow, contentDescription = player.playLabel)
            }
        } else {
            IconButton(onClick = actions::toggleMute, modifier = Modifier.testTag("mini.mute")) {
                Icon(if (player.muted) FrameIcons.VolumeOff else FrameIcons.VolumeUp, contentDescription = player.muteLabel,
                    tint = if (player.muted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            }
        }
        if (player.heart) {
            IconButton(onClick = actions::toggleLike, modifier = Modifier.testTag("mini.heart")) {
                Icon(
                    if (player.liked) FrameIcons.Favorite else FrameIcons.FavoriteBorder,
                    contentDescription = player.heartLabel,
                    tint = if (player.liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = { sheet = true }, modifier = Modifier.testTag("mini.menu")) {
            Icon(FrameIcons.MoreHoriz, contentDescription = T.MORE)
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
private fun PlayerSheet(player: PlayerBarState, actions: FrameActions, close: () -> Unit) {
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
    NavigationBar(Modifier.testTag("narrow.tabs")) {
        for (t in MobileTab.entries) {
            NavigationBarItem(
                selected = tab == t,
                onClick = { actions.selectTab(t) },
                icon = { Icon(tabIcon(t), contentDescription = null) },
                label = { Text(t.label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag("narrow.tab." + t.name),
            )
        }
    }
}

private fun tabIcon(tab: MobileTab): ImageVector = when (tab) {
    MobileTab.LIBRARY -> FrameIcons.LibraryMusic
    MobileTab.NOW -> FrameIcons.PlayCircle
    MobileTab.ROOM -> FrameIcons.Group
    MobileTab.SEARCH -> FrameIcons.Search
    MobileTab.ACCOUNT -> FrameIcons.AccountCircle
}
