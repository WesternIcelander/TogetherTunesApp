import Shared
import SwiftUI

// Administration's other people sections: Guests (list and search), Roles (a section per role with its permissions,
// Create a role), Login providers (a form per provider and one to add) and the Audit log (filters with suggestions,
// rows whose actor and action filter by themselves, Load more; a `Table` when wide on macOS and iPadOS 16+).

// ---- Guests ----

struct AdminGuestsSection: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        let s = admin.guests
        AdminForm(admin: admin, wide: wide, id: "admin.guests") {
            Section {
                AdminSearchField(placeholder: AR.GUESTS_SEARCH, id: "admin.guests.search", initial: s.query) { q in
                    admin.runGuests { $0.search(query: q) }
                }
            }
            Section {
                if let e = s.error { AdminError(e, id: "admin.guests.error") }
                if !s.loaded { AdminMuted(FT.LOADING) }
                if s.loaded && s.rows.isEmpty && s.error == nil { AdminMuted(AR.NO_GUESTS, id: "admin.guests.empty") }
                ForEach(s.rows) { g in
                    HStack(spacing: 12) {
                        AvatarCircleView(url: nil, letter: g.letter, colour: Int(g.colour), size: 32, headers: nil, id: "admin.guest.\(g.id).avatar")
                        VStack(alignment: .leading, spacing: 2) {
                            HStack(spacing: 6) {
                                Text(g.name).fontWeight(.semibold)
                                AdminSmall(AR.GUEST_BADGE)
                            }
                            AdminSmall(g.line, id: "admin.guest.\(g.id).line")
                        }
                    }
                    .accessibilityElement(children: .contain)
                    .accessibilityIdentifier("admin.guest." + g.id)
                }
                AdminLoadMore(visible: s.hasMore, busy: s.loadingMore, id: "admin.guests.more") { admin.runGuests { $0.loadMore() } }
            }
        }
    }
}

// ---- Roles ----

struct AdminRolesSection: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        let s = admin.roles
        AdminForm(admin: admin, wide: wide, id: "admin.roles") {
            Section {
                AdminMuted(s.intro)
                AdminNotice(notice: s.notice, error: s.error, prefix: "admin.roles")
                if !s.loaded { AdminMuted(FT.LOADING) }
            }
            ForEach(s.roles, id: \.id) { r in
                AdminRoleRows(admin: admin, role: r)
                    .id(r.id + "." + String(r.hashValue))
            }
            AdminCreateRoleRows(admin: admin)
                .id("create." + String(s.createdCount))
        }
        .background(
            Color.clear.alert(s.confirmDelete.map { AR.deleteRoleQuestion(name: $0.name) } ?? "", isPresented: Binding(
                get: { admin.roles.confirmDelete != nil },
                set: { up in if !up && admin.roles.confirmDelete != nil { admin.runRoles { $0.cancelDelete() } } }
            )) {
                Button(AR.DELETE, role: .destructive) { admin.runRoles { $0.confirmDelete() } }
                    .accessibilityIdentifier("admin.role.delete.confirm.ok")
                Button(AR.CANCEL, role: .cancel) { admin.runRoles { $0.cancelDelete() } }
            }
        )
    }
}

private struct AdminRoleRows: View {
    @ObservedObject var admin: AdminModel
    let role: RoleCard
    @State private var name: String
    @State private var isDefault: Bool
    @State private var held: Set<String>

    init(admin: AdminModel, role: RoleCard) {
        self.admin = admin
        self.role = role
        _name = State(initialValue: role.name)
        _isDefault = State(initialValue: role.isDefault)
        _held = State(initialValue: Set(role.permissions.filter { $0.held }.map { $0.name }))
    }

    var body: some View {
        let r = role
        let tag = "admin.role." + r.id
        Section {
            if r.nameEditable {
                TextField(AR.ROLE_NAME, text: limited($name, Int(AR.ROLE_NAME_MAX)))
                    .plainEntry()
                    .accessibilityIdentifier(tag + ".name")
            }
            Toggle(AR.DEFAULT_ROLE, isOn: $isDefault)
                .disabled(!r.editable)
                .accessibilityIdentifier(tag + ".default")
            ForEach(r.permissions, id: \.name) { p in
                Toggle(isOn: Binding(
                    get: { held.contains(p.name) },
                    set: { on in if on { held.insert(p.name) } else { held.remove(p.name) } }
                )) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(p.name).fontWeight(.medium)
                        AdminSmall(p.description_ + (p.offText ?? ""))
                    }
                }
                .disabled(!r.editable)
                .accessibilityIdentifier(tag + ".perm." + p.name)
            }
            if r.editable {
                HStack(spacing: 20) {
                    Button(AR.SAVE) {
                        admin.runRoles { $0.save(id: r.id, name: name, isDefault: isDefault, permissions: r.permissions.map { $0.name }.filter { held.contains($0) }) }
                    }
                    .buttonStyle(.borderless)
                    .disabled(r.busy)
                    .accessibilityIdentifier(tag + ".save")
                    if r.deletable {
                        Button(AR.DELETE_ROLE, role: .destructive) { admin.runRoles { $0.askDelete(id: r.id) } }
                            .buttonStyle(.borderless)
                            .disabled(r.busy)
                            .accessibilityIdentifier(tag + ".delete")
                    }
                }
            }
            if let e = r.error { AdminError(e, id: tag + ".error") }
        } header: {
            AdminHeading(text: r.title, id: tag)
        }
    }
}

private struct AdminCreateRoleRows: View {
    @ObservedObject var admin: AdminModel
    @State private var name = ""

    var body: some View {
        let s = admin.roles
        Section {
            HStack {
                TextField(AR.ROLE_NAME, text: limited($name, Int(AR.ROLE_NAME_MAX)))
                    .plainEntry()
                    .accessibilityIdentifier("admin.roles.create.name")
                Button(AR.CREATE_ROLE) { admin.runRoles { $0.create(name: name) } }
                    .buttonStyle(.borderless)
                    .disabled(s.creating || name.trimmingCharacters(in: .whitespaces).isEmpty)
                    .accessibilityIdentifier("admin.roles.create.go")
            }
            if let e = s.createError { AdminError(e, id: "admin.roles.create.error") }
        } header: {
            AdminHeading(text: AR.CREATE_ROLE_HEADING)
        }
    }
}

// ---- Login providers ----

struct AdminProvidersSection: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        let s = admin.providers
        AdminForm(admin: admin, wide: wide, id: "admin.providers") {
            Section {
                AdminMuted(s.intro)
                AdminNotice(notice: s.notice, error: s.error, prefix: "admin.providers")
                if !s.loaded { AdminMuted(FT.LOADING) }
            }
            ForEach(s.cards, id: \.key) { c in
                AdminProviderRows(admin: admin, card: c)
                    .id(c.key + "." + String(c.version))
            }
        }
        .background(
            Color.clear.alert(s.confirmDelete.map { AR.deleteProviderQuestion(name: $0.title) } ?? "", isPresented: Binding(
                get: { admin.providers.confirmDelete != nil },
                set: { up in if !up && admin.providers.confirmDelete != nil { admin.runProviders { $0.cancelDelete() } } }
            )) {
                Button(AR.DELETE, role: .destructive) { admin.runProviders { $0.confirmDelete() } }
                    .accessibilityIdentifier("admin.provider.delete.confirm.ok")
                Button(AR.CANCEL, role: .cancel) { admin.runProviders { $0.cancelDelete() } }
            }
        )
    }
}

/// A provider's form (or the one that adds), edited here until Save / Add provider.
private struct AdminProviderRows: View {
    @ObservedObject var admin: AdminModel
    let card: ProviderCard
    @State private var kind: String
    @State private var slug: String
    @State private var displayName: String
    @State private var issuer: String
    @State private var clientId: String
    @State private var clientSecret: String
    @State private var removeSecret: Bool
    @State private var scopes: String
    @State private var claimMapping: String
    @State private var enabled: Bool
    @State private var allowSignup: Bool

    init(admin: AdminModel, card: ProviderCard) {
        self.admin = admin
        self.card = card
        let f = card.form
        _kind = State(initialValue: f.kind)
        _slug = State(initialValue: f.slug)
        _displayName = State(initialValue: f.displayName)
        _issuer = State(initialValue: f.issuer)
        _clientId = State(initialValue: f.clientId)
        _clientSecret = State(initialValue: f.clientSecret)
        _removeSecret = State(initialValue: f.removeSecret)
        _scopes = State(initialValue: f.scopes)
        _claimMapping = State(initialValue: f.claimMapping)
        _enabled = State(initialValue: f.enabled)
        _allowSignup = State(initialValue: f.allowSignup)
    }

    private var form: AdminRules.ProviderForm {
        AdminRules.ProviderForm(
            kind: kind, slug: slug, displayName: displayName, issuer: issuer, clientId: clientId, clientSecret: clientSecret,
            removeSecret: removeSecret, scopes: scopes, claimMapping: claimMapping, enabled: enabled, allowSignup: allowSignup
        )
    }

    var body: some View {
        let c = card
        let tag = "admin.provider." + c.key
        Section {
            if let info = c.info { AdminSmall(info, id: tag + ".info") }
            Picker(AR.KIND, selection: $kind) {
                Text(AR.KIND_OIDC_LABEL).tag(AR.KIND_OIDC)
                Text(AR.KIND_OAUTH2_LABEL).tag(AR.KIND_OAUTH2)
            }
            .pickerStyle(.menu)
            .disabled(!c.kindEditable)
            .accessibilityIdentifier(tag + ".kind")
            labelled(AR.SLUG) {
                TextField(AR.SLUG, text: limited($slug, Int(AR.SLUG_MAX))).plainEntry().accessibilityIdentifier(tag + ".slug")
            }
            labelled(AR.BUTTON_LABEL) {
                TextField(AR.BUTTON_LABEL, text: limited($displayName, Int(AR.BUTTON_LABEL_MAX))).accessibilityIdentifier(tag + ".displayName")
            }
            labelled(AR.ISSUER) {
                TextField(AR.ISSUER, text: $issuer).plainEntry().accessibilityIdentifier(tag + ".issuer")
            }
            labelled(AR.CLIENT_ID) {
                TextField(AR.CLIENT_ID, text: $clientId).plainEntry().accessibilityIdentifier(tag + ".clientId")
            }
            labelled(AR.CLIENT_SECRET) {
                SecureField(c.secretPlaceholder, text: $clientSecret).accessibilityIdentifier(tag + ".secret")
            }
            if c.canRemoveSecret {
                Toggle(AR.REMOVE_SECRET, isOn: $removeSecret).accessibilityIdentifier(tag + ".removeSecret")
            }
            labelled(AR.SCOPES) {
                TextField(AR.SCOPES, text: $scopes).plainEntry().accessibilityIdentifier(tag + ".scopes")
            }
            labelled(AR.CLAIM_MAPPING) {
                TextEditor(text: $claimMapping)
                    .font(.system(.callout, design: .monospaced))
                    .plainEntry()
                    .frame(minHeight: 80)
                    .accessibilityIdentifier(tag + ".claimMapping")
            }
            Toggle(AR.ENABLED, isOn: $enabled).accessibilityIdentifier(tag + ".enabled")
            Toggle(AR.ALLOW_SIGNUP, isOn: $allowSignup).accessibilityIdentifier(tag + ".allowSignup")
            HStack(spacing: 20) {
                Button(c.saveLabel) { admin.runProviders { $0.save(id: c.id, form: form) } }
                    .buttonStyle(.borderless)
                    .disabled(c.busy)
                    .accessibilityIdentifier(tag + ".save")
                if let id = c.id {
                    Button(AR.DELETE_PROVIDER, role: .destructive) { admin.runProviders { $0.askDelete(id: id) } }
                        .buttonStyle(.borderless)
                        .disabled(c.busy)
                        .accessibilityIdentifier(tag + ".delete")
                }
            }
            if let e = c.error { AdminError(e, id: tag + ".error") }
        } header: {
            AdminHeading(text: c.title, id: tag)
        }
    }

    /// A field with its label above it (the labels are long).
    private func labelled<V: View>(_ label: String, @ViewBuilder _ field: () -> V) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.caption).foregroundColor(.secondary)
            field()
        }
    }
}

// ---- Audit log ----

struct AdminAuditSection: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        if wide, #available(iOS 16, macOS 13, *) {
            AdminAuditTablePage(admin: admin)
        } else {
            AdminForm(admin: admin, wide: wide, id: "admin.audit") {
                Section {
                    AdminMuted(admin.audit.intro)
                    AdminAuditFilter(admin: admin)
                        .id(admin.audit.action + "\u{1}" + admin.audit.actor)
                }
                Section {
                    AdminAuditStatus(admin: admin)
                    ForEach(admin.audit.rows) { r in
                        AdminAuditRowView(admin: admin, row: r)
                    }
                    AdminLoadMore(visible: admin.audit.hasMore, busy: admin.audit.loadingMore, id: "admin.audit.more") { admin.runAudit { $0.loadMore() } }
                }
            }
        }
    }
}

/// The filters: action (with suggestions) and actor, Filter and Clear.
private struct AdminAuditFilter: View {
    @ObservedObject var admin: AdminModel
    @State private var action: String
    @State private var actor: String

    init(admin: AdminModel) {
        self.admin = admin
        _action = State(initialValue: admin.audit.action)
        _actor = State(initialValue: admin.audit.actor)
    }

    var body: some View {
        let s = admin.audit
        VStack(alignment: .leading, spacing: 8) {
            TextField(AR.AUDIT_ACTION, text: $action)
                .plainEntry()
                .onSubmit { admin.runAudit { $0.setFilter(action: action, actor: actor) } }
                .accessibilityIdentifier("admin.audit.action")
            let suggestions = action != s.action ? AR.actionSuggestions(typed: action, max: 8) : []
            if !suggestions.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(suggestions, id: \.self) { a in
                            Button(a) {
                                action = a
                                admin.runAudit { $0.setFilter(action: a, actor: actor) }
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                            .accessibilityIdentifier("admin.audit.suggest." + a)
                        }
                    }
                }
                .accessibilityIdentifier("admin.audit.suggestions")
            }
            TextField(AR.AUDIT_ACTOR, text: $actor)
                .plainEntry()
                .onSubmit { admin.runAudit { $0.setFilter(action: action, actor: actor) } }
                .accessibilityIdentifier("admin.audit.actor")
            HStack(spacing: 12) {
                Button(AR.FILTER) { admin.runAudit { $0.setFilter(action: action, actor: actor) } }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("admin.audit.filter")
                Button(AR.CLEAR) { admin.runAudit { $0.clear() } }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("admin.audit.clear")
            }
        }
        .textFieldStyle(.roundedBorder)
    }
}

/// The error, Loading and the empty text.
private struct AdminAuditStatus: View {
    @ObservedObject var admin: AdminModel

    var body: some View {
        let s = admin.audit
        if let e = s.error { AdminError(e, id: "admin.audit.error") }
        if !s.loaded { AdminMuted(FT.LOADING) }
        if s.empty { AdminMuted(AR.NO_ENTRIES, id: "admin.audit.empty") }
    }
}

/// The actor: a link that filters by it (a user or guest id), or plain text.
private struct AuditActorView: View {
    @ObservedObject var admin: AdminModel
    let row: AuditRow

    var body: some View {
        let label = row.actor + (row.actorIsGuest ? " · " + AR.GUEST_BADGE : "")
        if let id = row.actorId {
            Button(label) { admin.runAudit { $0.filterByActor(actorId: id) } }
                .buttonStyle(.borderless)
                .accessibilityHint(AR.ONLY_THIS_ACTOR)
                .accessibilityIdentifier("admin.audit.row.\(row.id).actor")
        } else {
            Text(label).foregroundColor(.secondary)
        }
    }
}

/// The action: a link that filters by it.
private struct AuditActionView: View {
    @ObservedObject var admin: AdminModel
    let row: AuditRow

    var body: some View {
        Button(row.action) { admin.runAudit { $0.filterByAction(action: row.action) } }
            .buttonStyle(.borderless)
            .font(.body.weight(.medium))
            .accessibilityHint(AR.ONLY_THIS_ACTION)
            .accessibilityIdentifier("admin.audit.row.\(row.id).action")
    }
}

/// A row in the narrow form: the action and time, the actor, the target, the details and the IP (ip.view only).
private struct AdminAuditRowView: View {
    @ObservedObject var admin: AdminModel
    let row: AuditRow

    var body: some View {
        let tag = "admin.audit.row." + row.id
        VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 8) {
                AuditActionView(admin: admin, row: row)
                AdminSmall(row.time)
            }
            AuditActorView(admin: admin, row: row)
            if !row.target.isEmpty { AdminSmall(AR.COL_TARGET + ": " + row.target) }
            if !row.details.isEmpty { AdminSmall(row.details, id: tag + ".details") }
            if let ip = row.ip { AdminSmall(AR.COL_IP + ": " + ip, id: tag + ".ip") }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(tag)
    }
}

/// The audit log as a `Table` (wide, macOS 13 and iPadOS 16+), the IP column only for ip.view.
@available(iOS 16, macOS 13, *)
private struct AdminAuditTablePage: View {
    @ObservedObject var admin: AdminModel

    var body: some View {
        let s = admin.audit
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                AdminMuted(s.intro)
                AdminAuditFilter(admin: admin)
                    .id(s.action + "\u{1}" + s.actor)
                    .frame(maxWidth: 560, alignment: .leading)
                AdminAuditStatus(admin: admin)
                if !s.rows.isEmpty {
                    table(s)
                        .frame(height: adminTableHeight(rows: s.rows.count, rowHeight: tableRowHeight))
                        .accessibilityIdentifier("admin.audit.table")
                }
                AdminLoadMore(visible: s.hasMore, busy: s.loadingMore, id: "admin.audit.more") { admin.runAudit { $0.loadMore() } }
            }
            .padding(16)
        }
        .accessibilityIdentifier("admin.audit")
    }

    private var tableRowHeight: CGFloat {
        #if os(macOS)
        return 30
        #else
        return 56
        #endif
    }

    @ViewBuilder
    private func table(_ s: AdminAuditState) -> some View {
        if s.showIp {
            Table(s.rows) {
                TableColumn(AR.COL_TIME) { r in Text(r.time).font(.caption).accessibilityIdentifier("admin.audit.row." + r.id) }
                TableColumn(AR.COL_ACTOR) { r in AuditActorView(admin: admin, row: r) }
                TableColumn(AR.COL_ACTION) { r in AuditActionView(admin: admin, row: r) }
                TableColumn(AR.COL_TARGET) { r in Text(r.target).font(.caption) }
                TableColumn(AR.COL_DETAILS) { r in Text(r.details).font(.caption).accessibilityIdentifier("admin.audit.row.\(r.id).details") }
                TableColumn(AR.COL_IP) { r in Text(r.ip ?? "").font(.caption).accessibilityIdentifier("admin.audit.row.\(r.id).ip") }
            }
        } else {
            Table(s.rows) {
                TableColumn(AR.COL_TIME) { r in Text(r.time).font(.caption).accessibilityIdentifier("admin.audit.row." + r.id) }
                TableColumn(AR.COL_ACTOR) { r in AuditActorView(admin: admin, row: r) }
                TableColumn(AR.COL_ACTION) { r in AuditActionView(admin: admin, row: r) }
                TableColumn(AR.COL_TARGET) { r in Text(r.target).font(.caption) }
                TableColumn(AR.COL_DETAILS) { r in Text(r.details).font(.caption).accessibilityIdentifier("admin.audit.row.\(r.id).details") }
            }
        }
    }
}
