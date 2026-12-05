import Shared
import UniformTypeIdentifiers
import XCTest
@testable import TogetherTunes

/// What the drop targets read from a drag (AppDrag.swift): our own drags give the shared payload (with the titles
/// they started with), file URLs give upload sources, links and text give the first http(s) link, and the content
/// is told apart the way the shared `dropContent` says (ours, then files, then links).
@MainActor
final class AppDragTests: XCTestCase {
    private func load(_ providers: [NSItemProvider]) -> Dropped? {
        let content = dropContentOf(providers)
        let done = expectation(description: "loaded")
        var result: Dropped?
        loadDropped(providers, content: content) { d in
            result = d
            done.fulfill()
        }
        wait(for: [done], timeout: 5)
        return result
    }

    func testOurDragCarriesThePayloadTitlesAndLinks() {
        let payload = DragPayload.Items(source: .playlist, itemIds: ["i1", "i2"], playlistId: "p1", entryIds: ["e1", "e2"])
        let links = ["https://tt.example/items/i1", "https://tt.example/items/i2"]
        let p = AppDrag.provider(payload, links: links, titles: ["Alpha", "Beta"])
        XCTAssertEqual(p.suggestedName, "2 songs")
        XCTAssertEqual(dropContentOf([p]), .internal)
        XCTAssertTrue(p.hasItemConformingToTypeIdentifier(UTType.url.identifier), "other apps get the link")
        XCTAssertTrue(p.hasItemConformingToTypeIdentifier(UTType.plainText.identifier), "and the links as text")
        guard let d = load([p]) as? Dropped.Internal else { return XCTFail("our payload") }
        XCTAssertEqual(d.payload, payload)
        XCTAssertEqual(d.titles, ["Alpha", "Beta"])

        let text = expectation(description: "text")
        _ = p.loadObject(ofClass: String.self) { s, _ in
            XCTAssertEqual(s, links.joined(separator: "\n"))
            text.fulfill()
        }
        wait(for: [text], timeout: 5)
    }

    func testFilesBecomeUploadSources() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = dir.appendingPathComponent("song one.mp3")
        try Data(repeating: 7, count: 1234).write(to: file)
        let p = NSItemProvider(contentsOf: file)!
        XCTAssertEqual(dropContentOf([p]), .files)
        guard let d = load([p]) as? Dropped.Files else { return XCTFail("files") }
        XCTAssertEqual(d.files.count, 1)
        XCTAssertEqual(d.files.first?.size, 1234)
        d.files.forEach { $0.close() }
    }

    func testMediaWithoutAFileUrlIsCopiedOut() throws {
        // Files on iOS hands over the media itself: it is copied out of the drop under its name.
        let p = NSItemProvider()
        p.registerDataRepresentation(forTypeIdentifier: UTType.mpeg4Movie.identifier, visibility: .all) { done in
            done(Data(repeating: 1, count: 300), nil)
            return nil
        }
        p.suggestedName = "clip"
        XCTAssertEqual(dropContentOf([p]), .files)
        guard let d = load([p]) as? Dropped.Files else { return XCTFail("files") }
        XCTAssertEqual(d.files.first?.name, "clip.mp4")
        XCTAssertEqual(d.files.first?.size, 300)
        d.files.forEach { $0.close() }
    }

    #if !APP_STORE
    // Links dropped in from outside: full builds only (PLAN.md A12).
    func testLinksAndText() {
        let url = NSItemProvider(object: URL(string: "https://www.example.com/watch?v=abc")! as NSURL)
        XCTAssertEqual(dropContentOf([url]), .text)
        XCTAssertEqual((load([url]) as? Dropped.Text)?.value, "https://www.example.com/watch?v=abc")

        let text = NSItemProvider(object: "  https://example.org/x  \n" as NSString)
        XCTAssertEqual(dropContentOf([text]), .text)
        XCTAssertEqual((load([text]) as? Dropped.Text)?.value, "https://example.org/x")

        // Text that isn't a link: a Link without one ("That isn't a link." on the queue).
        let words = NSItemProvider(object: "just words" as NSString)
        let d = load([words]) as? Dropped.Text
        XCTAssertNotNil(d)
        XCTAssertNil(d?.value)
    }
    #endif

    func testNothingUsable() {
        let p = NSItemProvider()
        p.registerDataRepresentation(forTypeIdentifier: UTType.pdf.identifier, visibility: .all) { done in
            done(Data(), nil)
            return nil
        }
        XCTAssertEqual(dropContentOf([p]), DropContent.none)
        XCTAssertNil(load([p]))
    }
}
