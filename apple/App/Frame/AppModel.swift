import AVFoundation
import Shared
import SwiftUI
#if os(macOS)
import AppKit
#endif

/// The app's window on the shared `AppViewModel`: signing in (the servers and accounts screen), the frame of the
/// account in use (with Servers and accounts as a sheet over it), or the debug screen from the account menu. One per app: the room's players
/// (`players`) belong to it, not to a layout, so a size change never interrupts playback.
@MainActor
final class AppModel: ObservableObject {
    @Published private(set) var screen: AppScreen = AppScreen.Loading.shared
    /// The frame shown (nil while signing in or on the debug screen).
    @Published private(set) var frame: FrameModel?
    /// Fullscreen from the player bar's ⋯ menu (iOS: the status bar hides; macOS uses the window's own).
    @Published var fullscreen = false
    /// The account's accent colour, heart colours and logo (applied to everything drawn, `ttAppearance()`).
    @Published private(set) var appearance: AppearancePrefs = AppearancePrefs.companion.DEFAULT
    /// Servers and accounts shows as a sheet over the frame (the account menu's).
    @Published private(set) var serversOpen = false
    /// Why a link the system handed over couldn't be opened (an alert until dismissed).
    @Published private(set) var linkMessage: String?
    /// The servers and accounts screen (the sign-in, and the sheet).
    let servers: ServersModel

    /// The uploads' chunks go over a background session, which the system carries on while the app is suspended (the
    /// app delegate hands it the session's events when the system wakes the app for them).
    static let uploadTransport = BackgroundUploadTransport(
        identifier: (Bundle.main.bundleIdentifier ?? "io.siggi.togethertunes") + ".uploads",
        background: true
    )

    #if os(iOS)
    /// Offline playlists' downloads go over a background session, which the system carries on while the app is
    /// suspended (PLAN.md A10; the app delegate hands it the session's events). macOS downloads while the app runs.
    static let downloadTransport: BackgroundDownloadTransport? = BackgroundDownloadTransport(
        identifier: (Bundle.main.bundleIdentifier ?? "io.siggi.togethertunes") + ".downloads",
        background: true
    )
    #else
    static let downloadTransport: BackgroundDownloadTransport? = nil
    #endif

    let players = AVPlatformPlayerFactory()
    /// The item page's own players (the trim preview): apart from the room's, so their picture is never the room's.
    let previews = AVPreviewPlayers()
    let viewModel: AppViewModel
    #if os(macOS)
    /// The Discord status (PLAN.md A9; nil when this build has no Discord application ID).
    let discord: DiscordStatusModel?
    private var terminateObserver: NSObjectProtocol?
    #endif
    private var observer: Task<Void, Never>?
    private var appearanceObserver: Task<Void, Never>?
    private var serversObserver: Task<Void, Never>?
    private var linkObserver: Task<Void, Never>?
    /// Network changes and waking from sleep (macOS): the room checks its socket and redoes the sync.
    private var lifecycle: AppLifecycle?

    /// The app's data folder, `Application Support/io.siggi.togethertunes` (shared `AppleFolders`, the one place that
    /// names it; never the 2016 TogetherTunes's `Application Support/TogetherTunes`): servers, prefs, offline
    /// databases and pinned media.
    static var supportDirectory: URL {
        URL(fileURLWithPath: AppleFolders.shared.supportDir, isDirectory: true)
    }

    init() {
        AudioSession.configure()
        let support = AppModel.supportDirectory
        weak var weakSelf: AppModel?
        // This device's own preferences (the listen choices, the volume, the Discord status setting).
        let prefs = FileKeyValueStore(dir: support.appendingPathComponent("prefs", isDirectory: true).path)
        viewModel = AppViewModel(
            serverListPath: support.appendingPathComponent("servers.json").path,
            tokens: KeychainTokenStore(),
            players: players,
            canPlay: { mime in KotlinBoolean(value: AVURLAsset.isPlayableExtendedMIMEType(mime)) },
            prefs: prefs,
            deviceName: DebugModel.currentDeviceName(),
            onFullscreen: { weakSelf?.toggleFullscreen() },
            previews: { [previews] in previews.make() },
            uploadTransport: AppModel.uploadTransport,
            // The offline databases, one per server and account (PLAN.md A10).
            offlineDatabases: OfflineDatabases(
                dir: support.appendingPathComponent("Offline", isDirectory: true).path,
                drivers: NativeOfflineDriverFactory()
            ),
            // Their media: pinned in Application Support/io.siggi.togethertunes/Media, cached in
            // Caches/io.siggi.togethertunes/Media.
            offlineMedia: MediaStores.companion.forPlatform(platform: MediaPlatform()),
            // Metered or not (NWPathMonitor), for the downloads.
            networkMonitor: AppleNetworkMonitor(),
            mediaTransport: AppModel.downloadTransport
        )
        servers = ServersModel(viewModel: viewModel.servers)
        #if os(macOS)
        discord = DiscordStatusModel.start(prefs: prefs)
        #endif
        weakSelf = self
        #if os(macOS)
        // Quitting closes Discord's connection, which clears the status there.
        terminateObserver = NotificationCenter.default.addObserver(
            forName: NSApplication.willTerminateNotification, object: nil, queue: .main
        ) { _ in
            MainActor.assumeIsolated { weakSelf?.discord?.close() }
        }
        #endif
        observer = Task { [weak self, viewModel] in
            for await screen in viewModel.screen {
                self?.show(screen)
            }
        }
        appearanceObserver = Task { [weak self, viewModel] in
            for await p in viewModel.appearance {
                self?.appearance = p
            }
        }
        serversObserver = Task { [weak self, viewModel] in
            for await open in viewModel.serversOpen {
                self?.serversOpen = open.boolValue
            }
        }
        linkObserver = Task { [weak self, viewModel] in
            for await m in viewModel.linkMessage {
                self?.linkMessage = m
            }
        }
        viewModel.start()
        lifecycle = AppLifecycle(
            onNetworkChanged: { weakSelf?.viewModel.onNetworkChanged() },
            onWake: { weakSelf?.viewModel.onWake() },
            // The headphones went away (iOS): the shared frame decides what stops (PLAN.md A12).
            onAudioRoute: { weakSelf?.viewModel.audioRouteChanged(change: $0) }
        )
    }

    /// Closes the Servers and accounts sheet.
    func closeServers() { viewModel.closeServers() }

    /// A `togethertunes://` link opened in another app (`onOpenURL`; PLAN.md A9 "Links into the app"). The sign-in's
    /// redirect is ignored (ASWebAuthenticationSession has it).
    func openURL(_ url: URL) { viewModel.openExternalLink(link: url.absoluteString) }

    /// The link alert's OK.
    func dismissLinkMessage() { viewModel.dismissLinkMessage() }

    private func show(_ screen: AppScreen) {
        if let f = screen as? AppScreen.Frame {
            if frame?.viewModel !== f.frame { frame = FrameModel(viewModel: f.frame, players: players, previews: previews) }
        } else {
            frame = nil
        }
        // The lock screen and Control Center follow the frame shown (cleared without one).
        SystemMediaControls.shared.follow(frame?.viewModel)
        #if os(macOS)
        // So does the Discord status.
        discord?.follow(frame?.viewModel)
        #endif
        self.screen = screen
    }

    /// The debug screen's "Close debug screen".
    func closeDebug() { viewModel.closeDebug() }

    /// The app came to the foreground: the room checks its socket, measures the clock again and redoes the sync.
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
        appearanceObserver?.cancel()
        serversObserver?.cancel()
        linkObserver?.cancel()
        viewModel.close()
    }
}

/// The seek bar's position (`FrameViewModel.progress`, about every 250 ms while something plays), apart from
/// `FrameModel` so that only the views that draw it (the player bar's seek bar, Now Playing's) observe it: in
/// `FrameModel` every tick redrew every view observing the frame, the lists' rows among them (as Compose's
/// `ProgressReader`).
@MainActor
final class ProgressModel: ObservableObject {
    @Published fileprivate(set) var progress: PlayerProgress

    init(_ progress: PlayerProgress) { self.progress = progress }
}

/// One frame (`FrameViewModel`) for SwiftUI: its state and the navigation, and the headers the covers load with.
/// Observed by most of the frame's views, so it publishes only what changed (an equal state assigned again would
/// redraw them all).
@MainActor
final class FrameModel: ObservableObject {
    let viewModel: FrameViewModel
    let players: AVPlatformPlayerFactory
    /// The item page's player's factory (its picture).
    let previews: AVPreviewPlayers
    @Published private(set) var state: FrameState
    /// The seek bar's position, for the views that draw it only.
    let progress: ProgressModel
    @Published private(set) var nav: NavState
    /// The room list and New Room's form (the shared `RoomsViewModel`).
    @Published private(set) var rooms: RoomsState
    /// The last New Room focus request (`RoomsState.focusCreate`) the Rooms screen acted on.
    var handledFocusCreate: Int32 = 0
    /// The account's bearer header for covers (nil until known).
    @Published private(set) var imageHeaders: [String: String]?
    /// What can play on this device now (PLAN.md A10): offline, the lists grey out songs without a local copy, and
    /// the rows' cached badges read its local copies.
    @Published private(set) var availability: Availability
    #if !APP_STORE
    /// The Add from link dialog (nil when the frame has none).
    let addLink: AddLinkModel?
    #endif
    /// The search field's dropdown (nil when the frame has none).
    let searchDrop: SearchDropModel?
    /// The uploads: their box and questions (nil when the frame has none).
    let uploads: UploadsModel?
    /// The user settings (nil when the frame has none).
    let settings: SettingsModel?
    /// The Encodes screen (nil when the frame has none).
    let encodes: EncodesModel?
    /// Administration (nil when the frame has none).
    let admin: AdminModel?
    /// The document picker shows while set ("+ Upload files", the room view's Upload files).
    @Published var filePick: FilePick?
    /// Whether the wide layout's sidebar (Library | Rooms) is hidden: the frame's own state rather than the split
    /// view's, so the sidebar button, ⌃⌘S and the Mac's View menu share it, and a wide → narrow → wide switch keeps
    /// what the user chose.
    @Published var sidebarHidden = false
    private var tasks: [Task<Void, Never>] = []

    init(viewModel: FrameViewModel, players: AVPlatformPlayerFactory, previews: AVPreviewPlayers) {
        self.viewModel = viewModel
        self.players = players
        self.previews = previews
        #if !APP_STORE
        addLink = viewModel.extras.addLink.map { AddLinkModel(vm: $0) }
        #endif
        searchDrop = viewModel.searchDrop.map { SearchDropModel(vm: $0) }
        uploads = viewModel.uploads.map { UploadsModel(vm: $0) }
        settings = viewModel.settings.map { SettingsModel(vm: $0) }
        encodes = viewModel.encodes.map { EncodesModel(vm: $0) }
        admin = viewModel.admin.map { AdminModel(vm: $0) }
        state = viewModel.state.value
        progress = ProgressModel(viewModel.progress.value)
        nav = viewModel.nav.state.value
        rooms = viewModel.roomsList.state.value
        availability = viewModel.availability.value
        handledFocusCreate = rooms.focusCreate
        tasks.append(Task { [weak self, viewModel] in
            // The newest state, not the one emitted: `roomsRun` may already have taken a newer one (a typed
            // character must not be undone by an older emission arriving late).
            for await _ in viewModel.roomsList.state { self?.setRooms(viewModel.roomsList.state.value) }
        })
        tasks.append(Task { [weak self, viewModel] in
            for await _ in viewModel.state { self?.setState(viewModel.state.value) }
        })
        let source = progress
        tasks.append(Task { [viewModel, source] in
            for await p in viewModel.progress where p != source.progress { source.progress = p }
        })
        tasks.append(Task { [weak self, viewModel] in
            for await n in viewModel.nav.state where n != self?.nav { self?.nav = n }
        })
        tasks.append(Task { [weak self, viewModel] in
            for await a in viewModel.availability where a != self?.availability { self?.availability = a }
        })
        tasks.append(Task { [weak self, viewModel] in
            let headers = (try? await viewModel.imageHeaders()) ?? [:]
            self?.imageHeaders = headers
        })
    }

    /// The screen in the middle (the wide layout's place).
    var route: Route { nav.route }

    func title(_ route: Route) -> String { viewModel.title(route: route) }

    /// Calls `action` on the room list and takes its state at once (a typed field keeps its text and cursor).
    func roomsRun(_ action: (RoomsViewModel) -> Void) {
        action(viewModel.roomsList)
        setRooms(viewModel.roomsList.state.value)
    }

    /// Calls `action` on the frame and takes its state at once.
    func run(_ action: (FrameViewModel) -> Void) {
        action(viewModel)
        setState(viewModel.state.value)
    }

    // The flows' newest value is taken after each emission (and after `run`), so the same state often comes twice.
    private func setState(_ s: FrameState) {
        if s !== state && s != state { state = s }
    }

    private func setRooms(_ r: RoomsState) {
        if r !== rooms && r != rooms { rooms = r }
    }

    deinit {
        for t in tasks { t.cancel() }
    }
}
