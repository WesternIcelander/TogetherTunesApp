import Shared
import SwiftUI
import UniformTypeIdentifiers
#if os(iOS)
import UIKit
#endif

// Uploading picked files (the web's `filedrop.ts` box and questions) on the shared `UploadsViewModel`: the document
// picker (`fileImporter`, several audio and video files), the box at the bottom right (wide) or above the mini player
// (narrow) with each file's line and bar, Cancel while a batch runs and Close once it is through; the "Media type"
// sheet for videos (asked at once while the files upload; Leave uncategorized), the server's classify question, and
// the Show episodes sheet. On iOS the chunks go over a background `URLSession` (BackgroundUploadTransport), so an
// upload goes on while the app is in the background; a background task covers the steps between chunks.

/// The uploads' texts (shared).
let UT = UploadsViewModel.companion

/// The frame's uploads for SwiftUI: their state, kept in step with the fields as they are typed.
@MainActor
final class UploadsModel: ObservableObject {
    let vm: UploadsViewModel
    @Published private(set) var state: UploadsState
    private var task: Task<Void, Never>?
    #if os(iOS)
    private var background: UIBackgroundTaskIdentifier = .invalid
    #endif

    init(vm: UploadsViewModel) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await s in vm.state {
                self?.state = s
                self?.keepRunning(s.running)
            }
        }
    }

    /// A field's binding: the view model's value, and an edit goes to it at once.
    func binding(_ get: @escaping (UploadsState) -> String, _ set: @escaping (String) -> Void) -> Binding<String> {
        Binding(get: { get(self.state) }, set: { [weak self] v in
            set(v)
            if let self { self.state = self.vm.state.value }
        })
    }

    /// Calls `action` on the view model and takes its state at once.
    func run(_ action: (UploadsViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    /// iOS: while uploads run, the app asks for background time, so hashing, starting and finishing a file (between the
    /// background session's chunks) go on for a while after the app leaves the screen.
    private func keepRunning(_ running: Bool) {
        #if os(iOS)
        if running && background == .invalid {
            background = UIApplication.shared.beginBackgroundTask(withName: "Uploads") { [weak self] in
                guard let self else { return }
                UIApplication.shared.endBackgroundTask(self.background)
                self.background = .invalid
            }
        } else if !running && background != .invalid {
            UIApplication.shared.endBackgroundTask(background)
            background = .invalid
        }
        #endif
    }

    deinit { task?.cancel() }
}

extension FrameModel {
    /// Picks files (the document picker), then hands them to `then`. UI tests name the files to "pick" in
    /// `TT_UITEST_UPLOAD_FILES` (paths separated by `|`; debug builds only), since the system picker can't be driven.
    func pickFiles(_ then: @escaping ([UploadSource]) -> Void) {
        #if DEBUG
        if let test = ProcessInfo.processInfo.environment["TT_UITEST_UPLOAD_FILES"], !test.isEmpty {
            then(test.split(separator: "|").map { AppleFileUploadSource(url: URL(fileURLWithPath: String($0))) })
            return
        }
        #endif
        filePick = FilePick(then: then)
    }
}

/// A file picker waiting to show, and what gets the files.
struct FilePick {
    let then: ([UploadSource]) -> Void
}

extension View {
    /// The document picker, the uploads box and the uploads' sheets of the frame. [boxBottom]: the box's distance from
    /// the bottom (above the player bar or the mini player and the tab bar).
    @ViewBuilder
    func uploads(_ model: FrameModel, boxBottom: CGFloat) -> some View {
        if let uploads = model.uploads {
            modifier(UploadsModifier(frame: model, model: uploads, boxBottom: boxBottom))
        } else {
            self
        }
    }
}

private struct UploadsModifier: ViewModifier {
    @ObservedObject var frame: FrameModel
    @ObservedObject var model: UploadsModel
    let boxBottom: CGFloat

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .bottomTrailing) {
                UploadsBoxView(model: model)
                    .padding(.trailing, 12)
                    .padding(.leading, 12)
                    .padding(.bottom, boxBottom)
            }
            .fileImporter(
                isPresented: Binding(get: { frame.filePick != nil }, set: { if !$0 { frame.filePick = nil } }),
                allowedContentTypes: [.audio, .movie, .audiovisualContent],
                allowsMultipleSelection: true
            ) { result in
                let pick = frame.filePick
                frame.filePick = nil
                guard let pick, case let .success(urls) = result, !urls.isEmpty else { return }
                pick.then(urls.map { AppleFileUploadSource(url: $0) })
            }
            .sheet(isPresented: Binding(get: { model.state.question != nil }, set: { if !$0 && model.state.question != nil { model.run { $0.cancelType() } } })) {
                UploadTypeSheet(model: model)
            }
            .background(
                // A second view to hang the episodes sheet on (two sheets on one view don't both show on iOS 15).
                Color.clear.sheet(isPresented: Binding(get: { model.state.episodes != nil }, set: { if !$0 && model.state.episodes != nil { model.run { $0.cancelEpisodes() } } })) {
                    EpisodesSheet(model: model)
                }
            )
    }
}

// ---- The box ----

private struct UploadsBoxView: View {
    @ObservedObject var model: UploadsModel

    var body: some View {
        if !model.state.batches.isEmpty {
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    ForEach(model.state.batches, id: \.id) { b in
                        if b.id != model.state.batches.first?.id { Divider() }
                        BatchView(batch: b, model: model)
                    }
                }
                .padding(12)
            }
            .frame(maxWidth: 380, maxHeight: 300)
            .fixedSize(horizontal: false, vertical: true)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            .shadow(radius: 6)
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("uploads.box")
        }
    }
}

private struct BatchView: View {
    let batch: UploadBatchState
    @ObservedObject var model: UploadsModel

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(batch.title).font(.subheadline.weight(.semibold)).accessibilityIdentifier("uploads.title")
                Spacer()
                if batch.running {
                    Button(UT.CANCEL) { model.run { $0.cancel(batchId: batch.id) } }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("uploads.cancel")
                } else {
                    Button(UT.CLOSE) { model.run { $0.close(batchId: batch.id) } }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier("uploads.close")
                }
            }
            ForEach(Array(batch.lines.enumerated()), id: \.offset) { i, line in
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(line.name).font(.caption).lineLimit(1).truncationMode(.middle)
                        Text(line.text).font(.caption).foregroundColor(line.error ? .red : .secondary).lineLimit(2)
                            .accessibilityIdentifier("uploads.line.\(i).text")
                    }
                    if let f = line.fraction {
                        ProgressView(value: min(max(f.doubleValue, 0), 1)).accessibilityIdentifier("uploads.line.\(i).bar")
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("uploads.line.\(i)")
            }
            if let s = batch.summary {
                Text(s).font(.caption).foregroundColor(batch.error ? .red : .secondary).accessibilityIdentifier("uploads.summary")
            }
        }
    }
}

// ---- The Media type sheet ----

private struct UploadTypeSheet: View {
    @ObservedObject var model: UploadsModel

    var body: some View {
        // The last question stays while the sheet slides away.
        if let q = model.state.question {
            DialogContainer(
                title: q.title,
                okLabel: q.submitLabel,
                okEnabled: true,
                okId: "uploadType.ok",
                cancelId: "uploadType.cancel",
                onOK: { model.run { $0.submitType() } },
                onCancel: { model.run { $0.cancelType() } }
            ) {
                Form {
                    Section {
                        ForEach(q.types, id: \.type) { t in
                            TypeRow(label: t.label, selected: q.fields.mediaType == t.type) {
                                model.run { $0.setType(type: t.type) }
                            }
                            .accessibilityIdentifier("uploadType.type." + t.type)
                        }
                    } header: {
                        Text(q.question).textCase(nil).accessibilityIdentifier("uploadType.question")
                    }
                    if q.showFieldsShown {
                        ShowFieldsSection(
                            prefix: "uploadType",
                            name: model.binding({ $0.question?.fields.showName ?? "" }, { model.vm.setShowName(text: String($0.prefix(300))) }),
                            season: model.binding({ $0.question?.fields.season ?? "" }, { model.vm.setSeason(text: $0) }),
                            episode: model.binding({ $0.question?.fields.episode ?? "" }, { model.vm.setEpisode(text: $0) })
                        )
                    }
                    if let error = q.error {
                        Section {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("uploadType.error")
                        }
                    }
                    if q.allowLeave {
                        Section {
                            Button(CT.LEAVE_UNCATEGORIZED) { model.run { $0.leaveUncategorized() } }
                                .accessibilityIdentifier("uploadType.leave")
                        } footer: {
                            Text(CT.LEAVE_HINT)
                        }
                    }
                }
            }
        }
    }
}

// ---- The Show episodes sheet ----

private struct EpisodesSheet: View {
    @ObservedObject var model: UploadsModel

    var body: some View {
        if let e = model.state.episodes {
            DialogContainer(
                title: e.title,
                okLabel: UT.ADD,
                okEnabled: true,
                okId: "episodes.ok",
                cancelId: "episodes.cancel",
                onOK: { model.run { $0.submitEpisodes() } },
                onCancel: { model.run { $0.cancelEpisodes() } }
            ) {
                Form {
                    Section {
                        if e.showAll {
                            TextField(UT.SHOW_NAME_FOR_ALL, text: model.binding({ $0.episodes?.allName ?? "" }, { model.vm.setAllShowName(text: String($0.prefix(300))) }))
                                .accessibilityIdentifier("episodes.all")
                        }
                    } header: {
                        Text(e.intro).textCase(nil).accessibilityIdentifier("episodes.intro")
                    }
                    ForEach(Array(e.rows.enumerated()), id: \.offset) { i, r in
                        let index = Int32(i)
                        Section(r.fileName) {
                            TextField(CT.SHOW_NAME, text: model.binding({ row($0, i)?.showName ?? "" }, { model.vm.setEpisodeShowName(index: index, text: String($0.prefix(300))) }))
                                .accessibilityIdentifier("episodes.row.\(i).showName")
                            TextField(CT.SEASON, text: model.binding({ row($0, i)?.season ?? "" }, { model.vm.setEpisodeSeason(index: index, text: $0) }), prompt: Text(CT.SEASON_PLACEHOLDER))
                                #if os(iOS)
                                .keyboardType(.numberPad)
                                #endif
                                .accessibilityIdentifier("episodes.row.\(i).season")
                            TextField(CT.EPISODE, text: model.binding({ row($0, i)?.episode ?? "" }, { model.vm.setEpisodeNumber(index: index, text: $0) }))
                                #if os(iOS)
                                .keyboardType(.numberPad)
                                #endif
                                .accessibilityIdentifier("episodes.row.\(i).episode")
                        }
                    }
                    if let error = e.error {
                        Section {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("episodes.error")
                        }
                    }
                }
            }
        }
    }

    private func row(_ s: UploadsState, _ i: Int) -> EpisodeRow? {
        guard let rows = s.episodes?.rows, i < rows.count else { return nil }
        return rows[i]
    }
}
