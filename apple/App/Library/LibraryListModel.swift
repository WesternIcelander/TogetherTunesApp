import Shared
import SwiftUI
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// The library lists' texts (shared).
let LT = LibraryListViewModel.companion
/// The song interactions' texts (shared).
let ST = SongInteractions.companion

/// One library list for SwiftUI: the shared `LibraryListViewModel` of `route` (from the frame's `LibraryLists`, which
/// keeps only the list shown), its state and its song interactions' state. A screen that shows again (a tab chosen
/// again, a pop back to it) takes the list's view model again: when another list was shown in between, that is a
/// new one and the list loads again, as on the web.
@MainActor
final class LibraryListModel: ObservableObject {
    let route: Route
    private let lists: LibraryLists
    private(set) var viewModel: LibraryListViewModel
    @Published private(set) var state: LibraryListState
    @Published private(set) var songs: SongInteractionState
    #if !APP_STORE
    /// The search screen's Online results (`Route.Search` with a query), else nil.
    @Published private(set) var online: OnlineResultsModel?
    #endif
    /// The list's "Available offline" switch (an own playlist or Liked Songs; PLAN.md A10), else nil.
    @Published private(set) var offlineToggle: OfflineToggle?
    /// The items of the account's offline playlists, for the rows' badges.
    @Published private(set) var offlineItems: [String: OfflineItemStatus] = [:]
    private var tasks: [Task<Void, Never>] = []

    /// `route` must be a library list (`isLibraryList`).
    init(lists: LibraryLists, route: Route, viewModel: LibraryListViewModel) {
        self.lists = lists
        self.route = route
        self.viewModel = viewModel
        state = viewModel.state.value
        songs = viewModel.songs.state.value
        #if !APP_STORE
        online = viewModel.extras.online.map { OnlineResultsModel(vm: $0) }
        #endif
        observe()
    }

    /// The screen shows (again): the list kept for its route.
    func appear() {
        guard let vm = lists.list(route: route), vm !== viewModel else { return }
        viewModel = vm
        state = vm.state.value
        songs = vm.songs.state.value
        #if !APP_STORE
        online = vm.extras.online.map { OnlineResultsModel(vm: $0) }
        #endif
        observe()
    }

    var interactions: SongInteractions { viewModel.songs }

    /// The list has a section of this build's own under its rows (the search screen's other results).
    var hasExtraSection: Bool {
        #if APP_STORE
        false
        #else
        online != nil
        #endif
    }

    /// The list's header has this build's own action.
    var hasExtraAction: Bool {
        #if APP_STORE
        false
        #else
        state.extras.addLink != nil
        #endif
    }

    /// The row with `key`, if the list has it.
    func row(_ key: String) -> LibraryRow? { state.rows.first { $0.key == key } }

    private func observe() {
        for t in tasks { t.cancel() }
        let vm = viewModel
        offlineToggle = vm.availableOffline.value
        offlineItems = vm.offlineItems.value
        tasks = [
            Task { [weak self] in
                for await s in vm.state { self?.state = s }
            },
            Task { [weak self] in
                for await s in vm.songs.state { self?.songs = s }
            },
            Task { [weak self] in
                for await t in vm.availableOffline { self?.offlineToggle = t }
            },
            Task { [weak self] in
                for await i in vm.offlineItems { self?.offlineItems = i }
            },
        ]
    }

    deinit {
        for t in tasks { t.cancel() }
    }
}

/// The modifier keys held now (a click's Shift / Ctrl / Cmd on the Mac; none on iOS, where touch multi-selects in
/// the Select mode).
func currentMods() -> Mods {
    #if os(macOS)
    let f = NSEvent.modifierFlags
    return Mods(shift: f.contains(.shift), ctrl: f.contains(.control), meta: f.contains(.command))
    #else
    return Mods.companion.NONE
    #endif
}

/// Copies `text` to the system clipboard; whether that worked.
func copyToClipboard(_ text: String) -> Bool {
    #if os(iOS)
    UIPasteboard.general.string = text
    return true
    #else
    NSPasteboard.general.clearContents()
    return NSPasteboard.general.setString(text, forType: .string)
    #endif
}

/// The system's share sheet with `text` (a link), from code (a menu's Share…): the activity view over the frontmost view
/// controller on iOS, the sharing picker at the middle of the key window on the Mac.
func shareText(_ text: String) {
    #if os(iOS)
    presentShareSheet(text)
    #else
    guard let view = (NSApp.keyWindow ?? NSApp.mainWindow)?.contentView else { return }
    let picker = NSSharingServicePicker(items: [text])
    picker.show(relativeTo: NSRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1), of: view, preferredEdge: .minY)
    #endif
}
