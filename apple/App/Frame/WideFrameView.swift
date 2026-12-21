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
    /// The right panel's top inset (`PanelTop`): the largest the middle's navigation bar has made it.
    @State private var panelTop: CGFloat = 0

    var body: some View {
        Group {
            if let now = model.state.nowView {
                // The Now Playing View fills the window (no toolbar, sidebar or panel); the picture moves into it.
                NowPlayingWideView(model: model, now: now)
            } else {
                VStack(spacing: 0) {
                    split
                    Divider()
                    PlayerBarView(model: model)
                }
                // The uploads' box at the bottom right, above the player bar.
                .uploads(model, boxBottom: 96)
            }
        }
        .playlistDialogs(model)
        #if !APP_STORE
        .addLinkDialogs(model)
        #endif
        .leaveDialog(model)
        .personDialogs(model)
    }

    /// The query of the search screen shown ("" elsewhere): the field shows it (and empties on another screen).
    private var searchRouteQuery: String { (model.route as? Route.Search)?.query ?? "" }

    @ViewBuilder
    private var split: some View {
        if #available(iOS 16, macOS 13, *) {
            NavigationSplitView(columnVisibility: sidebarVisibility) {
                sidebar
                    .navigationSplitViewColumnWidth(min: 200, ideal: sidebarWidth, max: 340)
                    .modifier(HiddenSidebarToggleRemover(hidden: model.sidebarHidden))
            } detail: {
                detail
                    .modifier(SidebarToggleModifier(model: model))
            }
        } else {
            NavigationView {
                sidebar
                detail
            }
            .navigationViewStyle(.columns)
        }
    }

    /// The split view's columns from the frame's `sidebarHidden` (the user's choice; the system's own toggle and
    /// gestures write it back).
    @available(iOS 16, macOS 13, *)
    private var sidebarVisibility: Binding<NavigationSplitViewVisibility> {
        Binding(
            get: { model.sidebarHidden ? .detailOnly : .all },
            set: { v in
                let hidden = v == .detailOnly
                if model.sidebarHidden != hidden { model.sidebarHidden = hidden }
            }
        )
    }

    private var sidebar: some View {
        SidebarView(model: model)
            .toolbar {
                ToolbarItem(placement: .navigation) {
                    // The logo: All My Songs.
                    Button { model.viewModel.navigate(route: Route.Songs.shared) } label: {
                        Label { Text(FT.APP_NAME) } icon: { TTLogo(size: 22) }
                    }
                    .help(FT.APP_NAME)
                    .accessibilityIdentifier("frame.logo")
                }
            }
    }

    @ViewBuilder
    private var detail: some View {
        let middle = MiddleView(model: model)
            // The offline banner under the toolbar (PLAN.md A10).
            .connectionBanner(model)
            .navigationTitle(model.title(model.route))
            .searchField(frame: model, shown: searchRouteQuery, wide: true)
            .toolbar {
                // Back and Forward at the toolbar's leading edge, before the search field, like a browser's.
                ToolbarItemGroup(placement: .navigation) { HistoryButtonsView(model: model) }
                ToolbarItem(placement: .primaryAction) { AccountMenuView(model: model) }
            }
        // The room view of the room open here hides the right panel (its video moves into the view).
        let showPanel = model.state.panel != nil && !model.roomViewShown(model.route)
        if #available(iOS 17, macOS 14, *) {
            middle
                .inspector(isPresented: Binding(get: { showPanel }, set: { _ in })) {
                    panel
                        .modifier(PanelTop(top: $panelTop))
                        .inspectorColumnWidth(min: 280, ideal: panelWidth, max: 420)
                }
        } else {
            HStack(spacing: 0) {
                middle.frame(maxWidth: .infinity, maxHeight: .infinity)
                if showPanel {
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

/// The right panel's top on the iPad (iOS 17+). The inspector sits in the detail column under the middle's
/// navigation bar, which is taller with the middle's large title (at the top of its scroll) than with the inline
/// title (scrolled), so the panel moved down and up with it (Siggi, 2026-12-05, iPadOS 26.1). The panel takes the
/// largest top inset the bar has given it and keeps it: it stays at the large title's height when the title collapses
/// (the bar's strip above it stays empty), so it never moves while the middle scrolls. Not the smaller (inline) inset:
/// the large title's bar spans the panel's column and takes the taps under it (the panel's tabs stopped working).
/// Not the inspector on the split view (a full-height column): that changed the layout in portrait (the sidebar
/// collapsed and the toolbar moved into the middle). The Mac has no large titles and keeps the system's inset.
@available(iOS 17, macOS 14, *)
private struct PanelTop: ViewModifier {
    @Binding var top: CGFloat

    func body(content: Content) -> some View {
        #if os(iOS)
        // The reader keeps to the safe area: its inset is what the bar gives now; the panel adds the difference.
        GeometryReader { p in
            let inset = p.safeAreaInsets.top
            content
                .padding(.top, max(0, top - inset))
                .frame(width: p.size.width, height: p.size.height, alignment: .top)
                .onAppear { if inset > top { top = inset } }
                .onChange(of: inset) { _, now in if now > top { top = now } }
        }
        #else
        content
        #endif
    }
}

// ---- Toolbar ----

/// The sidebar button (iPad, iOS 17+): the system's sidebar toggle wasn't always reachable once the sidebar was
/// hidden (Siggi, iPadOS 26.1), so while it's hidden the frame shows its own at the middle's top leading edge in
/// place of the system's (`SidebarToggleModifier` on the middle, `HiddenSidebarToggleRemover` on the sidebar). While
/// the sidebar shows, the system's toggle in the sidebar's bar hides it.
/// Gate A7: any `.toolbar(removing:)` on the sidebar column while it shows (even `nil`), and an item added to its bar,
/// made taps in the middle (list header buttons, item pages, Manage Room) do nothing on the iPad (iOS 27.2
/// simulator); so the sidebar column is left as the system makes it while it shows. iOS 16 keeps the system's
/// toggle. ⌃⌘S is the scene's `SidebarToggleCommands` (iPad). The Mac keeps the system's toolbar button and View >
/// Show Sidebar (`SidebarCommands`), which write the same state through the split view's binding. iOS 15's
/// `NavigationView` keeps its own button.
@available(iOS 16, macOS 13, *)
private struct SidebarToggleModifier: ViewModifier {
    @ObservedObject var model: FrameModel

    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 17, *) {
            content
                .toolbar(removing: .sidebarToggle)
                .toolbar {
                    if model.sidebarHidden {
                        ToolbarItem(placement: .topBarLeading) {
                            SidebarButton(model: model)
                        }
                    }
                }
        } else {
            // iOS 16: the system's toggle.
            content
        }
        #else
        content
        #endif
    }
}

/// While the sidebar is hidden (iPad, iOS 17+), the system's toggle that the split view puts at the middle's top
/// leading edge is removed, so the frame's Show Sidebar is the only one. Applied only while hidden: while the sidebar
/// shows, the modifier must not be there at all (see `SidebarToggleModifier`).
@available(iOS 16, macOS 13, *)
private struct HiddenSidebarToggleRemover: ViewModifier {
    let hidden: Bool

    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 17, *), hidden {
            content.toolbar(removing: .sidebarToggle)
        } else {
            content
        }
        #else
        content
        #endif
    }
}

/// The toolbar button that shows or hides the wide layout's sidebar ("Show Sidebar" / "Hide Sidebar").
private struct SidebarButton: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        let label = model.sidebarHidden ? "Show Sidebar" : "Hide Sidebar"
        Button {
            withMotion { model.sidebarHidden.toggle() }
        } label: {
            Label(label, systemImage: "sidebar.left")
        }
        .help(label)
        .accessibilityLabel(label)
        .accessibilityIdentifier("frame.sidebarToggle")
    }
}

/// The account button with its menu (Settings, Rooms, Encodes, Invites, Administration, Debug, Log out): the user's
/// profile picture or letter avatar and name. The toolbar's menus take only an image, so the avatar is drawn into one.
private struct AccountMenuView: View {
    @ObservedObject var model: FrameModel
    @Environment(\.colorScheme) private var scheme
    @State private var picture: PlatformImage?

    var body: some View {
        let user = model.state.user
        Menu {
            ForEach(model.state.accountMenu, id: \.self) { action in
                Button(action.label) { model.viewModel.account(action: action) }
                    .accessibilityIdentifier("account." + action.name)
            }
        } label: {
            if let user {
                Label {
                    Text(user.name)
                } icon: {
                    avatar(user)
                }
                .labelStyle(.titleAndIcon)
            } else {
                Label(FT.ACCOUNT, systemImage: "person.crop.circle")
                    .labelStyle(.titleAndIcon)
            }
        }
        .help(user?.name ?? FT.ACCOUNT)
        .accessibilityIdentifier("frame.account")
        .task(id: AccountPictureKey(url: user?.pictureUrl, ready: model.imageHeaders != nil)) {
            picture = await loadAvatar(user?.pictureUrl, headers: model.imageHeaders)
        }
    }

    private func avatar(_ user: FrameUser) -> Image {
        let dark = scheme == .dark
        let image = avatarImage(
            picture: user.pictureUrl == nil ? nil : picture,
            letter: user.letter,
            fill: avatarFill(url: user.pictureUrl, colour: Int(user.colour), deleted: false, dark: dark),
            letterColour: avatarLetterColour(dark: dark),
            size: 24
        )
        #if os(iOS)
        return Image(uiImage: image).renderingMode(.original)
        #else
        return Image(nsImage: image).renderingMode(.original)
        #endif
    }

    private struct AccountPictureKey: Equatable {
        let url: String?
        let ready: Bool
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
                            // A library view: files and links dropped on it go in with its type.
                            row(e.label, tag: e.route.path, badge: e.count?.intValue)
                                .frameDrop(model, libraryTargetOf(route: e.route).map { DropTarget.SidebarLibrary(target: $0) })
                        }
                    }
                    PlaylistSections(model: model, narrow: false)
                case .rooms:
                    RoomListRows(model: model, prefix: "sidebar.rooms") { r in
                        row(r.name, tag: Self.roomTag(r.id), badge: Int(r.listeners), bold: r.current)
                    }
                }
            }
            .listStyle(.sidebar)
            .accessibilityIdentifier("frame.sidebar")
        }
    }

    private func row(_ label: String, tag: String, badge: Int?, bold: Bool = false) -> some View {
        Text(label)
            .fontWeight(bold ? .semibold : .regular)
            .lineLimit(1)
            .badge(badge ?? 0)
            .tag(tag)
            .accessibilityIdentifier("sidebar." + tag)
    }

    private static func roomTag(_ id: String) -> String { "room:" + id }

    /// The list's selection is the entry the shared state marks; choosing one navigates there.
    private func selection(_ sidebar: SidebarState) -> Binding<String?> {
        Binding(
            get: {
                switch sidebar.tab {
                case .library:
                    return sidebar.library.first(where: { $0.selected })?.route.path
                        ?? sidebar.playlists.first(where: { $0.selected })?.route.path
                case .rooms:
                    return model.rooms.rows.first(where: { $0.current }).map { Self.roomTag($0.id) }
                }
            },
            set: { tag in
                guard let tag else { return }
                let routes: [(String, Route)] = sidebar.library.map { ($0.route.path, $0.route) }
                    + sidebar.playlists.map { ($0.route.path, $0.route) }
                    + model.rooms.rows.map { (Self.roomTag($0.id), $0.route) }
                if let route = routes.first(where: { $0.0 == tag })?.1 { model.viewModel.navigate(route: route) }
            }
        )
    }
}

// ---- Middle ----

/// The middle: the screen shown. The library lists are `LibraryListScreen`, an item `ItemPageScreen`, Manage Room
/// `ManageRoomScreen`; the other screens: the Rooms screen (`RoomsScreen`), the room view of the room open here (`RoomViewScreen`); search (A7)
/// and account (A8) come later: for now their title, and Join on a room's view that isn't open here.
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
        } else if let manage = model.viewModel.manage, route is Route.RoomManage {
            ManageRoomScreen(frame: model, rooms: manage, route: route, wide: true)
                .id(route.path)
        } else if let settings = model.settings, route is Route.Account {
            SettingsScreen(frame: model, settings: settings, wide: true)
        } else if let encodes = model.encodes, route is Route.Encodes {
            EncodesScreen(frame: model, encodes: encodes, wide: true)
        } else if let admin = model.admin, route is Route.Admin {
            AdminScreen(frame: model, admin: admin, wide: true)
        } else if route is Route.Rooms {
            RoomsScreen(model: model)
        } else if model.roomViewShown(route), let rv = model.state.roomView, let panel = model.state.panel {
            RoomViewScreen(model: model, rv: rv, panel: panel)
        } else {
            screen(route)
        }
    }

    /// The screens that aren't built yet: their titles and Join.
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
            // A double-click (double tap) on a tab heading opens the room view (ui.md); the tab still switches.
            .simultaneousGesture(TapGesture(count: 2).onEnded { model.viewModel.openRoomView() })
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
                PanelRowsView(panel: panel, tab: panel.tab, model: model, drags: true)
            }
            .listStyle(.plain)
            .accessibilityIdentifier("frame.panel")
            #if os(macOS)
            // Escape ends the multi-select of the queue's or Recents' rows.
            .onExitCommand { model.viewModel.panel.clearSelection() }
            #endif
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
