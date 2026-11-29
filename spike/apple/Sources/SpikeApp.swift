import AVFoundation
import SwiftUI

/// Sync spike (throwaway): follows a room's timeline with AVPlayer and shows the drift.
/// Launch arguments (read through UserDefaults): `-baseUrl http://127.0.0.1:PORT -user alice -password … [-room testroom] [-correct NO]`.
@main
struct SpikeApp: App {
    @StateObject private var loop: SyncLoop = {
        let d = UserDefaults.standard
        let follower = RoomFollower(
            baseUrl: d.string(forKey: "baseUrl") ?? "http://127.0.0.1:18080",
            username: d.string(forKey: "user") ?? "alice",
            password: d.string(forKey: "password") ?? "alice-test-password",
            room: d.string(forKey: "room") ?? "testroom")
        let correct = d.object(forKey: "correct") == nil || d.bool(forKey: "correct")
        return SyncLoop(follower: follower, correct: correct)
    }()

    var body: some Scene {
        WindowGroup {
            VStack(alignment: .leading, spacing: 8) {
                PlayerLayerView(player: loop.player)
                    .aspectRatio(16.0 / 9.0, contentMode: .fit)
                    .background(Color.black)
                Text(loop.debugText)
                    .font(.system(.body, design: .monospaced))
                    .padding(12)
                Spacer()
            }
            .onAppear { loop.start() }
        }
    }
}

func spikeLog(_ line: String) {
    #if os(iOS)
    let tag = "ios"
    #else
    let tag = "macos"
    #endif
    print("SPIKE[\(tag)] \(line)")
    fflush(stdout)
}
