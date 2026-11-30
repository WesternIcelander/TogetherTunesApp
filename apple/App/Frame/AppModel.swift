import AVFoundation
import Shared
import SwiftUI
#if os(macOS)
import AppKit
#endif

/// The app's window on the shared `AppViewModel`: signing in (the debug screen's server and sign-in screens until A8),
/// the frame of the signed-in account, or the debug screen from the account menu. One per app: the room's players
/// (`players`) belong to it, not to a layout, so a size change never interrupts playback.
@MainActor
final class AppModel: ObservableObject {
    @Published private(set) var screen: AppScreen = AppScreen.Loading.shared
    /// The frame shown (nil while signing in or on the debug screen).
    @Published private(set) var frame: FrameModel?
    /// Fullscreen from the player bar's ⋯ menu (iOS: the status bar hides; macOS uses the window's own).
    @Published var fullscreen = false

    let players = AVPlatformPlayerFactory()
    /// The item page's own players (the trim preview): apart from the room's, so their picture is never the room's.
    let previews = AVPreviewPlayers()
    let viewModel: AppViewModel
    private var observer: Task<Void, Never>?

    init() {
        AudioSession.configure()
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("TogetherTunes", isDirectory: true)
        weak var weakSelf: AppModel?
        viewModel = AppViewModel(
            serverListPath: support.appendingPathComponent("servers.json").path,
            tokens: KeychainTokenStore(),
            players: players,
            canPlay: { mime in KotlinBoolean(value: AVURLAsset.isPlayableExtendedMIMEType(mime)) },
            prefs: FileKeyValueStore(dir: support.appendingPathComponent("prefs", isDirectory: true).path),
            deviceName: DebugModel.currentDeviceName(),
            onFullscreen: { weakSelf?.toggleFullscreen() },
            previews: { [previews] in previews.make() }
        )
        weakSelf = self
        observer = Task { [weak self, viewModel] in
            for await screen in viewModel.screen {
                self?.show(screen)
            }
        }
        viewModel.start()
    }

    private func show(_ screen: AppScreen) {
        if let f = screen as? AppScreen.Frame {
            if frame?.viewModel !== f.frame { frame = FrameModel(viewModel: f.frame, players: players, previews: previews) }
        } else {
            frame = nil
        }
        self.screen = screen
    }

    /// The debug screen's "Close debug screen".
    func closeDebug() { viewModel.closeDebug() }

    /// The app came to the foreground (measure the clock again).
    func onForeground() { viewModel.onForeground() }

    private func toggleFullscreen() {
        #if os(macOS)
        (NSApp.keyWindow ?? NSApp.mainWindow)?.toggleFullScreen(nil)
        #else
        fullscreen.toggle()
        #endif
    }

    deinit {
        observer?.cancel()
        viewModel.close()
    }
}

/// One frame (`FrameViewModel`) for SwiftUI: its state, the seek bar's progress and the navigation, and the headers
/// the covers load with.
@MainActor
final class FrameModel: ObservableObject {
    let viewModel: FrameViewModel
    let players: AVPlatformPlayerFactory
    /// The item page's player's factory (its picture).
    let previews: AVPreviewPlayers
    @Published private(set) var state: FrameState
    @Published private(set) var progress: PlayerProgress
    @Published private(set) var nav: NavState
    /// The account's bearer header for covers (nil until known).
    @Published private(set) var imageHeaders: [String: String]?
    /// The Add from link dialog (nil when the frame has none).
    let addLink: AddLinkModel?
    private var tasks: [Task<Void, Never>] = []

    init(viewModel: FrameViewModel, players: AVPlatformPlayerFactory, previews: AVPreviewPlayers) {
        self.viewModel = viewModel
        self.players = players
        self.previews = previews
        addLink = viewModel.addLink.map { AddLinkModel(vm: $0) }
        state = viewModel.state.value
        progress = viewModel.progress.value
        nav = viewModel.nav.state.value
        tasks.append(Task { [weak self, viewModel] in
            for await s in viewModel.state { self?.state = s }
        })
        tasks.append(Task { [weak self, viewModel] in
            for await p in viewModel.progress { self?.progress = p }
        })
        tasks.append(Task { [weak self, viewModel] in
            for await n in viewModel.nav.state { self?.nav = n }
        })
        tasks.append(Task { [weak self, viewModel] in
            let headers = (try? await viewModel.imageHeaders()) ?? [:]
            self?.imageHeaders = headers
        })
    }

    /// The screen in the middle (the wide layout's place).
    var route: Route { nav.route }

    func title(_ route: Route) -> String { viewModel.title(route: route) }

    deinit {
        for t in tasks { t.cancel() }
    }
}
