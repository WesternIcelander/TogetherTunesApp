import SwiftUI

@main
struct TogetherTunesApp: App {
    init() {
        // The `.playback` audio session (iOS): rooms play on with the silent switch on and in the background.
        AudioSession.configure()
    }

    var body: some Scene {
        WindowGroup {
            #if DEBUG
            if let baseUrl = DeviceLoginCheckView.baseUrl {
                DeviceLoginCheckView(baseUrl: baseUrl)
            } else {
                PlaceholderView()
                    .task { await AppLoginCheck.runIfAsked() }
            }
            #else
            PlaceholderView()
            #endif
        }
    }
}
