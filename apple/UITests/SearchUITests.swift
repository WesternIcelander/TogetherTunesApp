import XCTest

/// The search against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the token is never
/// printed). The field's suggestions (the web's dropdown) 1 s after typing: Search online, the library results,
/// See all results; Search online opens the search screen with its **Online results** section; a result opens its
/// item; Return opens the search screen with the library results and the Online results. The test server has no video service, so the online search
/// shows the server's refusal. On an iPhone the Search tab's field, on an iPad the toolbar's.
final class SearchUITests: XCTestCase {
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

    private var idiom: String { UIDevice.current.userInterfaceIdiom == .pad ? "ipad" : "iphone" }

    /// The search field (the navigation bar's on iPhone, the toolbar's on iPad).
    private var field: XCUIElement { app.searchFields.firstMatch }

    /// The search screen's library rows.
    private var listTitles: XCUIElementQuery {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'list.title.'"))
    }

    private func typeQuery(_ text: String) {
        XCTAssertTrue(field.waitForExistence(timeout: 30), "the search field")
        field.tap()
        field.typeText(text)
    }

    /// A suggestion: by its identifier in the Search tab's list (iPhone); the toolbar's suggestions are a menu,
    /// whose items keep only their labels (iPad).
    private func suggestion(_ id: String, _ label: String) -> XCUIElement {
        if UIDevice.current.userInterfaceIdiom == .pad {
            return app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
        }
        return element(id)
    }

    private var start: String { UIDevice.current.userInterfaceIdiom == .pad ? "/songs" : "/search" }

    func testSuggestionsSearchOnline() throws {
        try launch(start)
        typeQuery("Test Tone")

        // 1 s after typing: the library results with Search online at the top and See all results.
        XCTAssertTrue(suggestion("search.drop.row.0", "Test Tone Plain").waitForExistence(timeout: 15), "the library results")
        XCTAssertTrue(suggestion("search.drop.row.1", "Test Tone With Cover").exists, "both test tones")
        XCTAssertTrue(suggestion("search.drop.all", "See all results").exists, "See all results")
        let online = suggestion("search.drop.online", "Search online")
        XCTAssertTrue(online.exists, "Search online for alice")
        shot("\(idiom)-search-suggestions")

        // Search online: the search screen with its Online results (the server's refusal: no video service).
        online.tap()
        XCTAssertTrue(element("online.title").waitForExistence(timeout: 15), "the Online results section")
        XCTAssertTrue(element("online.error").waitForExistence(timeout: 30), "the server's message")
        XCTAssertFalse(element("online.error").label.isEmpty)
        XCTAssertTrue(waitFor(20) { self.listTitles.count >= 2 }, "the library results above")
        shot("\(idiom)-search-online")
    }

    func testASuggestionOpensItsItem() throws {
        try launch(start)
        typeQuery("Test Tone")
        let row = suggestion("search.drop.row.0", "Test Tone Plain")
        XCTAssertTrue(row.waitForExistence(timeout: 15), "the library results")
        // A tap opens its item (after the lists' wait).
        row.tap()
        XCTAssertTrue(element("item.page").waitForExistence(timeout: 15), "the item's page")
        XCTAssertFalse(suggestion("search.drop.all", "See all results").exists, "the suggestions closed")
    }

    func testReturnOpensTheResultsWithOnlineResults() throws {
        try launch(start)
        typeQuery("Test Tone\n")

        // The search screen: the library results, then Online results with the server's refusal.
        XCTAssertTrue(waitFor(20) { self.listTitles.count >= 2 }, "the library results")
        let title = element("online.title")
        XCTAssertTrue(title.waitForExistence(timeout: 15), "the Online results section")
        XCTAssertEqual(title.label, "Online results")
        XCTAssertTrue(element("online.error").waitForExistence(timeout: 30), "the server's message")
        XCTAssertTrue(waitFor(5) { (self.field.value as? String) == "Test Tone" }, "the field shows the query")
        shot("\(idiom)-search-screen")

        // See all results from the suggestions opens the same screen for the new text.
        field.tap()
        if let old = field.value as? String {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: old.count))
        }
        field.typeText("Video")
        let all = suggestion("search.drop.all", "See all results")
        XCTAssertTrue(all.waitForExistence(timeout: 15), "See all results")
        all.tap()
        XCTAssertTrue(waitFor(15) { (self.field.value as? String) == "Video" && self.listTitles.count >= 1 }, "the results for Video")
        XCTAssertTrue(element("online.title").waitForExistence(timeout: 15))
    }
}
