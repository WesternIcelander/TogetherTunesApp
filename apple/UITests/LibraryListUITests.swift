import XCTest

/// The library lists against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the token is never
/// printed). On an iPhone: the `List` rows, the ⋯ menu's Open, the long-press menu's Copy link, the Select mode with
/// the bar, a swipe action and the Shows overview. On an iPad: the wide `Table`, its sortable headings and the ⋯ menu.
final class LibraryListUITests: XCTestCase {
    private var app: XCUIApplication!

    private func launch(_ link: String) throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-tokenSignIn", base, token, "-openLink", link]
        app.launch()
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    func testNarrowRowsMenusSelectAndShows() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The narrow lists run on an iPhone") }
        try launch("/songs")
        let songsBar = app.navigationBars["All My Songs"]
        XCTAssertTrue(songsBar.waitForExistence(timeout: 30))
        let first = element("list.title.1")
        XCTAssertTrue(first.waitForExistence(timeout: 15))
        shot("songs")

        // ⋯: the song menu (no room open: Open, Copy link, Remove from library…, Select); Open shows the item.
        element("list.more.1").tap()
        let open = app.buttons["Open"]
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Copy link"].exists)
        XCTAssertTrue(app.buttons["Remove from library…"].exists)
        shot("more-menu")
        open.tap()
        XCTAssertTrue(songsBar.waitForNonExistence(timeout: 5), "the item's screen is pushed")
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))

        // Long press: the same menu; Copy link says so.
        XCTAssertTrue(first.waitForExistence(timeout: 15))
        first.press(forDuration: 1.2)
        let copy = app.buttons["Copy link"]
        XCTAssertTrue(copy.waitForExistence(timeout: 5))
        shot("context-menu")
        copy.tap()
        XCTAssertTrue(element("list.notice").waitForExistence(timeout: 5))
        XCTAssertEqual(element("list.notice").label, "Copied.")

        // Select: the edit mode, the bar counts the rows chosen; Cancel ends it.
        element("list.select").tap()
        XCTAssertTrue(element("list.selectCount").waitForExistence(timeout: 5))
        XCTAssertEqual(element("list.selectCount").label, "Tap songs to select them")
        element("list.title.1").tap()
        element("list.title.2").tap()
        XCTAssertEqual(element("list.selectCount").label, "2 selected")
        shot("select")
        element("list.selectCancel").tap()
        XCTAssertTrue(element("list.selectCount").waitForNonExistence(timeout: 5))

        // A swipe from the trailing edge: the menu's removal.
        app.cells.containing(.any, identifier: "list.title.2").firstMatch.swipeLeft()
        XCTAssertTrue(app.buttons["Remove from library…"].waitForExistence(timeout: 5))
        shot("swipe")
        element("list.title.1").tap()

        // A double tap alone (the local alone mode): plays the song now or queues it, by `doubleClickAlone`.
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        element("list.title.3").doubleTap()
        expectation(for: NSPredicate(format: "label BEGINSWITH 'Playing ' OR label CONTAINS ' added to '"), evaluatedWith: element("list.notice"))
        waitForExpectations(timeout: 10)
        XCTAssertFalse(element("list.error").exists)

        // Shows: the overview (the fixture's show) opens its episodes under the seasons.
        songsBar.buttons.element(boundBy: 0).tap()
        let shows = element("narrow.lib./shows")
        XCTAssertTrue(shows.waitForExistence(timeout: 5))
        shows.tap()
        XCTAssertTrue(app.navigationBars["Shows"].waitForExistence(timeout: 5))
        let show = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'list.show.'")).firstMatch
        if show.waitForExistence(timeout: 10) {
            shot("shows")
            show.tap()
            XCTAssertTrue(element("list.backToShows").waitForExistence(timeout: 10))
            XCTAssertTrue(element("list.title.1").waitForExistence(timeout: 10))
            shot("show")
        } else {
            XCTAssertTrue(element("list.empty").exists)
        }
    }

    func testWideTableSortAndMenu() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The wide table runs on an iPad") }
        // Portrait: the narrowest wide middle (the sidebar and the right panel beside it); the table has to fit there.
        XCUIDevice.shared.orientation = .portrait
        try launch("/songs")
        XCTAssertTrue(element("list.title.1").waitForExistence(timeout: 30))
        XCTAssertTrue(app.buttons["Album"].exists, "the table's headings")
        let secondTitle = element("list.title.2").label
        shot("table")

        // The Title heading sorts by title (the server's order), and again the other way.
        app.buttons["Title"].firstMatch.tap()
        let sorted = NSPredicate(format: "label != %@", secondTitle)
        expectation(for: sorted, evaluatedWith: element("list.title.2"))
        waitForExpectations(timeout: 10)
        shot("table-sorted")
        app.buttons["Title"].firstMatch.tap()
        // Back to # (the list's own order) for the next run.
        // (The "#" heading's element spans the whole heading row: tap it where its label is, left of Title.)
        app.buttons["Title"].firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5))
            .withOffset(CGVector(dx: -50, dy: 0)).tap()
        expectation(for: NSPredicate(format: "label == %@", secondTitle), evaluatedWith: element("list.title.2"))
        waitForExpectations(timeout: 10)

        // ⋯ on a row: the song menu.
        element("list.more.1").tap()
        XCTAssertTrue(app.buttons["Copy link"].waitForExistence(timeout: 5))
        shot("table-menu")
        app.buttons["Copy link"].tap()
        XCTAssertTrue(element("list.notice").waitForExistence(timeout: 5))

        // Select: the table's edit mode and the bar.
        element("list.select").tap()
        XCTAssertTrue(element("list.selectCount").waitForExistence(timeout: 5))
        element("list.selectCancel").tap()
        XCTAssertTrue(element("list.selectCount").waitForNonExistence(timeout: 5))
    }
}
