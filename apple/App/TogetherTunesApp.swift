import Shared
import SwiftUI

@main
struct TogetherTunesApp: App {
    /// The app's window model: one per app (the room's players belong to it, not to a window or a layout).
    @StateObject private var app: AppModel
    #if os(iOS)
    /// Hands the uploads' background session its events when the system wakes the app for them.
    @UIApplicationDelegateAdaptor(UploadsAppDelegate.self) private var delegate
    #endif
    #if TEST_BUILD && os(iOS)
    /// A test build's notice that a newer test build is uploaded (PLAN.md A12; TT_TEST_BUILD=YES only).
    @StateObject private var testBuild = TestBuildNoticeModel()
    #endif

    init() {
        // The `.playback` audio session (iOS): rooms play on with the silent switch on and in the background.
        AudioSession.configure()
        SyncDiagnostics.install()
        _app = StateObject(wrappedValue: AppModel())
        #if DEBUG && os(iOS)
        AnimationDump.startIfAsked()
        Task { @MainActor in AppearanceSwitch.startIfAsked() }
        #endif
        #if os(macOS)
        TextFieldKeys.installPassThrough()
        #endif
    }

    var body: some Scene {
        #if os(macOS)
        // One native window: a second one would be a second player in the same room.
        Window(FrameViewModel.companion.APP_NAME, id: "main") {
            root.frame(minWidth: 640, minHeight: 480)
                .onOpenURL { app.openURL($0) }
                .environment(\.discordStatus, app.discord)
                // The Discord status's first-time question (asked once, when Discord is first seen).
                .discordStatusPrompt(app.discord)
                // The mouse's back / forward buttons and the trackpad's swipe between pages (wide layout).
                .onAppear { HistoryInput.install { [weak app] in app?.frame } }
        }
        .defaultSize(width: 1280, height: 820)
        .windowToolbarStyle(.unified)
        .commands {
            SidebarCommands()
            HistoryCommands(app: app)
            PlaybackCommands(app: app)
        }
        // The Settings window (TogetherTunes > Settings…, ⌘,): the signed-in account's settings.
        Settings {
            SettingsWindowView(app: app)
                .environment(\.discordStatus, app.discord)
        }
        #else
        WindowGroup {
            root
                .onOpenURL { app.openURL($0) }
                #if TEST_BUILD
                .overlay(alignment: .top) { TestBuildBanner(model: testBuild) }
                #endif
        }
        .commands {
            SidebarToggleCommands(app: app)
            HistoryCommands(app: app)
            PlaybackCommands(app: app)
        }
        #endif
    }

    @ViewBuilder
    private var root: some View {
        #if DEBUG
        if let baseUrl = DeviceLoginCheckView.baseUrl {
            DeviceLoginCheckView(baseUrl: baseUrl)
        } else {
            RootView(app: app)
                .task { await AppLoginCheck.runIfAsked() }
        }
        #else
        RootView(app: app)
        #endif
    }
}

#if os(iOS)
/// ⌃⌘S (Toggle Sidebar) on an iPad with a keyboard, in the iPad's menu as Show Sidebar / Hide Sidebar: the wide
/// layout's sidebar (`FrameModel.sidebarHidden`). A scene command, so it doesn't depend on which column shows the
/// sidebar button. (The Mac uses the system's `SidebarCommands`.)
struct SidebarToggleCommands: Commands {
    @ObservedObject var app: AppModel

    var body: some Commands {
        CommandGroup(replacing: .sidebar) {
            if let frame = app.frame {
                SidebarToggleCommand(model: frame)
            }
        }
    }
}

private struct SidebarToggleCommand: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        Button(model.sidebarHidden ? "Show Sidebar" : "Hide Sidebar") {
            withMotion { model.sidebarHidden.toggle() }
        }
        .keyboardShortcut("s", modifiers: [.control, .command])
    }
}
#endif

#if os(iOS)
/// The app delegate's one job: the background sessions of the uploads (BackgroundUploadTransport) and of the offline
/// downloads (BackgroundDownloadTransport). When a chunk finishes while
/// the app is suspended (or was ended), the system wakes it and passes a completion handler, called once the session
/// has delivered its events (and the next chunk is on its way).
final class UploadsAppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String, completionHandler: @escaping () -> Void) {
        let transport = AppModel.uploadTransport
        if identifier == transport.identifier {
            transport.handleEvents(completion: completionHandler)
        } else if let downloads = AppModel.downloadTransport, identifier == downloads.identifier {
            downloads.handleEvents(completion: completionHandler)
        } else {
            completionHandler()
        }
    }
}
#endif
