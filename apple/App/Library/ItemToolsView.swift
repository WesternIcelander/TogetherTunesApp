import AVFoundation
import Shared
import SwiftUI
import UniformTypeIdentifiers
#if os(iOS)
import PhotosUI
import UIKit
#endif

// The item tools on the item page (the web's `item.ts` Trim section, Linked media, Look up details, Replace artwork
// and Find a music video; ui.md "Item page"), drawn from the shared `ItemTools` state (`ItemPageModel.tools`):
// the page's own player (`AVPreviewPlayer`, an `AVPlayer` apart from the room's; its picture through an
// `AVPlayerLayer`), the Trim section with its timelines, typed times and previews, the Linked media section and its
// editor in Edit details, Look up details (the album picker and the review in a sheet), Replace artwork (iOS: the
// photo picker, `PhotosPicker` from iOS 16 and `UIImagePickerController` on iOS 15, or Files; the Mac: a file
// dialog) and Find a music video's sheet. The server enforces every rule; its errors show as they come.

/// The item tools' texts (shared).
let TT = ItemTools.companion

// ---- The player ----

/// The page's player: the picture (videos), Play / Pause, the seek bar and the times.
struct ItemPlayerView: View {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel
    let player: ItemPlayerState
    @State private var dragging: Double?

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if player.video {
                PreviewVideoView(players: frame.previews)
                    .aspectRatio(16.0 / 9.0, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 4))
                    .accessibilityIdentifier("item.player.video")
            }
            HStack(spacing: 10) {
                Button { page.tool { $0.playPause() } } label: {
                    TTIcon(TTIcon.play(player.playing), size: 32)
                        .frame(minWidth: 32, minHeight: 32)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(player.playing ? TT.PAUSE : TT.PLAY)
                .accessibilityIdentifier("item.player.play")
                Slider(
                    value: Binding(get: { dragging ?? player.fraction }, set: { dragging = $0 }),
                    in: 0...1,
                    onEditingChanged: { editing in
                        if !editing, let d = dragging {
                            page.tool { $0.seekTo(fraction: d) }
                            dragging = nil
                        }
                    }
                )
                .accessibilityIdentifier("item.player.seek")
                Text(player.positionText + (player.durationText.isEmpty ? "" : " / " + player.durationText))
                    .font(.caption.monospacedDigit())
                    .foregroundColor(.secondary)
                    .accessibilityIdentifier("item.player.time")
            }
            .buttonStyle(.borderless)
            if let error = player.error {
                Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.player.error")
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("item.player")
    }
}

// ---- Trim ----

/// The Trim section: the player (a video's on the left half when wide) and the trim parts.
struct TrimSection: View {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel
    let wide: Bool

    var body: some View {
        let t = page.tools
        Section {
            if let p = t.player, p.video, wide {
                HStack(alignment: .top, spacing: 20) {
                    ItemPlayerView(page: page, frame: frame, player: p).frame(maxWidth: .infinity)
                    VStack(alignment: .leading, spacing: 20) {
                        ForEach(t.trim, id: \.part) { part in TrimPartView(page: page, part: part) }
                    }
                    .frame(maxWidth: .infinity)
                }
            } else {
                if let p = t.player { ItemPlayerView(page: page, frame: frame, player: p) }
                ForEach(t.trim, id: \.part) { part in TrimPartView(page: page, part: part) }
            }
        } header: {
            Text(TT.TRIM).accessibilityIdentifier("item.trim")
        }
    }
}

/// One trim part: its title and note, the timeline, Start / End with Set start / Set end, what Save does, Preview /
/// Preview end (Stop while playing), Save, Remove the trim / Follow the video trim, and its error.
private struct TrimPartView: View {
    @ObservedObject var page: ItemPageModel
    let part: TrimPartState
    @FocusState private var focused: Bool?
    /// What each field (start: true) held after its last commit: leaving a field commits only a change, so leaving
    /// it after Return doesn't apply its (reformatted) text again and clear a typo's problem.
    @State private var committed: [Bool: String] = [:]

    private var tag: String { "item.trim." + part.part.name.lowercased() }

    var body: some View {
        let p = part.part
        VStack(alignment: .leading, spacing: 8) {
            Text(part.title).font(.headline).accessibilityAddTraits(.isHeader)
            Text(part.note).font(.callout).foregroundColor(.secondary).accessibilityIdentifier(tag + ".note")
            TrimTimeline(page: page, part: part, tag: tag)
            ControlRows {
                timeField(TT.START, start: true)
                Button(TT.SET_START) { page.tool { $0.setAtPlayhead(p: p, start: true) } }
                    .accessibilityIdentifier(tag + ".setStart")
            } second: {
                timeField(TT.END, start: false)
                Button(TT.SET_END) { page.tool { $0.setAtPlayhead(p: p, start: false) } }
                    .accessibilityIdentifier(tag + ".setEnd")
            }
            Text(part.hint).font(.callout).foregroundColor(.secondary).accessibilityIdentifier(tag + ".hint")
            ControlRows {
                Button(part.previewing == .whole ? TT.STOP : TT.PREVIEW) { page.tool { $0.preview(p: p, which: .whole) } }
                    .accessibilityIdentifier(tag + ".preview")
                Button(part.previewing == .end ? TT.STOP : TT.PREVIEW_END) { page.tool { $0.preview(p: p, which: .end) } }
                    .accessibilityIdentifier(tag + ".previewEnd")
            } second: {
                Button(TT.SAVE) { page.tool { $0.saveTrim(p: p) } }
                    .disabled(!part.canSave)
                    .accessibilityIdentifier(tag + ".save")
                if let extra = part.extraLabel {
                    Button(extra) { page.tool { $0.removeAudioTrim() } }
                        .disabled(part.saving)
                        .accessibilityIdentifier(tag + ".extra")
                }
            }
            if let error = part.error {
                Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier(tag + ".error")
            }
        }
        .buttonStyle(.bordered)
        .padding(.vertical, 4)
        .onChange(of: focused) { [focused] now in
            // The field left (`focused` is the one before): its time is applied, if it changed since it was
            // focused or last applied.
            if let old = focused, text(old) != committed[old] { commit(old) }
            if let now { committed[now] = text(now) }
        }
    }

    private func text(_ start: Bool) -> String {
        guard let s = page.tools.trim.first(where: { $0.part == part.part }) else { return "" }
        return start ? s.startText : s.endText
    }

    /// Applies the typed time of the field (start: true).
    private func commit(_ start: Bool) {
        let p = part.part
        page.tool { t in
            if start { t.commitStart(p: p) } else { t.commitEnd(p: p) }
        }
        committed[start] = text(start)
    }

    /// Start (`start`) or End: the typed time, applied on Return and when the field is left.
    private func timeField(_ label: String, start: Bool) -> some View {
        let p = part.part
        return HStack(spacing: 6) {
            Text(label).foregroundColor(.secondary)
            TextField(label, text: page.toolBinding(
                { s in s.trim.first(where: { $0.part == p }).map { start ? $0.startText : $0.endText } ?? "" },
                { tools, v in
                    if start { tools.setStartText(p: p, text: v) } else { tools.setEndText(p: p, text: v) }
                }
            ))
            .textFieldStyle(.roundedBorder)
            .frame(width: 110)
            .disableAutocorrection(true)
            #if os(iOS)
            .keyboardType(.numbersAndPunctuation)
            .textInputAutocapitalization(.never)
            #endif
            .focused($focused, equals: start)
            .onSubmit { commit(start) }
            .accessibilityIdentifier(tag + (start ? ".start" : ".end"))
        }
    }
}

/// Two rows of controls, one under the other.
private struct ControlRows<A: View, B: View>: View {
    @ViewBuilder let first: () -> A
    @ViewBuilder let second: () -> B

    init(@ViewBuilder _ first: @escaping () -> A, @ViewBuilder second: @escaping () -> B) {
        self.first = first
        self.second = second
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) { first() }
            HStack(spacing: 8) { second() }
        }
    }
}

/// The timeline: the selection between the start and end handles, and the playhead (red). The handles drag, and are
/// adjustable (one frame per step) for VoiceOver.
private struct TrimTimeline: View {
    @ObservedObject var page: ItemPageModel
    let part: TrimPartState
    let tag: String

    private let handle: CGFloat = 14

    var body: some View {
        GeometryReader { g in
            let width = max(1, g.size.width - handle)
            let x = { (f: Double) in handle / 2 + width * CGFloat(min(max(f, 0), 1)) }
            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: 5)
                    .fill(Color.secondary.opacity(0.25))
                    .frame(width: width, height: 10)
                    .offset(x: handle / 2)
                Rectangle()
                    .fill(Color.accentColor.opacity(0.45))
                    .frame(width: max(0, x(part.endFraction) - x(part.startFraction)), height: 10)
                    .offset(x: x(part.startFraction))
                Rectangle()
                    .fill(Color.red)
                    .frame(width: 2, height: 36)
                    .offset(x: x(part.playheadFraction) - 1)
                    .accessibilityHidden(true)
                handleView(start: true, width: width, at: x(part.startFraction))
                handleView(start: false, width: width, at: x(part.endFraction))
            }
            .frame(height: 36)
            .coordinateSpace(name: tag)
        }
        .frame(height: 36)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(tag + ".timeline")
    }

    private func handleView(start: Bool, width: CGFloat, at: CGFloat) -> some View {
        let p = part.part
        return RoundedRectangle(cornerRadius: 3)
            .fill(Color.accentColor)
            .frame(width: handle, height: 32)
            .contentShape(Rectangle().inset(by: -8))
            .offset(x: at - handle / 2)
            .gesture(
                DragGesture(minimumDistance: 0, coordinateSpace: .named(tag))
                    .onChanged { v in
                        let f = Double((v.location.x - handle / 2) / width)
                        page.tool { t in
                            if start { t.dragStart(p: p, fraction: f) } else { t.dragEnd(p: p, fraction: f) }
                        }
                    }
            )
            .accessibilityElement()
            .accessibilityLabel(start ? TT.START : TT.END)
            .accessibilityValue(start ? part.startText : part.endText)
            .accessibilityAdjustableAction { dir in
                let d: Int32 = dir == .increment ? 1 : -1
                page.tool { $0.step(p: p, start: start, dir: d) }
            }
            .accessibilityIdentifier(tag + (start ? ".startHandle" : ".endHandle"))
    }
}

// ---- Linked media ----

/// The Linked media section: one row per link (a video opens its item page, an external link the browser).
struct LinkedMediaSection: View {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel

    var body: some View {
        let rows = page.tools.links
        if !rows.isEmpty {
            Section {
                ForEach(Array(rows.enumerated()), id: \.offset) { i, r in
                    LinkLine(row: r, id: "item.links.\(i)", frame: frame)
                }
            } header: {
                Text(TT.LINKED_MEDIA).accessibilityIdentifier("item.links")
            }
        }
    }
}

/// A link: its name, then the title (a button) with the artist and "(media expired)".
private struct LinkLine: View {
    let row: LinkRow
    let id: String
    @ObservedObject var frame: FrameModel
    @Environment(\.openURL) private var openURL

    var body: some View {
        Button {
            if let route = row.route {
                frame.viewModel.navigate(route: route)
            } else if let u = row.url, let url = URL(string: u) {
                openURL(url)
            }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(row.name).font(.caption).foregroundColor(.secondary)
                Text(row.text).foregroundColor(.accentColor)
                let extra = [row.artist, row.expired ? TT.MEDIA_EXPIRED : nil].compactMap { $0 }
                if !extra.isEmpty {
                    Text(extra.joined(separator: " · ")).font(.callout).foregroundColor(.secondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(id)
    }
}

/// Edit details → Linked media: the list (↑ / ↓ / ✕), then Add: a library search or an external link.
struct LinkEditorRows: View {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel
    let editor: LinkEditorState

    var body: some View {
        let e = editor
        Text(TT.LINKED_MEDIA).font(.headline).accessibilityIdentifier("item.edit.links")
        if e.links.isEmpty {
            Text(TT.NONE_YET).foregroundColor(.secondary).accessibilityIdentifier("item.edit.links.none")
        }
        ForEach(Array(e.links.enumerated()), id: \.offset) { i, r in
            HStack(spacing: 8) {
                LinkLine(row: r, id: "item.edit.link.\(i)", frame: frame)
                Button { page.tool { $0.moveLinkAt(i: Int32(i), delta: -1) } } label: { Image(systemName: "arrow.up") }
                    .disabled(i == 0)
                    .accessibilityLabel(TT.MOVE_UP)
                    .accessibilityIdentifier("item.edit.link.\(i).up")
                Button { page.tool { $0.moveLinkAt(i: Int32(i), delta: 1) } } label: { Image(systemName: "arrow.down") }
                    .disabled(i >= e.links.count - 1)
                    .accessibilityLabel(TT.MOVE_DOWN)
                    .accessibilityIdentifier("item.edit.link.\(i).down")
                Button { page.tool { $0.removeLinkAt(i: Int32(i)) } } label: { Image(systemName: "xmark") }
                    .accessibilityLabel(TT.REMOVE)
                    .accessibilityIdentifier("item.edit.link.\(i).remove")
            }
            .buttonStyle(.borderless)
        }
        Picker(TT.ADD, selection: Binding(get: { page.tools.linkEditor?.type ?? LinkType.shared.MUSIC_VIDEO }, set: { v in page.tool { $0.setLinkType(type: v) } })) {
            ForEach(LinkRulesKt.LINK_TYPES, id: \.self) { t in
                Text(linkTypeLabel(type: t)).tag(t)
            }
        }
        .accessibilityIdentifier("item.edit.links.type")
        if e.external {
            TextField(TT.LINK, text: page.toolBinding({ $0.linkEditor?.url ?? "" }, { $0.setLinkUrl(v: $1) }), prompt: Text(TT.LINK_HINT))
                .disableAutocorrection(true)
                #if os(iOS)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                #endif
                .onSubmit { page.tool { $0.addExternalLink() } }
                .accessibilityIdentifier("item.edit.links.url")
            TextField(TT.LABEL_OPTIONAL, text: page.toolBinding({ $0.linkEditor?.label ?? "" }, { $0.setLinkLabel(v: String($1.prefix(200))) }), prompt: Text(TT.LABEL_OPTIONAL))
                .onSubmit { page.tool { $0.addExternalLink() } }
                .accessibilityIdentifier("item.edit.links.label")
            Button(TT.ADD) { page.tool { $0.addExternalLink() } }
                .accessibilityIdentifier("item.edit.links.add")
        } else {
            TextField(TT.SEARCH_LIBRARY, text: page.toolBinding({ $0.linkEditor?.query ?? "" }, { $0.setLinkQuery(q: $1) }), prompt: Text(TT.SEARCH_LIBRARY))
                .disableAutocorrection(true)
                #if os(iOS)
                .textInputAutocapitalization(.never)
                .submitLabel(.search)
                #endif
                .onSubmit { page.tool { $0.searchLinksNow() } }
                .accessibilityIdentifier("item.edit.links.search")
            if let results = e.results {
                if results.isEmpty {
                    Text(TT.NOTHING_FOUND_LIBRARY).foregroundColor(.secondary).accessibilityIdentifier("item.edit.links.nothing")
                }
                ForEach(results, id: \.id) { r in
                    Button { page.tool { $0.addLinkItem(target: r) } } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "plus.circle")
                            Text(r.title).fontWeight(.semibold)
                            if let a = r.artist, !a.isEmpty { Text("· " + a).foregroundColor(.secondary) }
                        }
                    }
                    .accessibilityIdentifier("item.edit.links.result." + r.id)
                }
            }
        }
        if let error = e.error {
            Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.edit.links.error")
        }
    }
}

// ---- Look up details ----

/// Edit details → Look up details: the button, and on the page what the sheet doesn't show (looking up, nothing
/// found, the server's errors). The album picker and the review are in the sheet (`LookupSheet`).
struct LookupRows: View {
    @ObservedObject var page: ItemPageModel
    let lookup: LookupState

    var body: some View {
        let l = lookup
        Button(TT.LOOK_UP) { page.tool { $0.lookUp() } }
            .disabled(l.running || l.applying)
            .accessibilityIdentifier("item.lookup.run")
        if !page.lookupSheet {
            if l.running {
                HStack(spacing: 8) {
                    ProgressView()
                    Text(l.status ?? TT.LOOKING_UP)
                }
                .accessibilityIdentifier("item.lookup.status")
            } else if let status = l.status {
                Text(status).accessibilityIdentifier("item.lookup.status")
            }
            if let notice = l.notice {
                Text(notice).font(.callout).foregroundColor(.secondary).accessibilityIdentifier("item.lookup.notice")
            }
            if let error = l.error {
                Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.lookup.error")
            }
        }
    }
}

/// Look up details' sheet: "Which album is it on?" with the albums, or the review (a toggle per found field, "same"
/// where the item has it already), the found cover beside the current one, Apply / Cancel.
private struct LookupSheet: View {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel

    var body: some View {
        // Cancel and Apply leave an empty state, shown while the sheet slides away.
        if let l = page.tools.lookup {
            DialogContainer(
                title: TT.LOOK_UP,
                okLabel: l.review != nil ? TT.APPLY : nil,
                okEnabled: !l.applying && !l.running,
                okId: "item.lookup.apply",
                cancelId: "item.lookup.cancel",
                onOK: { page.tool { $0.applyLookup() } },
                onCancel: { page.tool { $0.cancelLookup() } }
            ) {
                Form {
                    if l.running || l.applying || l.status != nil || l.notice != nil || l.namesOnly {
                        Section {
                            if l.running || l.applying {
                                HStack(spacing: 8) {
                                    ProgressView()
                                    if let status = l.status { Text(status) }
                                }
                            } else if let status = l.status {
                                Text(status).accessibilityIdentifier("item.lookup.status")
                            }
                            if l.namesOnly {
                                Text(TT.NAMES_ONLY).foregroundColor(.secondary).accessibilityIdentifier("item.lookup.namesOnly")
                            }
                            if let notice = l.notice {
                                Text(notice).font(.callout).foregroundColor(.secondary).accessibilityIdentifier("item.lookup.notice")
                            }
                        }
                    }
                    if let albums = l.albums, !l.running {
                        Section {
                            ForEach(Array(albums.enumerated()), id: \.offset) { i, a in
                                Button { page.tool { $0.pickAlbum(index: Int32(i)) } } label: {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(a.name).fontWeight(.semibold)
                                        if !a.detail.isEmpty { Text(a.detail).font(.callout).foregroundColor(.secondary) }
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityIdentifier("item.lookup.album.\(i)")
                            }
                        }
                    }
                    if let review = l.review, !review.isEmpty {
                        Section {
                            ForEach(review, id: \.field) { r in reviewRow(r, l) }
                        }
                    }
                    if let c = l.cover {
                        Section {
                            HStack(alignment: .top, spacing: 20) {
                                VStack(spacing: 4) {
                                    if let current = c.currentUrl {
                                        CoverView(url: current, size: 120, headers: frame.imageHeaders)
                                    } else {
                                        ZStack {
                                            RoundedRectangle(cornerRadius: 4).fill(Color.secondary.opacity(0.12))
                                            Text(TT.NO_COVER_NOW).font(.callout).foregroundColor(.secondary).multilineTextAlignment(.center)
                                        }
                                        .frame(width: 120, height: 120)
                                        .accessibilityIdentifier("item.lookup.noCover")
                                    }
                                    Text(TT.NOW).font(.caption)
                                }
                                VStack(spacing: 4) {
                                    CoverView(url: c.foundUrl, size: 120, headers: frame.imageHeaders)
                                    Text(c.caption).font(.caption).accessibilityIdentifier("item.lookup.cover.caption")
                                }
                            }
                            .accessibilityElement(children: .contain)
                            .accessibilityIdentifier("item.lookup.cover")
                            Toggle(TT.USE_FOUND_COVER, isOn: Binding(get: { page.tools.lookup?.cover?.checked ?? false }, set: { v in page.tool { $0.setCoverChecked(checked: v) } }))
                                .disabled(l.applying)
                                .accessibilityIdentifier("item.lookup.cover.use")
                        }
                    }
                    if let error = l.error {
                        Section {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("item.lookup.error")
                        }
                    }
                }
            }
        }
    }

    /// A review row: the field, what the item has now and what was found, with its toggle (or "same").
    @ViewBuilder
    private func reviewRow(_ r: ReviewRow, _ l: LookupState) -> some View {
        let text = VStack(alignment: .leading, spacing: 2) {
            Text(r.label).fontWeight(.semibold)
            Text(TT.NOW + ": " + (r.current.isEmpty ? "—" : r.current)).font(.callout).foregroundColor(.secondary)
            Text(TT.FOUND + ": " + r.found).font(.callout)
        }
        if r.same {
            HStack {
                text
                Spacer(minLength: 8)
                Text(TT.SAME).font(.callout).foregroundColor(.secondary)
            }
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("item.lookup.row." + r.field.key)
        } else {
            Toggle(isOn: Binding(
                get: { page.tools.lookup?.checked.contains(r.field) ?? false },
                set: { v in page.tool { $0.setReviewChecked(field: r.field, checked: v) } }
            )) { text }
                .disabled(l.applying)
                .accessibilityLabel(TT.useFound(label: r.label))
                .accessibilityIdentifier("item.lookup.check." + r.field.key)
        }
    }
}

// ---- Replace artwork ----

/// Edit details → Replace artwork: iOS asks where from (the photo library or Files); the Mac opens the file dialog.
struct ArtworkRows: View {
    @ObservedObject var page: ItemPageModel
    let artwork: ArtworkState

    var body: some View {
        Group {
            #if os(iOS)
            Menu {
                Button { showPhotos() } label: { Label(TT.PHOTO_LIBRARY, systemImage: "photo.on.rectangle") }
                    .accessibilityIdentifier("item.artwork.photos")
                Button { page.fileImporter = true } label: { Label(TT.CHOOSE_FILE, systemImage: "folder") }
                    .accessibilityIdentifier("item.artwork.files")
            } label: {
                Text(TT.REPLACE_ARTWORK)
            }
            #else
            Button(TT.REPLACE_ARTWORK) { page.fileImporter = true }
            #endif
        }
        .disabled(artwork.busy)
        .accessibilityIdentifier("item.artwork.pick")
        if artwork.busy {
            ProgressView().accessibilityIdentifier("item.artwork.busy")
        }
        if let error = artwork.error {
            Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.artwork.error")
        }
    }

    #if os(iOS)
    private func showPhotos() {
        if #available(iOS 16, *) {
            page.photoPicker = true
        } else {
            page.legacyPhotoPicker = true
        }
    }
    #endif
}

extension ItemPageModel {
    /// A picked image's bytes: its type from the bytes (a photo's declared type may be one the picker converted
    /// from), else `declared`; the shared checks, then the upload.
    func sendArtwork(_ data: Data, declared: String) {
        let type = imageTypeOf(data) ?? declared
        tool { tools in
            guard tools.checkArtwork(type: type, size: Int64(data.count)) else { return }
            tools.replaceArtwork(bytes: bytesOfData(data: data), type: type)
        }
    }

    /// A file picked with the file importer: its type and size are checked before it is read.
    func sendArtworkFile(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentTypeKey])
        let declared = values?.contentType?.preferredMIMEType ?? artworkTypeOf(fileName: url.lastPathComponent)
        let size = Int64(values?.fileSize ?? 0)
        var ok = true
        if size > 0 { tool { ok = $0.checkArtwork(type: declared, size: size) } }
        guard ok else {
            if scoped { url.stopAccessingSecurityScopedResource() }
            return
        }
        Task.detached(priority: .userInitiated) {
            let data = try? Data(contentsOf: url)
            if scoped { url.stopAccessingSecurityScopedResource() }
            await MainActor.run {
                if let data {
                    self.sendArtwork(data, declared: declared)
                } else {
                    self.tool { $0.artworkFailed(text: TT.ARTWORK_UNREADABLE) }
                }
            }
        }
    }

    func artworkUnreadable() { tool { $0.artworkFailed(text: TT.ARTWORK_UNREADABLE) } }
}

/// JPEG, PNG or WebP by the file's first bytes, or nil.
func imageTypeOf(_ data: Data) -> String? {
    let b = [UInt8](data.prefix(12))
    if b.count >= 3, b[0] == 0xFF, b[1] == 0xD8, b[2] == 0xFF { return "image/jpeg" }
    if b.count >= 8, b[0..<8] == [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A] { return "image/png" }
    if b.count >= 12, b[0..<4] == [0x52, 0x49, 0x46, 0x46], b[8..<12] == [0x57, 0x45, 0x42, 0x50] { return "image/webp" }
    return nil
}

#if os(iOS)
/// iOS 15's photo picker (`PhotosPicker` needs iOS 16): `UIImagePickerController` on the photo library, images only,
/// exported as JPEG where the photo is in a format the server doesn't take.
struct LegacyPhotoPicker: UIViewControllerRepresentable {
    let onPicked: (Data?, String) -> Void
    let onCancel: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let c = UIImagePickerController()
        c.sourceType = .photoLibrary
        c.mediaTypes = [UTType.image.identifier]
        c.imageExportPreset = .compatible
        c.delegate = context.coordinator
        return c
    }

    func updateUIViewController(_ c: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UIImagePickerControllerDelegate, UINavigationControllerDelegate {
        let parent: LegacyPhotoPicker

        init(_ parent: LegacyPhotoPicker) { self.parent = parent }

        func imagePickerController(_ picker: UIImagePickerController, didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]) {
            if let url = info[.imageURL] as? URL, let data = try? Data(contentsOf: url), imageTypeOf(data) != nil {
                parent.onPicked(data, imageTypeOf(data) ?? "")
            } else if let image = info[.originalImage] as? UIImage, let data = image.jpegData(compressionQuality: 0.92) {
                parent.onPicked(data, "image/jpeg")
            } else {
                parent.onPicked(nil, "")
            }
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) { parent.onCancel() }
    }
}

/// iOS 16+: the system photo picker, images only, transcoded to a compatible format (a HEIC photo comes as JPEG).
@available(iOS 16, *)
private struct PhotosPickerModifier: ViewModifier {
    @ObservedObject var page: ItemPageModel
    @State private var item: PhotosPickerItem?

    func body(content: Content) -> some View {
        content
            .photosPicker(isPresented: $page.photoPicker, selection: $item, matching: .images, preferredItemEncoding: .compatible)
            .onChange(of: item) { picked in
                guard let picked else { return }
                item = nil
                let declared = picked.supportedContentTypes.first?.preferredMIMEType ?? ""
                Task {
                    let data = try? await picked.loadTransferable(type: Data.self)
                    if let data {
                        page.sendArtwork(data, declared: declared)
                    } else {
                        page.artworkUnreadable()
                    }
                }
            }
    }
}
#endif

// ---- Find a music video (not in a store build, PLAN.md A12) ----

#if !APP_STORE
/// Find a music video's sheet: the song, "Searching…", then a row per candidate with its still, title, uploader ·
/// length · type, Open in browser and Use this video; the server's errors; Cancel.
private struct VideoSearchSheet: View {
    @ObservedObject var page: ItemPageModel
    @Environment(\.openURL) private var openURL

    var body: some View {
        if let d = page.tools.videoSearch {
            DialogContainer(
                title: TT.FIND_VIDEO_TITLE,
                okLabel: nil,
                okEnabled: false,
                okId: "item.videoSearch.ok",
                cancelId: "item.videoSearch.cancel",
                onOK: {},
                onCancel: { page.tool { $0.closeVideoSearch() } }
            ) {
                Form {
                    Section {
                        if let status = d.status {
                            HStack(spacing: 8) {
                                if d.candidates.isEmpty && d.error == nil && status == TT.SEARCHING { ProgressView() }
                                Text(status)
                            }
                            .accessibilityElement(children: .combine)
                            .accessibilityIdentifier("item.videoSearch.status")
                        }
                        ForEach(d.candidates, id: \.videoId) { c in candidate(c, d) }
                    } header: {
                        Text(d.songTitle).textCase(nil).accessibilityIdentifier("item.videoSearch.song")
                    }
                    if let error = d.error {
                        Section {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("item.videoSearch.error")
                        }
                    }
                }
            }
        }
    }

    private func candidate(_ c: VideoCandidateRow, _ d: VideoSearchState) -> some View {
        HStack(alignment: .top, spacing: 12) {
            // A still from another host: loaded without the account's headers.
            AsyncImage(url: URL(string: c.thumbnailUrl)) { image in
                image.resizable().scaledToFill()
            } placeholder: {
                Color.secondary.opacity(0.18)
            }
            .frame(width: 128, height: 72)
            .clipShape(RoundedRectangle(cornerRadius: 4))
            .accessibilityHidden(true)
            .accessibilityIdentifier("item.videoSearch.thumb." + c.videoId)
            VStack(alignment: .leading, spacing: 4) {
                Text(c.title).fontWeight(.semibold)
                if !c.detail.isEmpty { Text(c.detail).font(.callout).foregroundColor(.secondary) }
                HStack(spacing: 8) {
                    Button(VideoSearchRulesKt.VIDEO_PREVIEW_LABEL) {
                        if let url = URL(string: c.watchUrl) { openURL(url) }
                    }
                    .accessibilityIdentifier("item.videoSearch.open." + c.videoId)
                    Button(VideoSearchRulesKt.VIDEO_USE_LABEL) { page.tool { $0.pickVideo(videoId: c.videoId) } }
                        .disabled(d.picking)
                        .accessibilityIdentifier("item.videoSearch.use." + c.videoId)
                }
                .buttonStyle(.bordered)
            }
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("item.videoSearch.row." + c.videoId)
    }
}
#endif

// ---- The sheets and pickers of a page ----

extension View {
    /// The item tools' sheets and pickers on the page: Look up details' sheet, Find a music video's sheet, and
    /// Replace artwork's pickers. Each hangs on its own background view (iOS 15 shows one sheet per view).
    func itemToolsSheets(page: ItemPageModel, frame: FrameModel) -> some View {
        modifier(ItemToolsSheets(page: page, frame: frame))
    }
}

private struct ItemToolsSheets: ViewModifier {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel

    func body(content: Content) -> some View {
        content
            .background(
                Color.clear.sheet(isPresented: Binding(
                    get: { page.lookupSheet },
                    set: { up in
                        if !up && page.lookupSheet {
                            page.lookupSheet = false
                            page.tool { $0.cancelLookup() }
                        }
                    }
                )) {
                    LookupSheet(page: page, frame: frame)
                }
            )
            #if !APP_STORE
            // A store build has no Find a music video (PLAN.md A12).
            .background(
                Color.clear.sheet(isPresented: Binding(
                    get: { page.tools.videoSearch != nil },
                    set: { up in if !up && page.tools.videoSearch != nil { page.tool { $0.closeVideoSearch() } } }
                )) {
                    VideoSearchSheet(page: page)
                }
            )
            #endif
            .background(
                Color.clear.fileImporter(isPresented: $page.fileImporter, allowedContentTypes: artworkContentTypes) { result in
                    if case let .success(url) = result { page.sendArtworkFile(url) }
                }
            )
            .background(photoPickers)
    }

    @ViewBuilder
    private var photoPickers: some View {
        #if os(iOS)
        if #available(iOS 16, *) {
            Color.clear.modifier(PhotosPickerModifier(page: page))
        } else {
            Color.clear.sheet(isPresented: $page.legacyPhotoPicker) {
                LegacyPhotoPicker(
                    onPicked: { data, type in
                        page.legacyPhotoPicker = false
                        if let data { page.sendArtwork(data, declared: type) } else { page.artworkUnreadable() }
                    },
                    onCancel: { page.legacyPhotoPicker = false }
                )
                .ignoresSafeArea()
            }
        }
        #else
        EmptyView()
        #endif
    }

    /// JPEG, PNG and WebP.
    private var artworkContentTypes: [UTType] { [.jpeg, .png, .webP] }
}
