#if os(macOS)
import AppKit
#endif
import Shared
import SwiftUI

// Back and Forward on the wide layout (the app has no browser around it): the toolbar's two buttons (a click goes one
// screen, holding them shows the screens they can go to), the Go menu with ⌘[ / ⌘] (the Mac's menu bar; an iPad with a
// keyboard), and on the Mac the mouse's back and forward buttons and the trackpad's swipe between pages. The shared
// `Navigator`'s wide history decides; the narrow layout has its own back button and gestures.

extension FrameModel {
    /// The wide layout shows (the narrow one has its own back button).
    var wideShown: Bool { !nav.narrow }

    /// Back on the wide layout; false: nowhere to go.
    @discardableResult
    func historyBack() -> Bool {
        guard wideShown else { return false }
        var went = false
        run { went = $0.back(narrow: false) }
        return went
    }

    /// Forward on the wide layout; false: nowhere to go.
    @discardableResult
    func historyForward() -> Bool {
        guard wideShown else { return false }
        var went = false
        run { went = $0.forward() }
        return went
    }
}

/// The toolbar's Back and Forward buttons (chevrons: Siggi has no icons for them), disabled when there's nowhere to go.
struct HistoryButtonsView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        HistoryButton(model: model, forward: false)
        HistoryButton(model: model, forward: true)
    }
}

/// One of the two: a click goes one screen; holding it (a long press on the iPad) shows the menu of the screens it can
/// go to, the nearest first, as a browser's does.
private struct HistoryButton: View {
    @ObservedObject var model: FrameModel
    let forward: Bool

    var body: some View {
        let history = model.state.history
        let label = forward ? history.forwardLabel : history.backLabel
        let enabled = forward ? model.nav.canGoForward : model.nav.canGoBack
        Menu {
            ForEach(model.viewModel.historyMenu(forward: forward), id: \.steps) { entry in
                Button(entry.label) { model.run { _ = $0.go(steps: entry.steps) } }
            }
        } label: {
            Label(label, systemImage: forward ? "chevron.forward" : "chevron.backward")
        } primaryAction: {
            if forward { model.historyForward() } else { model.historyBack() }
        }
        .menuIndicator(.hidden)
        .disabled(!enabled)
        .help(label)
        .accessibilityLabel(label)
        .accessibilityIdentifier(forward ? "frame.forward" : "frame.back")
    }
}

/// The Go menu (the Mac's menu bar, like Finder's; on an iPad with a keyboard the menu shown by holding ⌘): Back (⌘[)
/// and Forward (⌘]). ⌘← / ⌘→ stay Previous / Next in the Controls menu (`PlaybackCommands`), as in the Mac's music app.
struct HistoryCommands: Commands {
    @ObservedObject var app: AppModel

    var body: some Commands {
        CommandMenu(FT.GO_MENU) {
            if let frame = app.frame {
                HistoryMenuItems(model: frame)
            } else {
                Button(FT.HISTORY_BACK) {}.disabled(true)
                Button(FT.HISTORY_FORWARD) {}.disabled(true)
            }
        }
    }
}

private struct HistoryMenuItems: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        let history = model.state.history
        Button(history.backLabel) { model.historyBack() }
            .keyboardShortcut("[", modifiers: .command)
            .disabled(!model.wideShown || !model.nav.canGoBack)
            .accessibilityIdentifier("go.back")
        Button(history.forwardLabel) { model.historyForward() }
            .keyboardShortcut("]", modifiers: .command)
            .disabled(!model.wideShown || !model.nav.canGoForward)
            .accessibilityIdentifier("go.forward")
    }
}

#if os(macOS)
/// The mouse's back and forward buttons (buttons 4 and 5: `buttonNumber` 3 and 4) and the trackpad's swipe between
/// pages go back and forward on the wide layout. The swipe is AppKit's `.swipe` event, which comes for the three-finger
/// swipe (System Settings > Trackpad > More Gestures > Swipe between pages: three fingers, or two or three). The
/// two-finger swipe arrives as horizontal scrolling and would need AppKit's scroll-event swipe tracking
/// (`trackSwipeEvent`) against the middle's own scroll views: not done.
@MainActor
enum HistoryInput {
    private static var monitor: Any?

    static func install(frame: @escaping @MainActor () -> FrameModel?) {
        guard monitor == nil else { return }
        monitor = NSEvent.addLocalMonitorForEvents(matching: [.otherMouseDown, .swipe]) { event in
            guard let model = frame(), let forward = direction(of: event) else { return event }
            let went = forward ? model.historyForward() : model.historyBack()
            return went ? nil : event
        }
    }

    /// Where [event] goes: true forward, false back, nil: not a back / forward event.
    nonisolated static func direction(of event: NSEvent) -> Bool? {
        switch event.type {
        case .otherMouseDown:
            switch event.buttonNumber {
            case 3: return false
            case 4: return true
            default: return nil
            }
        case .swipe:
            // A swipe to the right (deltaX > 0) goes back, to the left forward, as in the system's browser.
            if event.deltaX > 0 { return false }
            if event.deltaX < 0 { return true }
            return nil
        default:
            return nil
        }
    }
}
#endif
