import Shared
import SwiftUI

// Administration → Users: the users (a `Table` with their pictures when wide on macOS and iPadOS 16+, rows in a form
// otherwise; search, Show deleted users with Purge…, Load more, Create a user) and a user's panel (beside the list when
// wide, in its place with "All users" when narrow): the picture (the settings' square crop), display name, roles, a
// temporary password, disable / enable, the sessions with their IP addresses (only for ip.view), Import a music
// library, Delete user… / Delete and purge… with the username typed out.

struct AdminUsersSection: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel
    let wide: Bool
    /// The panel beside the list (else in its place, with All users).
    let panelBeside: Bool

    var body: some View {
        let s = admin.users
        Group {
            if wide && !panelBeside, let p = s.panel {
                AdminForm(admin: admin, wide: true, id: "admin.user.panel") {
                    AdminNotice(notice: s.notice, error: s.error, prefix: "admin.users")
                    Section {
                        Button { admin.runUsers { $0.closePanel() } } label: {
                            Label(AR.BACK_TO_USERS, systemImage: "chevron.backward")
                        }
                        .accessibilityIdentifier("admin.user.back")
                    }
                    AdminUserPanelRows(frame: frame, admin: admin, panel: p)
                }
                .id(p.id)
            } else if wide {
                HStack(spacing: 0) {
                    usersList
                        .frame(maxWidth: .infinity)
                    if let p = s.panel {
                        Divider()
                        AdminForm(admin: admin, wide: true, id: "admin.user.panel") {
                            AdminUserPanelRows(frame: frame, admin: admin, panel: p)
                        }
                        .frame(maxWidth: .infinity)
                        .id(p.id)
                    }
                }
            } else {
                AdminForm(admin: admin, wide: false, id: "admin.users") {
                    AdminNotice(notice: s.notice, error: s.error, prefix: "admin.users")
                    if let p = s.panel {
                        Section {
                            Button { admin.runUsers { $0.closePanel() } } label: {
                                Label(AR.BACK_TO_USERS, systemImage: "chevron.backward")
                            }
                            .accessibilityIdentifier("admin.user.back")
                        }
                        AdminUserPanelRows(frame: frame, admin: admin, panel: p)
                            .id(p.id)
                    } else {
                        AdminUserListRows(frame: frame, admin: admin)
                    }
                }
            }
        }
        .adminUserDialogs(admin)
    }

    @ViewBuilder
    private var usersList: some View {
        if #available(iOS 16, macOS 13, *) {
            AdminUsersTablePage(frame: frame, admin: admin)
        } else {
            AdminForm(admin: admin, wide: true, id: "admin.users") {
                AdminNotice(notice: admin.users.notice, error: admin.users.error, prefix: "admin.users")
                AdminUserListRows(frame: frame, admin: admin)
            }
        }
    }
}

// ---- The list ----

/// The list's controls: search and Show deleted users.
private struct AdminUserControls: View {
    @ObservedObject var admin: AdminModel

    var body: some View {
        let s = admin.users
        AdminSearchField(placeholder: AR.USERS_SEARCH, id: "admin.users.search", initial: s.query) { q in
            admin.runUsers { $0.search(query: q) }
        }
        Toggle(AR.SHOW_DELETED, isOn: Binding(get: { s.showDeleted }, set: { v in admin.runUsers { $0.setShowDeleted(show: v) } }))
            .accessibilityIdentifier("admin.users.showDeleted")
    }
}

/// The users as form rows (narrow, and iOS 15).
private struct AdminUserListRows: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel

    var body: some View {
        let s = admin.users
        Section {
            AdminUserControls(admin: admin)
        }
        Section {
            if !s.loaded { AdminMuted(FT.LOADING) }
            if s.loaded && s.rows.isEmpty && s.error == nil { AdminMuted(s.emptyText, id: "admin.users.empty") }
            ForEach(s.rows) { r in
                AdminUserRowView(frame: frame, admin: admin, row: r)
            }
            AdminLoadMore(visible: s.hasMore, busy: s.loadingMore, id: "admin.users.more") { admin.runUsers { $0.loadMore() } }
        }
        if !s.showDeleted {
            Section {
                AdminCreateUserRows(admin: admin)
            } header: {
                AdminHeading(text: AR.CREATE_USER_HEADING)
            }
            .id("create." + String(s.createdCount))
        }
    }
}

private struct AdminUserRowView: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel
    let row: AdminUserRow

    private var tag: String { "admin.user." + row.id }

    var body: some View {
        if row.deleted {
            HStack(spacing: 12) {
                AvatarCircleView(url: nil, letter: "", colour: 0, deleted: true, size: 36, headers: frame.imageHeaders, id: tag + ".avatar")
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.displayName).fontWeight(.semibold).foregroundColor(.secondary)
                    AdminSmall(row.id)
                    AdminSmall(row.deletedText)
                }
                Spacer(minLength: 0)
                Button(AR.PURGE_BUTTON, role: .destructive) { admin.runUsers { $0.askPurge(id: row.id) } }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier(tag + ".purge")
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier(tag)
        } else {
            Button { admin.runUsers { $0.select(id: row.id) } } label: {
                HStack(spacing: 12) {
                    AvatarCircleView(url: row.pictureUrl, letter: row.letter, colour: Int(row.colour), size: 36, headers: frame.imageHeaders, id: tag + ".avatar")
                    VStack(alignment: .leading, spacing: 2) {
                        Text(row.username).fontWeight(row.selected ? .bold : .semibold).foregroundColor(.primary)
                        if !row.displayName.isEmpty { AdminSmall(row.displayName) }
                        AdminSmall([row.roles, row.status].filter { !$0.isEmpty }.joined(separator: " · "), id: tag + ".status")
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityAddTraits(row.selected ? .isSelected : [])
            .accessibilityIdentifier(tag)
        }
    }
}

/// The users as a `Table` (wide, macOS 13 and iPadOS 16+), in a scrolling page with the controls and Create a user.
@available(iOS 16, macOS 13, *)
private struct AdminUsersTablePage: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel

    var body: some View {
        let s = admin.users
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                AdminNotice(notice: s.notice, error: s.error, prefix: "admin.users")
                AdminUserControls(admin: admin)
                if !s.loaded { AdminMuted(FT.LOADING) }
                if s.loaded && s.rows.isEmpty && s.error == nil {
                    AdminMuted(s.emptyText, id: "admin.users.empty")
                } else {
                    table(s)
                        .frame(height: adminTableHeight(rows: s.rows.count))
                        .accessibilityIdentifier("admin.users.table")
                }
                AdminLoadMore(visible: s.hasMore, busy: s.loadingMore, id: "admin.users.more") { admin.runUsers { $0.loadMore() } }
                if !s.showDeleted {
                    GroupBox {
                        VStack(alignment: .leading, spacing: 8) {
                            AdminCreateUserRows(admin: admin)
                        }
                        .textFieldStyle(.roundedBorder)
                    } label: {
                        AdminHeading(text: AR.CREATE_USER_HEADING)
                    }
                    .id("create." + String(s.createdCount))
                }
            }
            .padding(16)
        }
        .accessibilityIdentifier("admin.users")
    }

    @ViewBuilder
    private func table(_ s: AdminUsersState) -> some View {
        if s.showDeleted {
            Table(s.rows) {
                TableColumn(AR.COL_USERNAME) { r in
                    HStack(spacing: 8) {
                        AvatarCircleView(url: nil, letter: "", colour: 0, deleted: true, size: 28, headers: frame.imageHeaders, id: "admin.user.\(r.id).avatar")
                        Text(r.displayName).foregroundColor(.secondary)
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("admin.user." + r.id)
                }
                TableColumn(AR.COL_STATUS) { r in Text(r.deletedText).foregroundColor(.secondary) }
                TableColumn("") { r in
                    Button(AR.PURGE_BUTTON, role: .destructive) { admin.runUsers { $0.askPurge(id: r.id) } }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("admin.user.\(r.id).purge")
                }
                .width(110)
            }
        } else {
            Table(s.rows, selection: Binding<String?>(
                get: { s.panel?.id },
                set: { id in
                    if let id { admin.runUsers { $0.select(id: id) } } else if s.panel != nil { admin.runUsers { $0.closePanel() } }
                }
            )) {
                TableColumn(AR.COL_USERNAME) { r in
                    HStack(spacing: 8) {
                        AvatarCircleView(url: r.pictureUrl, letter: r.letter, colour: Int(r.colour), size: 28, headers: frame.imageHeaders, id: "admin.user.\(r.id).avatar")
                        Text(r.username).fontWeight(.semibold)
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("admin.user." + r.id)
                }
                TableColumn(AR.COL_DISPLAY_NAME) { r in Text(r.displayName) }
                TableColumn(AR.COL_ROLES) { r in Text(r.roles) }
                TableColumn(AR.COL_STATUS) { r in Text(r.status).accessibilityIdentifier("admin.user.\(r.id).status") }
            }
        }
    }
}

/// Create a user: username, display name, a temporary password, and Create user.
private struct AdminCreateUserRows: View {
    @ObservedObject var admin: AdminModel
    @State private var username = ""
    @State private var displayName = ""
    @State private var password = ""

    var body: some View {
        let s = admin.users
        TextField(AR.USERNAME, text: limited($username, Int(AR.USERNAME_MAX)))
            .plainEntry()
            .accessibilityIdentifier("admin.users.create.username")
        TextField(AR.DISPLAY_NAME_OPTIONAL, text: limited($displayName, Int(AR.DISPLAY_NAME_MAX)))
            .accessibilityIdentifier("admin.users.create.displayName")
        TextField(AR.TEMPORARY_PASSWORD, text: $password)
            .plainEntry()
            .accessibilityIdentifier("admin.users.create.password")
        AdminSmall(AR.TEMPORARY_PASSWORD_HINT)
        Button(AR.CREATE_USER) { admin.runUsers { $0.createUser(username: username, displayName: displayName, password: password) } }
            .disabled(s.creating || username.trimmingCharacters(in: .whitespaces).isEmpty)
            .accessibilityIdentifier("admin.users.create.go")
        if let e = s.createError { AdminError(e, id: "admin.users.create.error") }
    }
}

/// A text binding that keeps at most `max` characters.
func limited(_ b: Binding<String>, _ max: Int) -> Binding<String> {
    Binding(get: { b.wrappedValue }, set: { b.wrappedValue = String($0.prefix(max)) })
}

// ---- The user's panel ----

private struct AdminUserPanelRows: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel
    let panel: AdminUserPanel

    var body: some View {
        let p = panel
        Section {
            VStack(alignment: .leading, spacing: 2) {
                Text(p.username).font(.title2.weight(.semibold)).accessibilityIdentifier("admin.user.panel.title")
                AdminSmall(p.detail, id: "admin.user.panel.detail")
            }
        }
        Section {
            HStack(spacing: 16) {
                AvatarCircleView(url: p.pictureUrl, letter: p.letter, colour: Int(p.colour), size: 72, headers: frame.imageHeaders, id: "admin.user.avatar" + (p.pictureUrl != nil ? ".picture" : ".letter"))
                VStack(alignment: .leading, spacing: 8) {
                    Button(AR.CHANGE_PICTURE) { admin.pickPicture() }
                        .buttonStyle(.borderless)
                        .disabled(p.pictureBusy)
                        .accessibilityIdentifier("admin.user.avatar.change")
                    if p.pictureUrl != nil {
                        Button(AR.REMOVE_PICTURE, role: .destructive) { admin.runUsers { $0.askRemovePicture() } }
                            .buttonStyle(.borderless)
                            .disabled(p.pictureBusy)
                            .accessibilityIdentifier("admin.user.avatar.remove")
                    }
                }
            }
            if let e = p.pictureError { AdminError(e, id: "admin.user.avatar.error") }
        } header: {
            AdminHeading(text: AR.PROFILE_PICTURE)
        }
        AdminUserNameRows(admin: admin, panel: p)
            .id("name." + p.id + "." + p.displayName)
        AdminUserRolesRows(admin: admin, panel: p)
            .id("roles." + p.id + "." + p.roles.map { $0.id + ($0.held ? "1" : "0") }.joined())
        AdminUserPasswordRows(admin: admin, panel: p)
            .id("password." + p.id)
        Section {
            Button(p.disabled ? AR.ENABLE_ACCOUNT : AR.DISABLE_ACCOUNT) { admin.runUsers { $0.toggleDisabled() } }
                .disabled(p.busy)
                .accessibilityIdentifier("admin.user.disable")
            if let e = p.disableError { AdminError(e, id: "admin.user.disable.error") }
        }
        if let ip = p.ipSessions {
            Section {
                if !ip.loaded {
                    Button(AR.SHOW_SESSIONS) { admin.runUsers { $0.loadIpSessions() } }
                        .disabled(ip.loading)
                        .accessibilityIdentifier("admin.user.ip.show")
                }
                if let e = ip.error { AdminError(e, id: "admin.user.ip.error") }
                if ip.loaded && ip.error == nil && ip.rows.isEmpty { AdminMuted(AR.NO_LIVE_SESSIONS, id: "admin.user.ip.none") }
                ForEach(ip.rows, id: \.id) { r in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(r.lines.first ?? "")
                        ForEach(Array(r.lines.dropFirst()), id: \.self) { AdminSmall($0) }
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("admin.user.ip." + r.id)
                }
            } header: {
                AdminHeading(text: AR.SESSIONS_HEADING)
            }
        }
        LibraryImportRows(admin: admin, model: admin.importer(p.id))
        Section {
            Button(AR.DELETE_USER_BUTTON, role: .destructive) { admin.runUsers { $0.askDelete() } }
                .disabled(p.busy)
                .accessibilityIdentifier("admin.user.delete")
            Button(AR.DELETE_AND_PURGE_BUTTON, role: .destructive) { admin.runUsers { $0.askDeleteAndPurge() } }
                .disabled(p.busy)
                .accessibilityIdentifier("admin.user.deletePurge")
        } header: {
            AdminHeading(text: AR.DELETE_USER_HEADING)
        }
    }
}

private struct AdminUserNameRows: View {
    @ObservedObject var admin: AdminModel
    let panel: AdminUserPanel
    @State private var name: String

    init(admin: AdminModel, panel: AdminUserPanel) {
        self.admin = admin
        self.panel = panel
        _name = State(initialValue: panel.displayName)
    }

    var body: some View {
        Section {
            HStack {
                TextField(AR.DISPLAY_NAME, text: limited($name, Int(AR.DISPLAY_NAME_MAX)))
                    .accessibilityIdentifier("admin.user.displayName")
                Button(AR.SAVE) { admin.runUsers { $0.saveDisplayName(name: name) } }
                    .buttonStyle(.borderless)
                    .disabled(panel.busy)
                    .accessibilityIdentifier("admin.user.displayName.save")
            }
            if let e = panel.nameError { AdminError(e, id: "admin.user.displayName.error") }
        } header: {
            AdminHeading(text: AR.DISPLAY_NAME)
        }
    }
}

private struct AdminUserRolesRows: View {
    @ObservedObject var admin: AdminModel
    let panel: AdminUserPanel
    @State private var held: Set<String>

    init(admin: AdminModel, panel: AdminUserPanel) {
        self.admin = admin
        self.panel = panel
        _held = State(initialValue: Set(panel.roles.filter { $0.held }.map { $0.id }))
    }

    var body: some View {
        Section {
            ForEach(panel.roles, id: \.id) { r in
                Toggle(r.name, isOn: Binding(
                    get: { held.contains(r.id) },
                    set: { on in if on { held.insert(r.id) } else { held.remove(r.id) } }
                ))
                .accessibilityIdentifier("admin.user.role." + r.id)
            }
            Button(AR.SAVE_ROLES) { admin.runUsers { $0.saveRoles(roleIds: panel.roles.map { $0.id }.filter { held.contains($0) }) } }
                .disabled(panel.busy)
                .accessibilityIdentifier("admin.user.roles.save")
            if let e = panel.rolesError { AdminError(e, id: "admin.user.roles.error") }
        } header: {
            AdminHeading(text: AR.ROLES)
        }
    }
}

private struct AdminUserPasswordRows: View {
    @ObservedObject var admin: AdminModel
    let panel: AdminUserPanel
    @State private var password = ""

    var body: some View {
        Section {
            HStack {
                TextField(AR.TEMPORARY_PASSWORD, text: $password)
                    .plainEntry()
                    .accessibilityIdentifier("admin.user.password")
                Button(AR.SET_PASSWORD) { admin.runUsers { $0.setTemporaryPassword(password: password) } }
                    .buttonStyle(.borderless)
                    .disabled(panel.busy)
                    .accessibilityIdentifier("admin.user.password.set")
            }
            if let e = panel.passwordError { AdminError(e, id: "admin.user.password.error") }
        } header: {
            AdminHeading(text: AR.TEMPORARY_PASSWORD)
        }
    }
}

// ---- Questions ----

extension View {
    /// The users section's questions: Disable and Remove picture as alerts, Delete user… / Delete and purge… (the
    /// username typed out) and Purge… as sheets (they show the server's refusal).
    fileprivate func adminUserDialogs(_ admin: AdminModel) -> some View {
        modifier(AdminUserDialogsModifier(admin: admin))
    }
}

private struct AdminUserDialogsModifier: ViewModifier {
    @ObservedObject var admin: AdminModel

    func body(content: Content) -> some View {
        let d = admin.users.dialog
        content
            .background(
                Color.clear.alert((d as? AdminUserDialog.Disable)?.text ?? "", isPresented: Binding(
                    get: { admin.users.dialog is AdminUserDialog.Disable },
                    set: { up in if !up && admin.users.dialog is AdminUserDialog.Disable { admin.runUsers { $0.cancelDialog() } } }
                )) {
                    Button(AR.DISABLE, role: .destructive) { admin.runUsers { $0.confirm(typed: "") } }
                        .accessibilityIdentifier("admin.user.disable.confirm.ok")
                    Button(AR.CANCEL, role: .cancel) { admin.runUsers { $0.cancelDialog() } }
                }
            )
            .background(
                Color.clear.alert((d as? AdminUserDialog.RemovePicture)?.text ?? "", isPresented: Binding(
                    get: { admin.users.dialog is AdminUserDialog.RemovePicture },
                    set: { up in if !up && admin.users.dialog is AdminUserDialog.RemovePicture { admin.runUsers { $0.cancelDialog() } } }
                )) {
                    Button(AR.REMOVE_PICTURE, role: .destructive) { admin.runUsers { $0.confirm(typed: "") } }
                        .accessibilityIdentifier("admin.user.avatar.remove.confirm.ok")
                    Button(AR.CANCEL, role: .cancel) { admin.runUsers { $0.cancelDialog() } }
                }
            )
            .background(
                Color.clear.sheet(isPresented: Binding(
                    get: { admin.users.dialog is AdminUserDialog.Delete || admin.users.dialog is AdminUserDialog.Purge },
                    set: { up in
                        if !up && (admin.users.dialog is AdminUserDialog.Delete || admin.users.dialog is AdminUserDialog.Purge) {
                            admin.runUsers { $0.cancelDialog() }
                        }
                    }
                )) {
                    AdminUserQuestionSheet(admin: admin)
                }
            )
    }
}

private struct AdminUserQuestionSheet: View {
    @ObservedObject var admin: AdminModel
    @State private var typed = ""

    var body: some View {
        if let d = admin.users.dialog as? AdminUserDialog.Delete {
            DialogContainer(
                title: d.title, okLabel: d.okLabel, okEnabled: !d.busy, okId: "admin.user.delete.ok", cancelId: "admin.user.delete.cancel",
                onOK: { admin.runUsers { $0.confirm(typed: typed) } },
                onCancel: { admin.runUsers { $0.cancelDialog() } }
            ) {
                Form {
                    Text(d.text).accessibilityIdentifier("admin.user.delete.text")
                    TextField(d.username, text: limited($typed, 64))
                        .plainEntry()
                        .accessibilityIdentifier("admin.user.delete.field")
                    if let e = d.error { AdminError(e, id: "admin.user.delete.error") }
                }
            }
            .interactiveDismissDisabled(d.busy)
        } else if let d = admin.users.dialog as? AdminUserDialog.Purge {
            DialogContainer(
                title: AR.PURGE_TITLE, okLabel: AR.PURGE, okEnabled: !d.busy, okId: "admin.user.purge.ok", cancelId: "admin.user.purge.cancel",
                onOK: { admin.runUsers { $0.confirm(typed: "") } },
                onCancel: { admin.runUsers { $0.cancelDialog() } }
            ) {
                Form {
                    Text(d.text).accessibilityIdentifier("admin.user.purge.text")
                    if let e = d.error { AdminError(e, id: "admin.user.purge.error") }
                }
            }
            .interactiveDismissDisabled(d.busy)
        }
    }
}
