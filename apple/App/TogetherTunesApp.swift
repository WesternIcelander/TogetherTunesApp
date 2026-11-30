import Shared
import SwiftUI

@main
struct TogetherTunesApp: App {
    /// The app's window model: one per app (the room's players belong to it, not to a window or a layout).
    @StateObject private var app: AppModel

    init() {
        // The `.playback` audio session (iOS): rooms play on with the silent switch on and in the background.
        AudioSession.configure()
        _app = StateObject(wrappedValue: AppModel())
        #if DEBUG && os(iOS)
        AnimationDump.startIfAsked()
        #endif
        #if os(macOS)
        PlaybackKeys.installTextFieldPassThrough()
        #endif
    }

    var body: some Scene {
        #if os(macOS)
        // One native window: a second one would be a second player in the same room.
        Window(FrameViewModel.companion.APP_NAME, id: "main") {
            root.frame(minWidth: 640, minHeight: 480)
        }
        .defaultSize(width: 1280, height: 820)
        .windowToolbarStyle(.unified)
        .commands {
            SidebarCommands()
            PlaybackCommands(app: app)
        }
        #else
        WindowGroup {
            root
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
