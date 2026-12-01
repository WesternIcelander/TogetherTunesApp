import Shared
import SwiftUI

// The Library tab's playlists on the shared `PlaylistManager` (ui.md "Autoplay from playlists", "Library rules"; the
// web's `frame.ts` sidebar): each row has the autoplay dot of the room open here (a button that toggles it), a
// click or tap opens the playlist, Cmd / Ctrl-click toggles it for autoplay (the Mac; Ctrl-click is the Mac's
// right-click, so Cmd), a second click within 300 ms makes it the only one (told apart in shared code), and the
// system's context menu (right-click, long press) and the ⋯ button (iOS) give its menu: Use / Stop using / Use only
// this one for autoplay, Open, Rename…, Delete…. The user's own playlists are dragged into a new order with
// `onMove` (the Mac's and the iPad's list drag; iPhone: the long press's lift, then a move); in the wide sidebar each
// row is a drop target too (songs, files and links; AppDrag.swift). + New Playlist, the
// error line, the others' autoplay playlists and the questions (alerts with a name field) are here too. The wide
// sidebar and the narrow Library pane both use these.

/// The playlist management's texts (shared).
let PM = PlaylistManager.companion

/// The playlists' part of the Library tab after the library entries: + New Playlist, the user's playlists (in their
/// order, dragged into a new one), the error line, and "Autoplay from others".
struct PlaylistSections: View {
    @ObservedObject var model: FrameModel
    let narrow: Bool

    var body: some View {
        let sidebar = model.state.sidebar
        let manager = model.viewModel.playlistManager
        Section {
            if sidebar.newPlaylist {
                Button { manager.doNewPlaylist() } label: {
                    HStack(spacing: 0) {
                        DotSpace()
                        Text(PM.NEW_PLAYLIST).foregroundColor(.accentColor).lineLimit(1)
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("sidebar.newPlaylist")
            }
            ForEach(sidebar.playlists, id: \.id) { p in
                PlaylistRowView(playlist: p, model: model, narrow: narrow)
            }
            .onMove(perform: manager.manages ? { from, to in move(sidebar.playlists, from, to) } : nil)
            if let error = sidebar.playlistError {
                Text(error).font(.caption).foregroundColor(.red).accessibilityIdentifier("sidebar.playlistError")
            }
        }
        if !sidebar.others.isEmpty {
            Section {
                ForEach(sidebar.others, id: \.id) { o in
                    Button { model.viewModel.navigate(route: o.route) } label: {
                        HStack(spacing: 0) {
                            DotView(on: true)
                            Text(o.name).foregroundColor(.primary).lineLimit(1)
                            Text(" · " + o.owner).font(.caption).foregroundColor(.secondary).lineLimit(1)
                            Spacer(minLength: 0)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel(o.label)
                    .accessibilityIdentifier("sidebar.others." + o.id)
                }
            } header: {
                Text(PM.OTHERS_HEADING).accessibilityIdentifier("sidebar.others")
            }
        }
    }

    /// `onMove`'s rows `from` dropped at `to`: the playlist goes before the first row there that isn't moving
    /// (none: at the end).
    private func move(_ rows: [SidebarPlaylist], _ from: IndexSet, _ to: Int) {
        guard let first = from.first, first < rows.count else { return }
        let before = dropTarget(rows.map(\.id), moving: from, to: to)
        model.viewModel.playlistManager.move(id: rows[first].id, before: before)
    }
}

/// The row `before` which the rows `moving` (indices into `keys`) land when `onMove` drops them at `to`: the
/// first key at or after `to` that isn't moving, nil for the end.
func dropTarget(_ keys: [String], moving: IndexSet, to: Int) -> String? {
    var i = max(0, to)
    while i < keys.count {
        if !moving.contains(i) { return keys[i] }
        i += 1
    }
    return nil
}

/// One playlist row (Liked Songs among the library entries too): the dot (a button with a room open here), the
/// name, ⋯ (iOS), the context menu, and the click that goes to the shared rules.
struct PlaylistRowView: View {
    let playlist: SidebarPlaylist
    @ObservedObject var model: FrameModel
    let narrow: Bool

    var body: some View {
        let p = playlist
        let manager = model.viewModel.playlistManager
        HStack(spacing: 0) {
            if let on = p.autoplay?.boolValue {
                Button { manager.toggle(id: p.id) } label: { DotView(on: on) }
                    .buttonStyle(.plain)
                    .help(p.dotHint)
                    .accessibilityLabel(p.dotLabel)
                    .accessibilityAddTraits(on ? .isSelected : [])
                    .accessibilityIdentifier("sidebar.dot." + p.id)
            } else {
                DotSpace()
            }
            Text(p.name)
                .foregroundColor(.primary)
                .lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
                .onTapGesture { manager.click(id: p.id, mods: currentMods()) }
                .accessibilityAddTraits(.isButton)
                .accessibilityAddTraits(p.selected ? .isSelected : [])
                .accessibilityHint(p.hint ?? "")
                .accessibilityAction { manager.click(id: p.id, mods: Mods.companion.NONE) }
                .accessibilityIdentifier((narrow ? "narrow.playlist." : "sidebar.playlist.") + p.id)
            #if os(iOS)
            Menu {
                PlaylistMenuItems(id: p.id, manager: manager)
            } label: {
                TTIcon(.more, size: 18)
                    .foregroundColor(.secondary)
                    .frame(minWidth: 32, minHeight: 32)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(p.moreLabel)
            .accessibilityIdentifier("sidebar.more." + p.id)
            #endif
        }
        .help(p.hint ?? "")
        .contextMenu { PlaylistMenuItems(id: p.id, manager: manager) }
        // Wide: songs, files and links dropped on it go into it (the shared rules say what it takes).
        .frameDrop(model, DropTarget.SidebarPlaylist(id: p.id, name: p.name), enabled: !narrow)
        .tag(p.route.path)
    }
}

/// Playlist `id`'s menu (shared `menuFor`, built when the menu shows), each entry chosen through `chooseFor`.
struct PlaylistMenuItems: View {
    let id: String
    let manager: PlaylistManager

    var body: some View {
        let actions = manager.menuFor(id: id)?.actions ?? []
        ForEach(actions, id: \.self) { a in
            Button(role: a == .delete ? .destructive : nil) { manager.chooseFor(id: id, action: a) } label: {
                Text(a.label)
            }
            .accessibilityIdentifier("playlistmenu." + a.name)
        }
    }
}

private let dotWidth: CGFloat = 28

/// The dot: Siggi's autoplay on (filled) when selected for autoplay in the room open here, off (a ring) when not.
struct DotView: View {
    let on: Bool

    var body: some View {
        ZStack {
            TTIcon(TTIcon.autoplay(on), size: 12).foregroundColor(.accentColor)
        }
        .frame(width: dotWidth, height: dotWidth)
        .contentShape(Rectangle())
    }
}

/// The dot's place without a room open here.
private struct DotSpace: View {
    var body: some View { Color.clear.frame(width: dotWidth, height: 1) }
}

// ---- The questions ----

extension View {
    /// The playlist questions (New, Rename: a name field; Delete: in the destructive style) and failures' alerts of
    /// the frame's playlist management. iOS 15 has no text field in an alert: a small sheet asks for the name there.
    func playlistDialogs(_ model: FrameModel) -> some View {
        modifier(PlaylistDialogsModifier(model: model))
    }
}

private struct PlaylistDialogsModifier: ViewModifier {
    @ObservedObject var model: FrameModel
    @State private var text = ""
    /// The question shown: the view model's, taken over only together with its field's text (`text`), so the alert's
    /// field is made with the name in it (shown in the same update as the question, the alert's field could stay
    /// empty: Rename's name was missing).
    @State private var shown: PlaylistDialog?

    func body(content: Content) -> some View {
        let dialog = shown
        let manager = model.viewModel.playlistManager
        let sheet = Self.nameSheet && dialog?.input == true
        content
            .onChange(of: model.state.sidebar.playlistDialog) { d in take(d) }
            .onAppear { take(model.state.sidebar.playlistDialog) }
            #if os(iOS)
            .sheet(isPresented: Binding(get: { sheet }, set: { if !$0 { manager.cancelDialog() } })) {
                if let d = dialog { NameSheet(dialog: d, text: $text, manager: manager) }
            }
            #endif
            .alert(dialog?.text ?? "", isPresented: Binding(get: { dialog != nil && !sheet }, set: { if !$0 { manager.cancelDialog() } }), presenting: dialog) { d in
                if d.input {
                    if #available(iOS 16, macOS 13, *) {
                        TextField("", text: $text)
                            .accessibilityIdentifier("playlistDialog.field")
                    }
                    Button(d.okLabel) { manager.submitDialog(text: text) }
                        .accessibilityIdentifier("playlistDialog.ok")
                } else {
                    Button(d.okLabel, role: d.danger ? .destructive : nil) { manager.submitDialog(text: nil) }
                        .accessibilityIdentifier("playlistDialog.ok")
                }
                if d.cancel {
                    Button(PM.CANCEL, role: .cancel) { manager.cancelDialog() }
                        .accessibilityIdentifier("playlistDialog.cancel")
                }
            }
    }

    private func take(_ d: PlaylistDialog?) {
        if d == shown { return }
        text = d?.value ?? ""
        shown = d
    }

    /// The name questions ask in a sheet (iOS 15: no text field in an alert).
    static var nameSheet: Bool {
        if #available(iOS 16, macOS 13, *) { return false }
        return true
    }
}

#if os(iOS)
/// iOS 15's name question: the question, the field, Cancel and the OK button.
private struct NameSheet: View {
    let dialog: PlaylistDialog
    @Binding var text: String
    let manager: PlaylistManager

    var body: some View {
        NavigationView {
            Form {
                Section(dialog.text) {
                    TextField("", text: $text)
                        .onSubmit { manager.submitDialog(text: text) }
                        .accessibilityIdentifier("playlistDialog.field")
                }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(PM.CANCEL) { manager.cancelDialog() }.accessibilityIdentifier("playlistDialog.cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(dialog.okLabel) { manager.submitDialog(text: text) }.accessibilityIdentifier("playlistDialog.ok")
                }
            }
        }
        .navigationViewStyle(.stack)
    }
}
#endif
