#if os(iOS)
import Shared
import SwiftUI

// The narrow layout (ui.md "Mobile (narrow windows)"; iPhone and narrow iPad windows): a `TabView` with Library,
// Now Playing, Room, Search and Account, each tab a navigation stack on the shared Navigator's back stack for that
// tab (`NavigationStack` from iOS 16, a `NavigationView` showing the stack's top before that); large titles that
// collapse into the bar as the screen scrolls (the native equivalent of the web's title fade); the mini player above
// the tab bar (the tab bar's bottom accessory from iOS 26.1, an inset above the tab bar before that; hidden on Now
// Playing) with the ⋯ menu as a sheet. What it shows is the shared `FrameViewModel`'s; the room and its players
// belong to the app, so switching layouts never interrupts playback.

struct NarrowFrameView: View {
    @ObservedObject var model: FrameModel
    @State private var menuShown = false

    var body: some View {
        tabs
            .playlistDialogs(model)
            .addLinkDialogs(model)
            .leaveDialog(model)
            .personDialogs(model)
            .sheet(isPresented: $menuShown) {
                PlayerMenuSheet(model: model) { menuShown = false }
            }
    }

    @ViewBuilder
    private var tabs: some View {
        let view = TabView(selection: Binding(get: { model.nav.tab }, set: { model.viewModel.selectTab(tab: $0) })) {
            ForEach(MobileTab.allCases, id: \.self) { t in
                TabStackView(tab: t, model: model, insetMiniPlayer: !Self.bottomAccessory, menuShown: $menuShown)
                    .tabItem { Label(t.label, systemImage: Self.icon(t)) }
                    .tag(t)
                    .accessibilityIdentifier("narrow.tab." + t.name)
            }
        }
        .accessibilityIdentifier("narrow.tabs")
        if #available(iOS 26.1, *) {
            view.tabViewBottomAccessory(isEnabled: model.nav.tab != .now) {
                MiniPlayerView(model: model, menuShown: $menuShown, accessory: true)
            }
        } else {
            view
        }
    }

    /// The mini player is the tab bar's bottom accessory (iOS 26.1, which can hide it on Now Playing).
    static var bottomAccessory: Bool {
        if #available(iOS 26.1, *) { return true }
        return false
    }

    static func icon(_ tab: MobileTab) -> String {
        switch tab {
        case .library: return "music.note.list"
        case .now: return "play.circle"
        case .room: return "person.2"
        case .search: return "magnifyingglass"
        case .account: return "person.crop.circle"
        }
    }
}

// ---- One tab ----

/// One bottom tab: its back stack (the shared Navigator's) as a navigation stack. A pop by the system (the back
/// button, the edge swipe, the back button's long-press menu) goes back in the shared stack; pushes come from the
/// shared state (the rows navigate there).
private struct TabStackView: View {
    let tab: MobileTab
    @ObservedObject var model: FrameModel
    let insetMiniPlayer: Bool
    @Binding var menuShown: Bool

    var body: some View {
        stack
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if insetMiniPlayer && tab != .now {
                    VStack(spacing: 0) {
                        Divider()
                        MiniPlayerView(model: model, menuShown: $menuShown, accessory: false)
                    }
                    .background(.bar)
                }
            }
    }

    @ViewBuilder
    private var stack: some View {
        let entries = model.nav.stack(tab: tab)
        if #available(iOS 16, *) {
            NavigationStack(path: path(entries)) {
                NarrowScreenView(entry: entries[0], tab: tab, model: model)
                    .navigationDestination(for: NavEntry.self) { entry in
                        NarrowScreenView(entry: entry, tab: tab, model: model)
                    }
            }
        } else {
            // iOS 15: the top of the stack, with the web's back button (`mobileBack`: to the tab's first screen,
            // or one screen back).
            NavigationView {
                NarrowScreenView(entry: entries.last ?? entries[0], tab: tab, model: model)
                    .toolbar {
                        ToolbarItem(placement: .navigationBarLeading) {
                            if let back = model.nav.tab == tab ? model.nav.back : nil {
                                Button { _ = model.viewModel.up() } label: {
                                    Label(back.label, systemImage: "chevron.backward").labelStyle(.titleAndIcon)
                                }
                                .accessibilityIdentifier("narrow.back")
                            }
                        }
                    }
            }
            .navigationViewStyle(.stack)
        }
    }

    /// The navigation path: the tab's stack above its first screen. Popped by the system: back in the shared stack
    /// as many screens as went.
    private func path(_ entries: [NavEntry]) -> Binding<[NavEntry]> {
        Binding(
            get: { Array(entries.dropFirst()) },
            set: { newPath in
                let vm = model.viewModel
                guard model.nav.tab == tab else { return }
                var above = model.nav.stack(tab: tab).count - 1
                while above > newPath.count, vm.back(narrow: true) { above -= 1 }
            }
        )
    }
}

// ---- The screens ----

/// One screen of a tab: a pane (Library, Now Playing, the room list, Account) or a route.
private struct NarrowScreenView: View {
    let entry: NavEntry
    let tab: MobileTab
    @ObservedObject var model: FrameModel
    @State private var searchText = ""

    var body: some View {
        switch onEnum(of: entry) {
        case .pane(let p) where p.pane == .now:
            NowPlayingView(model: model)
                .navigationTitle(p.pane.title)
                .navigationBarTitleDisplayMode(.inline)
        case .pane(let p):
            list { paneRows(p.pane) }
                .navigationTitle(p.pane.title)
                .navigationBarTitleDisplayMode(.large)
        case .screen(let s):
            if let lists = model.viewModel.library, isLibraryList(route: s.route) {
                LibraryListScreen(frame: model, lists: lists, route: s.route, wide: false)
            } else if let items = model.viewModel.items, s.route is Route.Item {
                ItemPageScreen(frame: model, pages: items, route: s.route, wide: false)
            } else if let search = s.route as? Route.Search {
                list { errorRow }
                    .navigationTitle(model.title(s.route))
                    .navigationBarTitleDisplayMode(.large)
                    .searchable(text: $searchText, placement: .navigationBarDrawer(displayMode: .always), prompt: FT.SEARCH)
                    .onSubmit(of: .search) { model.viewModel.search(q: searchText) }
                    .onAppear { searchText = search.query }
                    .onChange(of: search.query) { searchText = $0 }
            } else if model.roomViewShown(s.route), let rv = model.state.roomView, let panel = model.state.panel {
                // This Room, the room view: the video area stays at the top and everything scrolls under it.
                GeometryReader { geo in
                    VStack(spacing: 0) {
                        RoomStageView(model: model, rv: rv, panel: panel, maxHeight: geo.size.height * 0.4)
                            .padding(.horizontal, 8)
                            .padding(.top, 8)
                        list { routeRows(s.route) }
                            .keyboardGoesOnScroll()
                    }
                }
                .navigationTitle(model.title(s.route))
                .navigationBarTitleDisplayMode(.inline)
            } else {
                list { routeRows(s.route) }
                    .navigationTitle(model.title(s.route))
                    .navigationBarTitleDisplayMode(.large)
            }
        }
    }

    /// A screen's list, with the Room tab's sub-tabs at its top while they apply.
    private func list<Rows: View>(@ViewBuilder _ rows: () -> Rows) -> some View {
        List {
            if tab == .room, roomSubTab(entry: entry) != nil {
                RoomSubTabsView(entry: entry, model: model)
            }
            rows()
        }
        .listStyle(.insetGrouped)
        .accessibilityIdentifier("narrow.list")
    }

    @ViewBuilder
    private func paneRows(_ pane: MobilePane) -> some View {
        let sidebar = model.state.sidebar
        switch pane {
        case .library:
            Section {
                ForEach(sidebar.library, id: \.route.path) { e in
                    if let p = e.playlist {
                        // Liked Songs: a playlist row (its dot and menu).
                        PlaylistRowView(playlist: p, model: model, narrow: true)
                    } else {
                        LinkRow(label: e.label, badge: e.count?.intValue, id: "narrow.lib." + e.route.path) {
                            model.viewModel.navigate(route: e.route)
                        }
                    }
                }
            }
            PlaylistSections(model: model, narrow: true)
        case .rooms:
            roomRows
        case .account:
            Section {
                ForEach(model.state.accountMenu, id: \.self) { a in
                    LinkRow(label: a.label, badge: nil, id: "narrow.account." + a.name) {
                        model.viewModel.account(action: a)
                    }
                }
            } header: {
                if let user = model.state.user { Text(user.name) }
            }
        case .now:
            EmptyView()
        }
        errorRow
    }

    /// The Rooms pane: New Room +, the search, the rooms with their listener counts.
    private var roomRows: some View {
        Section {
            RoomListRows(model: model, prefix: "narrow.rooms") { r in
                LinkRow(label: r.name, badge: Int(r.listeners), id: "narrow.room." + r.id, bold: r.current) {
                    model.viewModel.navigate(route: r.route)
                }
            }
        }
    }

    /// A route's screen. The screens themselves come with A5 (library), A6 (rooms), A7 (search) and A8 (account);
    /// for now the Rooms screen, Join, and This Room (the room view: its video area is above the list; Leave, the
    /// request parts right under the video as the web's mobile room view, the queue, the people, Earlier).
    @ViewBuilder
    private func routeRows(_ route: Route) -> some View {
        if route is Route.Rooms {
            RoomsScreenSections(model: model)
        } else if let room = route as? Route.Room {
            if let panel = model.state.panel, model.viewModel.isThisRoom(ref: room.ref) {
                let rv = model.state.roomView
                if panel.canLeave {
                    Section {
                        Button(FT.LEAVE, role: .destructive) { model.viewModel.leave() }
                            .accessibilityIdentifier("narrow.leave")
                    }
                }
                if let rv { RequestPartsRows(model: model, rv: rv) }
                // Vote to skip is under the video while the room view shows.
                PanelRowsView(panel: panel, tab: .queue, model: model, nowButtons: rv == nil)
                Section(PanelTab.room.label) { PanelRowsView(panel: panel, tab: .room, model: model, header: false) }
                PanelRowsView(panel: panel, tab: .recents, model: model, header: false, recentsNow: false)
            } else {
                Section {
                    Button(FT.JOIN) { model.viewModel.join(ref: room.ref) }
                        .accessibilityIdentifier("narrow.join")
                }
            }
        }
        errorRow
    }

    @ViewBuilder
    private var errorRow: some View {
        if let error = model.state.error {
            Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("narrow.error")
        }
    }
}

extension View {
    /// Scrolling the list puts the keyboard away (iOS 16; Request Link's field sits in This Room's list).
    @ViewBuilder
    func keyboardGoesOnScroll() -> some View {
        if #available(iOS 16, *) {
            scrollDismissesKeyboard(.interactively)
        } else {
            self
        }
    }
}

/// A row that opens a screen: its label, a count, and the disclosure chevron.
private struct LinkRow: View {
    let label: String
    let badge: Int?
    let id: String
    var bold = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack {
                Text(label).fontWeight(bold ? .semibold : .regular).foregroundColor(.primary).lineLimit(1)
                Spacer(minLength: 8)
                if let badge {
                    Text("\(badge)").font(.callout).foregroundColor(.secondary)
                }
                Image(systemName: "chevron.forward")
                    .font(.footnote.weight(.semibold))
                    .foregroundColor(Color(uiColor: .tertiaryLabel))
            }
            .contentShape(Rectangle())
        }
        .accessibilityIdentifier(id)
    }
}

/// The Room tab's sub-tabs Rooms | This Room (This Room only while a room is open here).
private struct RoomSubTabsView: View {
    let entry: NavEntry
    @ObservedObject var model: FrameModel

    var body: some View {
        let shown = roomSubTab(entry: entry) ?? .rooms
        Picker("", selection: Binding(get: { shown }, set: { model.viewModel.selectRoomSubTab(sub: $0) })) {
            ForEach(RoomSubTab.allCases, id: \.self) { t in
                Text(t.label).tag(t)
            }
        }
        .pickerStyle(.segmented)
        .labelsHidden()
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets())
        .accessibilityIdentifier("narrow.subtabs")
    }
}

// ---- Now Playing ----

/// Now Playing: the player's picture fixed at the top (the cover for audio), the song and its times, then
/// Up Next | Recents. A6 turns it into the full-screen player (ui.md, the Now Playing tab).
private struct NowPlayingView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        let panel = model.state.panel
        let player = model.state.player
        VStack(spacing: 0) {
            // Outside the list, so it stays at the top; the room's picture (its players are the app's).
            if panel?.video == true {
                PlayerVideoView(players: model.players)
                    .aspectRatio(16 / 9, contentMode: .fit)
                    .accessibilityLabel(FT.VIDEO)
                    .accessibilityIdentifier("narrow.video")
            }
            List {
                if panel?.video != true {
                    HStack {
                        Spacer(minLength: 0)
                        CoverView(url: player.coverUrl, size: 280, headers: model.imageHeaders)
                        Spacer(minLength: 0)
                    }
                    .listRowBackground(Color.clear)
                    .listRowInsets(EdgeInsets(top: 16, leading: 0, bottom: 8, trailing: 0))
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(player.title).font(.title2.weight(.semibold)).lineLimit(2)
                        .accessibilityIdentifier("narrow.np.title")
                    Text(player.artist).foregroundColor(.secondary).lineLimit(1)
                    if player.hasRoom {
                        Text("\(model.progress.position) / \(model.progress.duration)")
                            .font(.caption.monospacedDigit())
                            .foregroundColor(.secondary)
                            .padding(.top, 4)
                    }
                }
                .listRowBackground(Color.clear)
                if let panel {
                    let tab: PanelTab = panel.tab == .room ? .queue : panel.tab
                    Picker("", selection: Binding(get: { tab }, set: { model.viewModel.selectPanelTab(tab: $0) })) {
                        ForEach([PanelTab.queue, PanelTab.recents], id: \.self) { t in
                            Text(t.narrowLabel).tag(t)
                        }
                    }
                    .pickerStyle(.segmented)
                    .labelsHidden()
                    .listRowBackground(Color.clear)
                    .accessibilityIdentifier("narrow.np.tabs")
                    PanelRowsView(panel: panel, tab: tab, model: model)
                }
                if let error = model.state.error {
                    Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("narrow.error")
                }
            }
            .listStyle(.plain)
        }
        .accessibilityIdentifier("narrow.now")
    }
}

// ---- Mini player ----

/// The mini player: cover, title and artist (a tap there opens Now Playing), play/pause with control or the mute
/// without, the heart, and ⋯ (the sheet). As the tab bar's bottom accessory it is smaller when the bar is inline.
private struct MiniPlayerView: View {
    @ObservedObject var model: FrameModel
    @Binding var menuShown: Bool
    let accessory: Bool

    var body: some View {
        let player = model.state.player
        HStack(spacing: 12) {
            Button { model.viewModel.openNowPlaying() } label: {
                HStack(spacing: 10) {
                    CoverView(url: player.coverUrl, size: accessory ? 30 : 40, headers: model.imageHeaders)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(player.title).font(.subheadline.weight(.medium)).lineLimit(1)
                            .accessibilityIdentifier("mini.title")
                        Text(player.artist).font(.caption).foregroundColor(.secondary).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier("mini.open")
            if player.controls == .controls {
                Button { model.viewModel.playPause() } label: {
                    Image(systemName: player.playing ? "pause.fill" : "play.fill").font(.title3)
                }
                .accessibilityLabel(player.playLabel)
                .accessibilityIdentifier("mini.play")
            } else {
                Button { model.viewModel.toggleMute() } label: {
                    Image(systemName: player.muted ? "speaker.slash.fill" : "speaker.wave.2.fill").font(.title3)
                        .foregroundColor(player.muted ? .accentColor : .primary)
                }
                .accessibilityLabel(player.muteLabel)
                .accessibilityIdentifier("mini.mute")
            }
            if player.heart {
                Button { model.viewModel.toggleLike() } label: {
                    Image(systemName: player.liked ? "heart.fill" : "heart").font(.title3)
                        .foregroundColor(player.liked ? .accentColor : .secondary)
                }
                .accessibilityLabel(player.heartLabel)
                .accessibilityIdentifier("mini.heart")
            }
            Button { menuShown = true } label: {
                Image(systemName: "ellipsis").font(.title3)
            }
            .accessibilityLabel(FT.MORE)
            .accessibilityIdentifier("mini.menu")
        }
        .buttonStyle(.borderless)
        .foregroundColor(.primary)
        .padding(.horizontal, accessory ? 14 : 16)
        .padding(.vertical, accessory ? 0 : 8)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("mini.player")
    }
}

/// The ⋯ menu as a sheet: the player menu's items (toggles with their state; disabled ones with their hint), then
/// Mute player and Mute only until end of song.
private struct PlayerMenuSheet: View {
    @ObservedObject var model: FrameModel
    let close: () -> Void

    var body: some View {
        let player = model.state.player
        let content = NavigationView {
            List {
                Section {
                    ForEach(player.menu, id: \.kind) { item in
                        row(item)
                    }
                }
                Section {
                    ForEach(player.muteMenu, id: \.self) { kind in
                        Button(kind.label) {
                            close()
                            model.viewModel.muteMenu(kind: kind)
                        }
                        .accessibilityIdentifier("sheet.mute." + kind.name)
                    }
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle(FT.MORE)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done", action: close).accessibilityIdentifier("sheet.done")
                }
            }
        }
        .navigationViewStyle(.stack)
        .accessibilityIdentifier("mini.sheet")
        if #available(iOS 16, *) {
            content.presentationDetents([.medium, .large])
        } else {
            content
        }
    }

    @ViewBuilder
    private func row(_ item: PlayerMenuItem) -> some View {
        let checked = item.checked?.boolValue
        Button {
            close()
            model.viewModel.menu(kind: item.kind, on: checked.map { KotlinBoolean(value: !$0) })
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.label).foregroundColor(item.enabled ? .primary : .secondary)
                    if !item.enabled, let hint = item.hint {
                        Text(hint).font(.caption).foregroundColor(.secondary)
                    }
                }
                Spacer(minLength: 8)
                if checked == true {
                    Image(systemName: "checkmark").foregroundColor(.accentColor)
                }
            }
            .contentShape(Rectangle())
        }
        .disabled(!item.enabled)
        .accessibilityAddTraits(checked == true ? .isSelected : [])
        .accessibilityIdentifier("sheet." + item.kind.name)
    }
}
#endif
