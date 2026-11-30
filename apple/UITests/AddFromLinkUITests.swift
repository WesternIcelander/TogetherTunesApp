import XCTest

/// Add from link against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the token is never
/// printed). The test server has no video service, so nothing is imported: the sheet (prompt, field, the generic
/// hint, Add enabled only with a link), the server's refusal shown in it with Add usable again, Cancel, the button on
/// All My Songs and Liked Songs (with Add All) and not on Movies. Runs on an iPhone (narrow) and an iPad (wide).
/// The classify sheet needs a new video from the video service and isn't reached here (the shared tests cover it).
final class AddFromLinkUITests: XCTestCase {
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

    private var idiom: String { UIDevice.current.userInterfaceIdiom == .pad ? "ipad" : "iphone" }

    func testTheSheetShowsTheServersRefusalAndCancels() throws {
        try launch("/songs")
        let button = element("list.addLink")
        XCTAssertTrue(button.waitForExistence(timeout: 30), "+ Add from link on All My Songs")
        XCTAssertEqual(button.label, "+ Add from link")
        button.tap()

        let field = app.textFields["addLink.url"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Add from link"].exists, "the sheet's title")
        XCTAssertEqual(element("addLink.prompt").label, "Enter a link:")
        XCTAssertEqual(element("addLink.hint").label, "A link to a song or video.")
        let add = app.buttons["addLink.add"]
        XCTAssertFalse(add.isEnabled, "no link: Add is disabled")
        shot("\(idiom)-addlink-empty")

        // The field takes the focus by itself.
        XCTAssertTrue(waitFor(5) { (field.value(forKey: "hasKeyboardFocus") as? Bool) == true }, "the field is focused")
        field.typeText("not a link")
        XCTAssertTrue(waitFor(5) { add.isEnabled })
        add.tap()
        let error = element("addLink.error")
        XCTAssertTrue(error.waitForExistence(timeout: 30), "the server's refusal shows")
        XCTAssertFalse(error.label.isEmpty)
        XCTAssertTrue(waitFor(5) { add.isEnabled }, "Add can be pressed again")
        XCTAssertFalse(element("addLink.status").exists, "no lookup line after the refusal")
        shot("\(idiom)-addlink-refused")

        app.buttons["addLink.cancel"].tap()
        XCTAssertTrue(waitFor(10) { !field.exists }, "Cancel closes the sheet")
        XCTAssertTrue(button.exists)

        // Opened again: empty, no error.
        button.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        XCTAssertFalse(element("addLink.error").exists)
        XCTAssertFalse(app.buttons["addLink.add"].isEnabled)
        app.buttons["addLink.cancel"].tap()
        XCTAssertTrue(waitFor(10) { !field.exists })
    }

    func testTheButtonIsOnPlaylistsNotOnMovies() throws {
        try launch("/liked")
        let button = element("list.addLink")
        XCTAssertTrue(button.waitForExistence(timeout: 30), "+ Add from link on Liked Songs")
        XCTAssertTrue(element("list.addAll.inOrder").waitForExistence(timeout: 10), "beside Add All")
        XCTAssertLessThan(button.frame.minX, element("list.addAll.inOrder").frame.minX + 1, "first in the row")
        shot("\(idiom)-addlink-liked")
        button.tap()
        let field = app.textFields["addLink.url"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        XCTAssertEqual(element("addLink.prompt").label, "Enter a link:")
        app.buttons["addLink.cancel"].tap()
        XCTAssertTrue(waitFor(10) { !field.exists })

        app.terminate()
        try launch("/movies")
        XCTAssertTrue(waitFor(30) { self.element("list.title.").exists || self.app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'list.title.'")).count > 0 || self.element("list.empty").exists })
        XCTAssertFalse(element("list.addLink").exists, "no button on Movies")
    }
}
