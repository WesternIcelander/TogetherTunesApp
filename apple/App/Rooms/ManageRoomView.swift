import Shared
import SwiftUI
#if os(iOS)
import UIKit
#endif

// Manage Room (the web's `roommanage.ts` and `outputspanel.ts`; ui.md "Manage Room") on the shared
// `ManageRoomViewModel`, as a grouped form: the room's name (wide: drawn here; narrow: the navigation bar's large
// title), Back to the room and the viewer's role, then the tabs Settings | Members | Bans | Outputs as a segmented
// picker. Settings: the room's fields (Name, Link name with its address, Visibility and Control as menu pickers) and
// the setting groups (a switch, a number / percentage / URL field or a menu per setting, with its default, the
// server's greyed-out reason in red, the cap and the help under it), Save settings, Delete the room. Members: each
// member with the Role menu, Make owner, Time out, Remove / Lift ban or Leave; Load more; Add by username with its
// role. Bans: each ban or timeout with Unban. Outputs: each output's URL with Copy and Share (the system share sheet),
// the plain-HTTP URL and its warning, Rotate URL, Turn on / off, Remove, the RTMP push with its status, target, key
// (Reveal, Copy) and viewer URL, its form; the notes; then the output and QR overlay settings. A member who doesn't
// moderate gets only Leave the room. Questions are alerts; the time out's minutes a sheet with the field.

/// Manage Room's texts (shared).
let MT = ManageRoomViewModel.companion

/// Manage Room for SwiftUI: the shared `ManageRoomViewModel` of `route` (from the frame's `ManageRooms`, which keeps
/// the one shown) and its state, kept in step with the fields as they are typed.
@MainActor
final class ManageRoomModel: ObservableObject {
    let route: Route
    private let rooms: ManageRooms
    private(set) var vm: ManageRoomViewModel
    @Published private(set) var state: ManageRoomState
    private var task: Task<Void, Never>?

    /// `route` must be a Manage Room route (`Route.RoomManage`).
    init(rooms: ManageRooms, route: Route) {
        self.rooms = rooms
        self.route = route
        vm = rooms.page(route: route)!
        state = vm.state.value
        observe()
    }

    /// The screen shows (again): the view model kept for its route.
    func appear() {
        guard let page = rooms.page(route: route), page !== vm else { return }
        vm = page
        state = page.state.value
        observe()
    }

    /// Calls `action` on the view model and takes its state at once (a typed field keeps its text and cursor).
    func run(_ action: (ManageRoomViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    /// A field's binding: `get` from the state, an edit goes to the view model.
    func binding(_ get: @escaping (ManageRoomState) -> String, _ set: @escaping (ManageRoomViewModel, String) -> Void) -> Binding<String> {
        Binding(get: { get(self.state) }, set: { [weak self] v in self?.run { set($0, v) } })
    }

    /// Copies `text` and marks `field` as copied ("Copied." beside it).
    func copy(_ text: String, field: String) {
        if copyToClipboard(text) { run { $0.copied(field: field) } }
    }

    private func observe() {
        task?.cancel()
        let vm = vm
        task = Task { [weak self] in
            // The newest state, not the one emitted (a typed character must not be undone by an older emission).
            for await _ in vm.state { self?.state = vm.state.value }
        }
    }

    deinit { task?.cancel() }
}

/// Manage Room of `route`. `wide`: the room's name is drawn in the page (narrow: the large title). `header`: rows
/// above the page (the narrow Room tab's sub-tabs).
struct ManageRoomScreen<Header: View>: View {
    @ObservedObject var frame: FrameModel
    let wide: Bool
    let header: Header
    @StateObject private var page: ManageRoomModel

    init(frame: FrameModel, rooms: ManageRooms, route: Route, wide: Bool, @ViewBuilder header: () -> Header) {
        self.frame = frame
        self.wide = wide
        self.header = header()
        _page = StateObject(wrappedValue: ManageRoomModel(rooms: rooms, route: route))
    }

    var body: some View {
        let s = page.state
        let loaded = s.load != .loading && s.load != .failed
        Form {
            header
            ManageRoomPage(page: page, frame: frame, wide: wide)
        }
        #if os(macOS)
        .formStyle(.grouped)
        #endif
        .accessibilityIdentifier("manage.page")
        .onAppear { page.appear() }
        .navigationTitle(loaded ? s.title : frame.title(page.route))
        #if os(iOS)
        .navigationBarTitleDisplayMode(wide ? .inline : .large)
        #endif
        .manageQuestions(page)
    }
}

extension ManageRoomScreen where Header == EmptyView {
    init(frame: FrameModel, rooms: ManageRooms, route: Route, wide: Bool) {
        self.init(frame: frame, rooms: rooms, route: route, wide: wide) { EmptyView() }
    }
}

/// The page's sections by how far loading got.
private struct ManageRoomPage: View {
    @ObservedObject var page: ManageRoomModel
    @ObservedObject var frame: FrameModel
    let wide: Bool

    var body: some View {
        let s = page.state
        Section {
            if wide {
                Text(s.title)
                    .font(.title.weight(.bold))
                    .accessibilityAddTraits(.isHeader)
                    .accessibilityIdentifier("manage.title")
            }
            if let r = s.roomRoute {
                Button(s.backLabel) { frame.viewModel.navigate(route: r) }
                    .accessibilityIdentifier("manage.back")
            }
            if let role = s.roleLine {
                Text(role).foregroundColor(.secondary).accessibilityIdentifier("manage.role")
            }
            switch s.load {
            case .loading:
                Text(MT.LOADING).foregroundColor(.secondary).accessibilityIdentifier("manage.loading")
            case .failed:
                if let f = s.failure { ErrorText(f, id: "manage.failure") }
                Button(MT.TRY_AGAIN) { page.run { $0.reload() } }.accessibilityIdentifier("manage.tryAgain")
            case .notManager:
                Text(MT.NOT_MANAGER).accessibilityIdentifier("manage.notManager")
            case .membership:
                if let m = s.membership {
                    Text(m.text).accessibilityIdentifier("manage.membership")
                    Button(m.leaveLabel, role: .destructive) { page.run { $0.leaveMembership() } }
                        .disabled(m.busy)
                        .accessibilityIdentifier("manage.leaveRoom")
                    if let e = m.error { ErrorText(e, id: "manage.membership.error") }
                }
            case .ready:
                Picker("", selection: Binding(get: { s.tab }, set: { t in page.run { $0.selectTab(t: t) } })) {
                    ForEach(s.tabs, id: \.self) { t in
                        Text(t.label).tag(t)
                    }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .accessibilityIdentifier("manage.tabs")
            }
        }
        if s.load == .ready {
            switch s.tab {
            case .settings: SettingsTabView(page: page)
            case .members: MembersTabView(page: page)
            case .bans: BansTabView(page: page)
            case .outputs: OutputsTabView(page: page)
            }
        }
    }
}

// ---- Settings ----

private struct SettingsTabView: View {
    @ObservedObject var page: ManageRoomModel

    var body: some View {
        let s = page.state
        if let form = s.settings {
            if let room = s.room {
                Section {
                    if form.readOnly {
                        Text(form.readOnlyText).foregroundColor(.secondary).accessibilityIdentifier("manage.settings.readOnly")
                    }
                    RoomFieldsRows(page: page, f: room)
                } header: {
                    Text(MT.ROOM)
                }
            }
            SettingGroupsView(page: page, form: form)
            SaveSection(page: page, form: form, id: "manage.settings") { $0.saveSettings() }
            if s.canDelete {
                Section {
                    Text(MT.DELETE_TEXT).foregroundColor(.secondary).accessibilityIdentifier("manage.delete.text")
                    Button(MT.DELETE_ROOM, role: .destructive) { page.run { $0.deleteRoom() } }
                        .disabled(s.deleting)
                        .accessibilityIdentifier("manage.delete.button")
                    if let e = s.deleteError { ErrorText(e, id: "manage.delete.error") }
                } header: {
                    Text(MT.DELETE_THE_ROOM).accessibilityIdentifier("manage.delete")
                }
            }
        }
    }
}

/// Name, Link name with the room's address under it, Visibility and Control.
private struct RoomFieldsRows: View {
    @ObservedObject var page: ManageRoomModel
    let f: RoomFields

    var body: some View {
        TextField(MT.NAME, text: page.binding({ $0.room?.name ?? "" }) { $0.setName(text: $1) })
            .disabled(!f.enabled)
            .accessibilityIdentifier("manage.field.name")
        VStack(alignment: .leading, spacing: 4) {
            TextField(MT.LINK_NAME, text: page.binding({ $0.room?.slug ?? "" }) { $0.setSlug(text: $1) })
                .disableAutocorrection(true)
                #if os(iOS)
                .textInputAutocapitalization(.never)
                .keyboardType(.URL)
                #endif
                .disabled(!f.enabled)
                .accessibilityIdentifier("manage.field.slug")
            Text(f.addressText).font(.caption).foregroundColor(.secondary).accessibilityIdentifier("manage.field.slug.address")
        }
        ChoicePicker(label: MT.VISIBILITY, choices: f.visibilityChoices, value: f.visibility, enabled: f.enabled,
                     id: "manage.field.visibility") { v in page.run { $0.setVisibility(v: v) } }
        ChoicePicker(label: MT.CONTROL, choices: f.controlChoices, value: f.controlMode, enabled: f.enabled,
                     id: "manage.field.control") { v in page.run { $0.setControlMode(m: v) } }
    }
}

/// The setting groups of a form, a section each, with their notes at the bottom.
private struct SettingGroupsView: View {
    @ObservedObject var page: ManageRoomModel
    let form: SettingsForm

    var body: some View {
        ForEach(form.groups, id: \.id) { g in
            Section {
                ForEach(g.fields, id: \.key) { f in
                    SettingRowView(page: page, f: f)
                }
                ForEach(Array(g.notes.enumerated()), id: \.offset) { i, n in
                    Text(n).font(.callout).foregroundColor(.secondary)
                        .accessibilityIdentifier("manage.group." + g.id + ".note.\(i)")
                }
            } header: {
                Text(g.title).accessibilityIdentifier("manage.group." + g.id)
            }
        }
    }
}

/// One setting: its control, then the default, the server's reason (red), the cap and the help.
private struct SettingRowView: View {
    @ObservedObject var page: ManageRoomModel
    let f: SettingField

    var body: some View {
        let id = "manage.setting." + f.key
        VStack(alignment: .leading, spacing: 4) {
            control(id)
            Text(f.defaultText).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".default")
            if let r = f.disabledReason {
                Text(r).font(.caption).foregroundColor(.red).accessibilityIdentifier(id + ".disabled")
            }
            if let c = f.capNote {
                Text(c).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".cap")
            }
            if let h = f.help {
                Text(h).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".help")
            }
        }
        .padding(.vertical, 2)
    }

    @ViewBuilder
    private func control(_ id: String) -> some View {
        let key = f.key
        switch f.kind {
        case .bool:
            Toggle(f.label, isOn: Binding(get: { f.checked }, set: { on in page.run { $0.setChecked(key: key, on: on) } }))
                .toggleStyle(.switch)
                .disabled(!f.enabled)
                .accessibilityIdentifier(id)
        case .select:
            ChoicePicker(label: f.label, choices: f.options, value: f.text, enabled: f.enabled, id: id) { v in
                page.run { $0.setValue(key: key, text: v) }
            }
        default:
            VStack(alignment: .leading, spacing: 2) {
                Text(f.label).font(.subheadline)
                TextField(f.label, text: Binding(get: { f.text }, set: { v in page.run { $0.setValue(key: key, text: v) } }),
                          prompt: f.placeholder.map { Text($0) })
                    .labelsHidden()
                    .disableAutocorrection(true)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .keyboardType(keyboard)
                    #endif
                    .textFieldStyle(.roundedBorder)
                    .disabled(!f.enabled)
                    .accessibilityIdentifier(id)
            }
        }
    }

    #if os(iOS)
    private var keyboard: UIKeyboardType {
        switch f.kind {
        case .int: return .numberPad
        case .threshold: return .decimalPad
        default: return .URL
        }
    }
    #endif
}

/// Save settings / Save output settings with its status and error (not for moderators).
private struct SaveSection: View {
    @ObservedObject var page: ManageRoomModel
    let form: SettingsForm
    let id: String
    let save: (ManageRoomViewModel) -> Void

    var body: some View {
        if !form.readOnly {
            Section {
                Button(form.saveLabel) { page.run(save) }
                    .disabled(form.saving)
                    .accessibilityIdentifier(id + ".save")
                if let saved = form.saved {
                    Text(saved).foregroundColor(.secondary).accessibilityIdentifier(id + ".saved")
                }
                if let e = form.error { ErrorText(e, id: id + ".error") }
            }
        }
    }
}

// ---- Members ----

private struct MembersTabView: View {
    @ObservedObject var page: ManageRoomModel

    var body: some View {
        let m = page.state.members
        Section {
            ForEach(m.rows, id: \.id) { r in
                MemberRowView(page: page, r: r)
            }
            if m.loading && m.rows.isEmpty {
                Text(MT.LOADING).foregroundColor(.secondary).accessibilityIdentifier("manage.members.loading")
            }
            if m.more {
                Button(MT.LOAD_MORE) { page.run { $0.moreMembers() } }
                    .disabled(m.loading)
                    .accessibilityIdentifier("manage.members.more")
            }
            if let e = m.error { ErrorText(e, id: "manage.members.error") }
        } header: {
            Text(ManageTab.members.label).accessibilityIdentifier("manage.members")
        }
        if !m.addRoles.isEmpty {
            Section {
                TextField(MT.USERNAME, text: page.binding({ $0.members.addUsername }) { $0.setAddUsername(text: $1) })
                    .disableAutocorrection(true)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    #endif
                    .onSubmit { page.run { $0.addMember() } }
                    .accessibilityIdentifier("manage.add.username")
                ChoicePicker(label: MT.ROLE, choices: m.addRoles, value: m.addRole, enabled: true, id: "manage.add.role") { v in
                    page.run { $0.setAddRole(role: v) }
                }
                Button(MT.ADD) { page.run { $0.addMember() } }
                    .disabled(m.adding || m.addUsername.trimmingCharacters(in: .whitespaces).isEmpty)
                    .accessibilityIdentifier("manage.add")
                if let e = m.addError { ErrorText(e, id: "manage.add.error") }
            } header: {
                Text(MT.ADD)
            }
        }
    }
}

/// A member: name, role and since, then the buttons the viewer may use on them.
private struct MemberRowView: View {
    @ObservedObject var page: ManageRoomModel
    let r: MemberRow

    var body: some View {
        let id = "manage.member." + r.id
        let userId = r.id
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Text(r.user.name).fontWeight(.semibold).lineLimit(1)
                Text(r.roleText).accessibilityIdentifier(id + ".role")
                Spacer(minLength: 4)
                Text(r.since).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".since")
            }
            FlowButtons {
                if !r.roleChoices.isEmpty {
                    Menu {
                        ForEach(pairs(r.roleChoices), id: \.0) { c in
                            Button(c.1) { page.run { $0.setMemberRole(userId: userId, role: c.0) } }
                                .accessibilityIdentifier(id + ".roleMenu." + c.0)
                        }
                    } label: {
                        Text(MT.ROLE + ": " + (pairs(r.roleChoices).first(where: { $0.0 == r.role })?.1 ?? r.role))
                    }
                    .disabled(r.busy)
                    .accessibilityIdentifier(id + ".roleMenu")
                }
                if r.canMakeOwner {
                    Button(MT.MAKE_OWNER) { page.run { $0.makeOwner(userId: userId) } }
                        .disabled(r.busy)
                        .accessibilityIdentifier(id + ".makeOwner")
                }
                if r.canTimeOut {
                    Button(MT.TIME_OUT) { page.run { $0.timeOut(userId: userId) } }
                        .disabled(r.busy)
                        .accessibilityIdentifier(id + ".timeOut")
                }
                if let l = r.removeLabel {
                    Button(l) { page.run { $0.removeMember(userId: userId) } }
                        .disabled(r.busy)
                        .accessibilityIdentifier(id + ".remove")
                }
                if r.canLeave {
                    Button(MT.LEAVE) { page.run { $0.leaveRole() } }
                        .accessibilityIdentifier(id + ".leave")
                }
            }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(id)
    }
}

// ---- Bans ----

private struct BansTabView: View {
    @ObservedObject var page: ManageRoomModel

    var body: some View {
        let b = page.state.bans
        Section {
            ForEach(b.rows, id: \.key) { r in
                let id = "manage.ban." + r.key
                let key = r.key
                HStack(alignment: .center, spacing: 12) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(r.person.name).fontWeight(.semibold)
                        Text(r.restriction).accessibilityIdentifier(id + ".restriction")
                        Text(r.identifiedBy + (r.ip.map { " " + $0 } ?? ""))
                            .font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".identifiedBy")
                        if let c = r.coveredNote {
                            Text(c).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".covered")
                        }
                        Text(r.since).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".since")
                    }
                    Spacer(minLength: 8)
                    Button(MT.UNBAN) { page.run { $0.unban(key: key) } }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier(id + ".unban")
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier(id)
            }
            if let empty = b.emptyText {
                Text(empty).foregroundColor(.secondary).accessibilityIdentifier("manage.bans.empty")
            }
            if b.more {
                Button(MT.LOAD_MORE) { page.run { $0.moreBans() } }.accessibilityIdentifier("manage.bans.more")
            }
            if let e = b.error { ErrorText(e, id: "manage.bans.error") }
        } header: {
            Text(ManageTab.bans.label).accessibilityIdentifier("manage.bans")
        } footer: {
            Text(b.intro).accessibilityIdentifier("manage.bans.intro")
        }
    }
}

// ---- Outputs ----

private struct OutputsTabView: View {
    @ObservedObject var page: ManageRoomModel

    var body: some View {
        let s = page.state
        let o = s.outputs
        Section {
            Text(o.intro).foregroundColor(.secondary).accessibilityIdentifier("manage.outputs.intro")
            if let e = o.error { ErrorText(e, id: "manage.outputs.error") }
            if o.blocks == nil && o.loading {
                Text(MT.LOADING).foregroundColor(.secondary).accessibilityIdentifier("manage.outputs.loading")
            }
            if o.blocks != nil && o.ownerOnly {
                Text(MT.OWNER_ONLY).foregroundColor(.secondary).accessibilityIdentifier("manage.outputs.ownerOnly")
            }
        } header: {
            Text(MT.STREAM_OUTPUTS).accessibilityIdentifier("manage.outputs")
        }
        if let blocks = o.blocks {
            ForEach(blocks, id: \.kind) { b in
                OutputBlockView(page: page, b: b, copied: o.copiedField)
            }
            if !o.notes.isEmpty {
                Section {
                    ForEach(Array(o.notes.enumerated()), id: \.offset) { i, n in
                        Text(n).font(.callout).foregroundColor(.secondary).accessibilityIdentifier("manage.outputs.note.\(i)")
                    }
                }
            }
        }
        if let form = s.outputSettings {
            if form.readOnly {
                Section {
                    Text(form.readOnlyText).foregroundColor(.secondary).accessibilityIdentifier("manage.outputSettings.readOnly")
                }
            }
            SettingGroupsView(page: page, form: form)
            SaveSection(page: page, form: form, id: "manage.outputSettings") { $0.saveOutputSettings() }
        }
    }
}

/// One output: its state and description, its URL(s) with Copy and Share, the RTMP push's parts, the buttons and
/// the RTMP form.
private struct OutputBlockView: View {
    @ObservedObject var page: ManageRoomModel
    let b: OutputBlock
    let copied: String?

    var body: some View {
        let id = "manage.output." + b.kind
        let kind = b.kind
        Section {
            if let st = b.stateLine { Text(st).accessibilityIdentifier(id + ".state") }
            if let d = b.description_ {
                Text(d).font(.callout).foregroundColor(.secondary).accessibilityIdentifier(id + ".description")
            }
            if let url = b.url {
                CopyRow(page: page, field: kind + ".url", text: url, copied: copied, share: true)
            }
            if let insecure = b.insecureUrl {
                VStack(alignment: .leading, spacing: 4) {
                    Text(MT.FOR_PLAIN_HTTP).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".insecureLabel")
                    CopyRow(page: page, field: kind + ".insecure", text: insecure, copied: copied, share: true)
                }
            }
            if let w = b.cleartextWarning { ErrorText(w, id: id + ".cleartext") }
            if let r = b.rtmp { rtmpRows(r, id: id) }
            if b.canCreate || b.canTurnOn || b.rtmp?.canSetUp == true || b.rtmp?.canChange == true || b.canRotate
                || b.canTurnOff || b.canRemove {
                FlowButtons {
                    if b.canCreate || b.canTurnOn {
                        Button(MT.TURN_ON) { page.run { $0.turnOnOutput(kind: kind) } }.accessibilityIdentifier(id + ".turnOn")
                    }
                    if b.rtmp?.canSetUp == true {
                        Button(MT.SET_UP_RTMP) { page.run { $0.openRtmpForm() } }.accessibilityIdentifier(id + ".setUp")
                    }
                    if b.rtmp?.canChange == true {
                        Button(MT.CHANGE_TARGET) { page.run { $0.openRtmpForm() } }.accessibilityIdentifier(id + ".change")
                    }
                    if b.canRotate {
                        Button(MT.ROTATE_URL) { page.run { $0.rotateOutput(kind: kind) } }.accessibilityIdentifier(id + ".rotate")
                    }
                    if b.canTurnOff {
                        Button(MT.TURN_OFF) { page.run { $0.turnOffOutput(kind: kind) } }.accessibilityIdentifier(id + ".turnOff")
                    }
                    if b.canRemove {
                        Button(MT.REMOVE, role: .destructive) { page.run { $0.removeOutput(kind: kind) } }
                            .accessibilityIdentifier(id + ".remove")
                    }
                }
            }
            if let f = b.rtmp?.form { RtmpFormRows(page: page, f: f) }
        } header: {
            Text(b.title).accessibilityIdentifier(id)
        }
    }

    @ViewBuilder
    private func rtmpRows(_ r: RtmpPart, id: String) -> some View {
        if let st = r.status { Text(MT.STATUS + st).accessibilityIdentifier(id + ".status") }
        if let d = r.detail { Text(d).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".detail") }
        if let t = r.target { Text(MT.TARGET + t).textSelection(.enabled).accessibilityIdentifier(id + ".target") }
        if let key = r.key {
            VStack(alignment: .leading, spacing: 4) {
                Text(MT.STREAM_KEY).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".keyLabel")
                SecretRow(page: page, field: "rtmp.key", secret: key, copied: copied)
            }
        }
        if r.noKey { Text(MT.NO_STREAM_KEY).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".noKey") }
        if let v = r.viewerUrl {
            VStack(alignment: .leading, spacing: 4) {
                Text(MT.VIEWER_URL).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".viewerLabel")
                CopyRow(page: page, field: "rtmp.viewer", text: v, copied: copied, share: true)
            }
        }
        if r.noViewerUrl {
            Text(MT.NO_VIEWER_URL).font(.caption).foregroundColor(.secondary).accessibilityIdentifier(id + ".noViewer")
        }
    }
}

/// A URL (selectable) with Copy, Share (the system share sheet) and "Copied." after a copy.
private struct CopyRow: View {
    @ObservedObject var page: ManageRoomModel
    let field: String
    let text: String
    let copied: String?
    let share: Bool

    var body: some View {
        let id = "manage.copy." + field
        VStack(alignment: .leading, spacing: 6) {
            Text(text)
                .font(.callout.monospaced())
                .textSelection(.enabled)
                .lineLimit(3)
                .accessibilityIdentifier(id)
            HStack(spacing: 12) {
                Button(MT.COPY) { page.copy(text, field: field) }
                    .accessibilityIdentifier(id + ".copy")
                if share { ShareButton(text: text, id: id + ".share") }
                if copied == field {
                    Text(MT.COPIED).foregroundColor(.secondary).accessibilityIdentifier(id + ".copied")
                }
            }
            .buttonStyle(.bordered)
        }
        .padding(.vertical, 2)
    }
}

/// The RTMP key: dots until Reveal; Copy copies it either way.
private struct SecretRow: View {
    @ObservedObject var page: ManageRoomModel
    let field: String
    let secret: String
    let copied: String?
    @State private var shown = false

    var body: some View {
        let id = "manage.copy." + field
        VStack(alignment: .leading, spacing: 6) {
            Group {
                if shown {
                    Text(secret).textSelection(.enabled)
                } else {
                    Text(String(repeating: "•", count: min(max(secret.count, 8), 24)))
                }
            }
            .font(.callout.monospaced())
            .accessibilityIdentifier(id)
            HStack(spacing: 12) {
                Button(shown ? MT.HIDE : MT.REVEAL) { shown.toggle() }
                    .accessibilityIdentifier(id + ".reveal")
                Button(MT.COPY) { page.copy(secret, field: field) }
                    .accessibilityIdentifier(id + ".copy")
                if copied == field {
                    Text(MT.COPIED).foregroundColor(.secondary).accessibilityIdentifier(id + ".copied")
                }
            }
            .buttonStyle(.bordered)
        }
        .padding(.vertical, 2)
    }
}

/// Set up RTMP push / Change target or key: the ingest URL, the key, Remove the stream key, the note, Save / Cancel.
private struct RtmpFormRows: View {
    @ObservedObject var page: ManageRoomModel
    let f: RtmpForm

    var body: some View {
        TextField(MT.INGEST_URL, text: page.binding({ rtmpForm($0)?.url ?? "" }) { $0.setRtmpUrl(text: $1) },
                  prompt: Text(MT.INGEST_PLACEHOLDER))
            .disableAutocorrection(true)
            #if os(iOS)
            .textInputAutocapitalization(.never)
            .keyboardType(.URL)
            #endif
            .accessibilityIdentifier("manage.rtmpForm.url")
        SecureField(MT.STREAM_KEY_LABEL, text: page.binding({ rtmpForm($0)?.key ?? "" }) { $0.setRtmpKey(text: $1) },
                    prompt: Text(f.keyPlaceholder))
            .accessibilityIdentifier("manage.rtmpForm.key")
        if f.hasKey {
            Toggle(MT.REMOVE_KEY, isOn: Binding(get: { f.removeKey }, set: { on in page.run { $0.setRtmpRemoveKey(on: on) } }))
                .accessibilityIdentifier("manage.rtmpForm.removeKey")
        }
        Text(f.note).font(.caption).foregroundColor(.secondary).accessibilityIdentifier("manage.rtmpForm.note")
        FlowButtons {
            Button(f.saveLabel) { page.run { $0.saveRtmp() } }
                .buttonStyle(.borderedProminent)
                .disabled(f.saving)
                .accessibilityIdentifier("manage.rtmpForm.save")
            Button(MT.CANCEL) { page.run { $0.closeRtmpForm() } }
                .accessibilityIdentifier("manage.rtmpForm.cancel")
        }
        if let e = f.error { ErrorText(e, id: "manage.rtmpForm.error") }
    }

    private func rtmpForm(_ s: ManageRoomState) -> RtmpForm? {
        s.outputs.blocks?.first(where: { $0.rtmp?.form != nil })?.rtmp?.form
    }
}

/// Share: the system share sheet with `text` (`ShareLink` on iOS 16 / macOS 13; iOS 15 presents the activity view).
private struct ShareButton: View {
    let text: String
    let id: String

    var body: some View {
        if #available(iOS 16, macOS 13, *) {
            ShareLink(item: text) { Text(MT.SHARE) }
                .accessibilityIdentifier(id)
        } else {
            #if os(iOS)
            Button(MT.SHARE) { presentShareSheet(text) }
                .accessibilityIdentifier(id)
            #endif
        }
    }
}

#if os(iOS)
/// iOS 15's share sheet: the activity view over the frontmost view controller.
private func presentShareSheet(_ text: String) {
    let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        .first(where: { $0.activationState == .foregroundActive })
    guard var top = scene?.windows.first(where: { $0.isKeyWindow })?.rootViewController else { return }
    while let p = top.presentedViewController { top = p }
    let sheet = UIActivityViewController(activityItems: [text], applicationActivities: nil)
    sheet.popoverPresentationController?.sourceView = top.view
    sheet.popoverPresentationController?.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
    top.present(sheet, animated: true)
}
#endif

// ---- Questions ----

extension View {
    /// Manage Room's question (`ManageRoomState.question`): the time out's minutes in a sheet (the field with its
    /// error), the others' yes / no in an alert (destructive where it removes something).
    func manageQuestions(_ page: ManageRoomModel) -> some View {
        modifier(ManageQuestionsModifier(page: page))
    }
}

private struct ManageQuestionsModifier: ViewModifier {
    @ObservedObject var page: ManageRoomModel

    func body(content: Content) -> some View {
        let q = page.state.question
        content
            .sheet(isPresented: Binding(get: { q?.input != nil }, set: { if !$0 { cancel() } })) {
                if let q { MinutesSheet(page: page, question: q) }
            }
            .alert(
                q?.text ?? "",
                isPresented: Binding(get: { q != nil && q?.input == nil }, set: { if !$0 { cancel() } }),
                presenting: q
            ) { q in
                Button(q.okLabel, role: q.danger ? .destructive : nil) { page.run { $0.answer(ok: true) } }
                    .accessibilityIdentifier("manage.question.ok")
                Button(q.cancelLabel, role: .cancel) { page.run { $0.answer(ok: false) } }
                    .accessibilityIdentifier("manage.question.cancel")
            }
    }

    /// The question went away without a button (swiped down, Escape): it is cancelled, unless a button already
    /// answered it (the binding may be told before or after the button's action).
    private func cancel() {
        let asked = page.state.question
        DispatchQueue.main.async {
            if let asked, page.state.question == asked { page.run { $0.answer(ok: false) } }
        }
    }
}

/// The time out's question: how many minutes, checked by the shared view model (the error under the field).
private struct MinutesSheet: View {
    @ObservedObject var page: ManageRoomModel
    let question: ManageQuestion
    @FocusState private var focused: Bool

    var body: some View {
        let q = page.state.question ?? question
        DialogContainer(
            title: q.okLabel,
            okLabel: q.okLabel,
            okEnabled: true,
            okId: "manage.question.ok",
            cancelId: "manage.question.cancel",
            onOK: { page.run { $0.answer(ok: true) } },
            onCancel: { page.run { $0.answer(ok: false) } }
        ) {
            Form {
                Section {
                    TextField(MT.MINUTES, text: page.binding({ $0.question?.input ?? "" }) { $0.setQuestionInput(text: $1) })
                        .focused($focused)
                        #if os(iOS)
                        // The iPad's decimal pad floats over the sheet's Cancel; the docked keyboard doesn't.
                        .keyboardType(UIDevice.current.userInterfaceIdiom == .pad ? .numbersAndPunctuation : .decimalPad)
                        #endif
                        .onSubmit { page.run { $0.answer(ok: true) } }
                        .accessibilityIdentifier("manage.question.input")
                    if let e = q.inputError {
                        Text(e).font(.caption).foregroundColor(.red).accessibilityIdentifier("manage.question.error")
                    }
                } header: {
                    Text(q.text).textCase(nil).accessibilityIdentifier("manage.question.text")
                }
            }
        }
        .onAppear { focused = true }
    }
}

// ---- Small parts ----

/// A labelled choice (the web's select) as a menu picker.
private struct ChoicePicker: View {
    let label: String
    let choices: [KotlinPair<NSString, NSString>]
    let value: String
    let enabled: Bool
    let id: String
    let pick: (String) -> Void

    var body: some View {
        Picker(label, selection: Binding(get: { value }, set: { v in if v != value { pick(v) } })) {
            ForEach(pairs(choices), id: \.0) { c in
                Text(c.1).tag(c.0)
            }
        }
        .pickerStyle(.menu)
        .disabled(!enabled)
        .accessibilityIdentifier(id)
    }
}

/// A row of buttons that wraps (each button acts alone inside a form row).
private struct FlowButtons<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        if #available(iOS 16, macOS 13, *) {
            FlowLayout(spacing: 8) { content() }
                .buttonStyle(.bordered)
        } else {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) { content() }
            }
            .buttonStyle(.bordered)
        }
    }
}

/// Lays its children out left to right, wrapping to the next line when the width runs out.
@available(iOS 16, macOS 13, *)
private struct FlowLayout: Layout {
    let spacing: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(width: proposal.width ?? .infinity, subviews)
        let width = rows.map { $0.width }.max() ?? 0
        let height = rows.reduce(0) { $0 + $1.height } + spacing * CGFloat(max(rows.count - 1, 0))
        return CGSize(width: proposal.width ?? width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in arrange(width: bounds.width, subviews) {
            var x = bounds.minX
            for i in row.items {
                let size = subviews[i].sizeThatFits(.unspecified)
                subviews[i].place(at: CGPoint(x: x, y: y + (row.height - size.height) / 2), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + spacing
        }
    }

    private struct Row {
        var items: [Int] = []
        var width: CGFloat = 0
        var height: CGFloat = 0
    }

    private func arrange(width: CGFloat, _ subviews: Subviews) -> [Row] {
        var rows: [Row] = []
        var row = Row()
        for i in subviews.indices {
            let size = subviews[i].sizeThatFits(.unspecified)
            if !row.items.isEmpty && row.width + spacing + size.width > width {
                rows.append(row)
                row = Row()
            }
            row.width += (row.items.isEmpty ? 0 : spacing) + size.width
            row.height = max(row.height, size.height)
            row.items.append(i)
        }
        if !row.items.isEmpty { rows.append(row) }
        return rows
    }
}

private struct ErrorText: View {
    let text: String
    let id: String

    init(_ text: String, id: String) {
        self.text = text
        self.id = id
    }

    var body: some View {
        Text(text).foregroundColor(.red).accessibilityIdentifier(id)
    }
}

/// Kotlin's (value, label) pairs as Swift tuples.
private func pairs(_ list: [KotlinPair<NSString, NSString>]) -> [(String, String)] {
    list.map { (String($0.first ?? ""), String($0.second ?? "")) }
}
