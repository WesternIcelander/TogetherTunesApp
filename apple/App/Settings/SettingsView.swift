import Shared
import SwiftUI
import UniformTypeIdentifiers
#if os(iOS)
import PhotosUI
#endif

// The user settings (the web's `/account/`; ui.md): the tabs Preferences | Account | Sessions | Invites | Storage (this device's) | About, drawn from the
// shared SettingsViewModel as a native `Form` (grouped sections, menu pickers, toggles, sliders; sheets for the
// password, delete account and crop questions). The wide layout shows them in the middle (the account menu's Settings
// and Invites), the narrow one as the Account tab's screen, and the Mac also in its Settings window (⌘,).

/// The settings in the middle (wide) or as an Account tab screen (narrow): the tabs as a segmented control, then the
/// tab shown.
struct SettingsScreen: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var settings: SettingsModel
    let wide: Bool

    var body: some View {
        let s = settings.state
        Form {
            #if os(macOS)
            if wide {
                Text(frame.title(frame.route))
                    .font(.largeTitle.weight(.bold))
                    .accessibilityIdentifier("middle.title")
            }
            #endif
            Section {
                Picker("", selection: Binding(get: { s.tab }, set: { t in settings.run { $0.selectTab(tab: t) } })) {
                    ForEach(s.tabs, id: \.self) { t in
                        Text(t.label).tag(t)
                    }
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .accessibilityIdentifier("settings.tabs")
            }
            SettingsTabContent(settings: settings, frame: frame, tab: s.tab)
        }
        .settingsFormStyle()
        .frame(maxWidth: wide ? 760 : .infinity)
        .frame(maxWidth: .infinity)
        .accessibilityIdentifier(wide ? "frame.middle" : "settings")
        .settingsDialogs(settings)
    }
}

#if os(macOS)
/// The Mac's Settings window (⌘,): the same tabs as a toolbar of tabs, on the signed-in account's settings.
struct SettingsWindowView: View {
    @ObservedObject var app: AppModel

    var body: some View {
        Group {
            if let frame = app.frame, let settings = frame.settings {
                SettingsWindowTabs(frame: frame, settings: settings)
            } else {
                Text(FT.LOADING)
                    .foregroundColor(.secondary)
                    .frame(width: 480, height: 200)
            }
        }
        .ttAppearance()
        .environment(\.ttAppearance, app.appearance)
    }
}

private struct SettingsWindowTabs: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var settings: SettingsModel

    var body: some View {
        let s = settings.state
        TabView(selection: Binding(get: { s.tab }, set: { t in settings.run { $0.selectTab(tab: t) } })) {
            ForEach(s.tabs, id: \.self) { t in
                Form {
                    SettingsTabContent(settings: settings, frame: frame, tab: t)
                }
                .formStyle(.grouped)
                .tabItem { Label(t.label, systemImage: Self.symbol(t)) }
                .tag(t)
            }
        }
        .frame(width: 620, height: 640)
        .accessibilityIdentifier("settings.window")
        .settingsDialogs(settings)
        .onAppear {
            // The window opens on the tab shown in the middle; it loads that tab's lists when first shown.
            settings.run { $0.selectTab(tab: s.tab) }
        }
    }

    private static func symbol(_ t: SettingsTab) -> String {
        switch t {
        case .preferences: return "gearshape"
        case .account: return "person.crop.circle"
        case .sessions: return "laptopcomputer.and.iphone"
        case .invites: return "envelope"
        case .storage: return "internaldrive"
        case .about: return "info.circle"
        }
    }
}
#endif

/// One tab's sections.
private struct SettingsTabContent: View {
    @ObservedObject var settings: SettingsModel
    @ObservedObject var frame: FrameModel
    let tab: SettingsTab

    var body: some View {
        let s = settings.state
        switch tab {
        case .preferences: PrefsSections(p: s.prefs, settings: settings)
        case .account: AccountSections(a: s.account, settings: settings, headers: frame.imageHeaders)
        case .sessions: SessionsSections(p: s.sessions, settings: settings)
        case .invites: InvitesSections(p: s.invites, settings: settings)
        case .storage:
            if let storage = settings.storage { StorageSections(storage: storage) }
        case .about: AboutSections(p: s.about)
        }
    }
}

extension View {
    @ViewBuilder
    fileprivate func settingsFormStyle() -> some View {
        #if os(macOS)
        formStyle(.grouped)
        #else
        self
        #endif
    }
}

/// A double-tap on touch screens (iOS), a double-click on the Mac.
private var touchFirst: Bool {
    #if os(iOS)
    return true
    #else
    return false
    #endif
}

// ---- Preferences ----

private struct PrefsSections: View {
    let p: PrefsPane
    @ObservedObject var settings: SettingsModel

    var body: some View {
        if !p.loaded {
            Section {
                if let e = p.error {
                    ErrorText(e, id: "settings.prefs.error")
                } else {
                    Muted(FT.LOADING, id: "settings.prefs.loading")
                }
            }
        } else {
            Section {
                ChoicePicker(label: SR.doubleClickLabel(touch: touchFirst), options: p.doubleClickOptions, value: p.prefs.doubleClickAlone, id: "settings.doubleClick") { v in
                    settings.run { $0.setDoubleClick(value: v) }
                }
            } footer: {
                Text(SR.doubleClickHint(touch: touchFirst))
            }
            Section {
                ChoicePicker(label: SR.APPEARANCE, options: p.themeOptions, value: p.theme, id: "settings.theme") { v in
                    settings.run { $0.setTheme(value: v) }
                }
            } footer: {
                Text(SR.APPEARANCE_HINT)
            }
            ForEach(p.colours, id: \.kind) { f in
                ColourFieldSection(f: f, settings: settings)
            }
            Section {
                ChoicePicker(label: SR.LOGO, options: p.logoOptions, value: p.logo, id: "settings.logo") { v in
                    settings.run { $0.setLogo(value: v) }
                }
            } footer: {
                Text(SR.LOGO_HINT)
            }
            Section {
                Toggle(SR.DEBUG, isOn: Binding(get: { p.prefs.debug }, set: { on in settings.run { $0.setDebug(on: on) } }))
                    .accessibilityIdentifier("settings.debug")
                if p.prefs.debug {
                    Button(SR.SEND_DIAGNOSTICS) { settings.run { $0.sendDiagnostics() } }
                        .disabled(p.sendingDiagnostics)
                        .accessibilityIdentifier("settings.diagnostics")
                    if let st = p.diagnosticsStatus { Muted(st, id: "settings.diagnostics.status") }
                    if let e = p.diagnosticsError { ErrorText(e, id: "settings.diagnostics.error") }
                }
            } footer: {
                Text(SR.DEBUG_HINT)
            }
            if let d = p.device {
                ThisDeviceSection(d: d, settings: settings)
            }
            #if os(macOS)
            // This Mac's own setting (shown when the build has a Discord status).
            DiscordStatusSection()
            #endif
            if p.status != nil || p.error != nil {
                Section {
                    if let st = p.status { Muted(st, id: "settings.prefs.status") }
                    if let e = p.error { ErrorText(e, id: "settings.prefs.error") }
                }
            }
        }
    }
}

/// Settings → This device (play on several devices): how this device is called in the devices list, saved with
/// `PUT /api/me/devices/{id}`; empty gives it the device's own name again.
private struct ThisDeviceSection: View {
    let d: DevicePane
    @ObservedObject var settings: SettingsModel
    @State private var name = ""
    @State private var nameShown: String?

    var body: some View {
        Section {
            HStack {
                TextField(d.label, text: Binding(get: { name }, set: { name = String($0.prefix(40)) }))
                    .textFieldStyle(.roundedBorder)
                    .accessibilityIdentifier("settings.device")
                Button(d.save) { settings.run { $0.saveDeviceName(typed: name) } }
                    .buttonStyle(.borderedProminent)
                    .disabled(d.busy)
                    .accessibilityIdentifier("settings.device.save")
            }
            if let st = d.status { Muted(st, id: "settings.device.status") }
            if let e = d.error { ErrorText(e, id: "settings.device.error") }
        } header: {
            Text(d.heading)
        } footer: {
            Text(d.hint)
        }
        .onAppear { sync() }
        .onChange(of: d.name) { _ in sync() }
    }

    /// The field shows the name the list has when it changes (not while it is being typed).
    private func sync() {
        if nameShown != d.name {
            nameShown = d.name
            name = d.name
        }
    }
}

/// A colour setting: its choice and Default, the light / dark preview, and Custom's swatches, mode and sliders.
private struct ColourFieldSection: View {
    let f: ColourFieldState
    @ObservedObject var settings: SettingsModel

    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var sizeClass
    private var compact: Bool { sizeClass == .compact }
    #else
    private let compact = false
    #endif

    private var tag: String { "settings.colour." + f.kind.name }

    /// The colour on the light and the dark background (side by side, or one above the other on a phone).
    @ViewBuilder
    private var previews: some View {
        ColourPreview(scheme: .light, colour: f.previewLight, id: tag + ".preview.light")
        ColourPreview(scheme: .dark, colour: f.previewDark, id: tag + ".preview.dark")
    }

    var body: some View {
        Section {
            ChoicePicker(label: f.label, options: f.options, value: f.selected, id: tag + ".select") { v in
                settings.run { $0.colourOption(kind: f.kind, option: v) }
            }
            Button(CF.DEFAULT_BUTTON) { settings.run { $0.colourDefault(kind: f.kind) } }
                .accessibilityIdentifier(tag + ".default")
            if compact {
                VStack(spacing: 8) { previews }
            } else {
                HStack(spacing: 8) { previews }
            }
            if f.custom {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 32), spacing: 8)], alignment: .leading, spacing: 8) {
                    ForEach(f.swatches, id: \.index) { sw in
                        Button { settings.run { $0.colourSwatch(kind: f.kind, index: sw.index) } } label: {
                            Circle()
                                .fill(Color(rgb: sw.light))
                                .overlay(Circle().stroke(Color.secondary.opacity(0.6), lineWidth: 1))
                                .frame(width: 28, height: 28)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(sw.label)
                        .accessibilityIdentifier(tag + ".swatch.\(sw.index)")
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityLabel(CF.PRESETS)
                ChoicePicker(label: CF.COLOUR_MODE, options: f.modes, value: f.mode, id: tag + ".mode") { v in
                    settings.run { $0.colourMode(kind: f.kind, mode: v) }
                }
                if f.advanced {
                    Text(CF.LIGHT_MODE).font(.subheadline.weight(.semibold))
                    ForEach(f.schemeSliders(scheme: .light), id: \.slider) { sl in ColourSliderRow(sl: sl, f: f, settings: settings, tag: tag) }
                    Text(CF.DARK_MODE).font(.subheadline.weight(.semibold))
                    ForEach(f.schemeSliders(scheme: .dark), id: \.slider) { sl in ColourSliderRow(sl: sl, f: f, settings: settings, tag: tag) }
                    if let w = f.warningLight { WarningText(w, id: tag + ".warning.light") }
                    if let w = f.warningDark { WarningText(w, id: tag + ".warning.dark") }
                } else {
                    ForEach(f.sliders, id: \.slider) { sl in ColourSliderRow(sl: sl, f: f, settings: settings, tag: tag) }
                }
            }
        } footer: {
            if let help = f.help { Text(help) }
        }
    }
}

/// One slider: the preview follows while it is dragged; the colour is saved when it is let go (or, for an adjustment
/// without a drag, such as VoiceOver's, shortly after).
private struct ColourSliderRow: View {
    let sl: SliderState
    let f: ColourFieldState
    @ObservedObject var settings: SettingsModel
    let tag: String
    @State private var editing = false
    @State private var settle: Task<Void, Never>?

    var body: some View {
        HStack(spacing: 8) {
            Text(sl.label).font(.callout).frame(width: 86, alignment: .leading)
            Slider(
                value: Binding(
                    get: { Double(sl.value) },
                    set: { v in
                        let kind = f.kind
                        let slider = sl.slider
                        settings.run { $0.colourSlide(kind: kind, slider: slider, value: Int32(v.rounded())) }
                        if !editing { settleSoon() }
                    }
                ),
                in: 0...Double(sl.max),
                step: 1,
                onEditingChanged: { on in
                    editing = on
                    if !on {
                        settle?.cancel()
                        let kind = f.kind
                        settings.run { $0.colourSlideDone(kind: kind) }
                    }
                }
            )
            .accessibilityLabel(sl.label)
            .accessibilityIdentifier(tag + ".slider." + sl.slider.name)
            Text("\(sl.value)")
                .font(.callout.monospacedDigit())
                .frame(width: 34, alignment: .trailing)
                .accessibilityIdentifier(tag + ".value." + sl.slider.name)
        }
    }

    private func settleSoon() {
        settle?.cancel()
        let kind = f.kind
        settle = Task { @MainActor in
            try? await Task.sleep(nanoseconds: 600_000_000)
            if Task.isCancelled || editing { return }
            settings.run { $0.colourSlideDone(kind: kind) }
        }
    }
}

/// The colour on a scheme's background (the web's sample): the mode's name, a dot and "Sample text".
private struct ColourPreview: View {
    let scheme: Scheme
    let colour: ThemeColour
    let id: String

    var body: some View {
        let dark = scheme == .dark
        let text = Color(rgb: Colours.shared.text(scheme: scheme))
        let c: Color = {
            switch colour.role {
            case .text: return text
            case .platformAccent: return Color.accentColor
            case .rgb: return colour.rgb.map(Color.init(rgb:)) ?? text
            }
        }()
        HStack(spacing: 8) {
            Text(dark ? CF.DARK : CF.LIGHT).font(.caption).foregroundColor(text)
            Circle().fill(c).frame(width: 14, height: 14).accessibilityIdentifier(id + ".swatch")
            Text(CF.SAMPLE_TEXT).font(.callout.weight(.semibold)).foregroundColor(c).lineLimit(1)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 8).fill(Color(rgb: Colours.shared.background(scheme: scheme))))
        .environment(\.colorScheme, dark ? .dark : .light)
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(id)
    }
}

// ---- Account ----

private struct AccountSections: View {
    let a: AccountPane
    @ObservedObject var settings: SettingsModel
    let headers: [String: String]?
    @State private var name = ""
    @State private var nameShown: String?
    @Environment(\.openURL) private var openURL

    var body: some View {
        Section {
            HStack(spacing: 16) {
                UserAvatarView(url: a.avatarUrl, letter: a.letter, colour: a.colour, size: 96, headers: headers, id: "settings.avatar")
                VStack(alignment: .leading, spacing: 8) {
                    Button(SR.CHANGE_PICTURE) { settings.pickPicture() }
                        .disabled(a.pictureBusy)
                        .accessibilityIdentifier("settings.avatar.change")
                    if a.avatarUrl != nil {
                        Button(SR.REMOVE_PICTURE, role: .destructive) { settings.run { $0.askRemovePicture() } }
                            .disabled(a.pictureBusy)
                            .accessibilityIdentifier("settings.avatar.remove")
                    }
                }
                .buttonStyle(.bordered)
            }
            .padding(.vertical, 4)
            if let st = a.pictureStatus { Muted(st, id: "settings.avatar.status") }
            if let e = a.pictureError { ErrorText(e, id: "settings.avatar.error") }
        } header: {
            Text(SR.PROFILE_PICTURE)
        }
        Section {
            ValueRow(label: SR.USERNAME, value: a.username, id: "settings.username")
            ValueRow(label: SR.ROLES, value: a.roles, id: "settings.roles")
        }
        Section {
            HStack {
                TextField(SR.DISPLAY_NAME, text: Binding(
                    get: { name },
                    set: { name = String($0.prefix(Int(SR.DISPLAY_NAME_MAX))) }
                ))
                .textFieldStyle(.roundedBorder)
                .accessibilityIdentifier("settings.displayName")
                Button(SR.SAVE) { settings.run { $0.saveDisplayName(name: name) } }
                    .buttonStyle(.borderedProminent)
                    .disabled(a.nameBusy)
                    .accessibilityIdentifier("settings.displayName.save")
            }
            if let st = a.nameStatus { Muted(st, id: "settings.displayName.status") }
            if let e = a.nameError { ErrorText(e, id: "settings.displayName.error") }
        } header: {
            Text(SR.DISPLAY_NAME)
        }
        .onAppear { syncName() }
        .onChange(of: a.displayName) { _ in syncName() }
        if a.hasPassword {
            Section {
                Button(SR.CHANGE_PASSWORD) { settings.run { $0.openChangePassword() } }
                    .accessibilityIdentifier("settings.password")
                if let st = a.passwordStatus { Muted(st, id: "settings.password.status") }
            }
        }
        Section {
            if let e = a.identityError { ErrorText(e, id: "settings.identity.error") }
            if a.identitiesLoaded && a.identities.isEmpty { Muted(SR.NO_LOGINS, id: "settings.identity.none") }
            ForEach(a.identities, id: \.id) { i in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(i.provider).fontWeight(.semibold)
                        if !i.email.isEmpty { Text(i.email).font(.caption).foregroundColor(.secondary) }
                        Text(i.linked + (i.lastLogin.isEmpty ? "" : " · " + i.lastLogin)).font(.caption).foregroundColor(.secondary)
                    }
                    Spacer(minLength: 8)
                    Button(SR.REMOVE, role: .destructive) { settings.run { $0.removeIdentity(id: i.id) } }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("settings.identity.\(i.id).remove")
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("settings.identity." + i.id)
            }
            if !a.linkable.isEmpty {
                Text(SR.LINK_ANOTHER)
                ForEach(a.linkable, id: \.url) { l in
                    Button(l.label) { if let url = URL(string: l.url) { openURL(url) } }
                        .accessibilityIdentifier("settings.link." + l.label)
                }
            }
        } header: {
            Text(SR.LINKED_LOGINS)
        } footer: {
            if !a.linkable.isEmpty { Text(SR.LINK_HINT) }
        }
        Section {
            Button(SR.DELETE_ACCOUNT_BUTTON, role: .destructive) { settings.run { $0.openDeleteAccount() } }
                .accessibilityIdentifier("settings.delete")
        } header: {
            Text(SR.DELETE_ACCOUNT)
        } footer: {
            Text(SR.DELETE_ACCOUNT_HINT).accessibilityIdentifier("settings.delete.hint")
        }
    }

    /// The field shows the saved name again when it changes on the server (not while it is being typed).
    private func syncName() {
        if nameShown != a.displayName {
            nameShown = a.displayName
            name = a.displayName
        }
    }
}

// ---- Sessions ----

private struct SessionsSections: View {
    let p: SessionsPane
    @ObservedObject var settings: SettingsModel

    var body: some View {
        Section {
            if p.loaded && p.rows.isEmpty { Muted(SR.NO_SESSIONS, id: "settings.sessions.none") }
            ForEach(p.rows, id: \.id) { r in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack(spacing: 8) {
                            Text(r.device).fontWeight(.semibold)
                            if r.current {
                                Text(SR.THIS_DEVICE)
                                    .font(.caption2.weight(.semibold))
                                    .foregroundColor(.white)
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(RoundedRectangle(cornerRadius: 4).fill(Color.accentColor))
                                    .accessibilityIdentifier("settings.session.\(r.id).current")
                            }
                        }
                        Text(r.kind).font(.caption).foregroundColor(.secondary)
                        Text("Logged in " + r.loggedIn + " · Last seen " + r.lastSeen + " · Expires " + r.expires)
                            .font(.caption)
                            .foregroundColor(.secondary)
                    }
                    Spacer(minLength: 8)
                    Button(r.button, role: r.current ? nil : .destructive) { settings.run { $0.revokeSession(id: r.id) } }
                        .buttonStyle(.borderless)
                        .disabled(r.busy)
                        .accessibilityIdentifier("settings.session.\(r.id).revoke")
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("settings.session." + r.id)
            }
            if p.hasMore {
                Button(SR.LOAD_MORE) { settings.run { $0.loadMoreSessions() } }
                    .disabled(p.busy)
                    .accessibilityIdentifier("settings.sessions.more")
            }
        } footer: {
            Text(SR.SESSIONS_HINT).accessibilityIdentifier("settings.sessions.hint")
        }
        Section {
            Button(SR.LOG_OUT_OTHERS, role: .destructive) { settings.run { $0.revokeOtherSessions() } }
                .disabled(p.busy)
                .accessibilityIdentifier("settings.sessions.others")
            if let e = p.error { ErrorText(e, id: "settings.sessions.error") }
        }
    }
}

// ---- Invites ----

private struct InvitesSections: View {
    let p: InvitesPane
    @ObservedObject var settings: SettingsModel
    @State private var note = ""
    @State private var copiedUrl: String?

    var body: some View {
        if p.canCreate {
            Section {
                ChoicePicker(label: SR.VALID_FOR, options: p.expiryOptions, value: "\(p.expiryHours)", id: "settings.invite.expiry") { v in
                    if let h = Int32(v) { settings.run { $0.setInviteExpiry(hours: h) } }
                }
                TextField(SR.NOTE_PLACEHOLDER, text: Binding(get: { note }, set: { note = String($0.prefix(Int(SR.MAX_NOTE))) }))
                    .accessibilityLabel(SR.NOTE)
                    .accessibilityIdentifier("settings.invite.note")
                Button(SR.CREATE_INVITE) {
                    settings.run { $0.createInvite(note: note) { note = "" } }
                }
                .disabled(p.busy)
                .accessibilityIdentifier("settings.invite.create")
            } header: {
                Text(SR.NOTE)
            } footer: {
                Text(SR.INVITES_HINT)
            }
        } else {
            Section {
                EmptyView()
            } footer: {
                Text(SR.INVITES_HINT)
            }
        }
        if let e = p.error {
            Section { ErrorText(e, id: "settings.invite.error") }
        }
        if let c = p.created {
            Section {
                Text(SR.INVITE_LINK_TEXT).font(.callout)
                Text(c.url)
                    .font(.callout.monospaced())
                    .textSelection(.enabled)
                    .accessibilityIdentifier("settings.invite.link")
                HStack(spacing: 16) {
                    Button(SR.COPY) { if copyToClipboard(c.url) { copiedUrl = c.url } }
                        .accessibilityIdentifier("settings.invite.copy")
                    InviteShareButton(text: c.url)
                    if copiedUrl == c.url { Muted(SR.COPIED, id: "settings.invite.copied") }
                }
                .buttonStyle(.bordered)
                Text(c.valid).font(.caption).foregroundColor(.secondary)
            }
        }
        Section {
            if p.loaded && p.rows.isEmpty { Muted(SR.NO_INVITES, id: "settings.invites.none") }
            ForEach(p.rows, id: \.id) { r in
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        if !r.note.isEmpty { Text(r.note).fontWeight(.semibold) }
                        Text(r.status).accessibilityIdentifier("settings.invite.\(r.id).status")
                        Text("Created " + r.created + " · Expires " + r.expires).font(.caption).foregroundColor(.secondary)
                    }
                    Spacer(minLength: 8)
                    if r.canRevoke {
                        Button(SR.REVOKE, role: .destructive) { settings.run { $0.revokeInvite(id: r.id) } }
                            .buttonStyle(.borderless)
                            .disabled(r.busy)
                            .accessibilityIdentifier("settings.invite.\(r.id).revoke")
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("settings.invite." + r.id)
            }
            if p.hasMore {
                Button(SR.LOAD_MORE) { settings.run { $0.loadMoreInvites() } }
                    .disabled(p.busy)
                    .accessibilityIdentifier("settings.invites.more")
            }
        }
    }
}

/// Share: the system share sheet with `text` (`ShareLink` on iOS 16 / macOS 13; iOS 15 presents the activity view).
private struct InviteShareButton: View {
    let text: String

    var body: some View {
        if #available(iOS 16, macOS 13, *) {
            ShareLink(item: text) { Text(SR.SHARE) }
                .accessibilityIdentifier("settings.invite.share")
        } else {
            #if os(iOS)
            Button(SR.SHARE) { presentShareSheet(text) }
                .accessibilityIdentifier("settings.invite.share")
            #endif
        }
    }
}

// ---- Dialogs ----

extension View {
    /// The settings' questions (change password and delete account in a sheet, remove picture in an alert), the crop
    /// sheet and the pickers.
    func settingsDialogs(_ settings: SettingsModel) -> some View {
        modifier(SettingsDialogsModifier(settings: settings))
    }
}

private struct SettingsDialogsModifier: ViewModifier {
    @ObservedObject var settings: SettingsModel

    func body(content: Content) -> some View {
        let d = settings.state.dialog
        content
            .background(
                Color.clear.sheet(isPresented: Binding(
                    get: { d is SettingsDialog.ChangePassword || d is SettingsDialog.DeleteAccount },
                    set: { up in if !up { settings.run { $0.cancelDialog() } } }
                )) {
                    SettingsQuestionSheet(settings: settings)
                }
            )
            .background(
                Color.clear.alert(SR.REMOVE_PICTURE_QUESTION, isPresented: Binding(
                    get: { d is SettingsDialog.RemovePicture },
                    set: { up in if !up && settings.state.dialog is SettingsDialog.RemovePicture { settings.run { $0.cancelDialog() } } }
                )) {
                    Button(SR.REMOVE, role: .destructive) { settings.run { $0.removePicture() } }
                        .accessibilityIdentifier("settings.avatar.remove.confirm")
                    Button(SR.CANCEL, role: .cancel) { settings.run { $0.cancelDialog() } }
                }
            )
            .background(
                Color.clear.sheet(item: Binding(get: { settings.cropping }, set: { settings.cropping = $0 })) { _ in
                    CropSheetHost(settings: settings)
                }
            )
            .background(
                Color.clear.fileImporter(isPresented: $settings.fileImporter, allowedContentTypes: [.image]) { result in
                    if case let .success(url) = result { settings.pickedFile(url) }
                }
            )
            .background(photoPickers)
    }

    @ViewBuilder
    private var photoPickers: some View {
        #if os(iOS)
        if #available(iOS 16, *) {
            Color.clear.modifier(AvatarPhotosPicker(settings: settings))
        } else {
            Color.clear.sheet(isPresented: $settings.legacyPhotoPicker) {
                LegacyPhotoPicker(
                    onPicked: { data, _ in
                        settings.legacyPhotoPicker = false
                        settings.picked(data)
                    },
                    onCancel: { settings.legacyPhotoPicker = false }
                )
                .ignoresSafeArea()
            }
        }
        #else
        EmptyView()
        #endif
    }
}

/// The crop sheet, following the settings' state (its busy flag and error) while it shows.
private struct CropSheetHost: View {
    @ObservedObject var settings: SettingsModel

    var body: some View {
        if let picture = settings.cropping {
            AvatarCropSheet(
                picture: picture,
                error: settings.state.account.cropError,
                busy: settings.state.account.pictureBusy,
                onCancel: { settings.cropping = nil },
                onSave: { settings.savePicture($0) }
            )
            .id(picture.id)
        }
    }
}

#if os(iOS)
/// iOS 16+: the system photo picker, images only, in a compatible format (a HEIC photo comes as JPEG).
@available(iOS 16, *)
private struct AvatarPhotosPicker: ViewModifier {
    @ObservedObject var settings: SettingsModel
    @State private var item: PhotosPickerItem?

    func body(content: Content) -> some View {
        content
            .photosPicker(isPresented: $settings.photoPicker, selection: $item, matching: .images, preferredItemEncoding: .compatible)
            .onChange(of: item) { picked in
                guard let picked else { return }
                item = nil
                Task {
                    let data = try? await picked.loadTransferable(type: Data.self)
                    settings.picked(data)
                }
            }
    }
}
#endif

/// Change password or Delete account: the fields, the error, Cancel and the action.
private struct SettingsQuestionSheet: View {
    @ObservedObject var settings: SettingsModel
    @State private var current = ""
    @State private var new = ""
    @State private var again = ""
    @State private var typed = ""

    var body: some View {
        if let d = settings.state.dialog {
            switch onEnum(of: d) {
            case .changePassword(let p):
                DialogContainer(
                    title: SR.CHANGE_PASSWORD, okLabel: SR.SAVE, okEnabled: !p.busy, okId: "settings.password.save", cancelId: "settings.password.cancel",
                    onOK: { settings.run { $0.changePassword(current: current, new: new, again: again) } },
                    onCancel: { settings.run { $0.cancelDialog() } }
                ) {
                    Form {
                        SecureField(SR.CURRENT_PASSWORD, text: $current).textContentType(.password).accessibilityIdentifier("settings.password.current")
                        SecureField(SR.NEW_PASSWORD, text: $new).newPasswordField().accessibilityIdentifier("settings.password.new")
                        SecureField(SR.NEW_PASSWORD_AGAIN, text: $again).newPasswordField().accessibilityIdentifier("settings.password.again")
                        if let e = p.error { ErrorText(e, id: "settings.password.error") }
                    }
                }
                .interactiveDismissDisabled(p.busy)
            case .deleteAccount(let q):
                DialogContainer(
                    title: SR.DELETE_ACCOUNT, okLabel: SR.DELETE_ACCOUNT, okEnabled: !q.busy, okId: "settings.delete.confirm", cancelId: "settings.delete.cancel",
                    onOK: { settings.run { $0.deleteAccount(typed: typed) } },
                    onCancel: { settings.run { $0.cancelDialog() } }
                ) {
                    Form {
                        Text(q.text).accessibilityIdentifier("settings.delete.text")
                        if q.hasPassword {
                            SecureField(q.placeholder, text: $typed).textContentType(.password).accessibilityIdentifier("settings.delete.input")
                        } else {
                            TextField(q.placeholder, text: $typed).accessibilityIdentifier("settings.delete.input")
                                #if os(iOS)
                                .textInputAutocapitalization(.never)
                                #endif
                                .disableAutocorrection(true)
                        }
                        if let e = q.error { ErrorText(e, id: "settings.delete.error") }
                    }
                }
                .interactiveDismissDisabled(q.busy)
            case .removePicture:
                EmptyView()
            }
        }
    }
}

// ---- Storage (this device's; PLAN.md A10) ----

/// Settings → Storage: what the offline playlists and the cache take, the cache size, Clear cache, the pre-cache
/// counts and "Download on mobile data".
private struct StorageSections: View {
    @ObservedObject var storage: StorageModel

    var body: some View {
        let p = storage.state
        if !p.available {
            Section { Muted(FT.LOADING, id: "settings.storage.loading") }
        } else {
            Section {
                ValueRow(label: STR.OFFLINE, value: p.pinnedText, id: "settings.storage.pinned")
            } footer: {
                Text(STR.OFFLINE_HINT)
            }
            Section {
                ValueRow(label: STR.CACHE, value: p.cacheText, id: "settings.storage.cache")
                ChoicePicker(label: STR.CACHE_LIMIT, options: p.cacheLimitOptions, value: p.cacheLimit, id: "settings.storage.limit") { v in
                    storage.run { $0.setCacheLimit(value: v) }
                }
                Button(STR.CLEAR_CACHE, role: .destructive) { storage.run { $0.clearCache() } }
                    .disabled(p.clearing)
                    .accessibilityIdentifier("settings.storage.clear")
                // What the last change or Clear cache did (here, where it shows on a phone too).
                if let st = p.status { Muted(st, id: "settings.storage.status") }
                if let e = p.error { ErrorText(e, id: "settings.storage.error") }
            } footer: {
                Text(STR.CACHE_HINT + " " + STR.CLEAR_CACHE_HINT)
            }
            Section {
                ChoicePicker(label: STR.PRECACHE_UNMETERED, options: p.precacheUnmeteredOptions, value: p.precacheUnmetered, id: "settings.storage.precacheUnmetered") { v in
                    storage.run { $0.setPrecacheUnmetered(value: v) }
                }
                ChoicePicker(label: STR.PRECACHE_METERED, options: p.precacheMeteredOptions, value: p.precacheMetered, id: "settings.storage.precacheMetered") { v in
                    storage.run { $0.setPrecacheMetered(value: v) }
                }
            } footer: {
                Text(STR.PRECACHE_HINT)
            }
            Section {
                Toggle(STR.DOWNLOAD_ON_MOBILE_DATA, isOn: Binding(get: { p.settings.downloadOnMobileData }, set: { on in
                    storage.run { $0.setDownloadOnMobileData(on: on) }
                }))
                .accessibilityIdentifier("settings.storage.mobileData")
            } footer: {
                Text(STR.DOWNLOAD_ON_MOBILE_DATA_HINT)
            }
        }
    }
}

// ---- About (the app's and the server's versions; PLAN.md A11) ----

/// Settings → About: the app's name and version, the server's address and version.
private struct AboutSections: View {
    let p: AboutPane

    var body: some View {
        Section {
            HStack(spacing: 12) {
                TTLogo(size: 48)
                Text(p.appName)
                    .font(.title2.weight(.semibold))
                    .accessibilityIdentifier("settings.about.name")
            }
            .padding(.vertical, 4)
        }
        Section(AboutRules.shared.APP) {
            ValueRow(label: AboutRules.shared.VERSION, value: p.appVersion, id: "settings.about.appVersion")
        }
        Section(AboutRules.shared.SERVER) {
            ValueRow(label: AboutRules.shared.ADDRESS, value: p.server, id: "settings.about.server")
            ValueRow(label: AboutRules.shared.VERSION, value: p.serverVersion, id: "settings.about.serverVersion")
            if let e = p.serverError { ErrorText(e, id: "settings.about.error") }
        }
        // The third-party notices (PLAN.md A12): the bundle's THIRD-PARTY-NOTICES.txt as plain text in a sheet.
        Section {
            Button(AboutRules.shared.NOTICES) { showNotices = true }
                .accessibilityIdentifier("settings.about.notices")
                .sheet(isPresented: $showNotices) { NoticesSheet() }
        }
    }

    @State private var showNotices = false
}

/// The app's THIRD-PARTY-NOTICES.txt (copied into the bundle by the "Third-party notices" build phase), in blocks so a
/// long licence text doesn't have to be laid out at once.
private struct NoticesSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var blocks: [String]?

    var body: some View {
        NavigationView {
            Group {
                if let blocks = blocks, !blocks.isEmpty {
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: 12) {
                            ForEach(blocks.indices, id: \.self) { i in
                                Text(blocks[i])
                                    .font(.system(.caption, design: .monospaced))
                                    .textSelection(.enabled)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                        .padding()
                    }
                    .accessibilityIdentifier("settings.about.notices.text")
                } else if blocks != nil {
                    Text(AboutRules.shared.NOTICES_MISSING)
                        .padding()
                        .accessibilityIdentifier("settings.about.notices.missing")
                } else {
                    ProgressView()
                }
            }
            .navigationTitle(AboutRules.shared.NOTICES)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(AboutRules.shared.CLOSE) { dismiss() }
                        .accessibilityIdentifier("settings.about.notices.close")
                }
            }
        }
        #if os(iOS)
        .navigationViewStyle(.stack)
        #else
        .frame(minWidth: 640, idealWidth: 720, minHeight: 480, idealHeight: 640)
        #endif
        .task {
            let text = await Task.detached(priority: .userInitiated) { () -> String? in
                guard let url = Bundle.main.url(forResource: "THIRD-PARTY-NOTICES", withExtension: "txt") else { return nil }
                return try? String(contentsOf: url, encoding: .utf8)
            }.value
            blocks = text.map { AboutRules.shared.noticeBlocks(text: $0) } ?? []
        }
    }
}

// ---- Parts ----

/// A labelled choice (the web's select) as a menu picker.
private struct ChoicePicker: View {
    let label: String
    let options: [PrefOption]
    let value: String
    let id: String
    let onPick: (String) -> Void

    var body: some View {
        Picker(label, selection: Binding(get: { value }, set: { onPick($0) })) {
            ForEach(options, id: \.value) { o in
                Text(o.label).tag(o.value)
            }
        }
        .pickerStyle(.menu)
        .accessibilityIdentifier(id)
    }
}

private struct ValueRow: View {
    let label: String
    let value: String
    let id: String

    var body: some View {
        HStack {
            Text(label)
            Spacer(minLength: 8)
            Text(value).foregroundColor(.secondary).multilineTextAlignment(.trailing).textSelection(.enabled)
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier(id)
    }
}

private struct Muted: View {
    let text: String
    let id: String

    init(_ text: String, id: String) {
        self.text = text
        self.id = id
    }

    var body: some View {
        Text(text).foregroundColor(.secondary).accessibilityIdentifier(id)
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

/// A contrast warning (Advanced): amber, never blocking.
private struct WarningText: View {
    let text: String
    let id: String
    @Environment(\.colorScheme) private var scheme

    init(_ text: String, id: String) {
        self.text = text
        self.id = id
    }

    var body: some View {
        Text(text)
            .font(.caption)
            .foregroundColor(scheme == .dark ? Color(hex: "#ffb74d") : Color(hex: "#9a5b00"))
            .accessibilityIdentifier(id)
    }
}

extension View {
    /// A new password field (the password manager may suggest one; macOS 14+).
    @ViewBuilder
    fileprivate func newPasswordField() -> some View {
        #if os(iOS)
        textContentType(.newPassword)
        #else
        if #available(macOS 14, *) { textContentType(.newPassword) } else { textContentType(.password) }
        #endif
    }
}
