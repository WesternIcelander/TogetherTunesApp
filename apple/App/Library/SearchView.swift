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

/// The search field's dropdown for SwiftUI: the shared `SearchDropViewModel`'s state and its library rows'
/// interactions'.
@MainActor
final class SearchDropModel: ObservableObject {
    let vm: SearchDropViewModel
    @Published private(set) var state: SearchDropState
    @Published private(set) var songs: SongInteractionState
    private var tasks: [Task<Void, Never>] = []

    init(vm: SearchDropViewModel) {
        self.vm = vm
        state = vm.state.value
        songs = vm.songs.state.value
        tasks = [
            Task { [weak self, vm] in
                for await _ in vm.state { self?.state = vm.state.value }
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
        songs = vm.songs.state.value
    }

    deinit {
        for t in tasks { t.cancel() }
    }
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
            if s.extras.canSearchOnline {
                Button(OnlineSearchTexts.shared.SEARCH_ONLINE) { drop.tap { $0.seeAll() } }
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
