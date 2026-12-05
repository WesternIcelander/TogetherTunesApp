import XCTest

/// The wide layout's right panel (Queue | Recents | Room) on an iPad, against a running test server
/// (`tools/testserver.sh`, signed in as alice with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`;
/// skipped without them; the token is never printed): its top stays put while the middle view's large title shows
/// (the middle's list at its top) and collapses to the inline title (scrolled down), in portrait and in landscape
/// (Siggi, 2026-12-05, iPadOS 26.1: the panel moved down a little with the large title), and its tabs take taps in
/// both states.
final class PanelPositionUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The right panel runs on an iPad") }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/rooms/testroom"])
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

    private func tree() {
        let a = XCTAttachment(string: app.debugDescription)
        a.name = "tree"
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

    /// The panel's tabs' top once it has settled (the same twice in a row).
    private func panelTop() -> CGFloat {
        let tabs = app.segmentedControls["panel.tabs"]
        var last = tabs.frame.minY
        for _ in 0..<8 {
            Thread.sleep(forTimeInterval: 0.4)
            let now = tabs.frame.minY
            if now == last { return now }
            last = now
        }
        return last
    }

    /// The middle's large title (Settings) shows at the top of its list and collapses when the list scrolls
    /// down; the panel's tabs stay where they are in both states, and come back to the same place when it scrolls up.
    private func check(_ name: String) {
        if !element("rv.leave").waitForExistence(timeout: 30) {
            tree()
            XCTFail("the room view")
        }
        // A middle view long enough to scroll (the fixture's song lists are too short): Settings.
        app.segmentedControls["sidebar.tabs"].buttons["Library"].tap()
        XCTAssertTrue(element("sidebar./songs").waitForExistence(timeout: 10))
        element("sidebar./songs").tap()
        let tabs = app.segmentedControls["panel.tabs"]
        XCTAssertTrue(tabs.waitForExistence(timeout: 15), "the right panel")
        element("frame.account").tap()
        let settings = element("account.SETTINGS")
        XCTAssertTrue(settings.waitForExistence(timeout: 10), "Settings in the account menu")
        settings.tap()
        XCTAssertTrue(app.segmentedControls["settings.tabs"].waitForExistence(timeout: 15), "the settings")
        XCTAssertTrue(tabs.waitForExistence(timeout: 10), "the right panel stays")
        // Drags start in the middle, between the sidebar and the panel.
        let window = app.windows.firstMatch
        let sidebar = element("frame.sidebar").frame
        let x = (sidebar.maxX + tabs.frame.minX) / 2
        func point(_ y: CGFloat) -> XCUICoordinate {
            window.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: x, dy: window.frame.height * y))
        }

        let bar = app.navigationBars["Settings"]
        let atTop = panelTop()
        let barAtTop = bar.exists ? bar.frame.height : 0
        shot("\(name)-top")

        // Scroll the middle down: the large title collapses.
        let from = point(0.65)
        from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -300)), withVelocity: .slow,
                   thenHoldForDuration: 0.3)
        let scrolled = panelTop()
        let barScrolled = bar.exists ? bar.frame.height : 0
        shot("\(name)-scrolled")
        if barAtTop > 0 && barScrolled > 0 {
            XCTAssertNotEqual(barAtTop, barScrolled, "the middle's title changed size")
        }
        let note = XCTAttachment(string: "bar \(barAtTop) → \(barScrolled), panel top \(atTop) → \(scrolled)")
        note.name = "\(name)-frames"
        note.lifetime = .keepAlways
        add(note)
        XCTAssertEqual(atTop, scrolled, accuracy: 0.5, "the panel's top stays put while the middle scrolls")
        // Nothing of the middle's bar covers the panel: its tabs take taps.
        tabs.buttons["Recents"].tap()
        XCTAssertTrue(waitFor(5) { tabs.buttons["Recents"].isSelected }, "Recents (scrolled)")

        // Back to the top: the large title again, the panel still in place.
        let back = point(0.4)
        back.press(forDuration: 0.05, thenDragTo: back.withOffset(CGVector(dx: 0, dy: 400)), withVelocity: .fast,
                   thenHoldForDuration: 0.3)
        XCTAssertEqual(panelTop(), atTop, accuracy: 0.5, "the panel's top after scrolling back up")
        tabs.buttons["Queue"].tap()
        XCTAssertTrue(waitFor(5) { tabs.buttons["Queue"].isSelected }, "Queue (large title)")
        XCTAssertEqual(panelTop(), atTop, accuracy: 0.5)
    }

    func testPanelStaysPutInPortrait() {
        XCUIDevice.shared.orientation = .portrait
        check("portrait")
    }

    func testPanelStaysPutInLandscape() {
        XCUIDevice.shared.orientation = .landscapeLeft
        check("landscape")
    }
}
