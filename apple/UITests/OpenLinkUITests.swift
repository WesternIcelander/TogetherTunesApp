import XCTest

/// Links into the app (PLAN.md A9) against a running test server (`tools/testserver.sh`), signed in as the fixture's
/// alice with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` and the song `TEST_RUNNER_TT_UITEST_SONG`
/// (skipped without them; the token is never printed): the Rooms tab's Open link (a link to an unknown server is
/// refused with the reason, the song's web URL opens its item page), the item page's Share…, and a `togethertunes://`
/// link that starts the app (`XCUIApplication.open`, iOS 16.4+) shows the item page.
final class OpenLinkUITests: XCTestCase {
    private var app: XCUIApplication!
    private var base = ""
    private var song = ""

    private func launch() throws {
        let env = ProcessInfo.processInfo.environment
        guard let b = env["TT_UITEST_BASE_URL"], !b.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty,
              let s = env["TT_UITEST_SONG"], !s.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN / TT_UITEST_SONG)")
        }
        base = b
        song = s
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/songs"])
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func waitFor(_ timeout: TimeInterval = 10, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// The Rooms tab's Open link: the narrow Room tab (no room open: the room list) or the sidebar's Rooms tab.
    private func openLinkButton() -> XCUIElement {
        if UIDevice.current.userInterfaceIdiom == .phone {
            app.tabBars.buttons["Room"].tap()
            let subtabs = app.segmentedControls["narrow.subtabs"]
            if subtabs.waitForExistence(timeout: 3) { subtabs.buttons["Rooms"].tap() }
            return element("narrow.rooms.openLink")
        }
        let tabs = app.segmentedControls["sidebar.tabs"]
        XCTAssertTrue(tabs.waitForExistence(timeout: 20))
        tabs.buttons["Rooms"].tap()
        return element("sidebar.rooms.openLink")
    }

    func testOpenLinkAndSystemLinks() throws {
        try launch()
        let open = openLinkButton()
        XCTAssertTrue(open.waitForExistence(timeout: 30))
        open.tap()
        let field = element("openLink.field")
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(element("openLink.message").label, "Paste a link to a room or an item, from this server or another one you've added.")

        // Another server: refused with the reason, the sheet stays.
        field.tap()
        field.typeText("https://elsewhere.example/rooms/lounge")
        element("openLink.open").tap()
        XCTAssertTrue(waitFor(5) { self.element("openLink.message").label.contains("elsewhere.example") }, element("openLink.message").label)
        shot("open-link-refused")

        // The song's web URL on this server: its item page.
        // (Cancel and open again: a fresh, empty field.)
        element("openLink.cancel").tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))
        open.tap()
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(element("openLink.message").label, "Paste a link to a room or an item, from this server or another one you've added.")
        field.tap()
        field.typeText(base + "/items/" + song)
        element("openLink.open").tap()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5), "the sheet closed")
        XCTAssertTrue(element("item.action.COPY_LINK").waitForExistence(timeout: 15))
        XCTAssertTrue(app.staticTexts["Test Tone With Cover"].firstMatch.exists, "the song's page")
        shot("open-link-item")

        // The item page's Share… beside Copy link: the system's share sheet.
        let share = element("item.action.SHARE")
        XCTAssertTrue(share.waitForExistence(timeout: 10))
        XCTAssertTrue(element("item.action.COPY_LINK").exists)
        if !share.isHittable { app.swipeUp() }
        share.tap()
        let sheet = app.otherElements["ActivityListView"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 10), "the share sheet")
        shot("share-sheet")
        // Closed: Close on newer systems, else a tap outside / swipe down.
        // (An iPad shows it as a popover: a tap outside closes it.)
        if app.buttons["Close"].exists {
            app.buttons["Close"].tap()
        } else {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5)).tap()
        }
        XCTAssertTrue(sheet.waitForNonExistence(timeout: 10))

        // A togethertunes:// link from another app, the web URL with the app's scheme, starting the app (it is signed in
        // already): the link waits for the server list, then the item page shows.
        guard #available(iOS 16.4, *) else { return }
        let link = base.replacingOccurrences(of: "http://", with: "togethertunes://")
            .replacingOccurrences(of: "https://", with: "togethertunes://") + "/items/" + song
        app.terminate()
        // (No -tokenSignIn / -openLink this time: the link alone decides the screen.)
        app.launchArguments = []
        app.open(URL(string: link)!)
        XCTAssertTrue(element("item.action.COPY_LINK").waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["Test Tone With Cover"].firstMatch.exists, "the song's page")
        shot("system-link-item")
    }
}
