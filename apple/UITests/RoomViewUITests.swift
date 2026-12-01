import XCTest

/// The room view against a running test server (`tools/testserver.sh`), signed in as the fixture's alice (owner of
/// its Test Room) with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the
/// token is never printed). On an iPad: the room's link opens the room view in the middle with the right panel
/// hidden (the video area with the card or the video, Leave, the people, Earlier), the owner's quick output buttons
/// (Turn on .ts, then its Copy link → "Copied."), Request Link refusing something that isn't a link (the text stays),
/// a sidebar list bringing the right panel back and a double tap on its tab heading opening the room view again,
/// then three columns in landscape.
/// On an iPhone: This Room with the video area above the list, Leave, Request Link with its hint, the queue, the
/// people and Earlier under it.
final class RoomViewUITests: XCTestCase {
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

    /// Scrolls `list` up in small steps until `e` is on screen above the mini player (or gives up); whether it is.
    @discardableResult
    private func scrollTo(_ e: XCUIElement, in list: XCUIElement, tries: Int = 16) -> Bool {
        func visible() -> Bool {
            guard e.exists && e.isHittable else { return false }
            let f = e.frame, l = list.frame
            return f.minY >= l.minY && f.maxY <= l.maxY - 130
        }
        var n = 0
        while !visible() && n < tries {
            let from = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: -150)), withVelocity: .slow, thenHoldForDuration: 0.2)
            n += 1
        }
        if !visible() { tree() }
        return visible()
    }

    /// Something that isn't a link: the server refuses it, the reason shows, the text stays for another try.
    private func requestNotALink(in list: XCUIElement?) {
        let field = element("rv.requestLink.field")
        if let list { scrollTo(field, in: list) }
        XCTAssertTrue(field.waitForExistence(timeout: 10), "Request Link")
        XCTAssertEqual(element("rv.requestLink.hint").label, "A link to a song or video.")
        let send = element("rv.requestLink.send")
        XCTAssertFalse(send.isEnabled, "Request waits for a link")
        field.tap()
        field.typeText("not a link")
        XCTAssertTrue(waitFor(5) { send.isEnabled })
        send.tap()
        let status = element("rv.requestLink.status")
        XCTAssertTrue(status.waitForExistence(timeout: 20), "the server's answer")
        XCTAssertTrue(waitFor(20) { !status.label.hasPrefix("Looking up") }, "the lookup ended: \(status.label)")
        XCTAssertFalse(status.label.hasPrefix("Added"), "refused: \(status.label)")
        XCTAssertEqual(field.value as? String, "not a link", "a refused link stays")
    }

    func testWideRoomViewOutputsRequestLinkAndPanel() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The wide room view runs on an iPad") }
        try launch("/rooms/testroom")
        if !element("rv.leave").waitForExistence(timeout: 30) {
            tree()
            XCTFail("the room view")
        }
        // The right panel is hidden in the room view; the video area shows the card or the video.
        XCTAssertFalse(element("panel.tabs").exists)
        XCTAssertFalse(element("panel.leave").exists)
        XCTAssertTrue(waitFor { self.element("rv.card").exists || self.element("rv.video").exists }, "the video area")
        XCTAssertTrue(prefixed("rv.columns.").firstMatch.exists)
        let columns = prefixed("rv.columns.").firstMatch.identifier
        XCTAssertTrue(prefixed("person.user:").firstMatch.waitForExistence(timeout: 10), "the people")
        XCTAssertTrue(app.staticTexts["Earlier"].exists || element("panel.earlier.empty").exists, "Earlier")
        shot("ipad-room-view")

        // The owner's quick output buttons: Turn on .ts, then its Copy link.
        let ts = element("rv.output.ts")
        XCTAssertTrue(ts.waitForExistence(timeout: 15), "the .ts output's button")
        if ts.label.hasPrefix("Turn on") {
            ts.tap()
            XCTAssertTrue(waitFor(15) { ts.exists && ts.label.hasPrefix("Copy") }, "turned on: \(ts.label)")
        }
        ts.tap()
        let outputsStatus = element("rv.outputs.status")
        XCTAssertTrue(outputsStatus.waitForExistence(timeout: 5))
        XCTAssertEqual(outputsStatus.label, "Copied.")
        shot("ipad-outputs")

        requestNotALink(in: nil)
        shot("ipad-request-refused")

        // All My Songs: the right panel is back; a double tap on its tab heading opens the room view again.
        app.segmentedControls["sidebar.tabs"].buttons["Library"].tap()
        let songs = element("sidebar./songs")
        XCTAssertTrue(songs.waitForExistence(timeout: 10))
        songs.tap()
        let tabs = app.segmentedControls["panel.tabs"]
        XCTAssertTrue(tabs.waitForExistence(timeout: 10), "the right panel is back")
        XCTAssertTrue(element("panel.leave").exists)
        XCTAssertFalse(element("rv.leave").exists)
        tabs.buttons["Queue"].doubleTap()
        XCTAssertTrue(element("rv.leave").waitForExistence(timeout: 10), "the room view again")
        XCTAssertFalse(element("panel.tabs").exists)
        XCTAssertEqual(prefixed("rv.columns.").firstMatch.identifier, columns)
        shot("ipad-room-view-again")

        // Landscape: wide enough for three columns (the video | the request parts and the queue | people, Earlier).
        XCUIDevice.shared.orientation = .landscapeLeft
        defer { XCUIDevice.shared.orientation = .portrait }
        XCTAssertTrue(waitFor { self.prefixed("rv.columns.3").firstMatch.exists },
                      "three columns: \(prefixed("rv.columns.").firstMatch.identifier)")
        XCTAssertTrue(element("rv.requestLink.field").exists)
        // The three columns fit the window: the field beside the video, the people beside the field.
        let window = app.windows.firstMatch.frame
        let field = element("rv.requestLink.field").frame
        let person = prefixed("person.user:").firstMatch.frame
        let stage = (element("rv.card").exists ? element("rv.card") : element("rv.video")).frame
        let frames = XCTAttachment(string: "window \(window) stage \(stage) field \(field) person \(person)")
        frames.name = "landscape-frames"
        frames.lifetime = .keepAlways
        add(frames)
        XCTAssertLessThan(stage.maxX, field.minX)
        XCTAssertLessThan(field.maxX, person.minX)
        XCTAssertLessThanOrEqual(person.maxX, window.maxX)
        sleep(2)
        shot("ipad-landscape-three-columns")
    }

    func testNarrowThisRoomVideoAreaAndRequestLink() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The narrow room view runs on an iPhone") }
        try launch("/rooms/testroom")
        if !element("narrow.leave").waitForExistence(timeout: 30) {
            tree()
            XCTFail("This Room")
        }
        // The video area sits above the list (the card for audio or nothing playing, else the video).
        XCTAssertTrue(waitFor { self.element("rv.card").exists || self.element("rv.video").exists }, "the video area")
        let stage = element("rv.card").exists ? element("rv.card") : element("rv.video")
        let list = element("narrow.list")
        XCTAssertLessThan(stage.frame.minY, list.frame.minY, "the video area is above the list")
        shot("iphone-this-room")

        requestNotALink(in: list)
        shot("iphone-request-refused")
        // Scrolling the list puts the keyboard away.
        // (The list scrolls the keyboard away interactively: a drag that doesn't reach the keyboard may only start it
        // going on a busy simulator, so up to three drags.)
        // (Once it has slid off, the accessibility tree can keep the keyboard element a while, below the screen:
        // count it as gone when no part of it is on screen.)
        func keyboardShown() -> Bool {
            guard app.keyboards.count > 0 else { return false }
            let k = app.keyboards.firstMatch.frame
            return !k.isEmpty && k.minY < app.frame.maxY - 1
        }
        var drags = 0
        while keyboardShown() && drags < 3 {
            let from = list.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.2))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: 200)))
            drags += 1
            _ = waitFor(5) { !keyboardShown() }
        }
        XCTAssertFalse(keyboardShown(), "the keyboard went")

        // Under it: the queue, the people and Earlier; the video area stays where it was.
        let top = stage.frame.minY
        XCTAssertTrue(scrollTo(list.staticTexts["Now Playing"], in: list), "Now Playing")
        XCTAssertTrue(scrollTo(list.staticTexts["Requests"], in: list), "Requests")
        let person = prefixed("person.user:").firstMatch
        XCTAssertTrue(scrollTo(person, in: list), "alice is in the people")
        let earlier = list.staticTexts["Earlier"]
        XCTAssertTrue(scrollTo(earlier, in: list), "Earlier")
        XCTAssertEqual(stage.frame.minY, top, accuracy: 1, "the video area doesn't scroll")
        shot("iphone-people-earlier")
    }
}
