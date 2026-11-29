import SwiftUI

@main
struct TogetherTunesApp: App {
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
