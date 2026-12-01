#if DEBUG && os(iOS)
import UIKit

/// Debug builds only, for the UI tests: with the launch argument `-appearanceSwitch` every window gets a tiny,
/// nearly invisible button `debug.appearance` at its leading edge, half way down (the top corner is the status bar's), that switches the windows between light and
/// dark (`overrideUserInterfaceStyle`) while the app runs, the way the app's Appearance setting will (A8). XCUITest's
/// `XCUIDevice.appearance` doesn't switch the simulator's appearance (seen on iOS 27.2), so `IconsUITests` uses this.
@MainActor
enum AppearanceSwitch {
    static let identifier = "debug.appearance"
    static let argument = "-appearanceSwitch"
    private static var timer: Timer?

    static func startIfAsked() {
        guard ProcessInfo.processInfo.arguments.contains(argument), timer == nil else { return }
        timer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { _ in
            Task { @MainActor in attach() }
        }
    }

    private static var windows: [UIWindow] {
        UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap { $0.windows }
    }

    private static func attach() {
        for window in windows where !window.subviews.contains(where: { $0 is SwitchButton }) {
            let b = SwitchButton(frame: CGRect(x: 0, y: window.bounds.midY - 12, width: 24, height: 24))
            b.autoresizingMask = [.flexibleTopMargin, .flexibleBottomMargin]
            b.addAction(UIAction { _ in toggle() }, for: .touchUpInside)
            window.addSubview(b)
        }
        for window in windows {
            if let b = window.subviews.first(where: { $0 is SwitchButton }), window.subviews.last !== b {
                window.bringSubviewToFront(b)
            }
        }
    }

    fileprivate static func toggle() {
        let dark = windows.first?.traitCollection.userInterfaceStyle != .dark
        for w in windows { w.overrideUserInterfaceStyle = dark ? .dark : .light }
        for case let b as SwitchButton in windows.flatMap(\.subviews) { b.accessibilityValue = dark ? "dark" : "light" }
    }

    private final class SwitchButton: UIButton {
        override init(frame: CGRect) {
            super.init(frame: frame)
            alpha = 0.02
            isAccessibilityElement = true
            accessibilityIdentifier = AppearanceSwitch.identifier
            accessibilityLabel = "appearance"
        }

        required init?(coder: NSCoder) { fatalError("not used") }

        override func accessibilityActivate() -> Bool {
            AppearanceSwitch.toggle()
            return true
        }
    }
}
#endif
