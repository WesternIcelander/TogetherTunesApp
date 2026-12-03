import Shared
import SwiftUI

// Administration's server half (the web's `admin.ts` Settings, Fonts and Card images tabs), drawn from the shared view
// models as native forms: the storage and online video service boxes above the server settings (each setting by its
// type: a switch, a menu, number fields, text areas, a secure field; Default / Clear and the default line under each;
// Save settings, with the output encoding question asked first), the card fonts (with uploads through the file
// dialog), and the custom card images (Upload… / Replace… through the file dialog, Delete asked). Settings and Fonts
// poll while they show (an update or a download runs).

/// Polls a part while it shows and the app isn't in the background (each `show()` with its `hide()`).
private struct AdminPolling: ViewModifier {
    let show: () -> Void
    let hide: () -> Void
    @Environment(\.scenePhase) private var scenePhase
    @State private var visible = false
    @State private var polling = false

    func body(content: Content) -> some View {
        content
            .onAppear {
                visible = true
                update()
            }
            .onDisappear {
                visible = false
                update()
            }
            .onChange(of: scenePhase) { _ in update() }
    }

    private func update() {
        let want = visible && scenePhase != .background
        guard want != polling else { return }
        polling = want
        if want { show() } else { hide() }
    }
}

// ---- Settings ----

struct AdminSettingsSection: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        let s = admin.settings
        AdminForm(admin: admin, wide: wide, id: "admin.settings") {
            if let s {
                if let e = s.error {
                    Section { AdminError(e, id: "admin.settings.error") }
                } else if !s.loaded {
                    Section { AdminMuted(FT.LOADING) }
                } else {
                    Section {
                        if let line = s.storageLine { Text(line).accessibilityIdentifier("admin.storage.line") }
                        if let w = s.storageWarning { AdminError(w, id: "admin.storage.warning") }
                        if let note = s.cleaningNote { AdminMuted(note, id: "admin.settings.cleaning") }
                    } header: {
                        AdminHeading(text: SAR.STORAGE)
                    }
                    #if !APP_STORE
                    // A store build has no online video service box (PLAN.md A12).
                    if s.serviceShown {
                        AdminServiceBox(admin: admin, box: s.service)
                    }
                    #endif
                    ForEach(Array(s.groups.enumerated()), id: \.offset) { i, g in
                        Section {
                            ForEach(g.fields, id: \.key) { f in
                                AdminSettingRow(admin: admin, field: f, wide: wide)
                            }
                        } header: {
                            VStack(alignment: .leading, spacing: 2) {
                                if i == 0 { AdminHeading(text: SAR.SETTINGS_TITLE) }
                                Text(g.label).font(.subheadline.weight(.semibold)).textCase(nil)
                                    .accessibilityIdentifier("admin.settings.group.\(i)")
                            }
                        }
                    }
                    Section {
                        AdminNotice(notice: s.notice, error: s.formError, prefix: "admin.settings")
                        Button(SAR.SAVE_SETTINGS) { admin.runSettings { $0.save() } }
                            .disabled(s.saving)
                            .accessibilityIdentifier("admin.settings.save")
                    }
                }
            }
        }
        .modifier(AdminPolling(show: { admin.vm.settings?.show() }, hide: { admin.vm.settings?.hide() }))
        .background(
            Color.clear.alert(s?.question ?? "", isPresented: Binding(
                get: { admin.settings?.question != nil },
                set: { up in if !up && admin.settings?.question != nil { admin.runSettings { $0.answer(ok: false) } } }
            )) {
                Button(s?.questionOk ?? SAR.CHANGE) { admin.runSettings { $0.answer(ok: true) } }
                    .accessibilityIdentifier("admin.settings.question.ok")
                Button(AR.CANCEL, role: .cancel) { admin.runSettings { $0.answer(ok: false) } }
                    .accessibilityIdentifier("admin.settings.question.cancel")
            }
        )
    }
}

/// One setting: its input by type, Default (or Clear) and the default line.
private struct AdminSettingRow: View {
    @ObservedObject var admin: AdminModel
    let field: SettingFieldView
    let wide: Bool

    private var tag: String { "admin.setting." + field.key }

    var body: some View {
        let f = field
        VStack(alignment: .leading, spacing: 4) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                input
                    .frame(maxWidth: wide ? 560 : .infinity, alignment: .leading)
                Spacer(minLength: 0)
                Button(f.resetLabel) { admin.runSettings { $0.reset(key: f.key) } }
                    .buttonStyle(.borderless)
                    .disabled(f.resetting)
                    .accessibilityHint(f.resetHint)
                    .accessibilityIdentifier(tag + ".reset")
            }
            AdminSmall(f.defaultLine, id: tag + ".default")
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(tag)
    }

    private func text(_ key: String) -> Binding<String> {
        Binding(get: { field.draft.text }, set: { v in admin.runSettings { $0.setText(key: key, text: v) } })
    }

    @ViewBuilder
    private var input: some View {
        let f = field
        let d = f.draft
        switch f.type {
        case "boolean":
            Toggle(f.key, isOn: Binding(get: { d.checked }, set: { v in admin.runSettings { $0.setChecked(key: f.key, checked: v) } }))
                .accessibilityIdentifier(tag + ".input")
        case "enum":
            Picker(f.key, selection: text(f.key)) {
                ForEach(f.options, id: \.self) { Text($0).tag($0) }
                if !f.options.contains(d.text) { Text(d.text).tag(d.text) }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier(tag + ".input")
        case "uploadQuota":
            VStack(alignment: .leading, spacing: 4) {
                Text(f.key).font(.caption).foregroundColor(.secondary)
                HStack(spacing: 6) {
                    TextField("", text: Binding(get: { field.draft.perHour }, set: { v in admin.runSettings { $0.setQuota(key: f.key, perHour: v, maxItemBytes: field.draft.maxItemBytes) } }))
                        .numberEntry()
                        .frame(width: 80)
                        .accessibilityIdentifier(tag + ".perHour")
                    Text(SAR.PER_HOUR)
                    TextField("", text: Binding(get: { field.draft.maxItemBytes }, set: { v in admin.runSettings { $0.setQuota(key: f.key, perHour: field.draft.perHour, maxItemBytes: v) } }))
                        .numberEntry()
                        .frame(width: 140)
                        .accessibilityIdentifier(tag + ".maxItemBytes")
                    Text(SAR.BYTES_PER_ITEM)
                }
                .textFieldStyle(.roundedBorder)
            }
        case "integer":
            labelled {
                TextField(f.placeholder ?? "", text: text(f.key))
                    .numberEntry()
                    .accessibilityIdentifier(tag + ".input")
            }
        case "bytes":
            labelled {
                HStack {
                    TextField("", text: text(f.key))
                        .decimalEntry()
                        .accessibilityIdentifier(tag + ".input")
                    Text(SAR.UNIT_GIB).foregroundColor(.secondary)
                }
            }
        case "text", "stringList":
            labelled {
                ZStack(alignment: .topLeading) {
                    if d.text.isEmpty, let p = f.placeholder {
                        Text(p).foregroundColor(.secondary.opacity(0.7)).padding(.top, 8).padding(.leading, 5)
                            .accessibilityHidden(true)
                    }
                    TextEditor(text: text(f.key))
                        .plainEntry()
                        .frame(minHeight: 70, maxHeight: 180)
                        .accessibilityIdentifier(tag + ".input")
                }
            }
        case "secret":
            labelled {
                SecureField(f.placeholder ?? "", text: text(f.key))
                    .accessibilityIdentifier(tag + ".input")
            }
        default:
            labelled {
                TextField("", text: text(f.key))
                    .plainEntry()
                    .accessibilityIdentifier(tag + ".input")
            }
        }
    }

    /// The setting's key above its field (the web labels its fields with the keys).
    private func labelled<V: View>(@ViewBuilder _ field: () -> V) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(self.field.key).font(.caption).foregroundColor(.secondary)
            field()
        }
    }
}

extension View {
    /// A whole-number field.
    func numberEntry() -> some View {
        #if os(iOS)
        return keyboardType(.numberPad)
        #else
        return self
        #endif
    }

    /// A decimal field.
    func decimalEntry() -> some View {
        #if os(iOS)
        return keyboardType(.decimalPad)
        #else
        return self
        #endif
    }
}

#if !APP_STORE
/// The online video service box: status, versions, the last update, Update now, Show update log, Test connection.
private struct AdminServiceBox: View {
    @ObservedObject var admin: AdminModel
    let box: ServiceBoxState

    var body: some View {
        let b = box
        Section {
            AdminMuted(SAR.SERVICE_INTRO)
            Text(b.status).accessibilityIdentifier("admin.service.status")
            ForEach(Array(b.versions.enumerated()), id: \.offset) { i, v in
                AdminSmall("• " + v, id: "admin.service.version.\(i)")
            }
            if let p = b.provider { Text(p).accessibilityIdentifier("admin.service.provider") }
            if let last = b.lastUpdate {
                if b.lastUpdateWarning { AdminError(last, id: "admin.service.last") } else { Text(last).accessibilityIdentifier("admin.service.last") }
            }
            Button(SAR.UPDATE_NOW) { admin.runSettings { $0.updateService() } }
                .disabled(!b.canUpdate || b.busy)
                .accessibilityIdentifier("admin.service.update")
            Button(SAR.SHOW_LOG) { admin.runSettings { $0.showServiceLog() } }
                .disabled(!b.canShowLog || b.busy)
                .accessibilityIdentifier("admin.service.log")
            Button(SAR.TEST_CONNECTION) { admin.runSettings { $0.testService() } }
                .disabled(b.busy)
                .accessibilityIdentifier("admin.service.test")
            if let r = b.result {
                if b.resultOk { Text(r).accessibilityIdentifier("admin.service.result") } else { AdminError(r, id: "admin.service.result") }
            }
            if let log = b.log { LogTextView(text: log, id: "admin.service.logText") }
            if let e = b.error { AdminError(e, id: "admin.service.error") }
        } header: {
            AdminHeading(text: SAR.SERVICE_TITLE, id: "admin.service")
        }
    }
}
#endif

// ---- Fonts ----

struct AdminFontsSection: View {
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        let s = admin.fonts
        AdminForm(admin: admin, wide: wide, id: "admin.fonts") {
            if let s {
                if let e = s.error {
                    Section { AdminError(e, id: "admin.fonts.error") }
                } else if !s.loaded {
                    Section { AdminMuted(FT.LOADING) }
                } else {
                    content(s)
                }
            }
        }
        .modifier(AdminPolling(show: { admin.vm.fonts?.show() }, hide: { admin.vm.fonts?.hide() }))
        .background(
            Color.clear.alert(s?.question ?? "", isPresented: Binding(
                get: { admin.fonts?.question != nil },
                set: { up in if !up && admin.fonts?.question != nil { admin.runFonts { $0.answerDownloadAll(ok: false) } } }
            )) {
                Button(s?.questionOk ?? SAR.DOWNLOAD) { admin.runFonts { $0.answerDownloadAll(ok: true) } }
                    .accessibilityIdentifier("admin.fonts.question.ok")
                Button(AR.CANCEL, role: .cancel) { admin.runFonts { $0.answerDownloadAll(ok: false) } }
            }
        )
    }

    @ViewBuilder
    private func content(_ s: AdminFontsState) -> some View {
        Section {
            AdminMuted(SAR.CARD_FONT_INTRO)
            Picker(SAR.CARD_FONT, selection: Binding(get: { s.selectedFont }, set: { v in admin.runFonts { $0.selectCardFont(value: v) } })) {
                ForEach(s.choices, id: \.value) { c in Text(c.label).tag(c.value) }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("admin.fonts.card")
            Button(SAR.USE_FONT) { admin.runFonts { $0.useCardFont() } }
                .disabled(s.busy)
                .accessibilityIdentifier("admin.fonts.use")
        } header: {
            AdminHeading(text: SAR.CARD_FONT)
        }
        Section {
            AdminMuted(SAR.UPLOAD_FONT_INTRO)
            Button(SAR.UPLOAD_FONT) {
                admin.pickFile(.font) { src in admin.runFonts { $0.uploadFont(source: src) } }
            }
            .disabled(s.uploading)
            .accessibilityIdentifier("admin.fonts.upload")
            ForEach(s.uploads, id: \.id) { u in
                HStack {
                    Text(u.line)
                    Spacer(minLength: 8)
                    Button(AR.DELETE, role: .destructive) { admin.runFonts { $0.deleteUpload(id: u.id) } }
                        .buttonStyle(.borderless)
                        .disabled(u.busy)
                        .accessibilityIdentifier("admin.fonts.upload.\(u.id).delete")
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("admin.fonts.upload." + u.id)
            }
        } header: {
            AdminHeading(text: SAR.UPLOAD_FONT_TITLE)
        }
        Section {
            Toggle(SAR.AUTO_DOWNLOAD, isOn: Binding(get: { s.autoDownload }, set: { v in admin.runFonts { $0.setAutoDownload(on: v) } }))
                .accessibilityIdentifier("admin.fonts.auto")
            Picker(SAR.CJK_LABEL, selection: Binding(get: { s.cjkVariant }, set: { v in admin.runFonts { $0.setCjkVariant(value: v) } })) {
                ForEach(Array(s.cjkVariants.enumerated()), id: \.offset) { _, p in
                    Text((p.second as String?) ?? "").tag((p.first as String?) ?? "")
                }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("admin.fonts.cjk")
            Button(s.downloadAllLabel) { admin.runFonts { $0.askDownloadAll() } }
                .disabled(!s.downloadAllEnabled || s.busy)
                .accessibilityIdentifier("admin.fonts.all")
            ForEach(s.fonts) { f in
                AdminFontRow(admin: admin, font: f, wide: wide)
            }
            AdminNotice(notice: s.notice, error: s.actionError, prefix: "admin.fonts")
        } header: {
            AdminHeading(text: SAR.SCRIPT_FONTS)
        }
        Section {
            if s.uncovered.isEmpty {
                Text(SAR.ALL_COVERED).accessibilityIdentifier("admin.fonts.covered")
            } else {
                ForEach(Array(s.uncovered.enumerated()), id: \.offset) { i, u in
                    if wide {
                        HStack(spacing: 12) {
                            Text(u.char).font(.title3).frame(width: 40, alignment: .leading)
                            Text(u.codePoint).frame(maxWidth: .infinity, alignment: .leading)
                            Text(u.script).frame(maxWidth: .infinity, alignment: .leading)
                            Text(u.count).frame(width: 60, alignment: .leading)
                            Text(u.font).frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("admin.fonts.uncovered.\(i)")
                    } else {
                        HStack(alignment: .firstTextBaseline, spacing: 12) {
                            Text(u.char).font(.title3)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(u.codePoint + " · " + u.script)
                                AdminSmall(SAR.COL_ITEMS + ": " + u.count + " · " + SAR.COL_FONT_HAS_IT + ": " + u.font)
                            }
                        }
                        .accessibilityElement(children: .combine)
                        .accessibilityIdentifier("admin.fonts.uncovered.\(i)")
                    }
                }
            }
        } header: {
            VStack(alignment: .leading, spacing: 4) {
                AdminHeading(text: SAR.UNCOVERED_TITLE)
                if wide && !s.uncovered.isEmpty {
                    HStack(spacing: 12) {
                        Text(SAR.COL_CHARACTER).frame(width: 40, alignment: .leading)
                        Text(SAR.COL_CODE_POINT).frame(maxWidth: .infinity, alignment: .leading)
                        Text(SAR.COL_SCRIPT).frame(maxWidth: .infinity, alignment: .leading)
                        Text(SAR.COL_ITEMS).frame(width: 60, alignment: .leading)
                        Text(SAR.COL_FONT_HAS_IT).frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .font(.caption)
                    .textCase(nil)
                }
            }
        }
    }
}

/// A script font: name, scripts, size, status, and Download or Remove (side by side when wide).
private struct AdminFontRow: View {
    @ObservedObject var admin: AdminModel
    let font: ScriptFontRow
    let wide: Bool

    var body: some View {
        let f = font
        let tag = "admin.font." + f.id
        let action = Button(f.action) { admin.runFonts { $0.fontAction(id: f.id) } }
            .buttonStyle(.borderless)
            .disabled(!f.actionEnabled || f.busy)
            .accessibilityIdentifier(tag + ".action")
        Group {
            if wide {
                HStack(spacing: 12) {
                    Text(f.name).fontWeight(.semibold).frame(maxWidth: .infinity, alignment: .leading)
                    Text(f.scripts).font(.callout).frame(maxWidth: .infinity, alignment: .leading)
                    Text(f.size).font(.callout).frame(width: 80, alignment: .leading)
                    Text(f.status).font(.callout).frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier(tag + ".status")
                    action.frame(width: 90, alignment: .trailing)
                }
            } else {
                VStack(alignment: .leading, spacing: 2) {
                    Text(f.name).fontWeight(.semibold)
                    AdminSmall(f.scripts + " · " + f.size)
                    Text(f.status).font(.callout).accessibilityIdentifier(tag + ".status")
                    action
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(tag)
    }
}

// ---- Card images ----

struct AdminCardsSection: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel
    let wide: Bool

    var body: some View {
        let s = admin.cards
        AdminForm(admin: admin, wide: wide, id: "admin.cards") {
            if let s {
                Section {
                    AdminMuted(s.intro)
                    if let e = s.error { AdminError(e, id: "admin.cards.error") }
                    if !s.loaded { AdminMuted(FT.LOADING) }
                    if s.loaded && s.error == nil { AdminSmall(s.spec, id: "admin.cards.spec") }
                } header: {
                    AdminHeading(text: SAR.CARDS_TITLE)
                }
                if s.loaded && s.error == nil {
                    ForEach(s.screens, id: \.screen) { c in
                        AdminCardRows(frame: frame, admin: admin, card: c)
                    }
                }
            }
        }
        .background(
            Color.clear.alert((s?.question?.second as String?) ?? "", isPresented: Binding(
                get: { admin.cards?.question != nil },
                set: { up in if !up && admin.cards?.question != nil { admin.runCards { $0.answerDelete(ok: false) } } }
            )) {
                Button(s?.questionOk ?? AR.DELETE, role: .destructive) { admin.runCards { $0.answerDelete(ok: true) } }
                    .accessibilityIdentifier("admin.cards.question.ok")
                Button(AR.CANCEL, role: .cancel) { admin.runCards { $0.answerDelete(ok: false) } }
            }
        )
    }
}

private struct AdminCardRows: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var admin: AdminModel
    let card: CardScreenRow

    var body: some View {
        let c = card
        let tag = "admin.card." + c.screen
        Section {
            AdminSmall(c.status, id: tag + ".status")
            if let url = c.imageUrl {
                CardImageView(url: url, headers: frame.imageHeaders)
                    .frame(maxWidth: 360)
                    .accessibilityLabel(c.label)
                    .accessibilityIdentifier(tag + ".image")
            }
            ForEach(Array(c.warnings.enumerated()), id: \.offset) { i, w in
                Text(w).foregroundColor(.orange).accessibilityIdentifier("\(tag).warning.\(i)")
            }
            HStack(spacing: 20) {
                Button(c.uploadLabel) {
                    admin.pickFile(.cardImage) { src in admin.runCards { $0.upload(screen: c.screen, source: src) } }
                }
                .buttonStyle(.borderless)
                .disabled(c.busy)
                .accessibilityIdentifier(tag + ".upload")
                if c.canDelete {
                    Button(AR.DELETE, role: .destructive) { admin.runCards { $0.askDelete(screen: c.screen) } }
                        .buttonStyle(.borderless)
                        .disabled(c.busy)
                        .accessibilityIdentifier(tag + ".delete")
                }
            }
            if let e = c.error { AdminError(e, id: tag + ".error") }
        } header: {
            AdminHeading(text: c.label, id: tag)
        }
    }
}

/// A card image at 16:9 on black, loaded with the account's headers.
private struct CardImageView: View {
    let url: String
    let headers: [String: String]?
    @State private var image: PlatformImage?

    var body: some View {
        ZStack {
            Color.black
            if let image {
                #if os(iOS)
                Image(uiImage: image).resizable().scaledToFit()
                #else
                Image(nsImage: image).resizable().scaledToFit()
                #endif
            }
        }
        .aspectRatio(16.0 / 9.0, contentMode: .fit)
        .task(id: url + (headers == nil ? "" : "+")) {
            guard let headers else { return }
            image = await CoverLoader.shared.load(url, headers: headers)
        }
    }
}
