import Shared
import SwiftUI

// The right panel's lists (ui.md "Layout (desktop)"; the web's frame.ts panel): Queue (suggestions above or below,
// Now Playing with vote to skip and Next episode, Requests with votes and ↑, From Playlist with ↑ and × and the
// "Autoplay stopped…" notice), Recents (Now Playing, Earlier) and Room (Manage Room, the presence line, the people
// with their avatars and moderation menus), for the wide right panel and the narrow Now Playing and This Room
// screens. Requests and From Playlist are reordered with `onMove` where the control mode allows (the Mac's and
// the iPad's list drag; iPhone: the long press's lift, then a move). In the wide right panel the rows drag their
// songs and the queue's sections are drop targets (AppDrag.swift). Everything shown and every rule is the shared
// `RoomPanel`'s (`FrameViewModel.panel`).

/// The panel's texts (shared).
let RP = RoomPanel.companion

/// The rows of the panel's `tab`, for a `List`. `header`: the status and the read-only notice show (false: another
/// tab in the same list showed them).
struct PanelRowsView: View {
    let panel: PanelState
    let tab: PanelTab
    @ObservedObject var model: FrameModel
    var header = true
    /// Vote to skip and Next episode under Now Playing (false: the room view has them under the video).
    var nowButtons = true
    /// Recents starts with Now Playing (false: Earlier only, the room view's people column).
    var recentsNow = true
    /// Drag and drop (the wide right panel): the rows drag their songs (to playlists, the queue, other apps), the
    /// queue's sections take songs, files and links, and Shift / Cmd-click selects several rows of the queue or Recents.
    var drags = false

    var body: some View {
        if header, let status = panel.status {
            muted(status, id: "panel.status")
        }
        if !(panel.status != nil && panel.nowPlaying == nil && panel.requests.isEmpty && panel.people.isEmpty) {
            if header && tab != .recents, let r = panel.readOnly {
                Text(r).font(.caption).foregroundColor(.red).accessibilityIdentifier("panel.readOnly")
            }
            switch tab {
            case .queue: queue
            case .recents: recents
            case .room: people
            }
        }
    }

    private var vm: RoomPanel { model.viewModel.panel }

    @ViewBuilder
    private var queue: some View {
        if panel.suggestionsPlace == .above { suggestions }
        nowPlaying(skip: true, buttons: nowButtons)
        Section(FT.REQUESTS) {
            if panel.requests.isEmpty {
                muted(RP.NO_REQUESTS, id: "panel.requests.empty")
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .frameDrop(model, DropTarget.Queue(section: QueueSection.shared.MANUAL), enabled: drags)
            } else {
                queueRows(panel.requests, QueueSection.shared.MANUAL)
            }
        }
        Section(FT.FROM_PLAYLIST) {
            if let text = panel.autoplayStopped {
                HStack {
                    Text(text + ".").font(.caption).foregroundColor(.secondary)
                        .accessibilityIdentifier("panel.autoplayStopped")
                    Spacer(minLength: 8)
                    if panel.resumeAutoplay {
                        Button(RP.RESUME_AUTOPLAY) { model.run { _ in vm.resumeAutoplay() } }
                            .buttonStyle(.borderless)
                            .accessibilityIdentifier("panel.resumeAutoplay")
                    }
                }
            }
            if panel.fromPlaylist.isEmpty {
                muted(RP.NOTHING_FROM_PLAYLISTS, id: "panel.fromPlaylist.empty")
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .frameDrop(model, DropTarget.Queue(section: QueueSection.shared.AUTOPLAY), enabled: drags)
            } else {
                queueRows(panel.fromPlaylist, QueueSection.shared.AUTOPLAY)
            }
        }
        if panel.suggestionsPlace == .below { suggestions }
    }

    private var suggestions: some View {
        Section(panel.suggestionsTitle) {
            ForEach(panel.suggestions, id: \.key) { EntryRowView(row: $0, model: model, drags: drags) }
        }
    }

    @ViewBuilder
    private func nowPlaying(skip: Bool, buttons: Bool) -> some View {
        Section(FT.NOW_PLAYING) {
            if let now = panel.nowPlaying {
                EntryRowView(row: now, model: model, showSkip: skip, drags: drags)
            } else {
                muted(RP.NOTHING_IS_PLAYING, id: "panel.now.empty")
            }
            if buttons { NowButtonsView(panel: panel, model: model) }
        }
    }

    @ViewBuilder
    private var recents: some View {
        if recentsNow { nowPlaying(skip: false, buttons: false) }
        Section(FT.EARLIER) {
            if let status = panel.earlierStatus {
                muted(status, id: "panel.earlier.status")
            } else if panel.earlier.isEmpty {
                muted(RP.NOTHING_PLAYED_YET, id: "panel.earlier.empty")
            } else {
                ForEach(panel.earlier, id: \.key) { EntryRowView(row: $0, model: model, drags: drags) }
            }
        }
    }

    @ViewBuilder
    private var people: some View {
        if let manage = panel.manage, let route = panel.manageRoute {
            Button(manage.label) { model.viewModel.navigate(route: route) }
                .accessibilityIdentifier("panel.manage")
        }
        if !panel.presence.isEmpty { muted(panel.presence, id: "panel.presence") }
        ForEach(panel.people, id: \.key) { p in
            PersonRowView(person: p, panel: panel, model: model)
        }
    }

    /// A queue section's rows: moved within it with `onMove` where the control mode allows; with drag and drop, songs,
    /// files, links and the other section's rows dropped between them (`onInsert`, at that place).
    @ViewBuilder
    private func queueRows(_ rows: [PanelRow], _ section: String) -> some View {
        let mover: ((IndexSet, Int) -> Void)? = panel.canMoveQueue ? { move(rows, section, $0, $1) } : nil
        if drags {
            ForEach(rows, id: \.key) { EntryRowView(row: $0, model: model, drags: true, listDrag: panel.canMoveQueue) }
                .onMove(perform: mover)
                .onInsert(of: dropTypes) { index, providers in
                    insertDrop(model.viewModel.dragDrop, DropTarget.Queue(section: section), keys: rows.map { $0.entryId ?? "" }, index: index, providers: providers)
                }
        } else {
            ForEach(rows, id: \.key) { EntryRowView(row: $0, model: model) }
                .onMove(perform: mover)
        }
    }

    /// `onMove`'s rows `from` of `section` dropped at `to`: `queue.move` before the first row there that isn't
    /// moving (none: the end). The shared panel refuses it by the control mode and skips moves that change nothing.
    private func move(_ rows: [PanelRow], _ section: String, _ from: IndexSet, _ to: Int) {
        let keys = rows.map { $0.entryId ?? "" }
        let moving = from.compactMap { $0 < rows.count ? rows[$0].entryId : nil }
        let before = dropTarget(keys, moving: from, to: to)
        model.run { _ in vm.moveQueue(entryIds: moving, before: before, section: section) }
    }

    private func muted(_ text: String, id: String) -> some View {
        Text(text).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id)
    }
}

/// Vote to skip and Next episode (under Now Playing in the panel, under the video in the room view); nothing when
/// neither applies.
struct NowButtonsView: View {
    let panel: PanelState
    @ObservedObject var model: FrameModel

    private var vm: RoomPanel { model.viewModel.panel }

    var body: some View {
        if panel.voteSkip != nil || panel.nextEpisode {
            HStack(spacing: 8) {
                if let vs = panel.voteSkip {
                    Button(vs.label) { model.run { _ in vm.voteSkip() } }
                        .disabled(!vs.enabled)
                        .accessibilityHint(RP.VOTE_SKIP_HINT)
                        .accessibilityIdentifier("panel.voteSkip")
                }
                if panel.nextEpisode {
                    Button(RP.NEXT_EPISODE) { model.run { _ in vm.nextEpisode() } }
                        .help(RP.NEXT_EPISODE_HINT)
                        .accessibilityHint(RP.NEXT_EPISODE_HINT)
                        .accessibilityIdentifier("panel.nextEpisode")
                }
            }
            .buttonStyle(.bordered)
        }
    }
}

// ---- A song's row ----

/// A song of the panel: cover, title and artist (a tap opens the item), Pinned or where it played (a link to that
/// room), its status line (what ingest is doing, **Failed** with Retry), and its buttons (heart, the vote with its
/// count, ↑, Accept / Reject, ×); ⋯ and the context menu (right-click, long press) give its menu.
struct EntryRowView: View {
    let row: PanelRow
    @ObservedObject var model: FrameModel
    @Environment(\.ttColours) private var colours
    /// Now Playing's × Skip shows (not on Recents).
    var showSkip = true
    /// The row drags its song (the wide right panel); `listDrag`: its list moves it with `onMove`, whose drag carries
    /// the song (`itemProvider`) rather than one of its own.
    var drags = false
    var listDrag = false

    private var vm: RoomPanel { model.viewModel.panel }

    var body: some View {
        HStack(spacing: 10) {
            CoverView(url: row.coverUrl, size: 40, headers: model.imageHeaders, kind: row.coverKind)
            VStack(alignment: .leading, spacing: 1) {
                Button(action: click) {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(row.title).lineLimit(1).foregroundColor(colours.songTitle(model.state.playing, item: row.itemId, entry: row.entryId, text: row.skipped ? .secondary : .primary))
                        if !row.artist.isEmpty {
                            Text(row.artist).font(.caption).foregroundColor(.secondary).lineLimit(1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("entry.open." + row.key)
                if row.pinned {
                    small(RP.PINNED).accessibilityIdentifier("entry.pinned." + row.key)
                }
                if let place = row.place {
                    if let route = row.placeRoute {
                        Button { model.viewModel.navigate(route: route) } label: {
                            Text(place).font(.caption).lineLimit(1)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("entry.place." + row.key)
                    } else {
                        small(place).accessibilityIdentifier("entry.place." + row.key)
                    }
                }
                if let status = row.status {
                    HStack(spacing: 6) {
                        Text(status)
                            .font(.caption.weight(row.failed ? .medium : .regular))
                            .foregroundColor(row.failed ? .red : .secondary)
                            .accessibilityIdentifier("entry.status." + row.key)
                        if row.retry {
                            Button(RP.RETRY) { act(.retry) }
                                .font(.caption)
                                .buttonStyle(.borderless)
                                .help(RP.RETRY_HINT)
                                .accessibilityHint(RP.RETRY_HINT)
                                .accessibilityIdentifier("entry.retry." + row.key)
                        }
                    }
                }
            }
            buttons
            if !row.menu.isEmpty && row.menu != [EntryAction.open] {
                Menu { menuItems } label: {
                    TTIcon(.more, size: 18)
                        .foregroundColor(.secondary)
                        .frame(width: 28, height: 28)
                        .contentShape(Rectangle())
                }
                .menuStyle(.borderlessButton)
                .fixedSize()
                .accessibilityLabel(row.moreLabel)
                .accessibilityIdentifier("entry.more." + row.key)
            }
        }
        .buttonStyle(.borderless)
        // No identifier on the row itself: a container's identifier replaces its children's.
        .contextMenu { if !row.menu.isEmpty { menuItems } }
        .modifier(EntryDrag(row: row, panel: vm, on: drags, list: listDrag))
        .listRowBackground(row.selected ? Color.accentColor.opacity(0.18) : nil)
    }

    @ViewBuilder
    private var buttons: some View {
        if row.heart {
            Button { model.run { $0.toggleLike(itemId: row.itemId) } } label: {
                TTHeart(liked: row.liked, size: 18)
            }
            .help(row.heartLabel)
            .accessibilityLabel(row.heartLabel)
            .accessibilityIdentifier("entry.heart." + row.key)
        }
        if let v = row.vote {
            Button { model.run { _ in vm.vote(row: row) } } label: {
                HStack(spacing: 4) {
                    Text("\(v.votes)").fontWeight(v.voted ? .bold : .regular)
                    TTIcon(.upvote, size: 14)
                }
                .foregroundColor(v.voted ? .accentColor : .primary)
            }
            .disabled(!v.enabled)
            .help(v.label)
            .accessibilityLabel(v.label)
            .accessibilityValue("\(v.votes)")
            .accessibilityIdentifier("entry.vote." + row.key)
        }
        if row.request {
            iconButton(.upvote, RP.REQUEST_IT, id: "entry.request.") { act(.request) }
        }
        if row.accept {
            Button(RP.ACCEPT) { act(.accept) }.accessibilityIdentifier("entry.accept." + row.key)
            Button(RP.REJECT) { act(.reject) }.accessibilityIdentifier("entry.reject." + row.key)
        }
        if row.remove {
            iconButton(.delete, row.removeLabel, id: "entry.remove.") { act(row.section == nil ? .withdraw : .remove) }
        }
        if showSkip && row.skip {
            iconButton(.skip, RP.SKIP, id: "entry.skip.") { act(.skip) }
        }
    }

    private var menuItems: some View {
        ForEach(row.menu, id: \.self) { a in
            Button(a.label) { act(a) }.accessibilityIdentifier("entry.menu." + a.name)
        }
    }

    private func iconButton(_ icon: IconName, _ label: String, id: String, _ action: @escaping () -> Void) -> some View {
        Button(action: action) {
            TTIcon(icon, size: 16).foregroundColor(.secondary).frame(width: 24, height: 24).contentShape(Rectangle())
        }
        .help(label)
        .accessibilityLabel(label)
        .accessibilityIdentifier(id + row.key)
    }

    private func open() { model.viewModel.navigate(route: Route.Item(id: row.itemId)) }

    /// A click on the song: Shift / Cmd-click selects rows of the queue or Recents (the Mac); a plain one ends the
    /// selection and opens the item.
    private func click() {
        if drags && vm.click(key: row.key, mods: currentMods()) { return }
        open()
    }

    private func act(_ action: EntryAction) {
        if action == .open {
            open()
            return
        }
        model.run { _ in vm.entryAction(entryId: row.entryId, itemId: row.itemId, action: action) }
    }

    private func small(_ text: String) -> some View {
        Text(text).font(.caption).foregroundColor(.secondary).lineLimit(1)
    }
}

/// A panel row's drag: its song, or the selected rows of its list with it (`RoomPanel.dragPayload`).
private struct EntryDrag: ViewModifier {
    let row: PanelRow
    let panel: RoomPanel
    let on: Bool
    let list: Bool

    func body(content: Content) -> some View {
        if on && list {
            content.itemProvider { make().map { AppDrag.provider($0.payload, links: $0.links, titles: $0.titles) } }
        } else {
            content.songDrag(enabled: on) { make() }
        }
    }

    private func make() -> (payload: DragPayload, links: [String], titles: [String])? {
        guard let p = panel.dragPayload(key: row.key) else { return nil }
        return (p, panel.dragLinks(key: row.key), panel.dragTitles(key: row.key))
    }
}

// ---- People ----

/// A person: the avatar (picture or letter), the name (with the guest badge), how they follow the room, and ⋯ for
/// moderators (the moderation menu, a confirmation dialog once the shared panel knows what can be done).
struct PersonRowView: View {
    let person: PanelPerson
    let panel: PanelState
    @ObservedObject var model: FrameModel

    private var vm: RoomPanel { model.viewModel.panel }

    var body: some View {
        let p = person
        let menu = panel.personMenu.flatMap { $0.key == p.key ? $0 : nil }
        HStack(spacing: 10) {
            PersonAvatarView(person: p, size: 32, headers: model.imageHeaders)
            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 6) {
                    Text(p.name).lineLimit(1).accessibilityIdentifier("person." + p.key)
                    if p.guest {
                        Text(RP.GUEST)
                            .font(.caption2.weight(.medium))
                            .foregroundColor(.secondary)
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .overlay(Capsule().stroke(Color.secondary.opacity(0.5), lineWidth: 1))
                            .accessibilityIdentifier("person.guest." + p.key)
                    }
                }
                Text(p.modeText).font(.caption).foregroundColor(.secondary).lineLimit(1)
            }
            Spacer(minLength: 0)
            if p.moderate {
                Button { model.run { _ in vm.openPersonMenu(key: p.key) } } label: {
                    TTIcon(.more, size: 18).foregroundColor(.secondary).frame(width: 28, height: 28).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .help(p.moderateLabel)
                .accessibilityLabel(p.moderateLabel)
                .accessibilityIdentifier("person.more." + p.key)
            }
        }
        .confirmationDialog(
            p.name,
            isPresented: Binding(
                get: { menu != nil },
                set: { shown in
                    // Dismissed: closed, after a chosen action has run.
                    if !shown { DispatchQueue.main.async { model.run { _ in vm.closePersonMenu() } } }
                }
            ),
            titleVisibility: .visible,
            presenting: menu
        ) { m in
            ForEach(m.actions, id: \.self) { a in
                Button(a.label, role: a == .ban || a == .banFromServer ? .destructive : nil) {
                    model.run { _ in vm.personAction(action: a) }
                }
                .accessibilityIdentifier("person.menu." + a.name)
            }
            Button(FT.CANCEL, role: .cancel) { model.run { _ in vm.closePersonMenu() } }
        } message: { m in
            if m.actions.isEmpty { Text(RP.NOTHING_YOU_CAN_DO) }
        }
    }
}

/// A person's picture in a circle (loaded with the account's headers), or their letter on their colour (a grey
/// circle for a deleted account).
struct PersonAvatarView: View {
    let person: PanelPerson
    let size: CGFloat
    let headers: [String: String]?
    @Environment(\.colorScheme) private var scheme
    @State private var image: PlatformImage?

    var body: some View {
        let dark = scheme == .dark
        ZStack {
            if let image {
                #if os(iOS)
                Image(uiImage: image).resizable().scaledToFill()
                #else
                Image(nsImage: image).resizable().scaledToFill()
                #endif
            } else {
                Circle().fill(Color(hex: circle(dark)))
                if !person.deleted && person.avatarUrl == nil {
                    Text(person.letter)
                        .font(.system(size: size * 0.45, weight: .semibold))
                        .foregroundColor(Color(hex: dark ? AvatarPalette.shared.LETTER_DARK : AvatarPalette.shared.LETTER_LIGHT))
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(Circle())
        .accessibilityHidden(true)
        .accessibilityIdentifier((person.avatarUrl != nil ? "person.avatar." : "person.letter.") + person.key)
        .task(id: Key(url: person.avatarUrl, ready: headers != nil)) {
            guard let url = person.avatarUrl, let headers else {
                image = nil
                return
            }
            image = CoverLoader.shared.cached(url)
            if image == nil { image = await CoverLoader.shared.load(url, headers: headers) }
        }
    }

    private func circle(_ dark: Bool) -> String {
        let palette = AvatarPalette.shared
        if person.deleted || person.avatarUrl != nil { return dark ? palette.DELETED_DARK : palette.DELETED_LIGHT }
        let colours = dark ? palette.dark : palette.light
        return colours[Int(person.colour) % colours.count]
    }

    private struct Key: Equatable {
        let url: String?
        let ready: Bool
    }
}

extension Color {
    /// A colour from "#rrggbb".
    init(hex: String) {
        let v = UInt32(hex.dropFirst(hex.hasPrefix("#") ? 1 : 0), radix: 16) ?? 0
        self.init(.sRGB, red: Double((v >> 16) & 0xff) / 255, green: Double((v >> 8) & 0xff) / 255, blue: Double(v & 0xff) / 255)
    }
}

// ---- The moderation questions ----

extension View {
    /// The moderation question of the panel (`PanelState.personDialog`): a timeout's length in a sheet (the field
    /// with its error), a ban's yes / no in an alert in the destructive style.
    func personDialogs(_ model: FrameModel) -> some View {
        modifier(PersonDialogsModifier(model: model))
    }
}

private struct PersonDialogsModifier: ViewModifier {
    @ObservedObject var model: FrameModel

    func body(content: Content) -> some View {
        let dialog = model.state.panel?.personDialog
        let vm = model.viewModel.panel
        content
            .sheet(isPresented: Binding(
                get: { dialog?.input == true },
                set: { if !$0 { DispatchQueue.main.async { model.run { _ in vm.cancelPersonDialog() } } } }
            )) {
                if let d = dialog { TimeoutSheet(dialog: d, model: model) }
            }
            .alert(
                dialog?.text ?? "",
                isPresented: Binding(
                    get: { dialog != nil && dialog?.input != true },
                    set: { if !$0 { DispatchQueue.main.async { model.run { _ in vm.cancelPersonDialog() } } } }
                ),
                presenting: dialog
            ) { d in
                Button(d.okLabel, role: d.danger ? .destructive : nil) { model.run { _ in vm.submitPersonDialog(text: nil) } }
                    .accessibilityIdentifier("person.dialog.ok")
                Button(FT.CANCEL, role: .cancel) { model.run { _ in vm.cancelPersonDialog() } }
                    .accessibilityIdentifier("person.dialog.cancel")
            }
    }
}

/// The timeout's question: how long (e.g. 10m, 2h, 1d), checked by the shared panel (the error under the field).
private struct TimeoutSheet: View {
    let dialog: PersonDialog
    @ObservedObject var model: FrameModel
    @State private var text = ""
    @FocusState private var focused: Bool

    var body: some View {
        let vm = model.viewModel.panel
        DialogContainer(
            title: dialog.okLabel,
            okLabel: dialog.okLabel,
            okEnabled: true,
            okId: "person.dialog.ok",
            cancelId: "person.dialog.cancel",
            onOK: { model.run { _ in vm.submitPersonDialog(text: text) } },
            onCancel: { model.run { _ in vm.cancelPersonDialog() } }
        ) {
            Form {
                Section {
                    TextField("", text: $text)
                        .focused($focused)
                        .disableAutocorrection(true)
                        #if os(iOS)
                        .textInputAutocapitalization(.never)
                        #endif
                        .onSubmit { model.run { _ in vm.submitPersonDialog(text: text) } }
                        .accessibilityIdentifier("person.dialog.field")
                    if let e = dialog.error {
                        Text(e).font(.caption).foregroundColor(.red).accessibilityIdentifier("person.dialog.error")
                    }
                } header: {
                    Text(dialog.text).textCase(nil).accessibilityIdentifier("person.dialog.text")
                }
            }
        }
        .onAppear {
            text = dialog.value
            focused = true
        }
    }
}
