import Shared
import SwiftUI

// The Encodes screen (the web's `/encodes/`; library-and-ingest.md#encode-jobs-page), drawn from the shared
// EncodesViewModel as a native `Form`: running and queued, failed, and finished in the last 24 hours (folded away).
// The wide layout shows it in the middle (the account menu's Encodes) with the web's columns side by side, the narrow
// one as the Account tab's screen with each job's lines stacked. The lists poll while the screen shows and the app
// isn't in the background.

let JR = JobRules.shared

/// The Encodes screen's state for SwiftUI: the shared `EncodesViewModel` and its state. One per frame.
@MainActor
final class EncodesModel: ObservableObject {
    let vm: EncodesViewModel
    @Published private(set) var state: EncodesState
    private var task: Task<Void, Never>?

    init(vm: EncodesViewModel) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await _ in vm.state { self?.state = vm.state.value }
        }
    }

    /// Calls `action` on the view model and takes its state at once.
    func run(_ action: (EncodesViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    deinit { task?.cancel() }
}

/// The Encodes screen in the middle (wide) or as an Account tab screen (narrow).
struct EncodesScreen<Header: View>: View {
    @ObservedObject var frame: FrameModel
    @ObservedObject var encodes: EncodesModel
    let wide: Bool
    /// Administration's Jobs: inside Administration (its own title and identifier), `header` above the lists.
    var embedded = false
    @ViewBuilder var header: () -> Header
    @Environment(\.scenePhase) private var scenePhase
    /// Whether this screen is on screen (a narrow screen pushed above it hides it but keeps it alive).
    @State private var visible = false
    /// Whether this screen asked the view model to poll (each `show()` has its `hide()`).
    @State private var polling = false

    var body: some View {
        let s = encodes.state
        Form {
            header()
            #if os(macOS)
            if wide && !embedded {
                Text(frame.title(frame.route))
                    .font(.largeTitle.weight(.bold))
                    .accessibilityIdentifier("middle.title")
            }
            #endif
            Section {
                Text(s.intro).foregroundColor(.secondary).accessibilityIdentifier("encodes.intro")
                if let notice = s.notice {
                    Text(notice).accessibilityIdentifier("encodes.notice")
                }
                if let error = s.error {
                    Text(error).foregroundColor(.red).accessibilityIdentifier("encodes.error")
                }
            }
            Section {
                if let paused = s.paused {
                    Text(paused).foregroundColor(.red).accessibilityIdentifier("encodes.paused")
                }
                JobRowsView(section: s.active, encodes: encodes, frame: frame, wide: wide)
            } header: {
                Heading(text: s.active.heading)
            }
            Section {
                JobRowsView(section: s.failed, encodes: encodes, frame: frame, wide: wide)
            } header: {
                Heading(text: s.failed.heading)
            }
            Section {
                Button {
                    encodes.run { $0.setDoneOpen(open: !s.doneOpen) }
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: "chevron.right")
                            .font(.footnote.weight(.semibold))
                            .rotationEffect(.degrees(s.doneOpen ? 90 : 0))
                            .accessibilityHidden(true)
                        Text(s.done.heading).font(.headline)
                        Spacer(minLength: 0)
                    }
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .foregroundColor(.primary)
                .accessibilityAddTraits(.isHeader)
                .accessibilityValue(s.doneOpen ? "Expanded" : "Collapsed")
                .accessibilityIdentifier("encodes.done.toggle")
                if s.doneOpen {
                    JobRowsView(section: s.done, encodes: encodes, frame: frame, wide: wide)
                }
            }
        }
        .encodesFormStyle()
        .frame(maxWidth: wide && !embedded ? 1000 : .infinity)
        .frame(maxWidth: .infinity)
        .accessibilityIdentifier(embedded ? "admin.jobs" : wide ? "frame.middle" : "encodes")
        .background(
            Color.clear.alert(s.cancelQuestion?.text ?? "", isPresented: Binding(
                get: { encodes.state.cancelQuestion != nil },
                set: { up in if !up && encodes.state.cancelQuestion != nil { encodes.run { $0.answerCancel(ok: false) } } }
            )) {
                Button(s.cancelQuestion?.okLabel ?? SAR.CANCEL_JOB_OK, role: .destructive) { encodes.run { $0.answerCancel(ok: true) } }
                    .accessibilityIdentifier("encodes.cancel.ok")
                Button(s.cancelQuestion?.cancelLabel ?? SAR.KEEP_IT, role: .cancel) { encodes.run { $0.answerCancel(ok: false) } }
                    .accessibilityIdentifier("encodes.cancel.keep")
            }
        )
        .onAppear {
            visible = true
            updatePolling()
        }
        .onDisappear {
            visible = false
            updatePolling()
        }
        .onChange(of: scenePhase) { _ in updatePolling() }
    }

    /// Polls while the screen shows and the app isn't in the background.
    private func updatePolling() {
        let want = visible && scenePhase != .background
        guard want != polling else { return }
        polling = want
        if want { encodes.vm.show() } else { encodes.vm.hide() }
    }
}

extension EncodesScreen where Header == EmptyView {
    init(frame: FrameModel, encodes: EncodesModel, wide: Bool) {
        self.init(frame: frame, encodes: encodes, wide: wide, header: { EmptyView() })
    }
}

private struct Heading: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.headline)
            .foregroundColor(.primary)
            .textCase(nil)
            .accessibilityAddTraits(.isHeader)
    }
}

/// One list's rows: loading, the empty text, the jobs and Load more.
private struct JobRowsView: View {
    let section: JobSection
    @ObservedObject var encodes: EncodesModel
    @ObservedObject var frame: FrameModel
    let wide: Bool

    var body: some View {
        let tag = "encodes." + section.state
        if !section.loaded {
            Text(FT.LOADING).foregroundColor(.secondary).accessibilityIdentifier(tag + ".loading")
        }
        if section.empty {
            Text(section.emptyText).foregroundColor(.secondary).accessibilityIdentifier(tag + ".empty")
        }
        ForEach(section.rows, id: \.id) { r in
            JobLine(row: r, encodes: encodes, frame: frame, wide: wide)
        }
        if section.hasMore {
            Button(JR.LOAD_MORE) { encodes.run { $0.loadMore(state: section.state) } }
                .disabled(section.loadingMore)
                .accessibilityIdentifier(tag + ".more")
        }
    }
}

/// A job: the item (a link to its page) with its artist, the job and preset, the state with the progress bar and the
/// item's error, the times, and Retry where the item offers it. Side by side when wide, stacked when narrow.
private struct JobLine: View {
    let row: JobRowView
    @ObservedObject var encodes: EncodesModel
    @ObservedObject var frame: FrameModel
    let wide: Bool

    private var tag: String { "encodes.job." + row.id }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if wide {
                HStack(alignment: .top, spacing: 16) {
                    VStack(alignment: .leading, spacing: 2) { item }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    VStack(alignment: .leading, spacing: 2) { job }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    VStack(alignment: .leading, spacing: 4) { stateCell }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    VStack(alignment: .leading, spacing: 2) { times }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    retry
                }
                log
            } else {
                VStack(alignment: .leading, spacing: 4) {
                    VStack(alignment: .leading, spacing: 2) { item }
                    job
                    stateCell
                    times
                    retry
                    log
                }
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(tag)
    }

    @ViewBuilder
    private var item: some View {
        Button {
            frame.viewModel.navigate(route: row.itemRoute)
        } label: {
            Text(row.title).fontWeight(.semibold).multilineTextAlignment(.leading)
        }
        .buttonStyle(.borderless)
        .accessibilityIdentifier(tag + ".item")
        if let artist = row.artist {
            Text(artist).font(.caption).foregroundColor(.secondary)
        }
    }

    @ViewBuilder
    private var job: some View {
        Text(row.kind).font(.callout).accessibilityIdentifier(tag + ".kind")
        if !row.tier.isEmpty {
            Text(row.tier).font(.caption).foregroundColor(.secondary)
        }
    }

    @ViewBuilder
    private var stateCell: some View {
        Text(row.state).font(.callout).accessibilityIdentifier(tag + ".state")
        if let p = row.progress {
            ProgressView(value: Double(p.floatValue))
                .accessibilityIdentifier(tag + ".progress")
        }
        if let error = row.error {
            Text(error).font(.caption).foregroundColor(.red).accessibilityIdentifier(tag + ".error")
        }
    }

    @ViewBuilder
    private var times: some View {
        ForEach(row.times, id: \.self) { line in
            Text(line).font(.caption).foregroundColor(.secondary)
        }
    }

    @ViewBuilder
    private var retry: some View {
        if row.canRetry || row.canCancel || row.hasLog {
            HStack(spacing: 12) {
                if row.canRetry {
                    Button(JR.RETRY) { encodes.run { $0.retry(jobId: row.id) } }
                        .buttonStyle(.borderless)
                        .disabled(row.retrying)
                        .accessibilityIdentifier(tag + ".retry")
                }
                if row.canCancel {
                    // Administration: a queued job (asked first).
                    Button(SAR.CANCEL_JOB, role: .destructive) { encodes.run { $0.askCancel(jobId: row.id) } }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier(tag + ".cancel")
                }
                if row.hasLog {
                    Button(row.log != nil ? SAR.HIDE_LOG : SAR.LOG) { encodes.run { $0.toggleLog(jobId: row.id) } }
                        .buttonStyle(.borderless)
                        .accessibilityIdentifier(tag + ".log")
                }
            }
        }
    }

    /// Administration: the job's log while it is open.
    @ViewBuilder
    private var log: some View {
        if let text = row.log {
            LogTextView(text: text, id: tag + ".logText")
        }
    }
}

/// A log in a monospaced box that scrolls sideways (Administration's job logs and the service's update log).
struct LogTextView: View {
    let text: String
    let id: String

    var body: some View {
        ScrollView(.horizontal) {
            Text(text)
                .font(.system(.caption, design: .monospaced))
                .textSelection(.enabled)
                .fixedSize(horizontal: true, vertical: false)
                .padding(8)
                .accessibilityIdentifier(id)
        }
        .background(RoundedRectangle(cornerRadius: 6).fill(Color.secondary.opacity(0.12)))
    }
}

extension View {
    @ViewBuilder
    fileprivate func encodesFormStyle() -> some View {
        #if os(macOS)
        formStyle(.grouped)
        #else
        self
        #endif
    }
}
