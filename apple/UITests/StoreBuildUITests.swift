import XCTest

/// The store build (PLAN.md A12, "Store builds without fetching from links") against a running test server
/// (`tools/testserver.sh`), signed in as the fixture's alice (an admin, who may import links) with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` and `TEST_RUNNER_TT_UITEST_SONG`; skipped without
/// them. Built with `APP_STORE` (`tools/ios-uitests.sh --store`) it checks that none of the link features shows: no
/// "+ Add from link" on All My Songs, no Search online among the suggestions, no Source line or Open in browser on an
/// item's page, no Request Link in a room. Built without it (every other build) the same places have them, so the
/// test shows it looks where they are.
final class StoreBuildUITests: XCTestCase {
    private var app: XCUIApplication!

    #if APP_STORE
    private let store = true
    #else
    private let store = false
    #endif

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

    private var wide: Bool { UIDevice.current.userInterfaceIdiom == .pad }
    private var idiom: String { wide ? "ipad" : "iphone" }
    private var build: String { store ? "store" : "full" }

    /// Any element whose label is exactly `label`.
    private func labelled(_ label: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
    }

    func testAllMySongsHasAddFromLinkOnlyOutsideTheStoreBuild() throws {
        try launch("/songs")
        let titles = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'list.title.'"))
        XCTAssertTrue(waitFor(30) { titles.count > 0 }, "All My Songs loaded")
        if store {
            XCTAssertFalse(element("list.addLink").exists, "no + Add from link")
            XCTAssertFalse(labelled("+ Add from link").exists)
        } else {
            XCTAssertTrue(element("list.addLink").waitForExistence(timeout: 10), "+ Add from link")
        }
        shot("\(idiom)-\(build)-songs")
    }

    func testTheSuggestionsHaveSearchOnlineOnlyOutsideTheStoreBuild() throws {
        try launch(wide ? "/songs" : "/search")
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30), "the search field")
        field.tap()
        field.typeText("Test Tone")
        let row = wide ? labelled("Test Tone Plain") : element("search.drop.row.0")
        XCTAssertTrue(row.waitForExistence(timeout: 15), "the library results")
        let online = wide ? labelled("Search online") : element("search.drop.online")
        if store {
            XCTAssertFalse(online.exists, "no Search online")
        } else {
            XCTAssertTrue(online.exists, "Search online")
        }
        shot("\(idiom)-\(build)-suggestions")
    }

    func testAnItemsPageShowsItsSourceOnlyOutsideTheStoreBuild() throws {
        guard let id = ProcessInfo.processInfo.environment["TT_UITEST_SONG"], !id.isEmpty else {
            throw XCTSkip("No TT_UITEST_SONG")
        }
        try launch("/items/" + id)
        XCTAssertTrue(element("item.cover").waitForExistence(timeout: 30), "the page loads")
        let kind = element("item.field.Kind")
        XCTAssertTrue(kind.waitForExistence(timeout: 10), "the details")
        if store {
            XCTAssertFalse(element("item.field.Source").exists, "no Source line")
        } else {
            XCTAssertTrue(element("item.field.Source").exists, "the Source line (an upload's)")
        }
        // The fixture's items are uploads: no Open in browser in either build.
        XCTAssertFalse(element("item.openInBrowser").exists)
        shot("\(idiom)-\(build)-item")
    }

    func testARoomHasRequestLinkOnlyOutsideTheStoreBuild() throws {
        try launch("/rooms/testroom")
        XCTAssertTrue(waitFor(30) { self.element("rv.leave").exists || self.element("narrow.leave").exists }, "the room view")
        XCTAssertTrue(waitFor { self.element("rv.card").exists || self.element("rv.video").exists }, "the video area")
        let field = element("rv.requestLink.field")
        // On an iPhone the request parts are further down This Room's list: small drags until it shows or the end.
        let list = element("narrow.list")
        var drags = 0
        while !wide && !field.exists && list.exists && drags < 8 {
            let from = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -150)))
            drags += 1
        }
        if store {
            XCTAssertFalse(field.exists, "no Request Link")
            XCTAssertFalse(labelled("Request Link").exists)
        } else {
            XCTAssertTrue(field.exists, "Request Link")
        }
        shot("\(idiom)-\(build)-room")
    }
}
