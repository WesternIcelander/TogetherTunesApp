import Shared
import SwiftUI

// Search online's results on the search screen (`LibraryListViewModel.extras.online`), full builds only (PLAN.md A12):
// the AppStore configuration leaves this file out (project.yml).

/// The search screen's online results (`LibraryListViewModel.extras.online`) for SwiftUI.
@MainActor
final class OnlineResultsModel: ObservableObject {
    let vm: OnlineResults
    @Published private(set) var state: OnlineResultsState
    private var task: Task<Void, Never>?

    init(vm: OnlineResults) {
        self.vm = vm
        state = vm.state.value
        task = Task { [weak self, vm] in
            for await _ in vm.state { self?.state = vm.state.value }
        }
    }

    func act(_ row: OnlineRow, _ action: OnlineAction) {
        vm.act(row: row, action: action)
        state = vm.state.value
    }

    deinit { task?.cancel() }
}

/// An online result on the search screen: its still (from another host, loaded without the account's headers),
/// title, "uploader · length", **Open in browser** and the actions. A double tap on the row adds it where Add to
/// Queue shows.
struct OnlineResultRow: View {
    let row: OnlineRow
    let state: OnlineResultsState
    let id: String
    let act: (OnlineAction) -> Void
    let click: () -> Void
    @Environment(\.openURL) private var openURL

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            AsyncImage(url: URL(string: row.thumbnail)) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                Color.secondary.opacity(0.18)
            }
            .frame(width: 112, height: 63)
            .clipShape(RoundedRectangle(cornerRadius: 4))
            .accessibilityHidden(true)
            .onTapGesture { click() }
            VStack(alignment: .leading, spacing: 4) {
                Text(row.title)
                    .fontWeight(.semibold)
                    .lineLimit(2)
                    .onTapGesture { click() }
                    .accessibilityIdentifier(id + ".title")
                if !row.detail.isEmpty {
                    Text(row.detail).font(.callout).foregroundColor(.secondary)
                        .accessibilityIdentifier(id + ".detail")
                }
                HStack(spacing: 8) {
                    Button(row.preview) { if let url = URL(string: row.url) { openURL(url) } }
                        .accessibilityIdentifier(id + ".open")
                    ForEach(state.actions, id: \.self) { a in
                        Button(a.label) { act(a) }
                            .disabled(a == .addToQueue && state.busy.contains(row.videoId))
                            .accessibilityIdentifier(id + "." + a.name.lowercased())
                    }
                }
                .buttonStyle(.bordered)
                .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(id)
    }
}

/// The section's heading and lines: "Searching online…" / "Nothing found online.", the error (the server's, e.g.
/// the hourly limit) and what the last action did.
private struct OnlineResultsLines: View {
    let state: OnlineResultsState

    var body: some View {
        if !state.status.isEmpty {
            Text(state.status).foregroundColor(.secondary).accessibilityIdentifier("online.status")
        }
        if let error = state.error {
            Text(error).foregroundColor(.red).accessibilityIdentifier("online.error")
        }
        if let notice = state.notice {
            Text(notice)
                .foregroundColor(state.noticeError ? .red : .secondary)
                .accessibilityIdentifier("online.notice")
        }
    }
}

/// The search screen's **Online results** as a `List` section (the narrow list).
struct OnlineResultsSection: View {
    @ObservedObject var online: OnlineResultsModel

    var body: some View {
        let s = online.state
        Section {
            OnlineResultsLines(state: s)
            ForEach(Array(s.rows.enumerated()), id: \.element.videoId) { i, row in
                OnlineResultRow(row: row, state: s, id: "online.row.\(i)",
                                act: { online.act(row, $0) }, click: { _ = online.vm.click(row: row) })
            }
        } header: {
            Text(OnlineSearchTexts.shared.ONLINE_RESULTS)
                .font(.title2.weight(.semibold))
                .foregroundColor(.primary)
                .textCase(nil)
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("online.title")
        }
    }
}

/// The search screen's **Online results** under the wide table: the heading over its own scroll.
struct OnlineResultsPane: View {
    @ObservedObject var online: OnlineResultsModel

    var body: some View {
        let s = online.state
        VStack(alignment: .leading, spacing: 8) {
            Text(OnlineSearchTexts.shared.ONLINE_RESULTS)
                .font(.title2.weight(.semibold))
                .accessibilityAddTraits(.isHeader)
                .accessibilityIdentifier("online.title")
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    OnlineResultsLines(state: s)
                    ForEach(Array(s.rows.enumerated()), id: \.element.videoId) { i, row in
                        OnlineResultRow(row: row, state: s, id: "online.row.\(i)",
                                        act: { online.act(row, $0) }, click: { _ = online.vm.click(row: row) })
                        Divider()
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, 12)
    }
}
