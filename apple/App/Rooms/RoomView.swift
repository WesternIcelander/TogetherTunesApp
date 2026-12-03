import Shared
import SwiftUI

// The room view (ui.md "Room view (desktop)"; the web's room view): the video area (the video, or a card like the
// stream's item card for audio items; the title line and vote to skip under it), the request parts (the owner's and
// moderators' quick output buttons, the Request Link box, the RTMP viewer URL), Now Playing / Requests / From
// Playlist, the people with Manage Room, and Earlier. Wide (iPad, Mac): one, two or three columns by the view's own
// width; on tall windows the video stays in place and the lists scroll beside or under it, on shorter ones the video
// is the first row of the main list and scrolls away with it. Narrow (iPhone, This Room): the video at the top and
// everything scrolling under it. What it shows is the shared `RoomViewModel`'s (`FrameState.roomView`) and
// `RoomPanel`'s; every action goes to them.

/// The room view's sizes (the web's gaps, its 16rem people column).
private let gap: CGFloat = 24
private let pad: CGFloat = 16
private let sideWidth: CGFloat = 256

/// The window's height (pt), for the room view's "video stays in place" rule; set by the wide frame.
private struct WindowHeightKey: EnvironmentKey {
    static let defaultValue: CGFloat = 0
}

extension EnvironmentValues {
    var windowHeight: CGFloat {
        get { self[WindowHeightKey.self] }
        set { self[WindowHeightKey.self] = newValue }
    }
}

extension FrameModel {
    /// Whether `route` is the room view of the room open here (shown once its state is there).
    func roomViewShown(_ route: Route) -> Bool {
        guard let room = route as? Route.Room else { return false }
        return state.panel != nil && state.roomView != nil && viewModel.isThisRoom(ref: room.ref)
    }
}

/// The room view in the wide layout's middle for the room open here (the right panel is hidden meanwhile; the
/// player's picture is here then).
struct RoomViewScreen: View {
    @ObservedObject var model: FrameModel
    let rv: RoomViewState
    let panel: PanelState
    @Environment(\.windowHeight) private var windowHeight

    var body: some View {
        GeometryReader { geo in
            let width = geo.size.width
            let columns = Int(RoomViewModelKt.roomViewColumns(viewWidth: Float(width)))
            // Without the window's height (not measured yet) the view's own stands in.
            let height = windowHeight > 0 ? windowHeight : geo.size.height
            let fixed = RoomViewModelKt.roomViewVideoFixed(windowHeight: Float(height))
            let maxVideo = CGFloat(RoomViewModelKt.roomViewVideoMaxHeight(windowHeight: Float(height), columns: Int32(columns)))
            VStack(alignment: .leading, spacing: 0) {
                RoomHeadView(model: model, rv: rv, panel: panel)
                    .padding(.horizontal, pad)
                    .padding(.vertical, 8)
                switch columns {
                case 3:
                    // The video | the request parts above the queue | the people and Earlier. The video's column
                    // never scrolls (it is no taller than 60 % of the window).
                    let avail = max(0, width - pad * 2 - gap * 2 - sideWidth)
                    HStack(alignment: .top, spacing: gap) {
                        VStack(spacing: 0) {
                            RoomStageView(model: model, rv: rv, panel: panel, maxHeight: maxVideo)
                            Spacer(minLength: 0)
                        }
                        .frame(width: avail * 2 / 3)
                        mainList(columns: 3, stageInList: false, maxVideo: maxVideo)
                            .frame(width: avail - avail * 2 / 3)
                        sideList.frame(width: sideWidth)
                    }
                    .padding(.horizontal, pad)
                case 2:
                    HStack(alignment: .top, spacing: gap) {
                        VStack(spacing: 0) {
                            if fixed { RoomStageView(model: model, rv: rv, panel: panel, maxHeight: maxVideo) }
                            mainList(columns: 2, stageInList: !fixed, maxVideo: maxVideo)
                        }
                        sideList.frame(width: sideWidth)
                    }
                    .padding(.horizontal, pad)
                default:
                    VStack(spacing: 0) {
                        if fixed { RoomStageView(model: model, rv: rv, panel: panel, maxHeight: maxVideo) }
                        mainList(columns: 1, stageInList: !fixed, maxVideo: maxVideo)
                    }
                    .padding(.horizontal, pad)
                }
            }
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("rv.columns.\(columns)" + (fixed ? ".fixed" : ""))
        }
    }

    /// The main list: the video (shorter windows), the request parts and the queue; in one column also the people
    /// and Earlier.
    private func mainList(columns: Int, stageInList: Bool, maxVideo: CGFloat) -> some View {
        List {
            if stageInList {
                RoomStageView(model: model, rv: rv, panel: panel, maxHeight: maxVideo)
                    .listRowInsets(EdgeInsets(top: 0, leading: 0, bottom: 0, trailing: 0))
                    .listRowSeparator(.hidden)
            }
            if columns == 1 {
                PanelRowsView(panel: panel, tab: .queue, model: model, header: false, nowButtons: false)
                RequestPartsRows(model: model, rv: rv)
                PanelRowsView(panel: panel, tab: .room, model: model, header: false)
                PanelRowsView(panel: panel, tab: .recents, model: model, header: false, recentsNow: false)
            } else {
                RequestPartsRows(model: model, rv: rv)
                PanelRowsView(panel: panel, tab: .queue, model: model, header: false, nowButtons: false)
            }
        }
        .listStyle(.plain)
        .accessibilityIdentifier("rv.scroll")
    }

    /// The people (Manage Room, the presence line) and Earlier.
    private var sideList: some View {
        List {
            PanelRowsView(panel: panel, tab: .room, model: model, header: false)
            PanelRowsView(panel: panel, tab: .recents, model: model, header: false, recentsNow: false)
        }
        .listStyle(.plain)
        .accessibilityIdentifier("rv.side")
    }
}

/// The room view's head: the room's name (on the Mac; iOS shows it in the navigation bar) with Leave, the status, the
/// read-only notice and the error line.
struct RoomHeadView: View {
    @ObservedObject var model: FrameModel
    let rv: RoomViewState
    let panel: PanelState

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                #if os(macOS)
                Text(rv.title)
                    .font(.largeTitle.weight(.bold))
                    .lineLimit(1)
                    .accessibilityIdentifier("middle.title")
                #endif
                Spacer(minLength: 8)
                if panel.canLeave {
                    Button(FT.LEAVE) { model.viewModel.leave() }
                        .accessibilityIdentifier("rv.leave")
                }
            }
            if let status = panel.status {
                Text(status).font(.caption).foregroundColor(.secondary).accessibilityIdentifier("rv.status")
            }
            if let r = panel.readOnly {
                Text(r).font(.caption).foregroundColor(.red).accessibilityIdentifier("rv.readOnly")
            }
            if let e = model.state.error {
                Text(e).font(.caption).foregroundColor(.red).accessibilityIdentifier("rv.error")
            }
        }
    }
}

/// **Move player here** over the card (ui.md "One window with sound per person"; the web's `.listen-overlay`): the
/// area dimmed with the button in the middle; a tap anywhere on it takes the sound for this window. `id` is the
/// button's accessibility identifier.
struct MovePlayerOverlay: View {
    let label: String
    let id: String
    let action: () -> Void

    var body: some View {
        ZStack {
            Color.black.opacity(0.55)
                .contentShape(Rectangle())
                .onTapGesture(perform: action)
                .accessibilityHidden(true)
            Button(action: action) {
                Text(label).font(.headline).padding(.horizontal, 8).padding(.vertical, 2)
            }
            .buttonStyle(.borderedProminent)
            #if os(iOS)
            .buttonBorderShape(.capsule) // macOS 14+ only; the Mac keeps its own button shape
            #endif
            .controlSize(.large)
            .accessibilityIdentifier(id)
        }
    }
}

/// The video area: the video (16:9, no taller than `maxHeight`), or the card (cover, title, artist) where no video
/// shows; under it the title line (only with a video; a link to the item) and vote to skip / Next episode.
struct RoomStageView: View {
    @ObservedObject var model: FrameModel
    let rv: RoomViewState
    let panel: PanelState
    let maxHeight: CGFloat

    var body: some View {
        let stage = rv.stage
        VStack(alignment: .leading, spacing: 8) {
            ZStack {
                Rectangle().fill(stage.video ? Color.black : Color.secondary.opacity(0.12))
                if stage.video {
                    PlayerVideoView(players: model.players)
                        .accessibilityLabel(FT.VIDEO)
                        .accessibilityIdentifier("rv.video")
                } else {
                    GeometryReader { g in card(stage, height: g.size.height) }
                    if stage.moveHere {
                        MovePlayerOverlay(label: stage.moveHereLabel, id: "rv.moveHere") { model.viewModel.moveSoundHere() }
                    }
                }
            }
            .aspectRatio(16 / 9, contentMode: .fit)
            .clipShape(RoundedRectangle(cornerRadius: 8))
            // No taller than `maxHeight`: no wider than its 16:9 width; centred in the column.
            .frame(maxWidth: max(maxHeight, 1) * 16 / 9)
            .frame(maxWidth: .infinity)
            if let t = stage.titleLine {
                VStack(alignment: .leading, spacing: 1) {
                    Button { model.viewModel.navigate(route: Route.Item(id: t.itemId)) } label: {
                        Text(t.title).font(.headline).foregroundColor(.primary).lineLimit(1)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("rv.titleLine")
                    if !t.artist.isEmpty {
                        Text(t.artist).font(.subheadline).foregroundColor(.secondary).lineLimit(1)
                    }
                }
            }
            NowButtonsView(panel: panel, model: model)
        }
        .padding(.bottom, 8)
    }

    /// The card, like the stream's item card.
    private func card(_ stage: RoomStage, height: CGFloat) -> some View {
        VStack(spacing: 6) {
            CoverView(url: stage.cardCoverUrl, size: max(24, min(height * 0.55, 280)), headers: model.imageHeaders, kind: stage.cardCoverKind)
            Text(stage.cardTitle)
                .font(.headline)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .accessibilityIdentifier("rv.card.title")
            if !stage.cardArtist.isEmpty {
                Text(stage.cardArtist)
                    .font(.subheadline)
                    .foregroundColor(.secondary)
                    .lineLimit(1)
                    .accessibilityIdentifier("rv.card.artist")
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("rv.card")
    }
}

/// The request parts as list sections: the quick output buttons with their status line, the Request Link box and the
/// RTMP viewer URL with Copy.
struct RequestPartsRows: View {
    @ObservedObject var model: FrameModel
    let rv: RoomViewState

    var body: some View {
        if !rv.quickOutputs.isEmpty || rv.outputsStatus != nil {
            Section {
                if !rv.quickOutputs.isEmpty {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 140), spacing: 8, alignment: .leading)], alignment: .leading, spacing: 6) {
                        ForEach(rv.quickOutputs, id: \.kind) { q in
                            Button(q.label) { quickOutput(q) }
                                .buttonStyle(.bordered)
                                .accessibilityIdentifier("rv.output." + q.kind)
                            // The app's addition: Share beside Copy link.
                            if q.action != .turnOn, let label = q.shareLabel {
                                Button(label) { shareText(q.url ?? "") }
                                    .buttonStyle(.bordered)
                                    .accessibilityIdentifier("rv.output." + q.kind + ".share")
                            }
                        }
                    }
                    .padding(.vertical, 4)
                }
                if let s = rv.outputsStatus {
                    Text(s).font(.caption).foregroundColor(rv.outputsError ? .red : .secondary)
                        .accessibilityIdentifier("rv.outputs.status")
                }
            }
        }
        #if !APP_STORE
        // A store build has no Request Link (PLAN.md A12).
        if let link = rv.requestLink {
            Section(link.heading) {
                RequestLinkBox(model: model, link: link)
            }
        }
        #endif
        if rv.uploadRequests {
            Section {
                Button(rv.uploadLabel) { [model] in model.pickFiles { files in model.run { $0.roomView.uploadFiles(files: files) } } }
                    .accessibilityIdentifier("rv.upload")
            }
        }
        if let url = rv.viewerUrl {
            Section(rv.viewerHeading) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(rv.viewerHint).font(.caption).foregroundColor(.secondary)
                    HStack {
                        Text(url)
                            .font(.caption)
                            .lineLimit(2)
                            .textSelection(.enabled)
                            .accessibilityLabel(RoomViewModel.companion.STREAM_URL)
                        Spacer(minLength: 8)
                        Button(RoomViewModel.companion.COPY) { copy(url) }
                            .buttonStyle(.borderless)
                            .accessibilityIdentifier("rv.viewer.copy")
                    }
                }
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("rv.viewer")
            }
        }
    }

    private func quickOutput(_ q: QuickOutput) {
        if q.action != .turnOn {
            copy(q.url ?? "")
        } else {
            model.run { $0.roomView.quickOutput(q: q) }
        }
    }

    private func copy(_ text: String) {
        if copyToClipboard(text) { model.run { $0.roomView.copied() } }
    }
}

#if !APP_STORE
/// The Request Link box: the field (Return sends), Request (or Suggest) with the hint, and what happened. A link
/// taken empties the field; a refused one stays for another try.
private struct RequestLinkBox: View {
    @ObservedObject var model: FrameModel
    let link: RequestLinkState
    @State private var text = ""

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            TextField(link.placeholder, text: $text)
                .textFieldStyle(.roundedBorder)
                .disableAutocorrection(true)
                #if os(iOS)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                #endif
                .submitLabel(.send)
                .onSubmit(send)
                .accessibilityLabel(link.fieldLabel)
                .accessibilityIdentifier("rv.requestLink.field")
            HStack(alignment: .firstTextBaseline) {
                Text(link.hint).font(.caption).foregroundColor(.secondary)
                    .accessibilityIdentifier("rv.requestLink.hint")
                Spacer(minLength: 8)
                Button(link.buttonLabel, action: send)
                    .buttonStyle(.borderedProminent)
                    .disabled(link.busy || text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("rv.requestLink.send")
            }
            if let s = link.status {
                Text(s).font(.caption).foregroundColor(link.error ? .red : .secondary)
                    .accessibilityIdentifier("rv.requestLink.status")
            }
        }
        .padding(.vertical, 4)
        .onChange(of: link.sent) { _ in text = "" }
        .onChange(of: text) { t in
            if t.count > 2048 { text = String(t.prefix(2048)) }
        }
    }

    private func send() {
        guard !link.busy else { return }
        let t = text
        model.run { $0.roomView.requestLink(link: t) }
    }
}
#endif
