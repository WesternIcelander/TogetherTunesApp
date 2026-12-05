import Shared
import SwiftUI
import UniformTypeIdentifiers

// Drag and drop in the wide layout (the Mac, the iPad's wide layout; the web's `dragdrop.ts` drop zones, ui.md "Drag
// and drop"), on the shared rules (`DragDrop`, `DragRules`): rows drag their songs (`onDrag`, or `itemProvider` where
// the list reorders them with `onMove`) as our payload plus the songs' links for other apps; the drop targets (the
// sidebar's playlists and library entries, the list shown, the queue's sections) ask the shared `accepts` while a drag
// is over them and hand the drop to the shared `drop`. Files (Finder, Files) and links (a browser) dragged in reach
// the same targets. The narrow layout only reorders within a list (`onMove`), like the Compose apps.

extension UTType {
    /// A drag that started in the app: the shared payload as JSON (`DRAG_TYPE` on the web). Declared in the
    /// Info.plist (project.yml); it stays in the app's own process.
    static let ttDrag = UTType(exportedAs: "io.siggi.togethertunes.drag", conformingTo: .data)
}

/// The types the drop targets take: ours, files (a file URL on the Mac, the media itself from Files on iOS), links and text.
let dropTypes: [UTType] = [.ttDrag, .fileURL, .audiovisualContent, .url, .plainText]

/// The drag that started in this app (set when it starts, so targets can ask the shared rules while it is over them:
/// an item provider's data can only be read once it is dropped).
@MainActor
enum AppDrag {
    struct Current {
        let payload: DragPayload
        let titles: [String]
    }

    static var current: Current?

    /// The item provider of a drag of `payload` (the songs `titles`), carrying `links` for other apps (the first as
    /// a URL, all of them as text, one per line).
    static func provider(_ payload: DragPayload, links: [String], titles: [String]) -> NSItemProvider {
        current = Current(payload: payload, titles: titles)
        let p = NSItemProvider()
        let json = Data(encodePayload(p: payload).utf8)
        p.registerDataRepresentation(forTypeIdentifier: UTType.ttDrag.identifier, visibility: .ownProcess) { done in
            done(json, nil)
            return nil
        }
        if let first = links.first, let url = URL(string: first) {
            p.registerObject(url as NSURL, visibility: .all)
        }
        if !links.isEmpty {
            p.registerObject(links.joined(separator: "\n") as NSString, visibility: .all)
        }
        p.suggestedName = dragLabel(titles: titles)
        return p
    }
}

// ---- What a drag carries ----

/// What is dragged, from the types the drag offers (the shared `dropContent`: ours first, then files, then links).
func dropContentOf(_ conforms: ([UTType]) -> Bool) -> DropContent {
    var types: [String] = []
    if conforms([.ttDrag]) { types.append(DragRulesKt.DRAG_TYPE) }
    if conforms([.fileURL, .audiovisualContent]) { types.append("Files") }
    if conforms([.url]) { types.append("text/uri-list") }
    if conforms([.plainText]) { types.append("text/plain") }
    return dropContent(types: types)
}

/// The drag's content from its item providers.
func dropContentOf(_ providers: [NSItemProvider]) -> DropContent {
    dropContentOf { types in
        providers.contains { p in types.contains { p.hasItemConformingToTypeIdentifier($0.identifier) } }
    }
}

/// Reads what `providers` carry as the shared `Dropped` of `content` (nil: nothing usable), on the main thread.
/// Our own drags give their payload (with the titles the drag started with); files give upload sources (a file URL
/// as it is, media from Files copied out of the drop first); links give the first http(s) link (null: the text wasn't
/// one).
@MainActor
func loadDropped(_ providers: [NSItemProvider], content: DropContent, done: @escaping @MainActor (Dropped?) -> Void) {
    switch content {
    case .internal:
        guard let p = providers.first(where: { $0.hasItemConformingToTypeIdentifier(UTType.ttDrag.identifier) }) else {
            done(nil)
            return
        }
        _ = p.loadDataRepresentation(forTypeIdentifier: UTType.ttDrag.identifier) { data, _ in
            let text = data.flatMap { String(data: $0, encoding: .utf8) }
            DispatchQueue.main.async {
                let current = AppDrag.current
                guard let payload = decodePayload(s: text) ?? current?.payload else {
                    done(nil)
                    return
                }
                let titles = current.map { $0.payload.isEqual(payload) ? $0.titles : [] } ?? []
                done(Dropped.Internal(payload: payload, titles: titles))
            }
        }
    case .files:
        loadFiles(providers) { urls in
            done(urls.isEmpty ? nil : Dropped.Files(files: urls.map { AppleFileUploadSource(url: $0) }))
        }
    case .text:
        loadTexts(providers) { urls, texts in
            done(Dropped.Text(value: textFromDrop(uriList: urls.joined(separator: "\n"), text: texts.joined(separator: "\n"))))
        }
    default:
        done(nil)
    }
}

/// The files `providers` carry, in order: file URLs (the Mac's Finder) as they are; media without one (Files on
/// iOS) copied into a folder of their own in the temporary directory, under their suggested names.
@MainActor
private func loadFiles(_ providers: [NSItemProvider], done: @escaping @MainActor ([URL]) -> Void) {
    let group = DispatchGroup()
    var found = [URL?](repeating: nil, count: providers.count)
    for (i, p) in providers.enumerated() {
        if p.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
            group.enter()
            _ = p.loadObject(ofClass: URL.self) { url, _ in
                DispatchQueue.main.async {
                    if let url, url.isFileURL { found[i] = url }
                    group.leave()
                }
            }
        } else if let type = p.registeredTypeIdentifiers.first(where: { UTType($0)?.conforms(to: .audiovisualContent) == true }) {
            group.enter()
            let name = p.suggestedName
            _ = p.loadFileRepresentation(forTypeIdentifier: type) { url, _ in
                // The file only exists during this call: copied out at once.
                let copy = url.flatMap { copyDropped($0, name: name, type: type) }
                DispatchQueue.main.async {
                    found[i] = copy
                    group.leave()
                }
            }
        }
    }
    group.notify(queue: .main) {
        let urls = found.compactMap { $0 }
        Task { @MainActor in done(urls) }
    }
}

/// Copies a dropped file out of the drop (its file goes once the drop's call returns), keeping its name.
func copyDropped(_ url: URL, name: String?, type: String) -> URL? {
    let dir = FileManager.default.temporaryDirectory
        .appendingPathComponent("drops", isDirectory: true)
        .appendingPathComponent(UUID().uuidString, isDirectory: true)
    var file = url.lastPathComponent
    if let name, !name.isEmpty {
        file = name
        let ext = url.pathExtension.isEmpty ? (UTType(type)?.preferredFilenameExtension ?? "") : url.pathExtension
        if !ext.isEmpty && (file as NSString).pathExtension.isEmpty { file += "." + ext }
    }
    let target = dir.appendingPathComponent(file.replacingOccurrences(of: "/", with: "_"))
    do {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try FileManager.default.copyItem(at: url, to: target)
        return target
    } catch {
        return nil
    }
}

/// The URLs and the texts `providers` carry (each provider's URL if it has one, else its text).
@MainActor
private func loadTexts(_ providers: [NSItemProvider], done: @escaping @MainActor ([String], [String]) -> Void) {
    let group = DispatchGroup()
    var urls = [String?](repeating: nil, count: providers.count)
    var texts = [String?](repeating: nil, count: providers.count)
    for (i, p) in providers.enumerated() {
        if p.hasItemConformingToTypeIdentifier(UTType.url.identifier) && p.canLoadObject(ofClass: URL.self) {
            group.enter()
            _ = p.loadObject(ofClass: URL.self) { url, _ in
                DispatchQueue.main.async {
                    urls[i] = url?.absoluteString
                    group.leave()
                }
            }
        } else if p.canLoadObject(ofClass: String.self) {
            group.enter()
            _ = p.loadObject(ofClass: String.self) { text, _ in
                DispatchQueue.main.async {
                    texts[i] = text
                    group.leave()
                }
            }
        }
    }
    group.notify(queue: .main) {
        let u = urls.compactMap { $0 }
        let t = texts.compactMap { $0 }
        Task { @MainActor in done(u, t) }
    }
}

// ---- Drop targets ----

/// A whole drop target (a sidebar entry, a list without positions, an empty queue section): tinted and outlined while
/// a drag it takes is over it; the drop goes to the shared `drop` (at the end, or `before` a row).
struct FrameDropDelegate: DropDelegate {
    let dragDrop: DragDrop
    let target: DropTarget
    var before: String?
    @Binding var targeted: Bool

    private func takes(_ info: DropInfo) -> (DropContent, Bool) {
        let content = dropContentOf { info.hasItemsConforming(to: $0) }
        let payload = content == .internal ? AppDrag.current?.payload : nil
        return (content, dragDrop.accepts(target: target, content: content, payload: payload))
    }

    func validateDrop(info: DropInfo) -> Bool { takes(info).1 }

    func dropEntered(info: DropInfo) { targeted = takes(info).1 }

    func dropExited(info: DropInfo) { targeted = false }

    func dropUpdated(info: DropInfo) -> DropProposal? {
        DropProposal(operation: takes(info).1 ? .copy : .forbidden)
    }

    func performDrop(info: DropInfo) -> Bool {
        targeted = false
        let (content, ok) = takes(info)
        guard ok else { return false }
        let target = target
        let before = before
        let dragDrop = dragDrop
        loadDropped(info.itemProviders(for: dropTypes), content: content) { dropped in
            if let dropped { dragDrop.drop(target: target, dropped: dropped, before: before) }
        }
        return true
    }
}

/// A drop on a list's rows at `index` of `keys` (`onInsert`): before that row (nil past the last), on `target`.
@MainActor
func insertDrop(_ dragDrop: DragDrop, _ target: DropTarget, keys: [String], index: Int, providers: [NSItemProvider]) {
    let content = dropContentOf(providers)
    let payload = content == .internal ? AppDrag.current?.payload : nil
    guard dragDrop.accepts(target: target, content: content, payload: payload) else { return }
    let before = index >= 0 && index < keys.count ? keys[index] : nil
    loadDropped(providers, content: content) { dropped in
        if let dropped { dragDrop.drop(target: target, dropped: dropped, before: before) }
    }
}

/// Songs dragged as a `Transferable` (the tables' rows on iOS 17 / macOS 14): our payload, and the links as text
/// for other apps.
@available(iOS 16, macOS 13, *)
struct SongDrag: Transferable {
    let json: String
    let links: [String]

    /// The drag of `payload` starts (the targets ask the shared rules about it while it is over them).
    @MainActor
    static func start(_ payload: DragPayload, links: [String], titles: [String]) -> SongDrag {
        AppDrag.current = AppDrag.Current(payload: payload, titles: titles)
        return SongDrag(json: encodePayload(p: payload), links: links)
    }

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: .ttDrag) { d in Data(d.json.utf8) }
        ProxyRepresentation(exporting: { (d: SongDrag) in d.links.joined(separator: "\n") })
    }
}

/// A drop at `index` of `keys` that came through `Transferable` (`DropItem`s): the same as `insertDrop` with providers.
@available(iOS 16, macOS 13, *)
@MainActor
func insertDrop(_ dragDrop: DragDrop, _ target: DropTarget, keys: [String], index: Int, items: [DropItem]) {
    guard let dropped = droppedOf(items) else { return }
    let payload = (dropped as? Dropped.Internal)?.payload
    guard dragDrop.accepts(target: target, content: dropped.content, payload: payload) else {
        (dropped as? Dropped.Files)?.files.forEach { $0.close() }
        return
    }
    let before = index >= 0 && index < keys.count ? keys[index] : nil
    dragDrop.drop(target: target, dropped: dropped, before: before)
}

/// What a `Transferable` drop brings (the table's `dropDestination` on iOS 17 / macOS 14): our payload, a file, a
/// URL or text, in the order the shared `dropContent` prefers them.
@available(iOS 16, macOS 13, *)
enum DropItem: Transferable {
    case payload(String)
    case file(URL)
    case url(URL)
    case text(String)

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(importedContentType: .ttDrag) { data in DropItem.payload(String(decoding: data, as: UTF8.self)) }
        FileRepresentation(importedContentType: .audiovisualContent) { received in
            // The received file goes once this returns: copied out first.
            guard let copy = copyDropped(received.file, name: nil, type: UTType.audiovisualContent.identifier) else {
                throw CocoaError(.fileReadUnknown)
            }
            return DropItem.file(copy)
        }
        ProxyRepresentation(importing: { (url: URL) in url.isFileURL ? DropItem.file(url) : DropItem.url(url) })
        ProxyRepresentation(importing: { (text: String) in DropItem.text(text) })
    }
}

/// The shared `Dropped` of `items` (nil: nothing usable): ours, else files, else the first link.
@available(iOS 16, macOS 13, *)
@MainActor
func droppedOf(_ items: [DropItem]) -> Dropped? {
    for case let .payload(json) in items {
        let current = AppDrag.current
        guard let payload = decodePayload(s: json) ?? current?.payload else { continue }
        let titles = current.map { $0.payload.isEqual(payload) ? $0.titles : [] } ?? []
        return Dropped.Internal(payload: payload, titles: titles)
    }
    let files: [URL] = items.compactMap { if case let .file(u) = $0 { return u } else { return nil } }
    if !files.isEmpty { return Dropped.Files(files: files.map { AppleFileUploadSource(url: $0) }) }
    let urls: [String] = items.compactMap { if case let .url(u) = $0 { return u.absoluteString } else { return nil } }
    let texts: [String] = items.compactMap { if case let .text(t) = $0 { return t } else { return nil } }
    if urls.isEmpty && texts.isEmpty { return nil }
    return Dropped.Text(value: textFromDrop(uriList: urls.joined(separator: "\n"), text: texts.joined(separator: "\n")))
}

extension View {
    /// Makes this view the drop target `target` of the frame (`enabled`: the wide layout), marked while a drag it takes is over it.
    func frameDrop(_ model: FrameModel, _ target: DropTarget?, before: String? = nil, enabled: Bool = true) -> some View {
        modifier(FrameDropModifier(dragDrop: model.viewModel.dragDrop, target: enabled ? target : nil, before: before))
    }

    /// Makes this view (a row) drag the songs `make` gives (nil: no drag), with a label beside the pointer ("Alpha",
    /// "3 songs").
    @ViewBuilder
    func songDrag(enabled: Bool = true, _ make: @escaping () -> (payload: DragPayload, links: [String], titles: [String])?) -> some View {
        if enabled {
            onDrag {
                guard let d = make() else { return NSItemProvider() }
                return AppDrag.provider(d.payload, links: d.links, titles: d.titles)
            } preview: {
                DragLabel(text: make().map { dragLabel(titles: $0.titles) } ?? "")
            }
        } else {
            self
        }
    }
}

private struct FrameDropModifier: ViewModifier {
    let dragDrop: DragDrop
    let target: DropTarget?
    let before: String?
    @State private var targeted = false

    func body(content: Content) -> some View {
        if let target {
            content
                .background(
                    RoundedRectangle(cornerRadius: 6)
                        .fill(Color.accentColor.opacity(targeted ? 0.15 : 0))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 6)
                        .stroke(Color.accentColor, lineWidth: targeted ? 2 : 0)
                        .accessibilityHidden(true)
                )
                .onDrop(of: dropTypes, delegate: FrameDropDelegate(dragDrop: dragDrop, target: target, before: before, targeted: $targeted))
        } else {
            content
        }
    }
}

/// The label beside the pointer while songs are dragged.
struct DragLabel: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.callout.weight(.medium))
            .lineLimit(1)
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .background(RoundedRectangle(cornerRadius: 8).fill(Color.accentColor))
            .foregroundColor(.white)
    }
}
