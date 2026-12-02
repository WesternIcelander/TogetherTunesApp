import Shared
import SwiftUI
#if os(iOS)
import UIKit
#else
import AppKit
#endif

// The offline parts of the lists and the frame (PLAN.md A10 "Offline UI"): a playlist's "Available offline" switch
// with its video option and download progress (in the list's header), the rows' offline / cached badges, rows greyed
// out while offline when their song isn't on the device, and the offline banner under the toolbar / navigation bar.
// The texts and rules are the shared `OfflineRules` and `ConnectionState`'s (the Compose screens draw the same).

/// The offline switch's and badges' texts (shared).
let OR = OfflineRules.shared

/// The "Available offline" switch of an own playlist or Liked Songs, its "Videos too" option and its progress while on.
struct OfflineSwitchView: View {
    let toggle: OfflineToggle
    let list: LibraryListModel

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            // One switch per line (the narrow header has no room for both side by side), the switch at the line's end.
            Toggle(OR.AVAILABLE_OFFLINE, isOn: Binding(get: { toggle.on }, set: { on in
                list.viewModel.setAvailableOffline(on: on, video: toggle.video)
            }))
            .accessibilityIdentifier("list.offline.switch")
            if toggle.on {
                Toggle(OR.VIDEO, isOn: Binding(get: { toggle.video }, set: { list.viewModel.setOfflineVideo(video: $0) }))
                    #if os(macOS)
                    .toggleStyle(.checkbox)
                    #endif
                    .accessibilityIdentifier("list.offline.video")
            }
            if toggle.on {
                if let text = OR.progressText(status: toggle.status) {
                    Text(text)
                        .font(.caption)
                        .foregroundColor(.secondary)
                        .accessibilityIdentifier("list.offline.progress")
                }
                if let p = OR.progress(status: toggle.status) {
                    ProgressView(value: min(max(Double(p.floatValue), 0), 1))
                        .accessibilityIdentifier("list.offline.bar")
                }
            }
        }
        .frame(maxWidth: 360, alignment: .leading)
        .padding(.top, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("list.offline")
    }
}

/// A row's badge ("Offline", "42 %", "Cached", …): its offline playlists' status, else a cached copy; nil: none.
@MainActor
func offlineBadge(_ row: LibraryRow, list: LibraryListModel, frame: FrameModel) -> OfflineBadge? {
    OR.badge(itemId: row.itemId, items: list.offlineItems, local: frame.availability.local)
}

/// A row's small badge.
struct OfflineBadgeView: View {
    let badge: OfflineBadge
    let key: String
    @Environment(\.ttColours) private var colours

    var body: some View {
        let (bg, fg) = colors
        Text(badge.label)
            .font(.caption2.weight(.medium))
            .lineLimit(1)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .foregroundColor(fg)
            .background(RoundedRectangle(cornerRadius: 5).fill(bg))
            .accessibilityLabel(badge.description_)
            .accessibilityIdentifier("list.badge." + key)
    }

    private var colors: (Color, Color) {
        switch badge.kind {
        case .offline: return (colours.accent.opacity(0.16), colours.accent)
        case .downloading, .waiting: return (Color.secondary.opacity(0.16), .primary)
        case .unavailable: return (Color.red.opacity(0.14), .red)
        case .cached: return (.clear, .secondary)
        }
    }
}

extension View {
    /// Greyed out while offline when `row`'s song isn't on the device (it can't be played or queued).
    @ViewBuilder
    func greyedOut(_ greyed: Bool) -> some View {
        if greyed {
            opacity(0.38).accessibilityValue(LocalAvailabilityKt.NOT_ON_DEVICE)
        } else {
            self
        }
    }
}

// ---- The offline banner ----

/// The offline banner (PLAN.md A10 "Offline detection"): "You're offline. Playing what's on this device." while the
/// server can't be reached (after a few seconds), and the room's line while its fork plays ("Reconnecting…" /
/// "Waiting for the connection…") with "Switch to alone mode". Nothing while online and the room is live. VoiceOver
/// reads a new line out (the web's polite live region).
struct ConnectionBannerView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        if let c = model.state.connection, c.banner || c.roomText != nil {
            VStack(alignment: .leading, spacing: 6) {
                if c.banner {
                    Text(c.bannerText).accessibilityIdentifier("frame.offline.text")
                }
                if let room = c.roomText {
                    HStack(spacing: 12) {
                        Text(room).accessibilityIdentifier("frame.offline.room")
                        if c.switchToAlone {
                            Button(c.switchToAloneLabel) { model.run { $0.switchToAlone() } }
                                .buttonStyle(.bordered)
                                .controlSize(.small)
                                .accessibilityIdentifier("frame.offline.switchToAlone")
                        }
                    }
                }
            }
            .font(.callout)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .background(.bar)
            .overlay(alignment: .bottom) { Divider() }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("frame.offline")
            .onAppear { announce(Self.spoken(c)) }
            .onChange(of: Self.spoken(c)) { announce($0) }
        }
    }

    private static func spoken(_ c: ConnectionState) -> String {
        [c.banner ? c.bannerText : nil, c.roomText].compactMap { $0 }.joined(separator: " ")
    }
}

/// Reads `text` out with VoiceOver (a polite announcement).
func announce(_ text: String) {
    guard !text.isEmpty else { return }
    #if os(iOS)
    UIAccessibility.post(notification: .announcement, argument: text)
    #else
    if let window = NSApp.keyWindow ?? NSApp.mainWindow {
        NSAccessibility.post(element: window, notification: .announcementRequested, userInfo: [
            .announcement: text,
            .priority: NSAccessibilityPriorityLevel.medium.rawValue,
        ])
    }
    #endif
}

extension View {
    /// The offline banner above this view (under the toolbar or the navigation bar).
    func connectionBanner(_ model: FrameModel) -> some View {
        safeAreaInset(edge: .top, spacing: 0) { ConnectionBannerView(model: model) }
    }
}
