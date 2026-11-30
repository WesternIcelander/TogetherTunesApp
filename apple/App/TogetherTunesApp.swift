import SwiftUI

@main
struct TogetherTunesApp: App {
    init() {
        // The `.playback` audio session (iOS): rooms play on with the silent switch on and in the background.
        AudioSession.configure()
    }

    var body: some Scene {
        // Until A4's frame: the A3 debug screen (add a server, sign in, pick a room, listen with the debug overlay).
        WindowGroup {
            #if DEBUG
            if let baseUrl = DeviceLoginCheckView.baseUrl {
                DeviceLoginCheckView(baseUrl: baseUrl)
            } else {
                DebugScreenView()
                    .task { await AppLoginCheck.runIfAsked() }
            }
            #else
            DebugScreenView()
            #endif
        }
    }
}
