import Shared
import SwiftUI

// Dialog parts shared by the sheets (a media type row, the show fields, the dialog container).

/// The media type question's texts (shared).
let CT = ClassifyTexts.shared

/// One media type: a checkmark row on iOS, a radio button on the Mac (none chosen is the web's "Choose…"). Also the item page's classify sheet.
struct TypeRow: View {
    let label: String
    let selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack {
                #if os(macOS)
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .foregroundColor(selected ? .accentColor : .secondary)
                Text(label)
                Spacer()
                #else
                Text(label).foregroundColor(.primary)
                Spacer()
                if selected {
                    Image(systemName: "checkmark").foregroundColor(.accentColor)
                }
                #endif
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// Show name, season ("none" when empty) and episode.
struct ShowFieldsSection: View {
    let prefix: String
    let name: Binding<String>
    let season: Binding<String>
    let episode: Binding<String>

    var body: some View {
        Section {
            TextField(CT.SHOW_NAME, text: name)
                .accessibilityIdentifier(prefix + ".showName")
            TextField(CT.SEASON, text: season, prompt: Text(CT.SEASON_PLACEHOLDER))
                #if os(iOS)
                .keyboardType(.numberPad)
                #endif
                .accessibilityIdentifier(prefix + ".season")
            TextField(CT.EPISODE, text: episode)
                #if os(iOS)
                .keyboardType(.numberPad)
                #endif
                .accessibilityIdentifier(prefix + ".episode")
        }
    }
}

// ---- The dialog's frame ----

/// A sheet's frame: iOS a navigation bar with the title, Cancel and the OK button; the Mac the title above the form
/// and the buttons under it (Escape cancels, Return presses OK).
struct DialogContainer<Content: View>: View {
    let title: String
    /// nil: only Cancel (e.g. a list whose rows act).
    let okLabel: String?
    let okEnabled: Bool
    let okId: String
    let cancelId: String
    let onOK: () -> Void
    let onCancel: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        #if os(iOS)
        NavigationView {
            content()
                .navigationTitle(title)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(CT.CANCEL, action: onCancel).accessibilityIdentifier(cancelId)
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        if let okLabel {
                            Button(okLabel, action: onOK).disabled(!okEnabled).accessibilityIdentifier(okId)
                        }
                    }
                }
        }
        .navigationViewStyle(.stack)
        #else
        VStack(alignment: .leading, spacing: 0) {
            Text(title).font(.headline).padding([.top, .horizontal], 20)
            content().formStyle(.grouped)
            HStack {
                Spacer()
                Button(CT.CANCEL, action: onCancel)
                    .keyboardShortcut(.cancelAction)
                    .accessibilityIdentifier(cancelId)
                if let okLabel {
                    Button(okLabel, action: onOK)
                        .keyboardShortcut(.defaultAction)
                        .disabled(!okEnabled)
                        .accessibilityIdentifier(okId)
                }
            }
            .padding([.bottom, .horizontal], 20)
        }
        .frame(minWidth: 440, idealWidth: 480, minHeight: 300)
        #endif
    }
}
