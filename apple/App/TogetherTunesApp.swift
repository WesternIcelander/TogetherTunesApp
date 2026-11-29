import SwiftUI

@main
struct TogetherTunesApp: App {
    var body: some Scene {
        WindowGroup {
            PlaceholderView()
                #if DEBUG
                .task { await AppLoginCheck.runIfAsked() }
                #endif
        }
    }
}
