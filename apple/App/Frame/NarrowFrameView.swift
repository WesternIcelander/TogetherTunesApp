#if os(iOS)
import Shared
import SwiftUI

// The narrow layout (ui.md "Mobile (narrow windows)"; iPhone and narrow iPad windows): a `TabView` with Library,
// Now Playing, Room, Search and Account, each tab a navigation stack on the shared Navigator's back stack for that
// tab (`NavigationStack` from iOS 16, `LegacyNavStack`'s UIKit navigation controller before that); large titles that
// collapse into the bar as the screen scrolls (the native equivalent of the web's title fade); the mini player above
// the tab bar (the tab bar's bottom accessory from iOS 26.1, an inset above the tab bar before that; hidden on Now
// Playing, the full-screen player `NowPlayerScreen`) with the ⋯ menu as a sheet. What it shows is the shared `FrameViewModel`'s; the room and its players
// belong to the app, so switching layouts never interrupts playback.

struct NarrowFrameView: View {
    @ObservedObject var model: FrameModel
    @State private var menuShown = false

    var body: some View {
        tabs
            // The uploads' box above the mini player and the tab bar.
            .uploads(model, boxBottom: 130)
            .playlistDialogs(model)
            #if !APP_STORE
            .addLinkDialogs(model)
            #endif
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
                    .tabItem { Self.tabLabel(t) }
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

    /// The tab's label: Siggi's icon (the asset's own 24 pt template), the system's person symbol for Account.
    @ViewBuilder
    static func tabLabel(_ tab: MobileTab) -> some View {
        if let icon = IconsKt.tabIcon(tab: tab) {
            Label(tab.label, image: icon.asset)
        } else {
            Label(tab.label, systemImage: "person.crop.circle")
        }
    }
}

// ---- One tab ----

/// One bottom tab: its back stack (the shared Navigator's) as a navigation stack. A pop by the system (the back
/// button, the edge swipe, the back button's long-press menu) goes back in the shared stack; pushes come from the
/// shared state (the rows navigate there) and slide in, pops slide out. iOS 16+: `NavigationStack` on the stack as
/// its path; iOS 15: `LegacyNavStack` (a UIKit navigation controller, see there).
private struct TabStackView: View {
    let tab: MobileTab
    @ObservedObject var model: FrameModel
    let insetMiniPlayer: Bool
    @Binding var menuShown: Bool
    // Hosting controllers of the iOS 15 stack don't inherit the environment: these go to its screens.
    @Environment(\.ttAppearance) private var appearance
    @Environment(\.windowHeight) private var windowHeight

    var body: some View {
        stack
            .barInset(edge: .bottom) {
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
        if #available(iOS 16, *), !LegacyNavStackChoice.used {
            NavigationStack(path: path(entries)) {
                NarrowScreenView(entry: entries[0], tab: tab, model: model, menuShown: $menuShown)
                    .connectionBanner(model)
                    .navigationDestination(for: NavEntry.self) { entry in
                        NarrowScreenView(entry: entry, tab: tab, model: model, menuShown: $menuShown)
                            .connectionBanner(model)
                    }
            }
        } else {
            LegacyNavStack(
                entries: entries,
                shown: model.nav.tab == tab,
                screen: { entry, index in legacyScreen(entry, index: index, entries: entries) },
                popped: { popTo($0) },
                id: "narrow.stack." + tab.name
            )
            .ignoresSafeArea()
        }
    }

    /// A screen of the iOS 15 stack: in its own `NavigationView` (its title, toolbar and search field), with the back
    /// button to the screen below (one screen back, like the system's).
    private func legacyScreen(_ entry: NavEntry, index: Int, entries: [NavEntry]) -> some View {
        let below = index > 0 && index - 1 < entries.count ? entries[index - 1] : nil
        return NavigationView {
            NarrowScreenView(entry: entry, tab: tab, model: model, menuShown: $menuShown)
                .connectionBanner(model)
                .toolbar {
                    ToolbarItem(placement: .navigationBarLeading) {
                        if let below {
                            Button { back(from: index) } label: {
                                Label(title(below), systemImage: "chevron.backward").labelStyle(.titleAndIcon)
                            }
                            .accessibilityIdentifier("narrow.back")
                        }
                    }
                }
        }
        .navigationViewStyle(.stack)
        .ttAppearance()
        .environment(\.ttAppearance, appearance)
        .environment(\.windowHeight, windowHeight)
    }

    /// A screen's title (the back button's label on the screen above it).
    private func title(_ entry: NavEntry) -> String {
        switch onEnum(of: entry) {
        case .pane(let p): return p.pane.title
        case .screen(let s): return model.title(s.route)
        }
    }

    /// The back button of the screen at `index`: back to the one below it.
    private func back(from index: Int) {
        popTo(index)
    }

    /// Back in the shared stack until `count` screens are left (the tab shown only).
    private func popTo(_ count: Int) {
        let vm = model.viewModel
        guard model.nav.tab == tab else { return }
        var above = model.nav.stack(tab: tab).count
        while above > count, vm.back(narrow: true) { above -= 1 }
    }

    /// The navigation path: the tab's stack above its first screen. Popped by the system: back in the shared stack
    /// as many screens as went.
    private func path(_ entries: [NavEntry]) -> Binding<[NavEntry]> {
        Binding(
            get: { Array(entries.dropFirst()) },
            set: { newPath in popTo(newPath.count + 1) }
        )
    }
}

// ---- The screens ----

/// One screen of a tab: a pane (Library, Now Playing, the room list, Account) or a route.
private struct NarrowScreenView: View {
    let entry: NavEntry
    let tab: MobileTab
    @ObservedObject var model: FrameModel
    /// The ⋯ sheet (the mini player's; Now Playing's ⋯ opens it too).
    @Binding var menuShown: Bool

    var body: some View {
        switch onEnum(of: entry) {
        case .pane(let p) where p.pane == .now:
            NowPlayerScreen(model: model, menuShown: $menuShown)
                .navigationTitle(p.pane.title)
                .navigationBarTitleDisplayMode(.inline)
        case .pane(let p):
            list { paneRows(p.pane) }
                .navigationTitle(p.pane.title)
                .navigationBarTitleDisplayMode(.large)
        case .screen(let s):
            if let lists = model.viewModel.library, let search = s.route as? Route.Search {
                // The Search tab: the field in the navigation bar over the results.
                // (A new query replaces the tab's screen: its list is a new one; the field stays.)
                LibraryListScreen(frame: model, lists: lists, route: s.route, wide: false)
                    .id(s.route.path)
                    .searchField(frame: model, shown: search.query, wide: false)
            } else if let lists = model.viewModel.library, isLibraryList(route: s.route) {
                LibraryListScreen(frame: model, lists: lists, route: s.route, wide: false)
            } else if let items = model.viewModel.items, s.route is Route.Item {
                ItemPageScreen(frame: model, pages: items, route: s.route, wide: false)
            } else if let manage = model.viewModel.manage, s.route is Route.RoomManage {
                // Manage Room: its own form, the Room tab's sub-tabs at its top.
                ManageRoomScreen(frame: model, rooms: manage, route: s.route, wide: false) {
                    if tab == .room, roomSubTab(entry: entry) != nil {
                        RoomSubTabsView(entry: entry, model: model)
                    }
                }
                .id(s.route.path)
            } else if let settings = model.settings, s.route is Route.Account {
                // The settings (Settings and Invites from the Account tab).
                SettingsScreen(frame: model, settings: settings, wide: false)
                    .navigationTitle(model.title(s.route))
                    .navigationBarTitleDisplayMode(.large)
            } else if let encodes = model.encodes, s.route is Route.Encodes {
                // Encodes (from the Account tab).
                EncodesScreen(frame: model, encodes: encodes, wide: false)
                    .navigationTitle(model.title(s.route))
                    .navigationBarTitleDisplayMode(.large)
            } else if let admin = model.admin, s.route is Route.Admin {
                // Administration (from the Account tab).
                AdminScreen(frame: model, admin: admin, wide: false)
                    .navigationTitle(model.title(s.route))
                    .navigationBarTitleDisplayMode(.large)
            } else if let search = s.route as? Route.Search {
                list { errorRow }
                    .navigationTitle(model.title(s.route))
                    .navigationBarTitleDisplayMode(.large)
                    .searchField(frame: model, shown: search.query, wide: false)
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
                if let user = model.state.user {
                    HStack(spacing: 12) {
                        UserAvatarView(url: user.pictureUrl, letter: user.letter, colour: user.colour, size: 40, headers: model.imageHeaders, id: "narrow.account.avatar")
                        Text(user.name)
                    }
                    .textCase(nil)
                    .padding(.bottom, 4)
                }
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

// ---- Mini player ----

/// The mini player: cover, title and artist (a tap there opens Now Playing), play/pause with control or the mute
/// without, the heart, and ⋯ (the sheet). As the tab bar's bottom accessory it is smaller when the bar is inline.
private struct MiniPlayerView: View {
    @ObservedObject var model: FrameModel
    @Binding var menuShown: Bool
    let accessory: Bool

    /// The mini player's icons (mute, heart, ⋯); play / pause is `TTIcon.playSize` of it (smaller in the bottom accessory).
    private var miniIcon: CGFloat { accessory ? 16 : 18 }

    var body: some View {
        let player = model.state.player
        HStack(spacing: 12) {
            Button { model.viewModel.openNowPlaying() } label: {
                HStack(spacing: 10) {
                    CoverView(url: player.coverThumbUrl ?? player.coverUrl, size: accessory ? 30 : 40, headers: model.imageHeaders, kind: player.coverKind)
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
                // Siggi's play / pause is a circle: 2.56 times its neighbours (as on the web).
                Button { model.viewModel.playPause() } label: {
                    TTIcon(TTIcon.play(player.playing), size: TTIcon.playSize(miniIcon))
                }
                .accessibilityLabel(player.playLabel)
                .accessibilityIdentifier("mini.play")
            } else {
                Button { model.viewModel.toggleMute() } label: {
                    TTIcon(TTIcon.speaker(player.muted), size: miniIcon)
                        .foregroundColor(player.muted ? .accentColor : .primary)
                }
                .accessibilityLabel(player.muteLabel)
                .accessibilityIdentifier("mini.mute")
            }
            if player.heart {
                Button { model.viewModel.toggleLike() } label: {
                    TTHeart(liked: player.liked, size: miniIcon)
                }
                .accessibilityLabel(player.heartLabel)
                .accessibilityIdentifier("mini.heart")
            }
            Button { menuShown = true } label: {
                TTIcon(.more, size: miniIcon)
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
