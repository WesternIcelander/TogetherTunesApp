import Foundation
import Network
import Shared
#if os(macOS)
import AppKit
#else
import AVFoundation
#endif

/// Network changes and (macOS) waking from sleep (PLAN.md A9 "Lifecycle"): Wi-Fi ↔ mobile data, another Wi-Fi, back
/// online, or the Mac woke up. Each makes the room check its socket (one bound to the network that's gone is replaced
/// at once), measure the clock again and redo the sync (`AppViewModel.onNetworkChanged` / `onWake`). Coming back to the
/// foreground is `RootView`'s `scenePhase` (`onForeground`); audio route changes (Bluetooth) are `AVPlatformPlayer`'s for
/// its output latency. iOS: the route change that took the sound's output away (`.oldDeviceUnavailable`: headphones
/// unplugged, Bluetooth or AirPlay gone) goes to the shared frame (`AppViewModel.audioRouteChanged`), which decides what
/// stops (PLAN.md A12); every other reason is reported as `.other`, which the frame ignores.
@MainActor
final class AppLifecycle {
    private let monitor = NWPathMonitor()
    private var tracker = NetworkPathTracker()
    #if os(macOS)
    private var wakeObserver: NSObjectProtocol?
    #else
    private var routeObserver: NSObjectProtocol?
    #endif

    init(
        onNetworkChanged: @escaping @MainActor () -> Void,
        onWake: @escaping @MainActor () -> Void,
        onAudioRoute: @escaping @MainActor (AudioRouteChange) -> Void = { _ in }
    ) {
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
        // On the main queue, so the decision lands before the sync engine's next look at the players (AVPlayer has
        // paused by itself; the engine would start it again out of the speaker).
        routeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification, object: AVAudioSession.sharedInstance(), queue: .main
        ) { note in
            let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            let change = AudioRoutes.change(reason: raw.flatMap(AVAudioSession.RouteChangeReason.init(rawValue:)))
            SyncDiagnostics.player("route change reason=\(raw.map(String.init) ?? "?") -> \(change == .outputGone ? "output gone" : "other")")
            MainActor.assumeIsolated { onAudioRoute(change) }
        }
        #if DEBUG || TT_TEST_HOOKS
        AudioRoutes.installTestHook()
        #endif
        #endif
    }

    deinit {
        monitor.cancel()
        #if os(macOS)
        if let wakeObserver { NSWorkspace.shared.notificationCenter.removeObserver(wakeObserver) }
        #else
        if let routeObserver { NotificationCenter.default.removeObserver(routeObserver) }
        #endif
    }
}

#if os(iOS)
/// iOS audio route changes as the shared frame takes them.
enum AudioRoutes {
    /// A route change's reason: the old output gone is `.outputGone` (the sound would move to the speaker); anything
    /// else (something connected, a category or override change, a wake) is `.other`.
    static func change(reason: AVAudioSession.RouteChangeReason?) -> AudioRouteChange {
        reason == .oldDeviceUnavailable ? .outputGone : .other
    }

    #if DEBUG || TT_TEST_HOOKS
    /// The Darwin notification that fakes the headphones going away (the simulator has none to unplug):
    /// `xcrun simctl spawn booted notifyutil -p io.siggi.togethertunes.test.outputGone`.
    static let testNotification = "io.siggi.togethertunes.test.outputGone"
    private static var hookInstalled = false

    /// Debug and test-hook builds: the Darwin notification posts a route change with reason `.oldDeviceUnavailable`,
    /// which goes through the same observers as a real one.
    static func installTestHook() {
        if hookInstalled { return }
        hookInstalled = true
        CFNotificationCenterAddObserver(
            CFNotificationCenterGetDarwinNotifyCenter(), nil,
            { _, _, _, _, _ in
                DispatchQueue.main.async { AudioRoutes.postOutputGone() }
            },
            testNotification as CFString, nil, .deliverImmediately
        )
    }

    /// Posts a route change as AVAudioSession does when the headphones are unplugged.
    static func postOutputGone() {
        NotificationCenter.default.post(
            name: AVAudioSession.routeChangeNotification,
            object: AVAudioSession.sharedInstance(),
            userInfo: [AVAudioSessionRouteChangeReasonKey: AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue]
        )
    }
    #endif
}
#endif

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
