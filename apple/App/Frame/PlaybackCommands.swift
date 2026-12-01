#if os(macOS)
import AppKit
#endif
import Shared
import SwiftUI

/// The Controls menu (the Mac's menu bar; on an iPad with a keyboard the menu shown by holding ⌘, and the menu bar of
/// iPadOS 26), like the player bar and by the same rights: Play / Pause (Space), Next (⌘→), Previous (⌘←), Volume Up
/// (⌘↑), Volume Down (⌘↓), Mute (⌥⌘↓) (the shared `PlaybackKeys`), and the ⋯ menu's items. The room decides; the server
/// enforces every rule.
struct PlaybackCommands: Commands {
    @ObservedObject var app: AppModel

    var body: some Commands {
        CommandMenu(PlaybackKeys.shared.MENU) {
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

    /// One playback key's item: its label (Play or Pause, Mute or Unmute), shortcut, and whether it does anything now.
    private func key(_ k: PlaybackKey, _ player: PlayerBarState, _ shortcut: KeyEquivalent, _ mods: EventModifiers) -> some View {
        Button(PlaybackKeys.shared.label(key: k, player: player)) { _ = model.viewModel.playbackKey(key: k) }
            .keyboardShortcut(shortcut, modifiers: mods)
            .disabled(!PlaybackKeys.shared.enabled(key: k, player: player))
            .accessibilityIdentifier("controls." + k.name)
    }

    var body: some View {
        let player = model.state.player
        key(.playPause, player, .space, [])
        key(.next, player, .rightArrow, .command)
        key(.previous, player, .leftArrow, .command)
        Divider()
        key(.volumeUp, player, .upArrow, .command)
        key(.volumeDown, player, .downArrow, .command)
        key(.mute, player, .downArrow, [.command, .option])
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

#if os(macOS)
/// While a text field is being typed in, the menu's keys (Space, ⌘← / ⌘→, ⌘↑ / ⌘↓) belong to the field: they go
/// straight to it instead of to the menu (a space in the search field never pauses the room). (On an iPad the system
/// gives text input the priority over a key command itself.)
enum TextFieldKeys {
    static func installPassThrough() {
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
