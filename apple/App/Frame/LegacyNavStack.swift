#if os(iOS)
import Shared
import SwiftUI
import UIKit

// iOS 15's navigation stack for one narrow tab (iOS 16+ uses `NavigationStack`). SwiftUI's `NavigationView` on iOS 15
// can't follow a back stack kept elsewhere without hidden `NavigationLink`s, which are unreliable there (pushes of
// several screens, links popping right back), so the tab's stack is a `UINavigationController` (UIKit, the same on
// every iOS version): one hosting controller per entry of the shared Navigator's stack, kept in sync both ways. A
// change of the shared stack pushes or pops with the system's animation (instantly while the tab is hidden or when it
// just came to the front, as the system does for tab switches); a pop by the user (the edge swipe, interactive) goes
// back in the shared stack. Each screen keeps its own SwiftUI `NavigationView` (its large title, toolbar and search
// field as before on iOS 15, where a hosting controller doesn't hand them to a UIKit navigation bar), so the UIKit bar
// is hidden and the screen's bar slides with it; its back button is the screen's own (`narrow.back`).

/// One tab's stack as a `UINavigationController` (see above).
struct LegacyNavStack<Screen: View>: UIViewControllerRepresentable {
    /// The tab's stack (the shared Navigator's), its first screen first.
    let entries: [NavEntry]
    /// This tab is the one shown.
    let shown: Bool
    /// The screen of an entry at its index in the stack.
    let screen: (NavEntry, Int) -> Screen
    /// The user went back by themselves (the edge swipe): `count` screens are left.
    let popped: (Int) -> Void
    /// The accessibility identifier of the stack's debug marker (debug builds' UI tests read its value: the screens and
    /// whether the last change animated).
    let id: String

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UINavigationController {
        let nav = UINavigationController()
        nav.setNavigationBarHidden(true, animated: false)
        nav.delegate = context.coordinator
        // The edge swipe's recognizer exists once the view has loaded.
        nav.loadViewIfNeeded()
        context.coordinator.nav = nav
        context.coordinator.takeBackGestures()
        #if DEBUG
        // For the UI tests: an invisible element with the stack's last change ("2 animated").
        let marker = UIView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        marker.isAccessibilityElement = true
        marker.accessibilityIdentifier = id
        marker.isUserInteractionEnabled = false
        nav.view.addSubview(marker)
        context.coordinator.marker = marker
        #endif
        context.coordinator.sync(nav, animated: false)
        return nav
    }

    func updateUIViewController(_ nav: UINavigationController, context: Context) {
        let c = context.coordinator
        c.parent = self
        // Animated only while the tab was and is in front (not when a tab switch brings it, like the system).
        let animated = c.wasShown && shown && nav.view.window != nil && !context.transaction.disablesAnimations
        c.wasShown = shown
        c.sync(nav, animated: animated)
    }

    final class Coordinator: NSObject, UINavigationControllerDelegate, UIGestureRecognizerDelegate {
        var parent: LegacyNavStack
        var wasShown = false
        weak var nav: UINavigationController?
        #if DEBUG
        weak var marker: UIView?
        #endif
        /// How many screens the last sync left (a pop below that was the user's).
        private var synced = 0
        /// A sync came during a transition: it runs when the transition ends.
        private var pending = false

        init(_ parent: LegacyNavStack) {
            self.parent = parent
            wasShown = parent.shown
        }

        /// The view controllers for the shared stack: the ones there kept while they show the same screen (a new
        /// query on the search screen on top keeps its screen, as `NavigationStack` does), new ones above.
        func sync(_ nav: UINavigationController, animated: Bool) {
            takeBackGestures()
            if nav.transitionCoordinator != nil {
                pending = true
                return
            }
            let entries = parent.entries
            let current = nav.viewControllers.compactMap { $0 as? EntryHostingController }
            var vcs: [UIViewController] = []
            var reusing = true
            for (i, entry) in entries.enumerated() {
                if reusing, i < current.count, Self.sameScreen(current[i].entry, entry, top: i == entries.count - 1 && i == current.count - 1) {
                    let vc = current[i]
                    vc.entry = entry
                    vc.rootView = AnyView(parent.screen(entry, i))
                    vcs.append(vc)
                } else {
                    reusing = false
                    let vc = EntryHostingController(entry: entry, rootView: AnyView(parent.screen(entry, i)))
                    vcs.append(vc)
                }
            }
            synced = vcs.count
            let changed = vcs.count != nav.viewControllers.count || zip(vcs, nav.viewControllers).contains { $0 !== $1 }
            if changed {
                nav.setViewControllers(vcs, animated: animated)
                #if DEBUG
                marker?.accessibilityValue = "\(vcs.count) " + (animated ? "animated" : "instant")
                #endif
            }
        }

        private static func sameScreen(_ a: NavEntry, _ b: NavEntry, top: Bool) -> Bool {
            if a == b { return true }
            guard top, let sa = a as? NavEntry.Screen, let sb = b as? NavEntry.Screen else { return false }
            return sa.route is Route.Search && sb.route is Route.Search
        }

        func navigationController(_ nav: UINavigationController, didShow viewController: UIViewController, animated: Bool) {
            let n = nav.viewControllers.count
            if n < synced {
                // The user went back (the edge swipe): the shared stack follows, and its change syncs again.
                synced = n
                pending = false
                parent.popped(n)
                return
            }
            if pending {
                pending = false
                sync(nav, animated: false)
            }
        }

        /// With the bar hidden UIKit's own delegate turns the edge swipe off: ours allows it above the first screen.
        /// iOS 26+ also goes back with a swipe anywhere on the content (only when this stack is forced on there).
        func takeBackGestures() {
            guard let nav else { return }
            if let edge = nav.interactivePopGestureRecognizer, edge.delegate !== self { edge.delegate = self }
            if #available(iOS 26, *), let content = nav.interactiveContentPopGestureRecognizer, content.delegate !== self {
                content.delegate = self
            }
        }

        func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
            guard let nav else { return false }
            return nav.viewControllers.count > 1 && nav.transitionCoordinator == nil
        }

        private func isPop(_ g: UIGestureRecognizer, of nav: UINavigationController) -> Bool {
            if g === nav.interactivePopGestureRecognizer { return true }
            if #available(iOS 26, *), g === nav.interactiveContentPopGestureRecognizer { return true }
            return false
        }

        /// The screens' own gestures (a row's swipe actions, scrolling) wait until the edge swipe has failed (it fails
        /// at once away from the edge), as UIKit arranges for its own stacks: a screen's nearest navigation controller
        /// is its own `NavigationView`'s, whose edge swipe never begins.
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldBeRequiredToFailBy other: UIGestureRecognizer) -> Bool {
            guard let nav, isPop(gestureRecognizer, of: nav), let view = other.view else { return false }
            return view.isDescendant(of: nav.view)
        }
    }
}

/// A screen of the stack: the hosting controller of one entry.
final class EntryHostingController: UIHostingController<AnyView> {
    var entry: NavEntry

    init(entry: NavEntry, rootView: AnyView) {
        self.entry = entry
        super.init(rootView: rootView)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("not used") }
}

/// The narrow layout uses the iOS 15 stack (`LegacyNavStack`): before iOS 16, or (debug builds, for the UI tests) with
/// the launch argument `-legacyNavStack` on newer systems.
enum LegacyNavStackChoice {
    static let argument = "-legacyNavStack"

    static var used: Bool {
        if #available(iOS 16, *) {
            #if DEBUG
            return ProcessInfo.processInfo.arguments.contains(argument)
            #else
            return false
            #endif
        }
        return true
    }
}
#endif
