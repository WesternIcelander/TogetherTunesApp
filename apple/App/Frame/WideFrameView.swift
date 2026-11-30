import Shared
import SwiftUI

// The wide layout (ui.md "Layout (desktop)"; macOS, iPad in landscape and large iPad windows): a split view with the
// sidebar (Library | Rooms), the middle (its own scroll) and the right panel of the room open here (Queue | Recents |
// Room, an inspector-style column against the window's right edge) with the video pane fixed at its bottom; the
// toolbar with the search field and the account menu; the player bar at the bottom. `NavigationSplitView` and
// `.inspector` where available, `NavigationView` with a column beside the middle on iOS 15 (and the column on
// iOS 16 / macOS 13, which have no inspector). What it shows is the shared `FrameViewModel`'s.

/// The sidebar's width and the right panel's (the web's 256 and 320).
private let sidebarWidth: CGFloat = 256
private let panelWidth: CGFloat = 320

struct WideFrameView: View {
    @ObservedObject var model: FrameModel
    @State private var searchText = ""

    var body: some View {
        VStack(spacing: 0) {
            split
            Divider()
            PlayerBarView(model: model)
        }
        .playlistDialogs(model)
        .addLinkDialogs(model)
        .onChange(of: searchRouteQuery) { q in
            // The field shows the search shown (and empties when another screen is chosen).
            searchText = q
        }
    }

    /// The query of the search screen shown ("" elsewhere).
    private var searchRouteQuery: String { (model.route as? Route.Search)?.query ?? "" }

    @ViewBuilder
    private var split: some View {
        if #available(iOS 16, macOS 13, *) {
            NavigationSplitView {
                sidebar
                    .navigationSplitViewColumnWidth(min: 200, ideal: sidebarWidth, max: 340)
            } detail: {
                detail
            }
        } else {
            NavigationView {
                sidebar
                detail
            }
            .navigationViewStyle(.columns)
        }
    }

    private var sidebar: some View {
        SidebarView(model: model)
            .toolbar {
                ToolbarItem(placement: .navigation) {
                    // The logo: All My Songs.
                    Button { model.viewModel.navigate(route: Route.Songs.shared) } label: {
                        Label(FT.APP_NAME, systemImage: "music.note")
                    }
                    .help(FT.APP_NAME)
                    .accessibilityIdentifier("frame.logo")
                }
            }
    }

    @ViewBuilder
    private var detail: some View {
        let middle = MiddleView(model: model)
            .navigationTitle(model.title(model.route))
            .searchable(text: $searchText, placement: .toolbar, prompt: FT.SEARCH)
            .onSubmit(of: .search) { model.viewModel.search(q: searchText) }
            .toolbar {
                ToolbarItem(placement: .primaryAction) { AccountMenuView(model: model) }
            }
        if #available(iOS 17, macOS 14, *) {
            middle
                .inspector(isPresented: Binding(get: { model.state.panel != nil }, set: { _ in })) {
                    panel
                        .inspectorColumnWidth(min: 280, ideal: panelWidth, max: 420)
                }
        } else {
            HStack(spacing: 0) {
                middle.frame(maxWidth: .infinity, maxHeight: .infinity)
                if model.state.panel != nil {
                    Divider()
                    panel.frame(width: panelWidth)
                }
            }
        }
    }

    @ViewBuilder
    private var panel: some View {
        if let p = model.state.panel {
            RightPanelView(panel: p, error: model.state.error, model: model)
        } else {
            Color.clear
        }
    }
}

// ---- Toolbar ----

/// The account button with its menu (Settings, Rooms, Encodes, Invites, Administration, Debug, Log out).
private struct AccountMenuView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        Menu {
            ForEach(model.state.accountMenu, id: \.self) { action in
                Button(action.label) { model.viewModel.account(action: action) }
                    .accessibilityIdentifier("account." + action.name)
            }
        } label: {
            Label(model.state.user?.name ?? FT.ACCOUNT, systemImage: "person.crop.circle")
                .labelStyle(.titleAndIcon)
        }
        .help(model.state.user?.name ?? FT.ACCOUNT)
        .accessibilityIdentifier("frame.account")
    }
}

// ---- Sidebar ----

/// The left sidebar: the Library | Rooms tabs over a sidebar list (the library lists with the Uncategorized count
/// and the playlists with their dots, menus and order (`PlaylistSections`), or the rooms with their listener counts).
private struct SidebarView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        let sidebar = model.state.sidebar
        VStack(spacing: 0) {
            Picker("", selection: Binding(get: { sidebar.tab }, set: { model.viewModel.selectSidebarTab(tab: $0) })) {
                ForEach(SidebarTab.allCases, id: \.self) { t in
                    Text(t.label).tag(t)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .accessibilityIdentifier("sidebar.tabs")
            List(selection: selection(sidebar)) {
                switch sidebar.tab {
                case .library:
                    ForEach(sidebar.library, id: \.route.path) { e in
                        if let p = e.playlist {
                            // Liked Songs: a playlist row (its dot and menu), never dragged.
                            PlaylistRowView(playlist: p, model: model, narrow: false)
                        } else {
                            row(e.label, tag: e.route.path, badge: e.count?.intValue)
                        }
                    }
                    PlaylistSections(model: model, narrow: false)
                case .rooms:
                    if let status = sidebar.roomsStatus {
                        Text(status).font(.caption).foregroundColor(.secondary)
                    }
                    ForEach(sidebar.rooms, id: \.id) { r in
                        row(r.name, tag: Self.roomTag(r), badge: r.listeners?.intValue)
                    }
                }
            }
            .listStyle(.sidebar)
            .accessibilityIdentifier("frame.sidebar")
        }
    }

    private func row(_ label: String, tag: String, badge: Int?) -> some View {
        Text(label)
            .lineLimit(1)
            .badge(badge ?? 0)
            .tag(tag)
            .accessibilityIdentifier("sidebar." + tag)
    }

    private static func roomTag(_ r: SidebarRoom) -> String { "room:" + r.id }

    /// The list's selection is the entry the shared state marks; choosing one navigates there.
    private func selection(_ sidebar: SidebarState) -> Binding<String?> {
        Binding(
            get: {
                switch sidebar.tab {
                case .library:
                    return sidebar.library.first(where: { $0.selected })?.route.path
                        ?? sidebar.playlists.first(where: { $0.selected })?.route.path
                case .rooms:
                    return sidebar.rooms.first(where: { $0.current }).map(Self.roomTag)
                }
            },
            set: { tag in
                guard let tag else { return }
                let routes: [(String, Route)] = sidebar.library.map { ($0.route.path, $0.route) }
                    + sidebar.playlists.map { ($0.route.path, $0.route) }
                    + sidebar.rooms.map { (Self.roomTag($0), $0.route) }
                if let route = routes.first(where: { $0.0 == tag })?.1 { model.viewModel.navigate(route: route) }
            }
        )
    }
}

// ---- Middle ----

/// The middle: the screen shown. The library lists are `LibraryListScreen`, an item `ItemPageScreen`; the other
/// screens come with A6 (rooms), A7 (search) and A8 (account): for now their title, the room list, and Join on a
/// room's view that isn't open here.
private struct MiddleView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        let route = model.route
        if let lists = model.viewModel.library, isLibraryList(route: route) {
            LibraryListScreen(frame: model, lists: lists, route: route, wide: true)
                .id(route.path)
        } else if let items = model.viewModel.items, route is Route.Item {
            ItemPageScreen(frame: model, pages: items, route: route, wide: true)
                .id(route.path)
        } else {
            screen(route)
        }
    }

    /// The screens that aren't built yet: their titles, the room list and Join.
    private func screen(_ route: Route) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                #if os(macOS)
                // iOS shows it as the navigation bar's large title; the Mac window's title is smaller.
                Text(model.title(route))
                    .font(.largeTitle.weight(.bold))
                    .accessibilityIdentifier("middle.title")
                #endif
                if let room = route as? Route.Room, !model.viewModel.isThisRoom(ref: room.ref) {
                    Button(FT.JOIN) { model.viewModel.join(ref: room.ref) }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("middle.join")
                } else if route is Route.Rooms {
                    ForEach(model.state.sidebar.rooms, id: \.id) { r in
                        Button(r.name) { model.viewModel.navigate(route: r.route) }
                            .buttonStyle(.borderless)
                    }
                }
                if model.state.panel == nil, let error = model.state.error {
                    Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("middle.error")
                }
            }
            .padding(24)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityIdentifier("frame.middle")
    }
}

// ---- Right panel ----

/// The right panel of the room open here: the tabs, the room's name (its view) and Leave, the rows, the error line
/// and the video pane fixed at the bottom (16:9, only while a video plays here).
struct RightPanelView: View {
    let panel: PanelState
    let error: String?
    @ObservedObject var model: FrameModel

    var body: some View {
        VStack(spacing: 0) {
            Picker("", selection: Binding(get: { panel.tab }, set: { model.viewModel.selectPanelTab(tab: $0) })) {
                ForEach(panel.tabs, id: \.self) { t in
                    Text(t.label).tag(t)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .padding(.horizontal, 12)
            .padding(.top, 8)
            .accessibilityIdentifier("panel.tabs")
            HStack {
                Button { model.viewModel.navigate(route: panel.roomRoute) } label: {
                    Text(panel.title).font(.headline).lineLimit(1)
                }
                .buttonStyle(.borderless)
                .accessibilityIdentifier("panel.room")
                Spacer(minLength: 8)
                if panel.canLeave {
                    Button(FT.LEAVE) { model.viewModel.leave() }
                        .accessibilityIdentifier("panel.leave")
                }
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 6)
            List {
                PanelRowsView(panel: panel, tab: panel.tab, model: model)
            }
            .listStyle(.plain)
            .accessibilityIdentifier("frame.panel")
            if let error {
                Text(error)
                    .font(.caption)
                    .foregroundColor(.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
                    .accessibilityIdentifier("panel.error")
            }
            // The video pane: fixed at the bottom, outside the rows' scroll; collapsed for audio and Audio Only.
            if panel.video {
                PlayerVideoView(players: model.players)
                    .aspectRatio(16 / 9, contentMode: .fit)
                    .accessibilityLabel(FT.VIDEO)
                    .accessibilityIdentifier("panel.video")
            }
        }
    }
}

/// The rows of the panel's `tab` (the wide right panel; the narrow layout's Now Playing and This Room use them too).
struct PanelRowsView: View {
    let panel: PanelState
    let tab: PanelTab
    @ObservedObject var model: FrameModel

    var body: some View {
        if let status = panel.status {
            muted(status)
        }
        switch tab {
        case .queue:
            if let now = panel.nowPlaying {
                Section(FT.NOW_PLAYING) { entry(now) }
            }
            if !panel.requests.isEmpty {
                Section(FT.REQUESTS) { ForEach(panel.requests, id: \.key) { entry($0) } }
            }
            if !panel.fromPlaylist.isEmpty {
                Section(FT.FROM_PLAYLIST) { ForEach(panel.fromPlaylist, id: \.key) { entry($0) } }
            }
            if panel.status == nil && panel.requests.isEmpty && panel.fromPlaylist.isEmpty {
                muted(FT.NOTHING_QUEUED)
            }
        case .recents:
            if let now = panel.nowPlaying {
                Section(FT.NOW_PLAYING) { entry(now) }
            }
            if !panel.earlier.isEmpty {
                Section(FT.EARLIER) { ForEach(panel.earlier, id: \.key) { entry($0) } }
            }
        case .room:
            if !panel.presence.isEmpty { muted(panel.presence) }
            ForEach(panel.people, id: \.key) { p in
                VStack(alignment: .leading, spacing: 2) {
                    Text(p.name)
                    Text(p.modeText).font(.caption).foregroundColor(.secondary)
                }
            }
        }
    }

    private func muted(_ text: String) -> some View {
        Text(text).font(.caption).foregroundColor(.secondary)
    }

    private func entry(_ row: PanelRow) -> some View {
        Button { model.viewModel.navigate(route: Route.Item(id: row.itemId)) } label: {
            HStack(spacing: 10) {
                CoverView(url: row.coverUrl, size: 36, headers: model.imageHeaders)
                VStack(alignment: .leading, spacing: 1) {
                    Text(row.title).lineLimit(1).foregroundColor(row.skipped ? .secondary : .primary)
                    if !row.artist.isEmpty {
                        Text(row.artist).font(.caption).foregroundColor(.secondary).lineLimit(1)
                    }
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
