import Shared
import SwiftUI
import UniformTypeIdentifiers

// The library lists in the middle (the web's `libview.ts`; ui.md "Layout (desktop)" and "Mobile"), on the shared
// `LibraryListViewModel` and its `SongInteractions`. Wide (the Mac, the iPad's wide layout): a `Table` with #,
// title (with the cover), artist, album, date added and time, whose headings sort the list the way the shared sort
// does, under the list's header. Narrow (iPhone, narrow iPad windows): `List` rows with the number, cover, title and
// artist. The Shows views are lists too: the overview's shows, and one show's episodes under their seasons' headings.
//
// The interactions are the shared ones, with the platform's controls: the system's own selection (Shift / Cmd-click
// and the arrow keys in a Mac table; the edit mode's checkmarks on iOS, turned on by Select) is the shared selection,
// with the bar's Add to Queue and Cancel; a tap on a row (a click on the title on the Mac) goes to the shared click,
// which opens the item after 300 ms or, tapped again in that time, requests the song; a Mac double-click on a row
// requests it. The song menu is the system's: `contextMenu` (right-click, long press) and a ⋯ `Menu` on each row,
// built from the shared `menuFor` (the linked media's entries once they have loaded: a menu that shows asks for
// them); swipe actions on iPhone rows for the menu's add and its removal.
//
// Wide, rows drag their songs (the selection with them) onto playlists, the queue and other apps, and the list is a drop
// target for songs, files and links (AppDrag.swift, on the shared `DragDrop`).

/// The library list of `route` (one of `isLibraryList`'s) for the frame `frame`, from its `lists`.
struct LibraryListScreen: View {
    @ObservedObject var frame: FrameModel
    let wide: Bool
    @StateObject private var list: LibraryListModel
    @Environment(\.openURL) private var openURL

    init(frame: FrameModel, lists: LibraryLists, route: Route, wide: Bool) {
        self.frame = frame
        self.wide = wide
        _list = StateObject(wrappedValue: LibraryListModel(lists: lists, route: route))
    }

    var body: some View {
        content
            // Wide: the list is a drop target (an own playlist: songs, files and links; a library view: files and
            // links); an own playlist's rows take drops at a place (the table's `onInsert`).
            .frameDrop(frame, DropTarget.List(route: list.route), enabled: wide)
            .onAppear { list.appear() }
            .navigationTitle(list.state.title)
            #if os(iOS)
            .navigationBarTitleDisplayMode(wide ? .automatic : .large)
            #endif
            .barInset(edge: .bottom) { SelectionBar(list: list) }
            .alert(
                list.songs.confirm?.text ?? "",
                isPresented: Binding(get: { list.songs.confirm != nil }, set: { if !$0 { list.interactions.cancelConfirm() } }),
                presenting: list.songs.confirm
            ) { c in
                Button(c.okLabel, role: .destructive) { list.interactions.confirm() }
                    .accessibilityIdentifier("list.confirmOk")
                Button(ST.CANCEL, role: .cancel) { list.interactions.cancelConfirm() }
                    .accessibilityIdentifier("list.confirmCancel")
            }
            #if os(iOS)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    // The Select mode (the web's touch Select; the system's edit mode with its checkmarks).
                    if !list.state.rows.isEmpty {
                        Button(list.songs.selecting ? ST.CANCEL : ST.SELECT) {
                            list.interactions.setSelecting(on: !list.songs.selecting)
                        }
                        .accessibilityIdentifier("list.select")
                    }
                }
            }
            #endif
    }

    /// iOS: an own playlist in the Select mode shows the list with the edit mode's reorder handles (the table has
    /// no handles; its rows drag too).
    private var reorderHandles: Bool {
        #if os(iOS)
        return list.songs.selecting && list.state.canReorder
        #else
        return false
        #endif
    }

    @ViewBuilder
    private var content: some View {
        let s = list.state
        let actions = RowActions(list: list, frame: frame, wide: wide, openURL: openURL)
        if !s.shows.isEmpty || list.route is Route.Shows {
            ShowsList(list: list, frame: frame, wide: wide)
        } else if wide && !(list.route is Route.Show) && !reorderHandles {
            if #available(iOS 16, macOS 13, *) {
                VStack(spacing: 0) {
                    ListHeaderView(list: list, frame: frame, wide: wide)
                        .padding(.horizontal, 24)
                        .padding(.top, 16)
                        .padding(.bottom, 8)
                    if s.load == .ready && !s.isEmpty {
                        SongTable(list: list, frame: frame, actions: actions)
                            .editing(list.songs.selecting) { list.interactions.setSelecting(on: $0) }
                        LoadMoreView(list: list)
                    } else if list.online == nil {
                        Spacer(minLength: 0)
                    }
                    #if !APP_STORE
                    if let online = list.online {
                        // The search screen: Online results under the library results (not in a store build).
                        Divider()
                        OnlineResultsPane(online: online)
                            .frame(maxHeight: s.load == .ready && !s.isEmpty ? 340 : .infinity, alignment: .top)
                    }
                    #endif
                }
            } else {
                SongList(list: list, frame: frame, actions: actions)
            }
        } else {
            SongList(list: list, frame: frame, actions: actions)
        }
    }
}

private extension LibraryListModel {
    convenience init(lists: LibraryLists, route: Route) {
        // `route` is a library list (the caller checked `isLibraryList`), so the lists have a view model for it.
        self.init(lists: lists, route: route, viewModel: lists.list(route: route)!)
    }
}

// ---- What the rows do ----

/// The rows' actions on the shared interactions: clicks, double-clicks, the menu and its effects.
@MainActor
struct RowActions {
    let list: LibraryListModel
    let frame: FrameModel
    let wide: Bool
    let openURL: OpenURLAction

    func open(_ route: Route) { frame.viewModel.navigate(route: route) }

    /// A tap on `row` (iOS), or a click on its title (the Mac, with the modifier keys held).
    func click(_ row: LibraryRow, onTitle: Bool = true) {
        list.interactions.click(row: row, mods: currentMods(), onTitle: onTitle, wide: wide) { open($0) }
    }

    /// The Mac's double-click on a row (iOS: a tap, `click`): requests the song.
    func primary(_ keys: Set<String>) {
        #if os(macOS)
        if keys.count == 1, let key = keys.first, let row = list.row(key) {
            list.interactions.doubleClick(row: row, how: nil)
        } else if keys.count > 1 {
            list.interactions.addSelected()
        }
        #else
        if let key = keys.first, let row = list.row(key) { click(row) }
        #endif
    }

    /// `onMove`'s rows `from` (indices into `keys`, the list's order) dropped at `to`: the entries move before the
    /// first row there that isn't moving (none: to the end). A row of the selection drags the selection.
    func move(_ keys: [String], _ from: IndexSet, _ to: Int) {
        let moving = from.sorted().filter { $0 < keys.count }.map { keys[$0] }
        guard let first = moving.first else { return }
        let dragged = moving.count == 1 ? list.viewModel.dragKeys(key: first) : moving
        var all = IndexSet(from)
        for (i, k) in keys.enumerated() where dragged.contains(k) { all.insert(i) }
        list.viewModel.moveEntries(keys: dragged, before: dropTarget(keys, moving: all, to: to))
    }

    /// What a drag starting on the row `key` carries (wide only: the narrow layout only reorders): its song, or the
    /// selection with it, and their links and titles.
    func drag(_ key: String) -> (payload: DragPayload, links: [String], titles: [String])? {
        guard wide, let p = list.viewModel.dragPayload(key: key) else { return nil }
        return (p, list.viewModel.dragLinks(key: key), list.viewModel.dragTitles(key: key))
    }

    /// The item provider of a drag starting on the row `key` (a table's or a reordered list's row).
    func dragProvider(_ key: String) -> NSItemProvider? {
        drag(key).map { AppDrag.provider($0.payload, links: $0.links, titles: $0.titles) }
    }

    /// Something dropped on the rows `keys` at `index` (`onInsert`): the shared drop on the list, before that row.
    func insert(_ keys: [String], at index: Int, _ providers: [NSItemProvider]) {
        insertDrop(frame.viewModel.dragDrop, DropTarget.List(route: list.route), keys: keys, index: index, providers: providers)
    }

    /// What a drag starting on the row `key` carries as a `Transferable` (iOS 17 / macOS 14 tables); empty: nothing
    /// (the narrow Select mode).
    @available(iOS 16, macOS 13, *)
    func songDrag(_ key: String) -> SongDrag {
        guard let d = drag(key) else { return SongDrag(json: "", links: []) }
        return SongDrag.start(d.payload, links: d.links, titles: d.titles)
    }

    /// The same for what a `Transferable` drop brought.
    @available(iOS 16, macOS 13, *)
    func insert(_ keys: [String], at index: Int, _ items: [DropItem]) {
        insertDrop(frame.viewModel.dragDrop, DropTarget.List(route: list.route), keys: keys, index: index, items: items)
    }

    func choose(_ row: LibraryRow, _ entry: SongMenuEntry) {
        guard let effect = list.interactions.chooseFor(row: row, entry: entry, wide: wide, open: { open($0) }) else { return }
        switch onEnum(of: effect) {
        case .copy(let c):
            list.interactions.copied(ok: copyToClipboard(c.text))
        case .share(let s):
            // After the menu has gone (a sheet asked for while it closes isn't shown).
            DispatchQueue.main.async { shareText(s.text) }
        case .openUrl(let o):
            if let url = URL(string: o.url) { openURL(url) }
        }
    }

    /// Asks for `row`'s linked media when its menu shows (a little later: not while SwiftUI builds the menu).
    func menuShown(_ row: LibraryRow) {
        guard !list.interactions.linksKnown(row: row) else { return }
        DispatchQueue.main.async { list.interactions.loadLinks(row: row) }
    }

    /// The menu of the rows `keys` (a right-click or long press on the list): the song menu of one row, or the
    /// selection's Add to Queue.
    @ViewBuilder
    func menu(_ keys: Set<String>) -> some View {
        if keys.count == 1, let key = keys.first, let row = list.row(key) {
            SongMenuItems(row: row, actions: self)
        } else if keys.count > 1 {
            Button(ST.ADD_TO_QUEUE) { list.interactions.addSelected() }
        }
    }
}

/// The song menu's entries for `row` (as known now; the linked media's once loaded).
struct SongMenuItems: View {
    let row: LibraryRow
    let actions: RowActions

    var body: some View {
        let entries = actions.list.interactions.menuFor(row: row)
        Group {
            ForEach(Array(entries.enumerated()), id: \.offset) { i, entry in
                Button(role: Self.removes(entry) ? .destructive : nil) { actions.choose(row, entry) } label: {
                    Text(entry.label)
                }
                .accessibilityIdentifier("songmenu.\(i)")
            }
        }
        .onAppear { actions.menuShown(row) }
    }

    static func removes(_ entry: SongMenuEntry) -> Bool {
        guard let song = entry as? SongMenuEntry.Song else { return false }
        return song.action == .removeFromPlaylist || song.action == .unlike || song.action == .removeFromLibrary
    }
}

/// A row's ⋯ button: the song menu.
private struct MoreMenu: View {
    let row: LibraryRow
    let actions: RowActions

    var body: some View {
        Menu {
            SongMenuItems(row: row, actions: actions)
        } label: {
            TTIcon(.more, size: 18)
                .frame(minWidth: 28, minHeight: 28)
                .contentShape(Rectangle())
        }
        #if os(macOS)
        .menuStyle(.borderlessButton)
        .menuIndicator(.hidden)
        .fixedSize()
        #else
        .buttonStyle(.borderless)
        #endif
        .simultaneousGesture(TapGesture().onEnded { actions.menuShown(row) })
        .accessibilityLabel(ST.moreFor(title: row.title))
        .accessibilityIdentifier("list.more." + row.key)
    }
}

// ---- The header ----

/// The list's header: the title (the Mac's; iOS shows it in the navigation bar), "← Shows", the summary, what the
/// last action did or why it failed, and the list's state ("Loading…", the failure with Try again, the empty text).
private struct ListHeaderView: View {
    @ObservedObject var list: LibraryListModel
    @ObservedObject var frame: FrameModel
    let wide: Bool

    /// Whether the header has anything to show (a list's empty header row would leave a gap on iOS).
    static func shows(list: LibraryListModel, frame: FrameModel, wide: Bool) -> Bool {
        #if os(macOS)
        return true
        #else
        let s = list.state
        return s.backToShows || s.playlistHeader || list.songs.addAll || s.addLink != nil || s.upload != nil || !s.summary.isEmpty || (frame.state.error != nil && !(wide && frame.state.panel != nil))
            || list.songs.notice != nil || list.songs.error != nil || s.loadingText != nil || s.failure != nil || s.isEmpty
            || list.offlineToggle != nil
        #endif
    }

    var body: some View {
        let s = list.state
        HStack(alignment: .bottom, spacing: 20) {
            if s.playlistHeader {
                // A playlist's cover: its first entry's (the placeholder when there is none).
                CoverView(url: s.coverUrl, size: wide ? 144 : 80, headers: frame.imageHeaders, kind: .music)
                    .accessibilityIdentifier("list.cover")
            }
            texts
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// + Add from link and Add All's buttons.
    @ViewBuilder
    private var actionRow: some View {
        #if !APP_STORE
        // A store build has no Add from link (PLAN.md A12).
        if list.state.addLink != nil {
            Button(AT.BUTTON) { list.viewModel.addFromLink() }
                .lineLimit(1)
                .accessibilityIdentifier("list.addLink")
        }
        #endif
        if list.state.upload != nil {
            Button(UT.UPLOAD_FILES) { [frame] in
                // Where the files go is taken now, from the list shown; the frame uploads them (the list may be gone by then).
                guard let target = list.state.upload else { return }
                frame.pickFiles { frame.viewModel.upload(target: target, files: $0) }
            }
                .lineLimit(1)
                .accessibilityIdentifier("list.upload")
        }
        if list.songs.addAll {
            HStack(spacing: 8) {
                Text(ST.ADD_ALL).font(.caption).foregroundColor(.secondary)
                Button(ST.IN_ORDER) { list.interactions.addAll(shuffle: false) }
                    .accessibilityIdentifier("list.addAll.inOrder")
                Button(ST.SHUFFLED) { list.interactions.addAll(shuffle: true) }
                    .accessibilityIdentifier("list.addAll.shuffled")
            }
            .lineLimit(1)
            .disabled(list.songs.addingAll)
        }
    }

    private var texts: some View {
        let s = list.state
        return VStack(alignment: .leading, spacing: 6) {
            if s.backToShows {
                Button(LT.BACK_TO_SHOWS) { frame.viewModel.navigate(route: Route.Shows.shared) }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("list.backToShows")
            }
            #if os(macOS)
            Text(s.title)
                .font(.largeTitle.weight(.bold))
                .lineLimit(2)
                .accessibilityIdentifier("middle.title")
            #endif
            if !s.summary.isEmpty {
                Text(s.summary).foregroundColor(.secondary).accessibilityIdentifier("list.summary")
            }
            if s.addLink != nil || s.upload != nil || list.songs.addAll {
                // The action row: + Add from link (All My Songs, own playlists and Liked Songs, with the right to add
                // links), then Add All (an own playlist with songs): to the room's queue in order or shuffled. Narrow:
                // Add All goes under the button (one row doesn't fit beside the cover).
                if wide {
                    HStack(spacing: 8) { actionRow }
                        .buttonStyle(.bordered)
                        .padding(.top, 2)
                } else {
                    VStack(alignment: .leading, spacing: 8) { actionRow }
                        .buttonStyle(.bordered)
                        .padding(.top, 2)
                }
            }
            if let toggle = list.offlineToggle {
                // An own playlist or Liked Songs: "Available offline" (PLAN.md A10).
                OfflineSwitchView(toggle: toggle, list: list)
            }
            if let error = frame.state.error, !(wide && frame.state.panel != nil) {
                Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("middle.error")
            }
            if let notice = list.songs.notice {
                Text(notice).font(.callout).foregroundColor(.secondary).accessibilityIdentifier("list.notice")
            }
            if let error = list.songs.error {
                Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("list.error")
            }
            if let loading = s.loadingText {
                Text(loading).foregroundColor(.secondary).accessibilityIdentifier("list.loading")
            }
            if let failure = s.failure {
                HStack(spacing: 12) {
                    Text(failure).foregroundColor(.red).accessibilityIdentifier("list.failure")
                    Button(LT.TRY_AGAIN) { list.viewModel.retry() }
                        .accessibilityIdentifier("list.retry")
                }
            }
            if s.isEmpty {
                Text(s.emptyText).foregroundColor(.secondary).accessibilityIdentifier("list.empty")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Load more at the end of a paged list: it loads by itself when the last row shows; this is the button for a
/// page that couldn't be loaded (with why), and "Loading…" while it loads.
private struct LoadMoreView: View {
    @ObservedObject var list: LibraryListModel

    var body: some View {
        let s = list.state
        if s.canLoadMore {
            HStack(spacing: 12) {
                if let e = s.moreError {
                    Text(e).font(.caption).foregroundColor(.red)
                }
                if s.loadingMore {
                    Text(LT.LOADING).foregroundColor(.secondary)
                } else {
                    Button(LT.LOAD_MORE) { list.viewModel.loadMore() }
                        .accessibilityIdentifier("list.loadMore")
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
    }
}

/// The selection bar while something is selected (or the Select mode is on): the count, Add to Queue and Cancel.
private struct SelectionBar: View {
    @ObservedObject var list: LibraryListModel

    var body: some View {
        if let text = list.songs.barText {
            VStack(spacing: 0) {
                Divider()
                HStack(spacing: 12) {
                    Text(text).accessibilityIdentifier("list.selectCount")
                    Spacer(minLength: 8)
                    Button(ST.ADD_TO_QUEUE) { list.interactions.addSelected() }
                        .buttonStyle(.borderedProminent)
                        .disabled(!list.songs.canAddSelected)
                        .accessibilityIdentifier("list.selectQueue")
                    Button(ST.CANCEL) { list.interactions.clearSelection() }
                        .accessibilityIdentifier("list.selectCancel")
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
            .background(.bar)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("list.selectBar")
        }
    }
}

// ---- Wide: the table ----

/// A row of the table (its columns' values; the sort itself is the shared one).
struct SongItem: Identifiable {
    let row: LibraryRow
    var id: String { row.key }
    var num: Int { Int(row.num) }
    var title: String { row.title }
    var artist: String { row.artist }
    var album: String { row.album }
    var added: String { row.added }
    var time: String { row.time }
}

@available(iOS 16, macOS 13, *)
private struct SongTable: View {
    @ObservedObject var list: LibraryListModel
    @ObservedObject var frame: FrameModel
    let actions: RowActions

    var body: some View {
        let items = list.state.rows.map { SongItem(row: $0) }
        let keys = items.map(\.id)
        // The rows drag their songs (the selection with them): onto playlists, the queue and other apps; an own
        // playlist in its own order takes them back at a place (they move), as it takes songs, files and links.
        // iOS 17 / macOS 14: the drops come through `Transferable` (`DropItem`; the iPad's table doesn't call
        // `onInsert`); before, through the item providers.
        Group {
            if #available(iOS 17, macOS 14, *) {
                Table(of: SongItem.self, selection: selection, sortOrder: sortOrder) {
                    columns(last: items.last?.id)
                } rows: {
                    ForEach(items) { item in
                        TableRow(item).draggable(actions.songDrag(item.id))
                    }
                    .dropDestination(for: DropItem.self) { index, dropped in actions.insert(keys, at: index, dropped) }
                }
            } else {
                Table(of: SongItem.self, selection: selection, sortOrder: sortOrder) {
                    columns(last: items.last?.id)
                } rows: {
                    ForEach(items) { item in
                        TableRow(item).itemProvider { actions.dragProvider(item.id) }
                    }
                    .onInsert(of: dropTypes) { index, providers in actions.insert(keys, at: index, providers) }
                }
            }
        }
        .contextMenu(forSelectionType: String.self) { keys in
            actions.menu(keys)
        } primaryAction: { keys in
            actions.primary(keys)
        }
    }

    // The minimum widths add up to what fits beside the sidebar and the right panel on a portrait iPad (the middle
    // is about 455 pt there); wider minimums push the table past both edges of its column and hide # and Title.
    @TableColumnBuilder<SongItem, KeyPathComparator<SongItem>>
    private func columns(last: String?) -> some TableColumnContent<SongItem, KeyPathComparator<SongItem>> {
        TableColumn(SortColumn.num.label, value: \SongItem.num) { item in
            Text("\(item.num)")
                .font(.callout.monospacedDigit())
                .foregroundColor(.secondary)
                .greyedOut(greyed(item))
                .onAppear { if item.id == last { loadMore() } }
        }
        .width(min: 24, ideal: 40, max: 60)
        TableColumn(SortColumn.title.label, value: \SongItem.title) { item in
            TitleCell(row: item.row, frame: frame, actions: actions)
                .greyedOut(greyed(item))
        }
        .width(min: 80, ideal: 300)
        TableColumn(SortColumn.artist.label, value: \SongItem.artist) { item in
            Text(item.artist).lineLimit(1).greyedOut(greyed(item))
        }
        .width(min: 48, ideal: 180)
        TableColumn(SortColumn.album.label, value: \SongItem.album) { item in
            Text(item.album).lineLimit(1).greyedOut(greyed(item))
        }
        .width(min: 40, ideal: 180)
        TableColumn(SortColumn.added.label, value: \SongItem.added) { item in
            Text(item.added).foregroundColor(.secondary).lineLimit(1).greyedOut(greyed(item))
        }
        .width(min: 48, ideal: 110, max: 140)
        // The time, with the offline / cached badge before it (PLAN.md A10; in the time's column rather than its own,
        // so the table still fits the portrait iPad's middle).
        TableColumn(SortColumn.duration.label, value: \SongItem.time) { item in
            let time = Text(item.time).font(.callout.monospacedDigit()).lineLimit(1).fixedSize().greyedOut(greyed(item))
            if let badge = offlineBadge(item.row, list: list, frame: frame) {
                // The badge only where it fits whole (a portrait iPad's narrow middle shows the time alone).
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 6) { OfflineBadgeView(badge: badge, key: item.id).fixedSize(); time }
                    time
                }
                .frame(maxWidth: .infinity, alignment: .trailing)
            } else {
                time.frame(maxWidth: .infinity, alignment: .trailing)
            }
        }
        .width(min: 36, ideal: 120, max: 190)
        TableColumn("") { item in
            if !list.songs.selecting { MoreMenu(row: item.row, actions: actions) }
        }
        .width(32)
    }

    private func loadMore() {
        let s = list.state
        if s.canLoadMore && s.moreError == nil && !s.loadingMore { list.viewModel.loadMore() }
    }

    /// Offline, a song without a copy on this device is greyed out.
    private func greyed(_ item: SongItem) -> Bool { frame.availability.greyed(itemId: item.row.itemId) }

    /// The table's selection is the shared one.
    private var selection: Binding<Set<String>> {
        Binding(get: { list.songs.selected }, set: { list.interactions.setSelected(keys: $0) })
    }

    /// The headings show the shared sort; a click on one sorts by it (the same one again: the other way).
    private var sortOrder: Binding<[KeyPathComparator<SongItem>]> {
        Binding(
            get: { [Self.comparator(list.state.sort)] },
            set: { order in
                guard let first = order.first, let column = Self.column(first), list.state.sortable(column: column) else { return }
                let now = list.state.sort
                if column != now.column || (first.order == .reverse) != now.desc {
                    list.viewModel.sortBy(column: column)
                }
            }
        )
    }

    private static func comparator(_ s: SortState) -> KeyPathComparator<SongItem> {
        let order: SortOrder = s.desc ? .reverse : .forward
        switch s.column {
        case .num: return KeyPathComparator(\SongItem.num, order: order)
        case .title: return KeyPathComparator(\SongItem.title, order: order)
        case .artist: return KeyPathComparator(\SongItem.artist, order: order)
        case .album: return KeyPathComparator(\SongItem.album, order: order)
        case .added: return KeyPathComparator(\SongItem.added, order: order)
        case .duration: return KeyPathComparator(\SongItem.time, order: order)
        }
    }

    private static func column(_ c: KeyPathComparator<SongItem>) -> SortColumn? {
        switch c.keyPath {
        case \SongItem.num: return .num
        case \SongItem.title: return .title
        case \SongItem.artist: return .artist
        case \SongItem.album: return .album
        case \SongItem.added: return .added
        case \SongItem.time: return .duration
        default: return nil
        }
    }
}

/// The title cell: the cover, the title and, for an item that isn't ready, its status. On the Mac a click on the
/// title goes to the shared click (it opens the item after the wait, Shift / Cmd-click multi-selects); a click
/// elsewhere on the row is the table's own (it selects).
private struct TitleCell: View {
    let row: LibraryRow
    @ObservedObject var frame: FrameModel
    @Environment(\.ttColours) private var colours
    let actions: RowActions

    var body: some View {
        HStack(spacing: 10) {
            CoverView(url: row.coverUrl, size: 32, headers: frame.imageHeaders, kind: row.coverKind)
            VStack(alignment: .leading, spacing: 1) {
                Text(row.title)
                    .lineLimit(1)
                    .foregroundColor(colours.songTitle(frame.state.playing, item: row.itemId))
                    #if os(macOS)
                    .onTapGesture { actions.click(row) }
                    #endif
                if let status = row.status {
                    Text(status).font(.caption).foregroundColor(.secondary).lineLimit(1)
                }
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("list.title." + row.key)
    }
}

// ---- Narrow (and a show's episodes): the list ----

/// The rows as a `List`: the header first, then the rows (under their seasons' headings for a show), then Load more.
private struct SongList: View {
    @ObservedObject var list: LibraryListModel
    @ObservedObject var frame: FrameModel
    let actions: RowActions

    var body: some View {
        let s = list.state
        let rows = s.rows
        let last = rows.last?.key
        let view = List(selection: selection) {
            if ListHeaderView.shows(list: list, frame: frame, wide: actions.wide) {
                ListHeaderView(list: list, frame: frame, wide: actions.wide)
                    .listRowSeparator(.hidden)
            }
            if s.load == .ready {
                ForEach(Array(s.sections.enumerated()), id: \.offset) { _, section in
                    Section {
                        ForEach(section.rows, id: \.key) { row in
                            SongListRow(row: row, list: list, frame: frame, actions: actions)
                                .onAppear { if row.key == last { loadMore() } }
                                .songDrag(enabled: actions.wide && !s.canReorder) { actions.drag(row.key) }
                        }
                        .onMove(perform: s.canReorder ? { from, to in actions.move(section.rows.map(\.key), from, to) } : nil)
                    } header: {
                        if let heading = section.heading {
                            Text(heading).accessibilityIdentifier("list.season." + heading)
                        }
                    }
                }
                LoadMoreView(list: list)
                    .listRowSeparator(.hidden)
            }
            #if !APP_STORE
            if let online = list.online {
                // The search screen: Online results under the library results (not in a store build).
                OnlineResultsSection(online: online)
            }
            #endif
        }
        .listStyle(.plain)
        .editing(list.songs.selecting) { list.interactions.setSelecting(on: $0) }
        .accessibilityIdentifier("list.rows")
        if #available(iOS 16, macOS 13, *) {
            view.contextMenu(forSelectionType: String.self) { keys in
                actions.menu(keys)
            } primaryAction: { keys in
                actions.primary(keys)
            }
        } else {
            view
        }
    }

    private func loadMore() {
        let s = list.state
        if s.canLoadMore && s.moreError == nil && !s.loadingMore { list.viewModel.loadMore() }
    }

    private var selection: Binding<Set<String>> {
        Binding(get: { list.songs.selected }, set: { list.interactions.setSelected(keys: $0) })
    }
}

/// A list row: the number (the edit mode shows its checkmark instead), the cover, the title and the artist (and
/// the status), on the wide layout the album and the time too, and ⋯. On iPhone its swipe actions are the menu's
/// add (leading) and its removal (trailing).
private struct SongListRow: View {
    let row: LibraryRow
    @ObservedObject var list: LibraryListModel
    @ObservedObject var frame: FrameModel
    @Environment(\.ttColours) private var colours
    let actions: RowActions

    var body: some View {
        let selecting = list.songs.selecting
        let content = HStack(spacing: 12) {
            if !selecting {
                Text("\(row.num)")
                    .font(.caption.monospacedDigit())
                    .foregroundColor(.secondary)
                    .frame(minWidth: 24, alignment: .trailing)
            }
            CoverView(url: row.coverUrl, size: 40, headers: frame.imageHeaders, kind: row.coverKind)
            VStack(alignment: .leading, spacing: 1) {
                Text(row.title)
                    .lineLimit(1)
                    .foregroundColor(colours.songTitle(frame.state.playing, item: row.itemId))
                    #if os(macOS)
                    .onTapGesture { actions.click(row) }
                    #endif
                let sub = [row.artist, row.status ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
                if !sub.isEmpty {
                    Text(sub).font(.caption).foregroundColor(.secondary).lineLimit(1)
                }
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("list.title." + row.key)
            Spacer(minLength: 0)
            if actions.wide {
                Text(row.album).font(.callout).foregroundColor(.secondary).lineLimit(1).frame(maxWidth: 200, alignment: .leading)
            }
            if let badge = offlineBadge(row, list: list, frame: frame) {
                OfflineBadgeView(badge: badge, key: row.key)
            }
            if actions.wide {
                Text(row.time).font(.callout.monospacedDigit()).lineLimit(1).frame(minWidth: 44, alignment: .trailing)
            }
            if !selecting { MoreMenu(row: row, actions: actions) }
        }
        .greyedOut(frame.availability.greyed(itemId: row.itemId))
        .contentShape(Rectangle())
        if #available(iOS 16, macOS 13, *) {
            swipes(content)
        } else {
            // iOS 15: no list-wide menu or primary action; the row's own.
            swipes(
                content
                    .onTapGesture { if !selecting { actions.click(row) } }
                    .contextMenu { SongMenuItems(row: row, actions: actions) }
            )
        }
    }

    @ViewBuilder
    private func swipes<V: View>(_ v: V) -> some View {
        #if os(iOS)
        if list.songs.selecting {
            v
        } else {
            let entries = list.interactions.menuFor(row: row)
            let add = entries.first { e in
                guard let s = e as? SongMenuEntry.Song else { return false }
                return s.action == .request || s.action == .queue
            }
            let remove = entries.first { SongMenuItems.removes($0) }
            v.swipeActions(edge: .leading) {
                if let add {
                    Button(add.label) { actions.choose(row, add) }.tint(.accentColor)
                }
            }
            .swipeActions(edge: .trailing) {
                if let remove {
                    Button(remove.label) { actions.choose(row, remove) }.tint(.red)
                }
            }
        }
        #else
        v
        #endif
    }
}

// ---- The Shows overview ----

/// The Shows overview: the header, then one row per show (its name, "2 seasons · 14 episodes") opening its screen.
private struct ShowsList: View {
    @ObservedObject var list: LibraryListModel
    @ObservedObject var frame: FrameModel
    let wide: Bool

    var body: some View {
        List {
            ListHeaderView(list: list, frame: frame, wide: wide)
                .listRowSeparator(.hidden)
            ForEach(list.state.shows, id: \.name) { show in
                Button { frame.viewModel.navigate(route: show.route) } label: {
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(show.name).foregroundColor(.primary).lineLimit(1)
                            Text(show.detail).font(.caption).foregroundColor(.secondary)
                        }
                        Spacer(minLength: 8)
                        #if os(iOS)
                        Image(systemName: "chevron.forward")
                            .font(.footnote.weight(.semibold))
                            .foregroundColor(Color(uiColor: .tertiaryLabel))
                        #endif
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("list.show." + show.name)
            }
        }
        .listStyle(.plain)
        .accessibilityIdentifier("list.shows")
    }
}

// ---- The Select mode ----

private extension View {
    /// The system's edit mode while the shared Select mode is on (iOS: the rows' checkmarks; `set` when the system
    /// ends it). The Mac has no edit mode: its lists multi-select with Shift / Cmd.
    @ViewBuilder
    func editing(_ on: Bool, set: @escaping (Bool) -> Void) -> some View {
        #if os(iOS)
        environment(\.editMode, Binding(get: { on ? .active : .inactive }, set: { set($0.isEditing) }))
        #else
        self
        #endif
    }
}
