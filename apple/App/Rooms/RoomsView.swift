import Shared
import SwiftUI

// The room list (ui.md "Layout (desktop)": the sidebar's Rooms tab with "New Room +", a search field and the rooms
// with their listener counts; the narrow layout's Rooms pane) and the Rooms screen (the web's rooms view: New
// Room's form, the search and every room with its owner, visibility, control, your role and listeners, Load more),
// on the shared `RoomsViewModel` (the frame's `roomsList`). Leave's fork / restore question is a native alert.

/// The room list's texts (shared).
let RT = RoomsViewModel.companion

/// The search field of the room list (an unlisted room's exact link name or link finds it too). Return searches
/// at once; typing searches 250 ms later (shared).
struct RoomSearchField: View {
    @ObservedObject var model: FrameModel
    let id: String

    var body: some View {
        HStack(spacing: 6) {
            TTIcon(.search, size: 16).foregroundColor(.secondary)
            TextField(RT.FIND_A_ROOM, text: Binding(
                get: { model.rooms.query },
                set: { q in model.roomsRun { $0.setQuery(q: q) } }
            ))
            .textFieldStyle(.plain)
            .disableAutocorrection(true)
            #if os(iOS)
            .textInputAutocapitalization(.never)
            .submitLabel(.search)
            #endif
            .onSubmit { model.viewModel.roomsList.load() }
            .accessibilityIdentifier(id)
        }
    }
}

/// The sidebar's Rooms tab (wide) or the Rooms pane (narrow): New Room + (users who may create rooms), the search,
/// the rooms (`row` draws one; `RoomRow.current` is the room open here), the status line and Load more.
struct RoomListRows<Row: View>: View {
    @ObservedObject var model: FrameModel
    /// The identifiers' prefix ("sidebar.rooms", "narrow.rooms").
    let prefix: String
    @ViewBuilder let row: (RoomRow) -> Row

    var body: some View {
        let s = model.rooms
        if s.canCreate {
            Button { model.roomsRun { $0.openNewRoom() } } label: {
                Text(RT.NEW_ROOM + " +").foregroundColor(.accentColor).lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityIdentifier(prefix + ".newRoom")
        }
        // The app's addition: a room or item URL pasted (the app has no address bar). The sheet is the frame's.
        Button { model.roomsRun { $0.showOpenLink() } } label: {
            Text(RT.OPEN_LINK).foregroundColor(.accentColor).lineLimit(1)
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(prefix + ".openLink")
        RoomSearchField(model: model, id: prefix + ".search")
        ForEach(s.rows, id: \.id) { r in row(r) }
        if let status = s.status {
            Text(status).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(prefix + ".status")
        }
        if s.more {
            Button(RT.LOAD_MORE) { model.viewModel.roomsList.loadMore() }
                .disabled(s.loadingMore)
                .accessibilityIdentifier(prefix + ".more")
        }
    }
}

/// Open link's sheet (`RoomsState.openLink`): the link field (Return opens), the hint or why it couldn't be opened, Open
/// and Cancel. A link elsewhere switches to that server's account (the shared `AppViewModel.openLink`).
struct OpenLinkSheet: View {
    @ObservedObject var model: FrameModel
    @FocusState private var focused: Bool

    var body: some View {
        #if os(iOS)
        NavigationView {
            Form { fields }
                .navigationTitle(RT.OPEN_LINK)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(RT.CANCEL) { close() }.accessibilityIdentifier("openLink.cancel")
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button(RT.OPEN) { submit() }.accessibilityIdentifier("openLink.open")
                    }
                }
        }
        .navigationViewStyle(.stack)
        .onAppear { focusSoon() }
        #else
        VStack(alignment: .leading, spacing: 12) {
            Text(RT.OPEN_LINK).font(.headline)
            fields
            HStack {
                Spacer()
                Button(RT.CANCEL) { close() }
                    .keyboardShortcut(.cancelAction)
                    .accessibilityIdentifier("openLink.cancel")
                Button(RT.OPEN) { submit() }
                    .keyboardShortcut(.defaultAction)
                    .accessibilityIdentifier("openLink.open")
            }
        }
        .padding(20)
        .frame(width: 460)
        .onAppear { focusSoon() }
        #endif
    }

    @ViewBuilder
    private var fields: some View {
        let f = model.rooms.openLink
        VStack(alignment: .leading, spacing: 6) {
            TextField(RT.OPEN_LINK_LABEL, text: Binding(
                get: { model.rooms.openLink?.text ?? "" },
                set: { t in model.roomsRun { $0.editOpenLink(text: t) } }
            ))
            .focused($focused)
            .disableAutocorrection(true)
            #if os(iOS)
            .textInputAutocapitalization(.never)
            .keyboardType(.URL)
            .submitLabel(.go)
            #else
            .textFieldStyle(.roundedBorder)
            #endif
            .onSubmit { submit() }
            .accessibilityIdentifier("openLink.field")
            Text(f?.error ?? RT.OPEN_LINK_HINT)
                .font(.caption)
                .foregroundColor(f?.error != nil ? .red : .secondary)
                .accessibilityIdentifier("openLink.message")
        }
    }

    private func submit() { model.roomsRun { $0.submitOpenLink() } }

    private func close() { model.roomsRun { $0.closeOpenLink() } }

    private func focusSoon() {
        // After the sheet is shown (a focus asked for while it slides in is lost).
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { focused = true }
    }
}

/// The Rooms screen's sections (`Route.Rooms`), for a `Form` (wide) or the narrow screen's list: the intro, New
/// Room's form (its name focused when New Room was chosen), the search, every room with its details, Load more.
struct RoomsScreenSections: View {
    @ObservedObject var model: FrameModel
    @FocusState private var nameFocused: Bool

    var body: some View {
        let s = model.rooms
        Section {
            Text(s.intro).foregroundColor(.secondary).accessibilityIdentifier("roomsScreen.intro")
        }
        if s.canCreate {
            form(s.form)
        }
        Section {
            RoomSearchField(model: model, id: "roomsScreen.search")
            ForEach(s.rows, id: \.id) { r in
                RoomDetailsRow(room: r) { model.viewModel.navigate(route: r.route) }
            }
            if let status = s.status {
                Text(status).foregroundColor(.secondary).accessibilityIdentifier("roomsScreen.status")
            }
            if s.more {
                Button(RT.LOAD_MORE) { model.viewModel.roomsList.loadMore() }
                    .disabled(s.loadingMore)
                    .accessibilityIdentifier("roomsScreen.more")
            }
        } header: {
            Text(RT.ROOMS)
        }
        .onAppear { focusIfAsked() }
        .onChange(of: s.focusCreate) { _ in focusIfAsked() }
    }

    /// New Room was chosen since the form last took the focus: the name field takes it.
    private func focusIfAsked() {
        let asked = model.rooms.focusCreate
        guard asked != model.handledFocusCreate else { return }
        model.handledFocusCreate = asked
        // After the screen is shown (a focus asked for during the push is lost).
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { nameFocused = true }
    }

    @ViewBuilder
    private func form(_ f: NewRoomForm) -> some View {
        let errors = f.errors
        Section {
            TextField(RT.NAME, text: field(\.name) { f, v in (v, f.slug, f.visibility, f.controlMode) })
                .focused($nameFocused)
                .accessibilityIdentifier("rooms.form.name")
            if let e = errors[.name] { error(e, id: "rooms.form.name.error") }
            VStack(alignment: .leading, spacing: 4) {
                TextField(RT.LINK_NAME, text: field(\.slug) { f, v in (f.name, v, f.visibility, f.controlMode) },
                          prompt: Text(RT.LINK_NAME + " – " + RT.LINK_NAME_PLACEHOLDER))
                    .disableAutocorrection(true)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    #endif
                    .accessibilityIdentifier("rooms.form.slug")
                if let e = errors[.slug] {
                    error(e, id: "rooms.form.slug.error")
                } else {
                    Text(RT.LINK_NAME_HINT).font(.caption).foregroundColor(.secondary)
                }
            }
            choice(RT.VISIBILITY, RoomListRules.shared.VISIBILITY_CHOICES, f.visibility, id: "rooms.form.visibility") { v in
                (f.name, f.slug, v, f.controlMode)
            }
            if let e = errors[.visibility] { error(e, id: "rooms.form.visibility.error") }
            choice(RT.CONTROL, RoomListRules.shared.CONTROL_MODE_CHOICES, f.controlMode, id: "rooms.form.control") { v in
                (f.name, f.slug, f.visibility, v)
            }
            if let e = errors[.controlMode] { error(e, id: "rooms.form.control.error") }
            Button(RT.CREATE_ROOM) { model.roomsRun { $0.create() } }
                .disabled(f.busy)
                .accessibilityIdentifier("rooms.form.create")
            if let e = f.error { error(e, id: "rooms.form.error") }
        } header: {
            Text(RT.CREATE_ROOM).accessibilityIdentifier("rooms.form")
        }
    }

    private typealias FormValues = (String, String, String, String)

    /// A text field of the form: an edit goes to the view model with the other fields as they are.
    private func field(_ key: KeyPath<NewRoomForm, String>, _ values: @escaping (NewRoomForm, String) -> FormValues) -> Binding<String> {
        Binding(
            get: { model.rooms.form[keyPath: key] },
            set: { v in edit(values(model.rooms.form, v)) }
        )
    }

    private func edit(_ v: FormValues) {
        model.roomsRun { $0.editForm(name: v.0, slug: v.1, visibility: v.2, controlMode: v.3) }
    }

    /// A labelled choice (the web's select) as a menu picker.
    private func choice(
        _ label: String, _ choices: [KotlinPair<NSString, NSString>], _ value: String, id: String,
        _ values: @escaping (String) -> FormValues
    ) -> some View {
        Picker(label, selection: Binding(get: { value }, set: { v in edit(values(v)) })) {
            ForEach(choices.map { (String($0.first ?? ""), String($0.second ?? "")) }, id: \.0) { c in
                Text(c.1).tag(c.0)
            }
        }
        .pickerStyle(.menu)
        .accessibilityIdentifier(id)
    }

    private func error(_ text: String, id: String) -> some View {
        Text(text).font(.caption).foregroundColor(.red).accessibilityIdentifier(id)
    }
}

/// The Rooms screen on the wide layout: the sections in a grouped form.
struct RoomsScreen: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        let form = Form {
            RoomsScreenSections(model: model)
        }
        #if os(macOS)
        form.formStyle(.grouped).accessibilityIdentifier("roomsScreen")
        #else
        form.accessibilityIdentifier("roomsScreen")
        #endif
    }
}

/// A room with its owner, visibility, control, the caller's role and how many are in it now.
struct RoomDetailsRow: View {
    let room: RoomRow
    let open: () -> Void

    var body: some View {
        Button(action: open) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(room.name)
                        .fontWeight(room.current ? .semibold : .regular)
                        .foregroundColor(.primary)
                        .lineLimit(1)
                    Text(details).font(.caption).foregroundColor(.secondary).lineLimit(2)
                }
                Spacer(minLength: 8)
                VStack(alignment: .trailing, spacing: 0) {
                    Text("\(room.listeners)").font(.headline.monospacedDigit()).foregroundColor(.primary)
                    Text(RT.LISTENING).font(.caption2).foregroundColor(.secondary)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("roomsScreen.room." + room.id)
    }

    private var details: String {
        var parts = [room.ownerIsGuest ? room.owner + " (" + RT.GUEST + ")" : room.owner, room.visibility, room.control]
        if !room.role.isEmpty { parts.append(room.role) }
        return parts.joined(separator: " · ")
    }
}

// ---- Leave ----

extension View {
    /// Leave's question (`FrameState.leave`): take the room's song and queue along (fork), go back to what played
    /// before (restore), and Cancel unless the room was deleted.
    func leaveDialog(_ model: FrameModel) -> some View {
        modifier(LeaveDialogModifier(model: model))
    }
}

private struct LeaveDialogModifier: ViewModifier {
    @ObservedObject var model: FrameModel

    func body(content: Content) -> some View {
        let offer = model.state.leave
        content.alert(
            FT.LEAVE_TITLE,
            isPresented: Binding(
                get: { offer != nil },
                set: { shown in
                    // Dismissed without a choice (Escape): Cancel, after any button's own action has run.
                    if !shown { DispatchQueue.main.async { model.run { $0.leaveAnswer(choice: nil) } } }
                }
            ),
            presenting: offer
        ) { o in
            Button(o.fork) { model.run { $0.leaveAnswer(choice: .fork) } }
                .accessibilityIdentifier("leave.fork")
            Button(o.restore) { model.run { $0.leaveAnswer(choice: .restore) } }
                .accessibilityIdentifier("leave.restore")
            if o.cancellable {
                Button(FT.CANCEL, role: .cancel) { model.run { $0.leaveAnswer(choice: nil) } }
                    .accessibilityIdentifier("leave.cancel")
            }
        } message: { o in
            Text(o.question)
        }
    }
}
