import XCTest

/// Drag and drop in the wide layout on an iPad (AppDrag.swift, on the shared `DragDrop`), against a running test
/// server (`tools/testserver.sh`, signed in as alice; skipped without one): a song dragged from the table onto a
/// sidebar playlist is added to it; a song dragged onto the queue's empty Requests is requested (it plays at once
/// when nothing is playing), and that request's row dragged out of the panel onto the playlist is added there too. Files and links from other apps can't be
/// dragged in by a UI test (AppDragTests reads them from item providers), and drops on the iPad's table rows don't
/// reach the app (the iPad's own playlists reorder with Select's handles, PlaylistUITests).
final class DragDropUITests: XCTestCase {
    private var app: XCUIApplication!

    private func launch(_ link: String) throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("Drag and drop is in the wide layout (iPad)") }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", link])
        XCUIDevice.shared.orientation = .landscapeLeft
    }

    override func tearDown() {
        XCUIDevice.shared.orientation = .portrait
        super.tearDown()
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func prefixed(_ prefix: String) -> XCUIElementQuery {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix))
    }

    private func playlistRow(_ name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'sidebar.playlist.' AND label == %@", name)).firstMatch
    }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func tree(_ name: String) {
        let a = XCTAttachment(string: app.debugDescription)
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func waitFor(_ timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// A long press on `from` (the drag lifts), then a slow move onto `to`, held there before letting go.
    private func drag(_ from: XCUIElement, to: XCUIElement) {
        from.press(forDuration: 1.0, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
    }

    /// Waits for the list's notice to read `text`.
    private func expectNotice(_ text: String) {
        let notice = element("list.notice")
        if !waitFor { notice.exists && notice.label == text } {
            tree("notice")
            XCTFail("the notice \(text); now: \(notice.exists ? notice.label : "none")")
        }
    }

    func testASongDraggedOntoASidebarPlaylist() throws {
        try launch("/songs")
        let fixture = playlistRow("Test Playlist")
        XCTAssertTrue(fixture.waitForExistence(timeout: 30), "the fixture's playlist in the sidebar")
        let song = prefixed("list.title.").firstMatch
        XCTAssertTrue(song.waitForExistence(timeout: 15), "All My Songs' rows")
        shot("before")
        drag(song, to: fixture)
        expectNotice("1 song added to Test Playlist.")
        shot("added-to-playlist")
    }

    func testASongDraggedOntoTheQueueAndOutOfIt() throws {
        try launch("/rooms/testroom")
        XCTAssertTrue(element("rv.leave").waitForExistence(timeout: 30), "in the room")
        app.segmentedControls["sidebar.tabs"].buttons["Library"].tap()
        let songs = element("sidebar./songs")
        XCTAssertTrue(songs.waitForExistence(timeout: 10))
        songs.tap()
        let tabs = app.segmentedControls["panel.tabs"]
        XCTAssertTrue(tabs.waitForExistence(timeout: 10), "the right panel")
        tabs.buttons["Queue"].tap()
        let empty = element("panel.requests.empty")
        guard empty.waitForExistence(timeout: 10) else { throw XCTSkip("The room's Requests aren't empty") }
        let song = prefixed("list.title.").firstMatch
        XCTAssertTrue(song.waitForExistence(timeout: 15), "All My Songs' rows")
        let title = song.label.components(separatedBy: ", ")[0]

        // Onto the empty Requests: requested (with nothing playing it starts playing at once: Now Playing).
        drag(song, to: empty)
        let request = app.descendants(matching: .any)
            .matching(NSPredicate(format: "(identifier BEGINSWITH 'entry.open.q:' OR identifier BEGINSWITH 'entry.open.now:') AND label BEGINSWITH %@", title)).firstMatch
        if !request.waitForExistence(timeout: 15) {
            tree("request")
            XCTFail("the request of \(title)")
        }
        shot("requested")
        let key = String(request.identifier.dropFirst("entry.open.".count))

        // The request dragged out of the panel onto a sidebar playlist: added there (the notice on the list shown).
        let fixture = playlistRow("Test Playlist")
        XCTAssertTrue(fixture.waitForExistence(timeout: 10))
        drag(request, to: fixture)
        expectNotice("1 song added to Test Playlist.")
        shot("queue-row-to-playlist")

        // Removed again, or skipped while it plays.
        let remove = element("entry.remove." + key)
        let skip = element("entry.skip." + key)
        if remove.exists {
            remove.tap()
        } else if skip.exists {
            skip.tap()
        }
        XCTAssertTrue(waitFor { !self.element("entry.open." + key).exists }, "the request goes again")
    }
}
