import Shared
import SwiftUI

// The search in SwiftUI (ui.md "Header search"; the web's `searchbox.ts`, `ytrows.ts` and the search page's online
// section), on the shared `SearchDropViewModel` and `OnlineResults`:
// - The field is the system's `.searchable`: in the toolbar on the Mac and the iPad's wide layout, in the Search
//   tab's navigation bar on iPhone (and narrow iPad windows). What the web shows in the dropdown under the header's
//   field is the field's suggestions (`searchSuggestions`, iOS 16 / macOS 13), 1 s after typing stops: Search
//   online, "Nothing found.", the library results (a tap opens the item, after the lists' wait where a double-click
//   would request it; in the Search tab's list with the cover and the song menu on a long press), what the last
//   action did, and See all results. The system closes the suggestions on every choice (the toolbar's are a menu),
//   so they can't switch to online results in place as the web's dropdown does: Search online opens the search
//   screen, whose Online results section searches by itself. Return opens the search screen. iOS 15 has no
//   suggestions: the field searches on Return.
// - The search screen is the library list of `Route.Search` (`LibraryListScreen`) with its **Online results**
//   section (`OnlineResultsSection`, `OnlineResultsPane`).
// "Open in browser" opens the watch page in the system browser (`openURL`). No service is named (CLAUDE.md).

/// The search texts (shared).
let SRT = SearchTexts.shared

/// The search field's dropdown for SwiftUI: the shared `SearchDropViewModel`'s state, its online results' and its
/// library rows' interactions'.
@MainActor
final class SearchDropModel: ObservableObject {
    let vm: SearchDropViewModel
    @Published private(set) var state: SearchDropState
    @Published private(set) var online: OnlineResultsState
    @Published private(set) var songs: SongInteractionState
    private var tasks: [Task<Void, Never>] = []

    init(vm: SearchDropViewModel) {
        self.vm = vm
        state = vm.state.value
        online = vm.online.state.value
        songs = vm.songs.state.value
        tasks = [
            Task { [weak self, vm] in
                for await _ in vm.state { self?.state = vm.state.value }
            },
            Task { [weak self, vm] in
                for await _ in vm.online.state { self?.online = vm.online.state.value }
            },
            Task { [weak self, vm] in
                for await _ in vm.songs.state { self?.songs = vm.songs.state.value }
            },
        ]
    }

    /// When a suggestion was last chosen: iOS submits the field when a suggestion is tapped, which must not also
    /// open the search screen.
    private(set) var tappedAt = Date.distantPast

    /// A suggestion was chosen: `action` on the view model.
    func tap(_ action: (SearchDropViewModel) -> Void) {
        tappedAt = Date()
        run(action)
    }

    /// Calls `action` on the view model and takes its states at once.
    func run(_ action: (SearchDropViewModel) -> Void) {
        action(vm)
        state = vm.state.value
        online = vm.online.state.value
        songs = vm.songs.state.value
    }

    deinit {
        for t in tasks { t.cancel() }
    }
}

/// The search screen's online results (`LibraryListViewModel.online`) for SwiftUI.
@MainActor
final class OnlineResultsModel: ObservableObject {
    let vm: OnlineResults
    @Published private(set) var state: OnlineResultsState
    private var task: Task<Void, Never>?

    init(vm: OnlineResults) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await _ in vm.state { self?.state = vm.state.value }
        }
    }

    func act(_ row: OnlineRow, _ action: OnlineAction) {
        vm.act(row: row, action: action)
        state = vm.state.value
    }

    deinit { task?.cancel() }
}

// ---- The field ----

extension View {
    /// The frame's search field on this view: `wide` in the toolbar, else the navigation bar's (iOS). `shown` is the
    /// query of the search screen shown ("" elsewhere); the field shows it.
    func searchField(frame: FrameModel, shown: String, wide: Bool) -> some View {
        modifier(SearchFieldModifier(frame: frame, shown: shown, wide: wide))
    }
}

private struct SearchFieldModifier: ViewModifier {
    @ObservedObject var frame: FrameModel
    let shown: String
    let wide: Bool
    @State private var text = ""
    @Environment(\.openURL) private var openURL

    func body(content: Content) -> some View {
        searchable(content)
            .onSubmit(of: .search) { enter() }
            .onAppear { text = shown }
            .onChange(of: shown) { text = $0 }
    }

    @ViewBuilder
    private func searchable(_ content: Content) -> some View {
        #if os(iOS)
        let placement: SearchFieldPlacement = wide ? .toolbar : .navigationBarDrawer(displayMode: .always)
        #else
        let placement: SearchFieldPlacement = .toolbar
        #endif
        if #available(iOS 16, macOS 13, *), let drop = frame.searchDrop {
            content
                .searchable(text: typed(drop), placement: placement, prompt: FT.SEARCH)
                .searchSuggestions { SearchSuggestions(drop: drop, frame: frame, wide: wide) }
        } else {
            content.searchable(text: $text, placement: placement, prompt: FT.SEARCH)
        }
    }

    /// The field's text; what the user types goes to the dropdown (the field showing the search shown doesn't).
    private func typed(_ drop: SearchDropModel) -> Binding<String> {
        Binding(get: { text }, set: { v in
            let t = String(v.prefix(200))
            guard t != text else { return }
            text = t
            drop.run { $0.input(newText: t) }
        })
    }

    /// Return: the marked row's watch page, or the search screen for the text.
    private func enter() {
        guard #available(iOS 16, macOS 13, *), let drop = frame.searchDrop else {
            frame.viewModel.search(q: text)
            return
        }
        // After the suggestion's own action (a tap on a suggestion submits the field too; that isn't Return).
        DispatchQueue.main.async {
            guard Date().timeIntervalSince(drop.tappedAt) > 0.6 else { return }
            var effect: SongEffect?
            drop.run { effect = $0.enter() }
            if let open = effect as? SongEffect.OpenUrl, let url = URL(string: open.url) { openURL(url) }
        }
    }
}

// ---- The suggestions (the web's dropdown) ----

@available(iOS 16, macOS 13, *)
private struct SearchSuggestions: View {
    @ObservedObject var drop: SearchDropModel
    @ObservedObject var frame: FrameModel
    let wide: Bool
    @Environment(\.openURL) private var openURL

    var body: some View {
        let s = drop.state
        // The toolbar's suggestions are a menu that doesn't change while it shows: it shows once the answer is in.
        if s.open && s.mode == .library && !(wide && s.loading) {
            // Search online: the search screen, whose Online results section searches by itself (the suggestions
            // close on every choice, on iPhone too, so the web's in-dropdown online results are that section here).
            #if !APP_STORE
            // A store build has no online search (PLAN.md A12).
            if s.canSearchOnline {
                Button(SRT.SEARCH_ONLINE) { drop.tap { $0.seeAll() } }
                    .accessibilityIdentifier("search.drop.online")
            }
            #endif
            if !s.status.isEmpty {
                line(s.status, red: false, id: "search.drop.status")
            }
            ForEach(Array(s.rows.enumerated()), id: \.element.key) { i, row in
                libraryRow(row, i)
            }
            if let error = s.error ?? drop.songs.error {
                line(error, red: true, id: "search.drop.error")
            } else if let notice = drop.songs.notice {
                line(notice, red: false, id: "search.drop.notice")
            }
            Button(SRT.SEE_ALL) { drop.tap { $0.seeAll() } }
                .accessibilityIdentifier("search.drop.all")
        }
    }

    /// A line of text: in the toolbar's suggestions (a menu: the iPad's wide layout, the Mac) a disabled item, in the
    /// Search tab's list a text.
    @ViewBuilder
    private func line(_ text: String, red: Bool, id: String) -> some View {
        if wide {
            Button(text) { drop.tap { _ in } }.accessibilityIdentifier(id)
        } else {
            Text(text).foregroundColor(red ? .red : .secondary).accessibilityIdentifier(id)
        }
    }

    /// A library result: a tap opens it (or requests it, tapped twice where that adds). In the toolbar's menu its
    /// title and artist; in the Search tab's list the cover too, and its song menu (without Select) on a long press.
    @ViewBuilder
    private func libraryRow(_ row: LibraryRow, _ index: Int) -> some View {
        if wide {
            Button {
                drop.tap { $0.clickRow(index: Int32(index)) }
            } label: {
                Text(row.title)
                if !row.subtitle.isEmpty { Text(row.subtitle) }
            }
            .accessibilityIdentifier("search.drop.row.\(index)")
        } else {
            richRow(row, index)
        }
    }

    private func richRow(_ row: LibraryRow, _ index: Int) -> some View {
        Button {
            drop.tap { $0.clickRow(index: Int32(index)) }
        } label: {
            HStack(spacing: 10) {
                CoverView(url: row.coverUrl, size: 32, headers: frame.imageHeaders, kind: row.coverKind)
                VStack(alignment: .leading, spacing: 1) {
                    Text(row.title).lineLimit(1)
                    if !row.subtitle.isEmpty {
                        Text(row.subtitle).font(.caption).foregroundColor(.secondary).lineLimit(1)
                    }
                }
            }
        }
        .contextMenu {
            let songs = drop.vm.songs
            ForEach(Array(songs.menuFor(row: row).enumerated()), id: \.offset) { i, entry in
                Button(role: SongMenuItems.removes(entry) ? .destructive : nil) { choose(row, entry) } label: {
                    Text(entry.label)
                }
                .accessibilityIdentifier("search.drop.menu.\(i)")
            }
            .onAppear {
                if !songs.linksKnown(row: row) { DispatchQueue.main.async { songs.loadLinks(row: row) } }
            }
        }
        .accessibilityIdentifier("search.drop.row.\(index)")
    }

    private func choose(_ row: LibraryRow, _ entry: SongMenuEntry) {
        let songs = drop.vm.songs
        let effect = songs.chooseFor(row: row, entry: entry, wide: wide) { route in
            frame.viewModel.navigate(route: route)
        }
        guard let effect else { return }
        switch onEnum(of: effect) {
        case .copy(let c):
            songs.copied(ok: copyToClipboard(c.text))
        case .share(let s):
            DispatchQueue.main.async { shareText(s.text) }
        case .openUrl(let o):
            if let url = URL(string: o.url) { openURL(url) }
        }
    }
}

// ---- Online results on the search screen (not in a store build, PLAN.md A12) ----

#if !APP_STORE

/// An online result on the search screen: its still (from another host, loaded without the account's headers),
/// title, "uploader · length", **Open in browser** and the actions. A double tap on the row adds it where Add to
/// Queue shows.
struct OnlineResultRow: View {
    let row: OnlineRow
    let state: OnlineResultsState
    let id: String
    let act: (OnlineAction) -> Void
    let click: () -> Void
    @Environment(\.openURL) private var openURL

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            AsyncImage(url: URL(string: row.thumbnail)) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                Color.secondary.opacity(0.18)
            }
            .frame(width: 112, height: 63)
            .clipShape(RoundedRectangle(cornerRadius: 4))
            .accessibilityHidden(true)
            .onTapGesture { click() }
            VStack(alignment: .leading, spacing: 4) {
                Text(row.title)
                    .fontWeight(.semibold)
                    .lineLimit(2)
                    .onTapGesture { click() }
                    .accessibilityIdentifier(id + ".title")
                if !row.detail.isEmpty {
                    Text(row.detail).font(.callout).foregroundColor(.secondary)
                        .accessibilityIdentifier(id + ".detail")
                }
                HStack(spacing: 8) {
                    Button(row.preview) { if let url = URL(string: row.url) { openURL(url) } }
                        .accessibilityIdentifier(id + ".open")
                    ForEach(state.actions, id: \.self) { a in
                        Button(a.label) { act(a) }
                            .disabled(a == .addToQueue && state.busy.contains(row.videoId))
                            .accessibilityIdentifier(id + "." + a.name.lowercased())
                    }
                }
                .buttonStyle(.bordered)
                .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(id)
    }
}

/// The section's heading and lines: "Searching online…" / "Nothing found online.", the error (the server's, e.g.
/// the hourly limit) and what the last action did.
private struct OnlineResultsLines: View {
    let state: OnlineResultsState

    var body: some View {
        if !state.status.isEmpty {
            Text(state.status).foregroundColor(.secondary).accessibilityIdentifier("online.status")
        }
        if let error = state.error {
            Text(error).foregroundColor(.red).accessibilityIdentifier("online.error")
        }
        if let notice = state.notice {
            Text(notice)
                .foregroundColor(state.noticeError ? .red : .secondary)
                .accessibilityIdentifier("online.notice")
        }
    }
}

/// The search screen's **Online results** as a `List` section (the narrow list).
struct OnlineResultsSection: View {
    @ObservedObject var online: OnlineResultsModel

    var body: some View {
        let s = online.state
        Section {
            OnlineResultsLines(state: s)
            ForEach(Array(s.rows.enumerated()), id: \.element.videoId) { i, row in
                OnlineResultRow(row: row, state: s, id: "online.row.\(i)",
                                act: { online.act(row, $0) }, click: { _ = online.vm.click(row: row) })
            }
        } header: {
            Text(SRT.ONLINE_RESULTS)
                .font(.title2.weight(.semibold))
                .foregroundColor(.primary)
                .textCase(nil)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("online.title")
        }
    }
}

/// The search screen's **Online results** under the wide table: the heading over its own scroll.
struct OnlineResultsPane: View {
    @ObservedObject var online: OnlineResultsModel

    var body: some View {
        let s = online.state
        VStack(alignment: .leading, spacing: 8) {
            Text(SRT.ONLINE_RESULTS)
                .font(.title2.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("online.title")
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    OnlineResultsLines(state: s)
                    ForEach(Array(s.rows.enumerated()), id: \.element.videoId) { i, row in
                        OnlineResultRow(row: row, state: s, id: "online.row.\(i)",
                                        act: { online.act(row, $0) }, click: { _ = online.vm.click(row: row) })
                        Divider()
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, 12)
    }
}
#endif
