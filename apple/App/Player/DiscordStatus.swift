#if os(macOS)
import AppKit
import Shared
import SwiftUI

/// The Discord status on the Mac (PLAN.md A9): the shared `PresenceController` on Discord's IPC socket in `$TMPDIR`
/// (`MacDiscordStatus`, the `macosMain` transport), fed with what the frame shown is heard playing
/// (`FrameViewModel.presence`; no frame, i.e. signed out, clears it). The first time Discord is seen while the device
/// setting was never set, the main window asks once (`DiscordStatusPrompt`, a native alert); after that only the
/// Settings switch (Preferences) changes it. Quitting closes the connection, which clears the status on Discord's side.
/// The texts are the shared `DiscordStatusLabels`.
@MainActor
final class DiscordStatusModel: ObservableObject {
    let controller: PresenceController
    /// The per-device setting (never set, on, off).
    @Published private(set) var setting: PresenceSetting
    /// The first-time question is to be shown.
    @Published private(set) var prompt = false
    /// Discord is connected (the handshake was accepted).
    @Published private(set) var connected = false
    private var tasks: [Task<Void, Never>] = []
    private var frame: FrameViewModel?
    private var frameTask: Task<Void, Never>?
    private var followed = false

    /// The model on this build's application ID and the real Discord; nil when the build has none.
    static func start(prefs: KeyValueStore) -> DiscordStatusModel? {
        MacDiscordStatus.shared.start(store: prefs).map { DiscordStatusModel(controller: $0) }
    }

    init(controller: PresenceController) {
        self.controller = controller
        setting = controller.setting.value
        prompt = controller.prompt.value.boolValue
        connected = controller.connected.value.boolValue
        tasks.append(Task { [weak self, controller] in
            for await s in controller.setting { self?.setting = s }
        })
        tasks.append(Task { [weak self, controller] in
            for await p in controller.prompt { self?.prompt = p.boolValue }
        })
        tasks.append(Task { [weak self, controller] in
            for await c in controller.connected { self?.connected = c.boolValue }
        })
    }

    /// Follows `frame`'s status (nil: no frame, the status is cleared).
    func follow(_ frame: FrameViewModel?) {
        if followed, frame === self.frame { return }
        followed = true
        frameTask?.cancel()
        frameTask = nil
        self.frame = frame
        guard let frame else {
            controller.show(activity: nil)
            return
        }
        controller.show(activity: frame.presence.value)
        frameTask = Task { [weak self, controller] in
            for await a in frame.presence {
                guard let self, self.frame === frame else { return }
                controller.show(activity: a)
            }
        }
    }

    /// The Settings switch: on only when switched on (never set counts as off here).
    var enabled: Bool {
        get { setting == .on }
        set { controller.setEnabled(on: newValue) }
    }

    /// The question's answer: "Show" (true) or "Don't show" (false).
    func answerPrompt(_ show: Bool) { controller.answerPrompt(show: show) }

    /// Stops (the app quits): closes the connection.
    func close() {
        frameTask?.cancel()
        for t in tasks { t.cancel() }
        tasks = []
        controller.close()
    }
}

/// The Discord model, given to the window and the Settings scene (nil: no Discord status in this build).
private struct DiscordStatusKey: EnvironmentKey {
    static let defaultValue: DiscordStatusModel? = nil
}

extension EnvironmentValues {
    var discordStatus: DiscordStatusModel? {
        get { self[DiscordStatusKey.self] }
        set { self[DiscordStatusKey.self] = newValue }
    }
}

extension View {
    /// The first-time question on this view (the main window), when the build has a Discord status.
    @ViewBuilder
    func discordStatusPrompt(_ model: DiscordStatusModel?) -> some View {
        if let model {
            modifier(DiscordStatusPrompt(model: model))
        } else {
            self
        }
    }
}

/// The first-time question as a native alert: "Show" switches the status on, "Don't show" (also Escape) off.
private struct DiscordStatusPrompt: ViewModifier {
    @ObservedObject var model: DiscordStatusModel

    func body(content: Content) -> some View {
        content.alert(
            DiscordStatusLabels.shared.PROMPT_TITLE,
            // The alert closes only through its buttons, which answer it.
            isPresented: Binding(get: { model.prompt }, set: { _ in })
        ) {
            Button(DiscordStatusLabels.shared.SHOW) { model.answerPrompt(true) }
                .keyboardShortcut(.defaultAction)
            Button(DiscordStatusLabels.shared.DONT_SHOW, role: .cancel) { model.answerPrompt(false) }
        } message: {
            Text(DiscordStatusLabels.shared.HINT)
        }
    }
}

/// Settings → Preferences: "Show what's playing on Discord" with its hint (this Mac's own setting).
struct DiscordStatusSection: View {
    @Environment(\.discordStatus) private var model

    var body: some View {
        if let model {
            DiscordStatusToggle(model: model)
        }
    }
}

private struct DiscordStatusToggle: View {
    @ObservedObject var model: DiscordStatusModel

    var body: some View {
        Section {
            Toggle(DiscordStatusLabels.shared.SETTING, isOn: Binding(get: { model.enabled }, set: { model.enabled = $0 }))
                .accessibilityIdentifier("settings.discord") // not-ui: an accessibility identifier
        } footer: {
            Text(DiscordStatusLabels.shared.HINT)
        }
    }
}
#endif
