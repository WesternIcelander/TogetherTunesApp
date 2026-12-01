import XCTest

/// The wide layout's sidebar on an iPad, against a running test server (`tools/testserver.sh`, signed in as alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`; skipped without them; the token is never
/// printed): in portrait and in landscape the sidebar button hides the sidebar, stays reachable at the middle's top
/// leading edge as Show Sidebar and brings it back; ⌃⌘S does the same. The middle keeps its screen throughout, and
/// there is only one sidebar button (the system's toggle is replaced by the frame's).
final class SidebarUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The sidebar runs on an iPad") }
        continueAfterFailure = false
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

    private var sidebarShown: Bool {
        let songs = element("sidebar./songs")
        return songs.exists && songs.isHittable && songs.frame.minX >= 0
    }

    private func sidebarButtons() -> Int {
        app.buttons.matching(NSPredicate(format: "label CONTAINS[c] 'sidebar'")).allElementsBoundByIndex
            .filter { $0.isHittable }.count
    }

    private func checkToggles(_ name: String) {
        let toggle = element("frame.sidebarToggle")
        XCTAssertTrue(element("sidebar./songs").waitForExistence(timeout: 30), "the sidebar")
        XCTAssertTrue(waitFor { self.sidebarShown }, "the sidebar shows")
        XCTAssertTrue(app.navigationBars["All My Songs"].exists || app.staticTexts["All My Songs"].exists)
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.label, "Hide Sidebar")
        XCTAssertEqual(sidebarButtons(), 1, "one sidebar button")
        shot("\(name)-shown")

        // The button hides it; Show Sidebar is reachable at the middle's top leading edge.
        toggle.tap()
        XCTAssertTrue(waitFor { !self.sidebarShown }, "hidden")
        XCTAssertTrue(waitFor { toggle.exists && toggle.isHittable && toggle.label == "Show Sidebar" }, "Show Sidebar")
        let window = app.windows.firstMatch.frame
        XCTAssertLessThan(toggle.frame.midX, window.midX, "at the leading edge")
        XCTAssertGreaterThanOrEqual(toggle.frame.minX, window.minX)
        XCTAssertEqual(sidebarButtons(), 1, "one sidebar button")
        XCTAssertTrue(app.staticTexts["All My Songs"].exists || app.navigationBars["All My Songs"].exists, "the middle stays")
        shot("\(name)-hidden")
        toggle.tap()
        XCTAssertTrue(waitFor { self.sidebarShown }, "back")
        XCTAssertTrue(waitFor { toggle.label == "Hide Sidebar" })

        // ⌃⌘S (Toggle Sidebar), twice. The simulator drops the first key press after the app's launch, so a Shift
        // press goes first.
        app.typeKey(XCUIKeyboardKey.shift.rawValue, modifierFlags: [])
        Thread.sleep(forTimeInterval: 1)
        XCTAssertTrue(sidebarShown)
        app.typeKey("s", modifierFlags: [.control, .command])
        if !waitFor(10, { !self.sidebarShown }) { tree(); XCTFail("⌃⌘S hides it") }
        app.typeKey("s", modifierFlags: [.control, .command])
        XCTAssertTrue(waitFor { self.sidebarShown }, "⌃⌘S shows it")
        XCTAssertTrue(app.staticTexts["All My Songs"].exists || app.navigationBars["All My Songs"].exists, "the middle stays")
    }

    func testSidebarHidesAndComesBackInPortrait() {
        XCUIDevice.shared.orientation = .portrait
        checkToggles("portrait")
    }

    func testSidebarHidesAndComesBackInLandscape() {
        XCUIDevice.shared.orientation = .landscapeLeft
        checkToggles("landscape")
    }
}
