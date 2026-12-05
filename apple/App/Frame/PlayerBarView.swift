import Shared
import SwiftUI

/// The frame's texts (shared).
let FT = FrameViewModel.companion

/// The player bar at the bottom of the wide layout (ui.md "Player bar"): the song (cover, title link, artist); the
/// controls the rights allow (previous / play-pause / next, or only the listener's mute and heart), the heart and the
/// seek bar with its times; mute (a click mutes, its context menu has Mute player / Mute only until end of song) and
/// the volume; the ⋯ menu as a native `Menu`. What it shows is the shared `FrameViewModel`'s.
struct PlayerBarView: View {
    @ObservedObject var model: FrameModel
    /// Over the Now Playing View: no bar material (the view puts it on translucent black).
    var overlay = false

    var body: some View {
        let player = model.state.player
        HStack(spacing: 16) {
            SongView(player: player, model: model)
                .frame(maxWidth: .infinity, alignment: .leading)
            VStack(spacing: 2) {
                ControlsView(player: player, vm: model.viewModel)
                SeekBarView(player: player, source: model.progress, vm: model.viewModel)
            }
            .frame(maxWidth: 560)
            .layoutPriority(1)
            VolumeView(player: player, vm: model.viewModel, model: model)
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
        .frame(minHeight: 72)
        .background(overlay ? AnyShapeStyle(Color.clear) : AnyShapeStyle(.bar))
        // A container: its parts keep their own identifiers.
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("frame.player")
    }
}

private struct SongView: View {
    let player: PlayerBarState
    let model: FrameModel

    var body: some View {
        HStack(spacing: 12) {
            CoverView(url: player.coverThumbUrl ?? player.coverUrl, size: 52, headers: model.imageHeaders, kind: player.coverKind)
            VStack(alignment: .leading, spacing: 2) {
                Button { model.viewModel.navigate(route: player.titleRoute) } label: {
                    Text(player.title).font(.body.weight(.medium)).lineLimit(1)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("pb.title")
                Text(player.artist).font(.caption).foregroundColor(.secondary).lineLimit(1)
                    .accessibilityIdentifier("pb.artist")
            }
        }
    }
}

private struct ControlsView: View {
    let player: PlayerBarState
    let vm: FrameViewModel

    var body: some View {
        HStack(spacing: 18) {
            if player.controls == .controls {
                Button { vm.previous() } label: { TTIcon(.prev, size: pbIcon) }
                    .help(FT.PREVIOUS)
                    .accessibilityLabel(FT.PREVIOUS)
                    .accessibilityIdentifier("pb.prev")
                // Siggi's play / pause is a circle: 2.56 times its neighbours (as on the web).
                Button { vm.playPause() } label: {
                    TTIcon(TTIcon.play(player.playing), size: TTIcon.playSize(pbIcon))
                }
                .help(player.playLabel)
                .accessibilityLabel(player.playLabel)
                .accessibilityIdentifier("pb.play")
                Button { vm.next() } label: { TTIcon(.next, size: pbIcon) }
                    .help(FT.NEXT)
                    .accessibilityLabel(FT.NEXT)
                    .accessibilityIdentifier("pb.next")
            }
            if player.heart {
                Button { vm.toggleLike() } label: {
                    TTHeart(liked: player.liked, size: pbIcon)
                }
                .help(player.heartLabel)
                .accessibilityLabel(player.heartLabel)
                .accessibilityIdentifier("pb.heart")
            }
        }
        .buttonStyle(.borderless)
        // Siggi's icons in the text colour, as on the web (the heart sets its own).
        .foregroundColor(.primary)
        .frame(minHeight: 28)
    }
}

/// The seek bar: the only part of the bar that observes the position (redrawn on every tick while playing).
private struct SeekBarView: View {
    let player: PlayerBarState
    @ObservedObject var source: ProgressModel
    let vm: FrameViewModel
    /// Where the knob is while it is dragged (the room isn't told until it is let go).
    @State private var dragging: Double?

    var body: some View {
        let progress = source.progress
        let duration = max(progress.durationMs, 1)
        HStack(spacing: 8) {
            Text(progress.position).font(.caption2.monospacedDigit()).foregroundColor(.secondary)
                .accessibilityIdentifier("pb.pos")
            Slider(
                value: Binding(
                    get: { dragging ?? min(max(progress.positionMs, 0), duration) },
                    set: { dragging = $0 }
                ),
                in: 0...duration,
                onEditingChanged: { editing in
                    if !editing, let d = dragging {
                        vm.seek(positionMs: d)
                        dragging = nil
                    }
                }
            )
            .disabled(!player.canSeek)
            .controlSize(.small)
            .accessibilityLabel(FT.POSITION)
            .accessibilityIdentifier("pb.seek")
            Text(progress.duration).font(.caption2.monospacedDigit()).foregroundColor(.secondary)
                .accessibilityIdentifier("pb.dur")
        }
    }
}

private struct VolumeView: View {
    let player: PlayerBarState
    let vm: FrameViewModel
    let model: FrameModel

    var body: some View {
        HStack(spacing: 8) {
            // Play on several devices: the devices button, left of mute as on the web (it holds the system's picker).
            DevicesButton(model: model, size: pbIcon, id: "pb.devices")
            // A click mutes or unmutes; the context menu (right-click, long press) has the two mute choices.
            Button { vm.toggleMute() } label: {
                TTIcon(TTIcon.speaker(player.muted), size: pbIcon)
                    .foregroundColor(player.muted ? .accentColor : .primary)
                    .frame(minWidth: 22)
            }
            .buttonStyle(.borderless)
            .help(player.muteHint)
            .accessibilityLabel(player.muteLabel)
            .accessibilityIdentifier("pb.mute")
            .contextMenu {
                ForEach(player.muteMenu, id: \.self) { kind in
                    Button(kind.label) { vm.muteMenu(kind: kind) }
                }
            }
            Slider(
                value: Binding(get: { Double(player.volume) }, set: { vm.setVolume(slider: Int32($0.rounded())) }),
                in: 0...100
            )
            .controlSize(.small)
            .frame(maxWidth: 130)
            .accessibilityLabel(FT.VOLUME)
            .accessibilityIdentifier("pb.volume")
            // Where the sound goes (AirPlay, Bluetooth): the system's own picker; in the devices list while there is one.
            if player.devices == nil {
                RoutePickerView(size: pbIcon)
                    .accessibilityIdentifier("pb.route")
            }
            PlayerMenuView(player: player, vm: vm)
        }
    }
}

/// The ⋯ menu: Audio Only, Requests-only mode, Show QR code, Now Playing View, Fullscreen (by the shared state).
struct PlayerMenuView: View {
    let player: PlayerBarState
    let vm: FrameViewModel

    var body: some View {
        Menu {
            ForEach(player.menu, id: \.kind) { item in
                if let checked = item.checked?.boolValue {
                    Toggle(item.label, isOn: Binding(get: { checked }, set: { vm.menu(kind: item.kind, on: KotlinBoolean(value: $0)) }))
                        .disabled(!item.enabled)
                        .help(item.hint ?? "")
                } else {
                    Button(item.label) { vm.menu(kind: item.kind, on: nil) }
                        .disabled(!item.enabled)
                        .help(item.hint ?? "")
                }
            }
        } label: {
            TTIcon(.more, size: pbIcon).foregroundColor(.primary)
        }
        .menuStyle(.borderlessButton)
        #if os(macOS)
        .menuIndicator(.hidden)
        #endif
        .fixedSize()
        .help(FT.MORE)
        .accessibilityLabel(FT.MORE)
        .accessibilityIdentifier("pb.menu")
    }
}

/// The player bar's icons (previous, next, heart, mute, ⋯); play / pause is `TTIcon.playSize` of it.
let pbIcon: CGFloat = 18
