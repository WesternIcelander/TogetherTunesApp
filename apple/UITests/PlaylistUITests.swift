import XCTest

/// The playlists against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the token is never
/// printed). On an iPhone: the Library pane's + New Playlist, Rename… (⋯) and Delete… (⋯, asked first) with
/// their questions, the local autoplay's dots alone, the playlist's header (cover, Add All into the local alone queue), its entries moved in the Select mode's edit mode, and
/// with the fixture room open the autoplay dots. On an iPad: the wide sidebar's rows and ⋯ menu, the table's header,
/// and an entry moved in the Select mode (the list with reorder handles). The table's own row drag isn't driven:
/// XCUITest's synthesized drags don't lift its rows.
final class PlaylistUITests: XCTestCase {
    private var app: XCUIApplication!

    private func launch(_ link: String) throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", link])
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func prefixed(_ prefix: String) -> XCUIElementQuery {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix))
    }

    /// The playlist row labelled `name` (identifier `prefix` + its id).
    private func playlistRow(_ prefix: String, _ name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label == %@", prefix, name)).firstMatch
    }

    private func id(of row: XCUIElement, _ prefix: String) -> String { String(row.identifier.dropFirst(prefix.count)) }

    /// The titles of the list's rows, top to bottom.
    private func titles() -> [String] {
        prefixed("list.title.").allElementsBoundByIndex
            .filter { $0.exists }
            .sorted { $0.frame.minY < $1.frame.minY }
            // The title alone (the list's rows read "title, artist").
            .map { $0.label.components(separatedBy: ", ")[0] }
    }

    /// Polls `condition` for up to `timeout` seconds.
    private func waitFor(_ timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func type(into field: XCUIElement, _ text: String, clear: Bool) {
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        // The question focuses its field: a tap into a focused field opens the edit menu (Paste, once an earlier test
        // copied something), which then takes the next tap (the question's button).
        if (field.value(forKey: "hasKeyboardFocus") as? Bool) != true { field.tap() }
        if clear {
            // The question fills its field in (the current name) as it opens: wait for it, or the new text is
            // typed after the old one.
            func filled() -> String? {
                guard let value = field.value as? String, !value.isEmpty, value != field.placeholderValue else { return nil }
                return value
            }
            let end = Date().addingTimeInterval(5)
            while filled() == nil && Date() < end { Thread.sleep(forTimeInterval: 0.25) }
            if let value = filled() {
                field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: value.count + 2))
            }
        }
        field.typeText(text)
    }

    func testNarrowNewRenameDeleteHeaderAndMove() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The narrow Library pane runs on an iPhone") }
        try launch("/songs")
        let songsBar = app.navigationBars["All My Songs"]
        XCTAssertTrue(songsBar.waitForExistence(timeout: 30))
        songsBar.buttons["Library"].tap()
        let fixture = playlistRow("narrow.playlist.", "Test Playlist")
        XCTAssertTrue(fixture.waitForExistence(timeout: 15))
        XCTAssertTrue(playlistRow("narrow.playlist.", "Liked Songs").exists, "Liked Songs is a playlist row")
        // Alone (the local alone mode): the dots pick the playlists for the local autoplay.
        XCTAssertTrue(prefixed("sidebar.dot.").firstMatch.waitForExistence(timeout: 10), "alone: the local autoplay's dots")
        shot("library")

        // + New Playlist: the name, then the new playlist opens.
        element("sidebar.newPlaylist").tap()
        XCTAssertTrue(app.alerts["Name of the new playlist"].waitForExistence(timeout: 5))
        type(into: app.alerts.textFields.firstMatch, "UI Test List", clear: false)
        shot("new-question")
        app.alerts.buttons["Create"].firstMatch.tap()
        let newBar = app.navigationBars["UI Test List"]
        XCTAssertTrue(newBar.waitForExistence(timeout: 10))
        XCTAssertTrue(element("list.cover").waitForExistence(timeout: 5), "a playlist's header has its cover")
        newBar.buttons.element(boundBy: 0).tap()

        // ⋯ → Rename…: the name to change.
        let created = playlistRow("narrow.playlist.", "UI Test List")
        XCTAssertTrue(created.waitForExistence(timeout: 10))
        let createdId = id(of: created, "narrow.playlist.")
        element("sidebar.more." + createdId).tap()
        XCTAssertTrue(app.buttons["Delete…"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Open"].exists)
        shot("more-menu")
        app.buttons["Rename…"].tap()
        XCTAssertTrue(app.alerts["Rename the playlist"].waitForExistence(timeout: 5))
        type(into: app.alerts.textFields.firstMatch, "UI Renamed", clear: true)
        app.alerts.buttons["Rename"].firstMatch.tap()
        let renamed = playlistRow("narrow.playlist.", "UI Renamed")
        XCTAssertTrue(renamed.waitForExistence(timeout: 10))

        // ⋯ → Delete…: asks first. (Not the long press: on a playlist row, which can also be dragged to move it, the
        // long press leaves UIKit's lift animator running (`UIPacingAnimationForAnimatorsKey` in the animation dump)
        // while the menu shows, so XCUITest waits out its 60 s idle timeout on every action. The menu is the same.)
        element("sidebar.more." + id(of: renamed, "narrow.playlist.")).tap()
        XCTAssertTrue(app.buttons["Delete…"].waitForExistence(timeout: 5))
        shot("more-menu-delete")
        app.buttons["Delete…"].tap()
        let question = app.alerts["Delete the playlist \"UI Renamed\"? The songs stay in your library."]
        XCTAssertTrue(question.waitForExistence(timeout: 5))
        shot("delete-question")
        question.buttons["Delete"].firstMatch.tap()
        XCTAssertTrue(renamed.waitForNonExistence(timeout: 10))

        // The fixture's playlist: the header (cover, summary, Add All) and the entries.
        fixture.tap()
        XCTAssertTrue(app.navigationBars["Test Playlist"].waitForExistence(timeout: 10))
        XCTAssertTrue(element("list.cover").waitForExistence(timeout: 10))
        XCTAssertTrue(element("list.summary").exists)
        XCTAssertTrue(element("list.addAll.inOrder").waitForExistence(timeout: 10))
        XCTAssertTrue(element("list.addAll.shuffled").exists)
        XCTAssertTrue(prefixed("list.title.").firstMatch.waitForExistence(timeout: 10))
        shot("playlist")
        // Add All alone: the songs go into the local alone queue ("N songs added to …").
        element("list.addAll.inOrder").tap()
        expectation(for: NSPredicate(format: "label CONTAINS ' added to '"), evaluatedWith: element("list.notice"))
        waitForExpectations(timeout: 10)
        XCTAssertFalse(element("list.error").exists)

        // Select: the edit mode's reorder handles; the first entry dragged below the third moves there.
        let before = titles()
        XCTAssertGreaterThanOrEqual(before.count, 3)
        element("list.select").tap()
        let handles = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Reorder'"))
        XCTAssertTrue(handles.firstMatch.waitForExistence(timeout: 5), "an own playlist's rows have reorder handles")
        let sorted = handles.allElementsBoundByIndex.sorted { $0.frame.minY < $1.frame.minY }
        shot("edit-mode")
        sorted[0].press(forDuration: 0.6, thenDragTo: sorted[2], withVelocity: .slow, thenHoldForDuration: 0.6)
        let moved = [before[1], before[2], before[0]] + before.dropFirst(3)
        XCTAssertTrue(waitFor { self.titles() == moved }, "the entries' new order: \(titles())")
        shot("moved")
        element("list.select").tap()
    }

    func testNarrowDotsInTheRoomOpenHere() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The narrow Library pane runs on an iPhone") }
        try launch("/rooms/testroom")
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))
        app.tabBars.buttons["Library"].tap()
        let songsBar = app.navigationBars["All My Songs"]
        if songsBar.waitForExistence(timeout: 5) { songsBar.buttons["Library"].tap() }
        let fixture = playlistRow("narrow.playlist.", "Test Playlist")
        XCTAssertTrue(fixture.waitForExistence(timeout: 15))
        let pid = id(of: fixture, "narrow.playlist.")
        let dot = element("sidebar.dot." + pid)
        XCTAssertTrue(dot.waitForExistence(timeout: 15), "a room open here: the dots")
        let label = dot.label
        shot("dots")
        dot.tap()
        let flipped = label.hasPrefix("Use ") ? "Stop using Test Playlist for autoplay" : "Use Test Playlist for autoplay"
        expectation(for: NSPredicate(format: "label == %@", flipped), evaluatedWith: element("sidebar.dot." + pid))
        waitForExpectations(timeout: 10)
        shot("dot-toggled")
        // The menu has the room's choices; toggled back to how it was.
        element("sidebar.more." + pid).tap()
        XCTAssertTrue(app.buttons["Use only this one for autoplay"].waitForExistence(timeout: 5))
        app.buttons[flipped.hasPrefix("Stop") ? "Stop using for autoplay" : "Use for autoplay"].tap()
        expectation(for: NSPredicate(format: "label == %@", label), evaluatedWith: element("sidebar.dot." + pid))
        waitForExpectations(timeout: 10)
    }

    func testWideSidebarMenuAndMove() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The wide sidebar runs on an iPad") }
        try launch("/songs")
        let fixture = playlistRow("sidebar.playlist.", "Test Playlist")
        XCTAssertTrue(fixture.waitForExistence(timeout: 30))
        XCTAssertTrue(element("sidebar.newPlaylist").exists)
        let pid = id(of: fixture, "sidebar.playlist.")
        element("sidebar.more." + pid).tap()
        XCTAssertTrue(app.buttons["Rename…"].waitForExistence(timeout: 5))
        shot("sidebar-menu")
        app.buttons["Open"].tap()
        XCTAssertTrue(element("list.cover").waitForExistence(timeout: 10))
        XCTAssertTrue(element("list.addAll.inOrder").waitForExistence(timeout: 10))
        XCTAssertTrue(prefixed("list.title.").firstMatch.waitForExistence(timeout: 10))
        shot("table")

        // Select: the edit mode's list with reorder handles; the first entry dragged below the third moves there.
        let before = titles()
        XCTAssertGreaterThanOrEqual(before.count, 3)
        element("list.select").tap()
        let handles = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Reorder'"))
        XCTAssertTrue(handles.firstMatch.waitForExistence(timeout: 5), "an own playlist's rows have reorder handles")
        let sorted = handles.allElementsBoundByIndex.sorted { $0.frame.minY < $1.frame.minY }
        shot("edit-mode")
        sorted[0].press(forDuration: 0.6, thenDragTo: sorted[2], withVelocity: .slow, thenHoldForDuration: 0.6)
        let moved = [before[1], before[2], before[0]] + before.dropFirst(3)
        XCTAssertTrue(waitFor { self.titles() == moved }, "the entries' new order: \(titles())")
        shot("moved")
        element("list.select").tap()
        XCTAssertTrue(waitFor { self.app.buttons["Album"].exists }, "the table again")
    }
}
