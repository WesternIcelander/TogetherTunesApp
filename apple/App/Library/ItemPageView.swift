import Shared
import SwiftUI

// The item page (the web's `item.ts`; ui.md "Item page") on the shared `ItemPageViewModel`, as a grouped form: the
// cover beside the title (wide: drawn here; narrow: the navigation bar's large title), the status badge, the artist
// and the details; the warnings and notes; Processing at the top while a job is queued or running (with its bar and
// the Log as a disclosure group), else at the bottom; the action buttons the server allows (Add to / Remove from my
// library, Copy link, Retry, Pin / Unpin, Purge media), Add to playlist… (a menu of the user's playlists) and Open in
// browser; the user's playlists holding it; and Edit details (open by default) with the artists' rows, the song
// details, the media type (a picker) and the show fields. Purge and Remove ask with an alert; the classify question
// for an uncategorized video is a sheet (the Add from link one's frame and rows). The item tools (the player, Trim,
// Linked media and its editor, Look up details, Replace artwork, Find a music video) are in ItemToolsView.swift.

/// The item page's texts (shared).
let IT = ItemPageViewModel.companion

/// One item page for SwiftUI: the shared `ItemPageViewModel` of `route` (from the frame's `ItemPages`, which keeps only
/// the page shown) and its state, kept in step with the fields as they are typed. A screen that shows again (a pop
/// back to it after another item was shown) takes the page's view model again, which loads it again, as on the web.
@MainActor
final class ItemPageModel: ObservableObject {
    let route: Route
    private let pages: ItemPages
    private(set) var vm: ItemPageViewModel
    @Published private(set) var state: ItemPageState
    /// The item tools' state (`vm.tools`).
    @Published private(set) var tools: ItemToolsState
    /// Look up details' sheet (the album picker and the review) is up. It stays up while an album picked in it is
    /// looked up, and goes when there is nothing more to pick or review (a status or an error shows on the page).
    @Published var lookupSheet = false
    /// Replace artwork's pickers.
    @Published var photoPicker = false
    @Published var legacyPhotoPicker = false
    @Published var fileImporter = false
    private var task: Task<Void, Never>?
    private var toolsTask: Task<Void, Never>?

    /// `route` must be an item route (`Route.Item`).
    init(pages: ItemPages, route: Route) {
        self.pages = pages
        self.route = route
        vm = pages.page(route: route)!
        state = vm.state.value
        tools = vm.tools.state.value
        observe()
    }

    /// The screen shows (again): the page kept for its route.
    func appear() {
        guard let page = pages.page(route: route), page !== vm else { return }
        vm = page
        state = page.state.value
        tools = page.tools.state.value
        observe()
    }

    /// A field's binding: the view model's value, and an edit goes to it (its state changes at once).
    func binding(_ get: @escaping (ItemPageState) -> String, _ set: @escaping (ItemPageViewModel, String) -> Void) -> Binding<String> {
        Binding(get: { get(self.state) }, set: { [weak self] v in
            guard let self else { return }
            set(self.vm, String(v.prefix(300)))
            self.state = self.vm.state.value
        })
    }

    /// Calls `action` on the view model and takes its state at once.
    func run(_ action: (ItemPageViewModel) -> Void) {
        action(vm)
        state = vm.state.value
    }

    /// Calls `action` on the item tools and takes their state at once.
    func tool(_ action: (ItemTools) -> Void) {
        action(vm.tools)
        takeTools()
    }

    /// A tools field's binding (like `binding`).
    func toolBinding(_ get: @escaping (ItemToolsState) -> String, _ set: @escaping (ItemTools, String) -> Void) -> Binding<String> {
        Binding(get: { get(self.tools) }, set: { [weak self] v in
            guard let self else { return }
            set(self.vm.tools, String(v.prefix(2000)))
            self.takeTools()
        })
    }

    private func takeTools() {
        let t = vm.tools.state.value
        tools = t
        let l = t.lookup
        let wants = l != nil && ((l?.albums?.isEmpty == false) || l?.review != nil)
        if wants {
            if !lookupSheet { lookupSheet = true }
        } else if !(l?.running ?? false) && lookupSheet {
            lookupSheet = false
        }
    }

    private func observe() {
        task?.cancel()
        toolsTask?.cancel()
        let vm = vm
        task = Task { [weak self] in
            // The latest state, not the one emitted: a field's edit takes the state at once, and an older emission
            // arriving after it would put the field back while typing.
            for await _ in vm.state { self?.state = vm.state.value }
        }
        toolsTask = Task { [weak self] in
            for await _ in vm.tools.state {
                guard let self, self.vm === vm else { return }
                self.takeTools()
            }
        }
    }

    deinit {
        task?.cancel()
        toolsTask?.cancel()
    }
}

/// The page of item `route` for the frame `frame`. `wide`: the title is drawn in the page (narrow: the large title).
struct ItemPageScreen: View {
    @ObservedObject var frame: FrameModel
    let wide: Bool
    @StateObject private var page: ItemPageModel

    init(frame: FrameModel, pages: ItemPages, route: Route, wide: Bool) {
        self.frame = frame
        self.wide = wide
        _page = StateObject(wrappedValue: ItemPageModel(pages: pages, route: route))
    }

    var body: some View {
        let s = page.state
        content(s)
            .onAppear { page.appear() }
            .navigationTitle(s.load == .ready ? s.title : frame.title(page.route))
            #if os(iOS)
            .navigationBarTitleDisplayMode(wide ? .inline : .large)
            #endif
            .alert(
                (s.question as? ItemQuestion.Confirm)?.text ?? "",
                isPresented: Binding(
                    get: { page.state.question is ItemQuestion.Confirm },
                    set: { if !$0 && page.state.question is ItemQuestion.Confirm { page.run { $0.cancelQuestion() } } }
                ),
                presenting: s.question as? ItemQuestion.Confirm
            ) { q in
                Button(q.okLabel, role: q.danger ? .destructive : nil) { page.run { $0.confirm() } }
                    .accessibilityIdentifier("item.question.ok")
                Button(IT.CANCEL, role: .cancel) { page.run { $0.cancelQuestion() } }
                    .accessibilityIdentifier("item.question.cancel")
            }
            .sheet(isPresented: Binding(
                get: { page.state.question is ItemQuestion.Classify },
                set: { if !$0 && page.state.question is ItemQuestion.Classify { page.run { $0.cancelQuestion() } } }
            )) {
                ItemClassifySheet(page: page)
            }
            .itemToolsSheets(page: page, frame: frame)
    }

    @ViewBuilder
    private func content(_ s: ItemPageState) -> some View {
        Form {
            switch s.load {
            case .loading:
                Text(IT.LOADING).foregroundColor(.secondary).accessibilityIdentifier("item.loading")
            case .notFound:
                Section {
                    if wide { Text(IT.NOT_FOUND).font(.title2.weight(.semibold)) }
                    Text(IT.NOT_FOUND_TEXT).accessibilityIdentifier("item.notFound")
                }
            case .failed:
                Section {
                    if let f = s.failure { Text(f).foregroundColor(.red).accessibilityIdentifier("item.failure") }
                    Button(IT.TRY_AGAIN) { page.run { $0.retryLoad() } }.accessibilityIdentifier("item.tryAgain")
                }
            default:
                ItemReadyPage(page: page, frame: frame, wide: wide)
            }
        }
        #if os(macOS)
        .formStyle(.grouped)
        #endif
        .accessibilityIdentifier("item.page")
    }
}

// ---- The loaded page ----

private struct ItemReadyPage: View {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel
    let wide: Bool
    @Environment(\.openURL) private var openURL

    var body: some View {
        let s = page.state
        if s.deleted {
            Section {
                Text(IT.RECORD_DELETED).accessibilityIdentifier("item.deleted")
                if let notice = s.notice {
                    Text(notice).font(.callout).foregroundColor(.secondary).accessibilityIdentifier("item.notice")
                }
                if let error = s.error {
                    Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.error")
                }
            }
        } else {
            readyBody(s)
        }
    }

    @ViewBuilder
    private func readyBody(_ s: ItemPageState) -> some View {
        let t = page.tools
        header(s)
        if !s.warnings.isEmpty || !s.notes.isEmpty {
            Section {
                ForEach(Array(s.warnings.enumerated()), id: \.offset) { i, w in
                    Text(w).foregroundColor(.red).accessibilityIdentifier("item.warning.\(i)")
                }
                ForEach(Array(s.notes.enumerated()), id: \.offset) { i, n in
                    Text(n).foregroundColor(.secondary).accessibilityIdentifier("item.note.\(i)")
                }
            }
        }
        if let p = s.processing, p.first { processing(p) }
        // The player: in the Trim section when it shows, else here.
        if !t.trimShown, let p = t.player {
            Section { ItemPlayerView(page: page, frame: frame, player: p) }
        }
        actions(s)
        LinkedMediaSection(page: page, frame: frame)
        if let lists = s.inPlaylists {
            Section {
                if lists.isEmpty {
                    Text(IT.IN_NO_PLAYLISTS).foregroundColor(.secondary).accessibilityIdentifier("item.playlists.none")
                }
                ForEach(lists, id: \.id) { p in
                    Button { frame.viewModel.navigate(route: p.route) } label: {
                        HStack {
                            Label(p.name, systemImage: "music.note.list")
                            Spacer(minLength: 8)
                            Image(systemName: "chevron.forward").font(.footnote.weight(.semibold)).foregroundColor(.secondary)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("item.playlist." + p.id)
                }
            } header: {
                Text(IT.IN_PLAYLISTS).accessibilityIdentifier("item.playlists")
            }
        }
        if let e = s.edit { ItemEditSection(page: page, frame: frame, edit: e) }
        if t.trimShown { TrimSection(page: page, frame: frame, wide: wide) }
        if let p = s.processing, !p.first { processing(p) }
    }

    /// The cover beside the title, the badge, the artist and the details.
    private func header(_ s: ItemPageState) -> some View {
        Section {
            HStack(alignment: .top, spacing: 16) {
                CoverView(url: s.coverUrl, size: wide ? 160 : 96, headers: frame.imageHeaders, kind: s.coverKind)
                    .accessibilityIdentifier("item.cover")
                VStack(alignment: .leading, spacing: 6) {
                    if wide {
                        Text(s.title)
                            .font(.title.weight(.semibold))
                            .accessibilityAddTraits(.isHeader)
                            .accessibilityIdentifier("item.title")
                    }
                    if let badge = s.badge {
                        Text(badge)
                            .font(.caption.weight(.medium))
                            .padding(.horizontal, 8)
                            .padding(.vertical, 2)
                            .background(Capsule().fill(Color.accentColor.opacity(0.18)))
                            .accessibilityIdentifier("item.badge")
                    }
                    if !s.artist.isEmpty {
                        Text(s.artist).font(.title3).accessibilityIdentifier("item.artist")
                    }
                }
                Spacer(minLength: 0)
            }
            .padding(.vertical, 4)
            ForEach(s.fields, id: \.label) { f in
                HStack(alignment: .firstTextBaseline) {
                    Text(f.label).foregroundColor(.secondary)
                    Spacer(minLength: 12)
                    Text(f.value)
                        .multilineTextAlignment(.trailing)
                        .fixedSize(horizontal: false, vertical: true)
                        .textSelection(.enabled)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("item.field." + f.label)
            }
        }
    }

    /// Processing: the job's summary, its bar while busy, its times and the Log.
    private func processing(_ p: ItemProcessing) -> some View {
        Section {
            Text(p.summary).accessibilityIdentifier("item.processing.summary")
            if let progress = p.progress {
                ProgressView(value: progress.doubleValue).accessibilityIdentifier("item.processing.bar")
            }
            Text(p.times).font(.callout).foregroundColor(.secondary).accessibilityIdentifier("item.processing.times")
            if let log = p.log {
                DisclosureGroup(
                    isExpanded: Binding(get: { page.state.processing?.logOpen ?? false }, set: { open in page.run { $0.setLogOpen(open: open) } })
                ) {
                    ScrollView(.horizontal) {
                        Text(log)
                            .font(.system(.caption, design: .monospaced))
                            .textSelection(.enabled)
                            .fixedSize(horizontal: true, vertical: false)
                            .accessibilityIdentifier("item.processing.log")
                    }
                } label: {
                    Text(IT.LOG).accessibilityIdentifier("item.processing.logToggle")
                }
            }
        } header: {
            Text(IT.PROCESSING).accessibilityIdentifier(p.first ? "item.processing.top" : "item.processing.bottom")
        }
    }

    /// The action buttons, Add to playlist…, Open in browser, and the notice or error.
    private func actions(_ s: ItemPageState) -> some View {
        Section {
            ForEach(s.actions, id: \.self) { a in
                Button(role: a == .purge || a == .deleteRecord ? .destructive : nil) {
                    page.run { vm in
                        if let link = vm.act(action: a) {
                            if a == .share { shareText(link) } else { vm.copied(ok: copyToClipboard(link)) }
                        }
                    }
                } label: {
                    Text(s.labelOf(a: a))
                }
                .disabled(s.working)
                .accessibilityIdentifier("item.action." + a.name)
            }
            if s.canAddToPlaylist {
                Menu {
                    if s.addPlaylists.isEmpty {
                        Button(IT.NO_PLAYLISTS) {}.disabled(true)
                    }
                    ForEach(s.addPlaylists, id: \.id) { p in
                        Button(p.name) { page.run { $0.addToPlaylist(playlist: p) } }
                            .accessibilityIdentifier("item.playlistMenu." + p.id)
                    }
                } label: {
                    Text(IT.ADD_TO_PLAYLIST)
                }
                .disabled(s.working)
                .accessibilityIdentifier("item.addToPlaylist")
            }
            #if !APP_STORE
            // A store build shows nothing of an item's origin (PLAN.md A12).
            if let source = s.extras.sourceUrl, let url = URL(string: source) {
                Button {
                    openURL(url)
                } label: {
                    Label(ItemPageExtrasKt.OPEN_IN_BROWSER, systemImage: "safari")
                }
                .accessibilityIdentifier("item.openInBrowser")
            }
            #endif
            if let notice = s.notice {
                Text(notice).font(.callout).foregroundColor(.secondary).accessibilityIdentifier("item.notice")
            }
            if let error = s.error {
                Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.error")
            }
        }
    }
}

// ---- Edit details ----

/// Edit details: a disclosure group (open by default) with the form, Save and the problems.
private struct ItemEditSection: View {
    @ObservedObject var page: ItemPageModel
    @ObservedObject var frame: FrameModel
    let edit: ItemEditState

    var body: some View {
        Section {
            DisclosureGroup(
                isExpanded: Binding(get: { page.state.edit?.open ?? false }, set: { open in page.run { $0.setEditOpen(open: open) } })
            ) {
                form
            } label: {
                Text(IT.EDIT_DETAILS).font(.headline).accessibilityIdentifier("item.edit.toggle")
            }
        }
    }

    @ViewBuilder
    private var form: some View {
        let e = edit
        if let l = page.tools.lookup { LookupRows(page: page, lookup: l) }
        if let a = page.tools.artwork { ArtworkRows(page: page, artwork: a) }
        Group {
            field(IT.TITLE, "title", { $0.edit?.title ?? "" }, { $0.setTitle(v: $1) })
            artists(e)
            field(IT.ALBUM, "album", { $0.edit?.album ?? "" }, { $0.setAlbum(v: $1) })
            detail(IT.ALBUM_ARTIST, .albumArtist)
            detailPair(IT.TRACK, .track, .trackTotal)
            detailPair(IT.DISC, .disc, .discTotal)
            detail(IT.RELEASE_DATE, .date, prompt: IT.RELEASE_DATE_HINT)
            detail(IT.GENRE, .genre)
            detail(IT.LABEL, .label)
            detail(IT.COPYRIGHT, .copyright)
            detail(IT.ISRC, .isrc, prompt: IT.ISRC_HINT)
            detail(IT.BARCODE, .barcode, number: true)
        }
        .disabled(e.saving)
        if e.hasMediaType {
            Group {
                Picker(IT.MEDIA_TYPE, selection: Binding(get: { page.state.edit?.mediaType ?? "" }, set: { v in page.run { $0.setMediaType(v: v) } })) {
                    ForEach(e.mediaTypes, id: \.self) { t in
                        Text(mediaTypeLabel(type: t)).tag(t)
                    }
                }
                .accessibilityIdentifier("item.edit.mediaType")
                if e.mediaType == MediaType.shared.SHOW {
                    field(IT.SHOW_NAME, "showName", { $0.edit?.showName ?? "" }, { $0.setShowName(v: $1) })
                    field(IT.SEASON, "season", { $0.edit?.season ?? "" }, { $0.setSeason(v: $1) }, prompt: CT.SEASON_PLACEHOLDER, number: true)
                    field(IT.EPISODE, "episode", { $0.edit?.episode ?? "" }, { $0.setEpisode(v: $1) }, number: true)
                }
            }
            .disabled(e.saving)
        }
        if let le = page.tools.linkEditor {
            LinkEditorRows(page: page, frame: frame, editor: le).disabled(e.saving)
        }
        Button(IT.SAVE) { page.run { $0.save() } }
            .disabled(e.saving)
            .accessibilityIdentifier("item.edit.save")
        if let error = e.error {
            Text(error).foregroundColor(.red).accessibilityIdentifier("item.edit.error")
        }
    }

    /// The artists' rows (↑ / ↓ / ✕) and + Add artist.
    @ViewBuilder
    private func artists(_ e: ItemEditState) -> some View {
        let count = e.artists.count
        ForEach(0..<count, id: \.self) { i in
            HStack(spacing: 8) {
                labeled(IT.artistLabel(index: Int32(i))) {
                    TextField(IT.artistLabel(index: Int32(i)), text: page.binding({ s in
                        guard let a = s.edit?.artists, i < a.count else { return "" }
                        return a[i]
                    }, { $0.setArtist(index: Int32(i), v: $1) }))
                    .accessibilityIdentifier("item.edit.artist.\(i)")
                }
                Button { page.run { $0.moveArtist(index: Int32(i), delta: -1) } } label: {
                    Image(systemName: "arrow.up")
                }
                .disabled(i == 0)
                .accessibilityLabel(IT.MOVE_UP)
                .accessibilityIdentifier("item.edit.artist.\(i).up")
                Button { page.run { $0.moveArtist(index: Int32(i), delta: 1) } } label: {
                    Image(systemName: "arrow.down")
                }
                .disabled(i >= count - 1)
                .accessibilityLabel(IT.MOVE_DOWN)
                .accessibilityIdentifier("item.edit.artist.\(i).down")
                Button { page.run { $0.removeArtist(index: Int32(i)) } } label: {
                    Image(systemName: "xmark")
                }
                .accessibilityLabel(IT.REMOVE_ARTIST)
                .accessibilityIdentifier("item.edit.artist.\(i).remove")
            }
            .buttonStyle(.borderless)
        }
        Button(IT.ADD_ARTIST) { page.run { $0.addArtist() } }
            .accessibilityIdentifier("item.edit.addArtist")
        if let error = fieldError(e, .artists) {
            Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.edit.artists.error")
        }
    }

    /// A song details field (with its problem under it).
    private func detail(_ label: String, _ f: DetailField, prompt: String? = nil, number: Bool = false) -> some View {
        field(label, f.key, { inputValue($0.edit?.input, f) }, { vm, v in vm.setInput { inputWith($0, f, v) } }, prompt: prompt, number: number, error: fieldError(edit, f))
    }

    /// Track / Disc: the number and its total ("of").
    private func detailPair(_ label: String, _ one: DetailField, _ total: DetailField) -> some View {
        Group {
            detail(label, one, number: true)
            detail(label + " " + IT.OF, total, number: true)
        }
    }

    private func field(
        _ label: String,
        _ id: String,
        _ get: @escaping (ItemPageState) -> String,
        _ set: @escaping (ItemPageViewModel, String) -> Void,
        prompt: String? = nil,
        number: Bool = false,
        error: String? = nil
    ) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            labeled(label) {
                TextField(label, text: page.binding(get, set), prompt: fieldPrompt(prompt))
                    .disableAutocorrection(true)
                    #if os(iOS)
                    .keyboardType(number ? .numberPad : .default)
                    #endif
                    .accessibilityIdentifier("item.edit." + id)
            }
            if let error {
                Text(error).font(.callout).foregroundColor(.red).accessibilityIdentifier("item.edit.\(id).error")
            }
        }
    }

    /// The field's hint. iOS: the label is above the field, so without a hint it shows none (not the label again).
    private func fieldPrompt(_ prompt: String?) -> Text? {
        #if os(iOS)
        return Text(prompt ?? "")
        #else
        return prompt.map { Text($0) }
        #endif
    }

    /// iOS: the label above the field (a form's field shows only its prompt); the Mac: the form's own label column.
    @ViewBuilder
    private func labeled<F: View>(_ label: String, @ViewBuilder _ field: () -> F) -> some View {
        #if os(iOS)
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption).foregroundColor(.secondary)
            field()
        }
        #else
        field()
        #endif
    }

    private func fieldError(_ e: ItemEditState, _ f: DetailField) -> String? {
        e.fieldErrors.first(where: { $0.key.key == f.key })?.value
    }
}

/// A song details field's value as typed.
private func inputValue(_ i: DetailsInput?, _ f: DetailField) -> String {
    guard let i else { return "" }
    switch f {
    case .albumArtist: return i.albumArtist
    case .track: return i.track
    case .trackTotal: return i.trackTotal
    case .disc: return i.disc
    case .discTotal: return i.discTotal
    case .isrc: return i.isrc
    case .date: return i.date
    case .genre: return i.genre
    case .copyright: return i.copyright
    case .label: return i.label
    case .barcode: return i.barcode
    case .artists: return ""
    }
}

/// `i` with field `f` set to `v`.
private func inputWith(_ i: DetailsInput, _ f: DetailField, _ v: String) -> DetailsInput {
    func pick(_ field: DetailField, _ old: String) -> String { field == f ? v : old }
    return DetailsInput(
        albumArtist: pick(.albumArtist, i.albumArtist),
        track: pick(.track, i.track),
        trackTotal: pick(.trackTotal, i.trackTotal),
        disc: pick(.disc, i.disc),
        discTotal: pick(.discTotal, i.discTotal),
        isrc: pick(.isrc, i.isrc),
        date: pick(.date, i.date),
        genre: pick(.genre, i.genre),
        copyright: pick(.copyright, i.copyright),
        label: pick(.label, i.label),
        barcode: pick(.barcode, i.barcode)
    )
}

// ---- The classify question ----

/// "Media type": the type an uncategorized video needs before it goes into the library (the Add from link sheet's
/// frame and rows).
private struct ItemClassifySheet: View {
    @ObservedObject var page: ItemPageModel

    var body: some View {
        // The last question stays while the sheet slides away.
        if let c = page.state.question as? ItemQuestion.Classify {
            DialogContainer(
                title: IT.MEDIA_TYPE,
                okLabel: IT.ADD_TO_LIBRARY,
                okEnabled: true,
                okId: "item.classify.ok",
                cancelId: "item.classify.cancel",
                onOK: { page.run { $0.submitClassify() } },
                onCancel: { page.run { $0.cancelQuestion() } }
            ) {
                Form {
                    Section {
                        ForEach(c.types, id: \.self) { t in
                            TypeRow(label: mediaTypeLabel(type: t), selected: c.fields.mediaType == t) {
                                page.run { $0.setClassifyType(type: t) }
                            }
                            .accessibilityIdentifier("item.classify.type." + t)
                        }
                    } header: {
                        Text(c.text).textCase(nil).accessibilityIdentifier("item.classify.question")
                    }
                    if c.showFields {
                        ShowFieldsSection(
                            prefix: "item.classify",
                            name: page.binding({ ($0.question as? ItemQuestion.Classify)?.fields.showName ?? "" }, { $0.setClassifyShowName(v: $1) }),
                            season: page.binding({ ($0.question as? ItemQuestion.Classify)?.fields.season ?? "" }, { $0.setClassifySeason(v: $1) }),
                            episode: page.binding({ ($0.question as? ItemQuestion.Classify)?.fields.episode ?? "" }, { $0.setClassifyEpisode(v: $1) })
                        )
                    }
                    if let error = c.error {
                        Section {
                            Text(error).foregroundColor(.red).accessibilityIdentifier("item.classify.error")
                        }
                    }
                }
            }
        }
    }
}
