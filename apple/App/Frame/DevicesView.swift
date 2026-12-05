import Shared
import SwiftUI

/// Play on several devices (ui.md "Play on several devices"; the web's frame.ts `#wireDevices`): the devices button
/// beside the media controls (the wide player bar, left of mute; the narrow Now Playing screen, right of the controls)
/// and its list: "Play on several devices at once", the system's picker for where the sound goes (AirPlay, Bluetooth;
/// while this device plays), then one row per device with its name, "This device" or the room under it, and a check
/// (it plays) or a dash (this device plays, but in another window). A popover on the iPad and the Mac; on the iPhone the
/// popover becomes a sheet. Everything it shows and does is the shared `FrameViewModel`'s.
struct DevicesButton: View {
    @ObservedObject var model: FrameModel
    var size: CGFloat
    let id: String
    @State private var shown = false

    var body: some View {
        if let devices = model.state.player.devices {
            Button { shown = true } label: {
                TTIcon(.deviceSelector, size: size).frame(minWidth: size + 4, minHeight: size + 4)
            }
            .buttonStyle(.borderless)
            .foregroundColor(.primary)
            .help(devices.title)
            .accessibilityLabel(devices.title)
            .accessibilityIdentifier(id)
            .popover(isPresented: $shown) {
                DevicesListView(model: model)
            }
        }
    }
}

/// The list in the popover (or sheet): read from the model, so it follows the server's `devices` messages while open.
private struct DevicesListView: View {
    @ObservedObject var model: FrameModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let devices = model.state.player.devices
        let content = VStack(alignment: .leading, spacing: 0) {
            #if os(iOS)
            if UIDevice.current.userInterfaceIdiom == .phone {
                HStack {
                    Text(devices?.title ?? "").font(.headline)
                    Spacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 16)
                .padding(.bottom, 4)
            }
            #endif
            if let d = devices {
                Toggle(d.multiLabel, isOn: Binding(get: { d.multiOutput }, set: { on in model.viewModel.setMultiOutput(enabled: on) }))
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .accessibilityIdentifier("devices.multi")
                if d.playbackTarget {
                    // The system's own picker: AirPlay, Bluetooth, the device's speaker.
                    HStack(spacing: 8) {
                        RoutePickerView(size: 22)
                            .accessibilityIdentifier("devices.target")
                        Text(d.playbackTargetLabel).foregroundColor(.secondary)
                    }
                    .padding(.horizontal, 12)
                    .padding(.bottom, 6)
                }
                Divider()
                ForEach(d.rows, id: \.deviceId) { row in
                    DeviceRowView(row: row) { model.viewModel.tapDevice(deviceId: row.deviceId) }
                }
                if let e = model.state.error {
                    Text(e).font(.caption).foregroundColor(.red)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 6)
                        .accessibilityIdentifier("devices.error")
                }
            } else {
                // The room went (left, kicked) while the list was open.
                Color.clear.frame(height: 1).onAppear { dismiss() }
            }
        }
        .padding(.bottom, 8)
        .frame(minWidth: 300, maxWidth: 420, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("devices.list")
        #if os(iOS)
        if #available(iOS 16.0, *) {
            ScrollView { content }.presentationDetents([.medium, .large])
        } else {
            ScrollView { content }
        }
        #else
        content
        #endif
    }
}

/// One device: its name, "This device" or its room under it, a check or a dash on the right.
private struct DeviceRowView: View {
    let row: DeviceRow
    let tap: () -> Void

    var body: some View {
        Button(action: tap) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.name).foregroundColor(.primary).lineLimit(1)
                    if !row.subtitle.isEmpty {
                        Text(row.subtitle).font(.caption).foregroundColor(.secondary).lineLimit(1)
                    }
                }
                Spacer(minLength: 8)
                Text(mark)
                    .font(.body.weight(.semibold))
                    .foregroundColor(.accentColor)
                    .frame(minWidth: 20)
                    .accessibilityIdentifier("devices.mark." + row.deviceId)
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(row.label)
        .accessibilityAddTraits(row.mark == DeviceMark.check ? [.isButton, .isSelected] : .isButton)
        .accessibilityIdentifier("devices.row." + row.deviceId)
    }

    private var mark: String {
        switch row.mark {
        case DeviceMark.check: return "✓"
        case DeviceMark.dash: return "–"
        default: return ""
        }
    }
}
