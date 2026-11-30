#if os(macOS)
import AppKit
import Shared
import SwiftUI

/// The menu bar's Controls menu (macOS), like the player bar and by the same rights: Play / Pause (Space), Next
/// (⌘→), Previous (⌘←), Volume Up (⌘↑), Volume Down (⌘↓), Mute (⌥⌘↓), and the ⋯ menu's items. The room decides; the
/// server enforces every rule.
struct PlaybackCommands: Commands {
    @ObservedObject var app: AppModel

    var body: some Commands {
        CommandMenu(PlaybackKeys.MENU) {
            if let frame = app.frame {
                PlaybackMenuItems(model: frame)
            } else {
                Button(FT.PLAY) {}.disabled(true)
            }
        }
    }
}

/// The menu's items for one frame.
private struct PlaybackMenuItems: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        let player = model.state.player
        let controls = player.controls == .controls && player.hasRoom
        Button(player.playLabel) { model.viewModel.playPause() }
            .keyboardShortcut(.space, modifiers: [])
            .disabled(!controls)
        Button(FT.NEXT) { model.viewModel.next() }
            .keyboardShortcut(.rightArrow, modifiers: .command)
            .disabled(!controls)
        Button(FT.PREVIOUS) { model.viewModel.previous() }
            .keyboardShortcut(.leftArrow, modifiers: .command)
            .disabled(!controls)
        Divider()
        Button(PlaybackKeys.VOLUME_UP) { model.viewModel.setVolume(slider: min(100, player.volume + PlaybackKeys.VOLUME_STEP)) }
            .keyboardShortcut(.upArrow, modifiers: .command)
        Button(PlaybackKeys.VOLUME_DOWN) { model.viewModel.setVolume(slider: max(0, player.volume - PlaybackKeys.VOLUME_STEP)) }
            .keyboardShortcut(.downArrow, modifiers: .command)
        Button(player.muteLabel) { model.viewModel.toggleMute() }
            .keyboardShortcut(.downArrow, modifiers: [.command, .option])
        ForEach(player.muteMenu, id: \.self) { kind in
            Button(kind.label) { model.viewModel.muteMenu(kind: kind) }
        }
        if player.heart {
            Divider()
            Button(player.heartLabel) { model.viewModel.toggleLike() }
        }
        if !player.menu.isEmpty {
            Divider()
            ForEach(player.menu, id: \.kind) { item in
                if let checked = item.checked?.boolValue {
                    Toggle(item.label, isOn: Binding(get: { checked }, set: { model.viewModel.menu(kind: item.kind, on: KotlinBoolean(value: $0)) }))
                        .disabled(!item.enabled)
                } else {
                    Button(item.label) { model.viewModel.menu(kind: item.kind, on: nil) }
                        .disabled(!item.enabled)
                }
            }
        }
    }
}

/// The Controls menu's own texts.
enum PlaybackKeys {
    static let MENU = "Controls"
    static let VOLUME_UP = "Increase Volume"
    static let VOLUME_DOWN = "Decrease Volume"
    static let VOLUME_STEP: Int32 = 10

    /// While a text field is being typed in, the menu's keys (Space, ⌘← / ⌘→, ⌘↑ / ⌘↓) belong to the field: they
    /// go straight to it instead of to the menu (a space in the search field never pauses the room).
    static func installTextFieldPassThrough() {
        guard monitor == nil else { return }
        monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { event in
            guard let window = event.window, window.firstResponder is NSTextView, isMenuKey(event) else { return event }
            window.firstResponder?.keyDown(with: event)
            return nil
        }
    }

    private static var monitor: Any?

    private static func isMenuKey(_ event: NSEvent) -> Bool {
        let mods = event.modifierFlags.intersection([.command, .option, .control, .shift])
        switch event.keyCode {
        case 49: return mods.isEmpty // Space
        case 123, 124, 125, 126: return mods == .command || mods == [.command, .option] // ← → ↓ ↑
        default: return false
        }
    }
}
#endif
