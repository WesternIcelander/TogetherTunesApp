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
        Task { @MainActor in AppearanceSwitch.startIfAsked() }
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
        .commands {
            SidebarToggleCommands(app: app)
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
            withAnimation { model.sidebarHidden.toggle() }
        }
        .keyboardShortcut("s", modifiers: [.control, .command])
    }
}
#endif
