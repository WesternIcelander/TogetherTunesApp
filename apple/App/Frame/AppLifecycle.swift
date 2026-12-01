import Foundation
import Network
#if os(macOS)
import AppKit
#endif

/// Network changes and (macOS) waking from sleep (PLAN.md A9 "Lifecycle"): Wi-Fi ↔ mobile data, another Wi-Fi, back
/// online, or the Mac woke up. Each makes the room check its socket (one bound to the network that's gone is replaced
/// at once), measure the clock again and redo the sync (`AppViewModel.onNetworkChanged` / `onWake`). Coming back to the
/// foreground is `RootView`'s `scenePhase` (`onForeground`); audio route changes (Bluetooth) are `AVPlatformPlayer`'s.
@MainActor
final class AppLifecycle {
    private let monitor = NWPathMonitor()
    private var tracker = NetworkPathTracker()
    #if os(macOS)
    private var wakeObserver: NSObjectProtocol?
    #endif

    init(onNetworkChanged: @escaping @MainActor () -> Void, onWake: @escaping @MainActor () -> Void) {
        monitor.pathUpdateHandler = { [weak self] path in
            let signature = NetworkPathTracker.signature(of: path)
            Task { @MainActor in
                guard let self else { return }
                if self.tracker.update(signature) { onNetworkChanged() }
            }
        }
        monitor.start(queue: DispatchQueue(label: "io.siggi.togethertunes.network"))
        #if os(macOS)
        wakeObserver = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didWakeNotification, object: nil, queue: .main
        ) { _ in
            MainActor.assumeIsolated { onWake() }
        }
        #else
        _ = onWake // iOS: the app is suspended rather than asleep; returning is the scene becoming active
        #endif
    }

    deinit {
        monitor.cancel()
        #if os(macOS)
        if let wakeObserver { NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver) }
        #endif
    }
}

/// When the network path counts as changed: its signature (online or not, and the interfaces it may use, in order)
/// differs from the last one. The first path (the monitor reports the current one at once) is the starting point.
struct NetworkPathTracker {
    private var last: String?

    /// [signature] is the path now; true when that's a change.
    mutating func update(_ signature: String) -> Bool {
        defer { last = signature }
        guard let last else { return false }
        return last != signature
    }

    /// The parts of a path that matter for the socket: offline, or the interfaces in the order they're used.
    static func signature(of path: NWPath) -> String {
        signature(online: path.status == .satisfied, interfaces: path.availableInterfaces.map { "\($0.name):\($0.type)" })
    }

    static func signature(online: Bool, interfaces: [String]) -> String {
        online ? interfaces.joined(separator: ",") : "offline"
    }
}
