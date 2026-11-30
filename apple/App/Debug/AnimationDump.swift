#if DEBUG
import Foundation
import os
#if os(iOS)
import UIKit
#endif

/// Debug builds only, for the UI tests: with the launch argument `-dumpAnimations` the app lists every running layer
/// animation once a second, so a test that sees XCUITest's "never idle" stall can tell what keeps animating. The list
/// is the value of an invisible accessibility element `debug.animations` (iOS) and goes to the log (subsystem
/// `io.siggi.togethertunes`, category `animations`) whenever it changes.
enum AnimationDump {
    /// One running animation of a layer.
    struct Animation: Equatable {
        var key: String
        var className: String
        /// The key path a property animation changes (nil for others).
        var keyPath: String?
        var duration: Double
        var repeatCount: Float
    }

    /// A layer with running animations.
    struct Entry: Equatable {
        /// The class of the view that owns the layer (the nearest one up the layer tree).
        var viewClass: String
        /// The layer's own class when it isn't the view's layer (a sublayer of the view).
        var layerClass: String?
        /// The nearest accessibility identifier above the layer, if any.
        var accessibilityId: String?
        var animations: [Animation]
    }

    static let identifier = "debug.animations"
    static let argument = "-dumpAnimations"

    static var enabled: Bool { ProcessInfo.processInfo.arguments.contains(argument) }

    /// The list as text: one line per layer, "none" without any.
    static func format(_ entries: [Entry]) -> String {
        if entries.isEmpty { return "none" }
        return entries.map { e in
            var line = e.viewClass
            if let layer = e.layerClass { line += " (" + layer + ")" }
            line += " [" + (e.accessibilityId ?? "-") + "]: "
            line += e.animations.map(format).joined(separator: "; ")
            return line
        }.joined(separator: "\n")
    }

    static func format(_ a: Animation) -> String {
        var s = a.key + "=" + a.className
        if let path = a.keyPath { s += "(" + path + ")" }
        s += " " + (a.duration.isInfinite || a.duration >= 1e9 ? "inf" : String(format: "%.2f", a.duration)) + "s"
        let r = a.repeatCount
        // UIKit's "forever" is often `Float.greatestFiniteMagnitude` (no Int holds it).
        let repeats = r.isInfinite || r >= 1e9 ? "inf" : (r == r.rounded() ? String(Int(r)) : String(format: "%.2f", r))
        s += " repeat " + repeats
        return s
    }

    static let log = Logger(subsystem: "io.siggi.togethertunes", category: "animations")

    #if os(iOS)
    @MainActor private static var timer: Timer?
    @MainActor private static var lastLogged = ""

    /// Starts the once-a-second dump when the launch argument asks for it.
    static func startIfAsked() {
        guard enabled else { return }
        Task { @MainActor in
            guard timer == nil else { return }
            timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in
                Task { @MainActor in refresh() }
            }
        }
    }

    @MainActor
    private static func refresh() {
        let windows = UIApplication.shared.connectedScenes
            .compactMap { $0 as? UIWindowScene }
            .flatMap { $0.windows }
        var entries: [Entry] = []
        for window in windows {
            collect(window.layer, in: window, into: &entries)
        }
        let text = format(entries)
        for window in windows {
            let view = window.subviews.compactMap { $0 as? DumpView }.first ?? {
                let v = DumpView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
                window.addSubview(v)
                return v
            }()
            view.accessibilityValue = text
            if window.subviews.last !== view { window.bringSubviewToFront(view) }
        }
        if text != lastLogged {
            lastLogged = text
            log.info("animations:\n\(text, privacy: .public)")
        }
    }

    private static func collect(_ layer: CALayer, in window: UIWindow, into entries: inout [Entry]) {
        if layer.delegate is DumpView { return }
        if let keys = layer.animationKeys(), !keys.isEmpty {
            let animations = keys.compactMap { key -> Animation? in
                guard let a = layer.animation(forKey: key) else { return nil }
                return Animation(
                    key: key,
                    className: String(describing: type(of: a)),
                    keyPath: (a as? CAPropertyAnimation)?.keyPath,
                    duration: a.duration,
                    repeatCount: a.repeatCount
                )
            }
            let owner = owningView(of: layer)
            let ownLayer = owner?.layer === layer
            entries.append(Entry(
                viewClass: owner.map { String(describing: type(of: $0)) } ?? "?",
                layerClass: ownLayer ? nil : String(describing: type(of: layer)),
                accessibilityId: accessibilityId(above: layer, owner: owner, in: window),
                animations: animations
            ))
        }
        for sub in layer.sublayers ?? [] {
            collect(sub, in: window, into: &entries)
        }
    }

    private static func owningView(of layer: CALayer) -> UIView? {
        var l: CALayer? = layer
        while let current = l {
            if let view = current.delegate as? UIView { return view }
            l = current.superlayer
        }
        return nil
    }

    /// The nearest identifier up the view tree, else the smallest identified accessibility element (SwiftUI's are
    /// not views) whose frame holds the layer's centre.
    private static func accessibilityId(above layer: CALayer, owner: UIView?, in window: UIWindow) -> String? {
        var v = owner
        while let view = v {
            if let id = view.accessibilityIdentifier, !id.isEmpty { return id }
            v = view.superview
        }
        let center = window.layer.convert(CGPoint(x: layer.bounds.midX, y: layer.bounds.midY), from: layer)
        let point = window.convert(center, to: nil)
        var best: (id: String, area: CGFloat)?
        func visit(_ element: Any, depth: Int) {
            guard depth < 40 else { return }
            if let obj = element as? NSObject {
                if let ident = (obj as? UIAccessibilityIdentification)?.accessibilityIdentifier, !ident.isEmpty {
                    let frame = obj.accessibilityFrame
                    if frame.contains(point) {
                        let area = frame.width * frame.height
                        if best == nil || area < best!.area { best = (ident, area) }
                    }
                }
                if let children = obj.accessibilityElements {
                    for c in children { visit(c, depth: depth + 1) }
                } else if let view = obj as? UIView {
                    for c in view.subviews where !(c is DumpView) { visit(c, depth: depth + 1) }
                }
            }
        }
        visit(window, depth: 0)
        return best?.id
    }

    /// The invisible element that carries the list (no touches, no layer animations of its own).
    private final class DumpView: UIView {
        override init(frame: CGRect) {
            super.init(frame: frame)
            isUserInteractionEnabled = false
            alpha = 0.02
            isAccessibilityElement = true
            accessibilityIdentifier = AnimationDump.identifier
            accessibilityLabel = "animations"
        }

        required init?(coder: NSCoder) { fatalError("not used") }
    }
    #endif
}
#endif
