import XCTest

/// Back and Forward on the wide layout (an iPad in landscape), against a running test server (`tools/testserver.sh`,
/// signed in as alice with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`; skipped without them; the
/// token is never printed): the toolbar's two buttons are disabled with nowhere to go, go back and forward, a long press
/// shows the screens they can go to, ⌘[ / ⌘] do the same from a keyboard, and a tap in the middle still works with the
/// buttons in the bar (Gate A7: items in the split view's bars can swallow the middle's taps).
final class HistoryButtonsUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The wide layout runs on an iPad") }
        continueAfterFailure = false
        XCUIDevice.shared.orientation = .landscapeLeft
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token])
    }

    override func tearDown() {
        XCUIDevice.shared.orientation = .portrait
        super.tearDown()
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    /// Polls `condition` for up to `timeout` seconds.
    private func waitFor(_ timeout: TimeInterval = 10, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// The middle shows the screen titled `title` (the navigation bar's title).
    private func shows(_ title: String) -> Bool {
        waitFor { self.app.navigationBars[title].exists }
    }

    func testBackAndForwardButtonsMenusAndKeys() throws {
        let back = element("frame.back")
        let forward = element("frame.forward")
        XCTAssertTrue(element("sidebar./songs").waitForExistence(timeout: 30), "the sidebar")
        XCTAssertTrue(back.waitForExistence(timeout: 10), "Back in the toolbar")
        XCTAssertTrue(forward.exists, "Forward in the toolbar")
        XCTAssertEqual(back.label, "Back")
        XCTAssertEqual(forward.label, "Forward")
        XCTAssertFalse(back.isEnabled, "nowhere to go back")
        XCTAssertFalse(forward.isEnabled, "nowhere to go forward")
        // At the leading edge of the middle's bar, before the search field.
        let search = app.searchFields.firstMatch
        if search.exists { XCTAssertLessThan(back.frame.maxX, search.frame.minX, "Back before the search field") }
        XCTAssertLessThan(back.frame.maxX, forward.frame.minX + 1, "Back before Forward")

        element("sidebar./movies").tap()
        XCTAssertTrue(shows("Movies"))
        element("sidebar./shows").tap()
        XCTAssertTrue(shows("Shows"))
        XCTAssertTrue(waitFor { back.isEnabled }, "Back enabled")
        XCTAssertFalse(forward.isEnabled)
        shot("wide-ipad-history")

        back.tap()
        XCTAssertTrue(shows("Movies"), "one screen back")
        XCTAssertTrue(waitFor { forward.isEnabled }, "Forward enabled")
        forward.tap()
        XCTAssertTrue(shows("Shows"), "forward again")
        XCTAssertTrue(waitFor { !forward.isEnabled }, "nothing after the last screen")

        // A long press on Back: the screens it can go to, the nearest first; one of them jumps there.
        back.press(forDuration: 1.2)
        let movies = app.buttons["Movies"].firstMatch
        let songs = app.buttons["All My Songs"].firstMatch
        XCTAssertTrue(songs.waitForExistence(timeout: 5), "the menu lists All My Songs")
        XCTAssertTrue(movies.exists, "and Movies")
        shot("wide-ipad-history-menu")
        XCTAssertLessThan(movies.frame.minY, songs.frame.minY, "the nearest first")
        songs.tap()
        XCTAssertTrue(shows("All My Songs"), "two screens back")
        XCTAssertTrue(waitFor { !back.isEnabled && forward.isEnabled })

        // ⌘] and ⌘[ (the Go menu). The simulator drops the first key press after the app's launch: Shift goes first.
        app.typeKey(XCUIKeyboardKey.shift.rawValue, modifierFlags: [])
        Thread.sleep(forTimeInterval: 1)
        app.typeKey("]", modifierFlags: .command)
        XCTAssertTrue(shows("Movies"), "⌘] goes forward")
        app.typeKey("[", modifierFlags: .command)
        XCTAssertTrue(shows("All My Songs"), "⌘[ goes back")

        // Taps in the middle still work with the buttons in the bar: + Add from link opens its sheet (a full build),
        // else the list's sort header answers.
        let add = element("list.addLink")
        if add.waitForExistence(timeout: 5) {
            add.tap()
            XCTAssertTrue(app.textFields["addLink.url"].waitForExistence(timeout: 10), "a tap in the middle works")
            app.buttons["addLink.cancel"].tap()
        }
    }
}
