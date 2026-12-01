import Shared
import SwiftUI

// Import a music library in a user's panel (the web's `libimportui.ts`), as form sections: the form (a zip from this
// device through the file dialog, or a folder or zip on the server when the server allows it; Also import smart
// playlists; Check), the upload's bar with Cancel, then the check's counts with Import / Cancel, the progress with
// Cancel import (asked first), the result, and the problems with Show all. It polls while it shows.

struct LibraryImportRows: View {
    @ObservedObject var admin: AdminModel
    @ObservedObject var model: LibraryImportModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var picked: UploadSource?
    @State private var useServer = false
    @State private var path = ""
    @State private var smart = false
    @State private var visible = false
    @State private var polling = false

    var body: some View {
        let s = model.state
        let v = s.view
        Section {
            AdminMuted(LIR.INTRO)
            if let other = v.otherText { Text(other).accessibilityIdentifier("admin.import.other") }
            if let h = v.heading {
                VStack(alignment: .leading, spacing: 2) {
                    Text(h).fontWeight(.semibold).accessibilityIdentifier("admin.import.heading")
                    if let src = s.source { AdminSmall(src) }
                }
            }
            if let e = v.error { AdminError(e, id: "admin.import.importError") }
            if let p = v.progress {
                VStack(alignment: .leading, spacing: 4) {
                    ProgressView(value: Double(p.value), total: Double(max(p.max, 1)))
                        .accessibilityIdentifier("admin.import.progress")
                    AdminSmall(p.text, id: "admin.import.progress.text")
                }
            }
            if !v.lines.isEmpty {
                VStack(alignment: .leading, spacing: 2) {
                    ForEach(v.lines, id: \.self) { Text("• " + $0) }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("admin.import.lines")
            }
            if let h = s.problemsHeading {
                VStack(alignment: .leading, spacing: 2) {
                    Text(h)
                    ForEach(Array(s.problems.enumerated()), id: \.offset) { AdminSmall("• " + $0.element) }
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("admin.import.problems")
            }
            if let more = s.moreProblems {
                Button(more) { model.run { $0.showAllProblems() } }
                    .disabled(s.busy)
                    .accessibilityIdentifier("admin.import.showAll")
            }
            if !v.actions.isEmpty {
                HStack(spacing: 16) {
                    ForEach(v.actions, id: \.self) { a in
                        Button(a.label, role: a.name == "CANCEL_IMPORT" ? .destructive : nil) { model.run { $0.action(a: a) } }
                            .buttonStyle(.borderless)
                            .font(a.name == "IMPORT" ? .body.weight(.semibold) : .body)
                            .disabled(s.busy)
                            .accessibilityIdentifier("admin.import.action." + a.name)
                    }
                }
            }
            if s.formShown {
                form(s, v)
            }
            if let e = s.error { AdminError(e, id: "admin.import.error") }
        } header: {
            AdminHeading(text: LIR.HEADING, id: "admin.import")
        }
        .onAppear {
            visible = true
            updatePolling()
        }
        .onDisappear {
            visible = false
            updatePolling()
        }
        .onChange(of: scenePhase) { _ in updatePolling() }
        .background(
            Color.clear.alert(LIR.CANCEL_IMPORT_QUESTION, isPresented: Binding(
                get: { model.state.confirmCancelImport },
                set: { up in if !up && model.state.confirmCancelImport { model.run { $0.confirmCancelImport(yes: false) } } }
            )) {
                Button(ImportAction.cancelImport.label, role: .destructive) { model.run { $0.confirmCancelImport(yes: true) } }
                    .accessibilityIdentifier("admin.import.cancelImport.ok")
                Button(LIR.KEEP_IMPORTING, role: .cancel) { model.run { $0.confirmCancelImport(yes: false) } }
            }
        )
    }

    @ViewBuilder
    private func form(_ s: LibraryImportState, _ v: ImportView) -> some View {
        if let upload = s.upload {
            VStack(alignment: .leading, spacing: 4) {
                ProgressView(value: Double(upload.fraction))
                    .accessibilityIdentifier("admin.import.upload")
                HStack {
                    AdminSmall(upload.text, id: "admin.import.upload.text")
                    Spacer(minLength: 8)
                    Button(LIR.CANCEL) { model.run { $0.cancelUpload() } }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("admin.import.upload.cancel")
                }
            }
        } else {
            if v.showPathOption {
                Picker("", selection: $useServer) {
                    Text(LIR.UPLOAD_ZIP).tag(false)
                    Text(LIR.SERVER_PATH).tag(true)
                }
                .pickerStyle(.segmented)
                .labelsHidden()
                .accessibilityIdentifier("admin.import.source")
            }
            if !useServer || !v.showPathOption {
                HStack {
                    Button(LIR.CHOOSE_ZIP) {
                        admin.pickFile(.zip) { f in
                            picked = f
                            useServer = false
                        }
                    }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("admin.import.choose")
                    if let f = picked {
                        Spacer(minLength: 8)
                        AdminSmall(f.name, id: "admin.import.file")
                    }
                }
            } else {
                TextField(LIR.PATH_PLACEHOLDER, text: $path)
                    .plainEntry()
                    .accessibilityIdentifier("admin.import.path")
                if let hint = v.pathHint { AdminSmall(hint, id: "admin.import.pathHint") }
            }
            Toggle(LIR.SMART_PLAYLISTS, isOn: $smart)
                .accessibilityIdentifier("admin.import.smart")
            Button(LIR.CHECK) {
                if useServer && v.showPathOption {
                    model.run { $0.checkPath(path: path, smartPlaylists: smart) }
                } else {
                    model.run { $0.uploadZip(source: picked, smartPlaylists: smart) }
                }
            }
            .disabled(s.busy)
            .accessibilityIdentifier("admin.import.check")
        }
    }

    /// Polls while the section shows and the app isn't in the background.
    private func updatePolling() {
        let want = visible && scenePhase != .background
        guard want != polling else { return }
        polling = want
        if want { model.vm.show() } else { model.vm.hide() }
    }
}
