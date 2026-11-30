import XCTest

/// The rooms list, the right panel and the Room tab against a running test server (`tools/testserver.sh`), signed in
/// as the fixture's alice (owner of its Test Room) with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`
/// (skipped without them; the token is never printed). On an iPhone: two songs queued from All My Songs, This Room
/// with Now Playing, the request's vote and ×, the people; the Rooms sub-tab with New Room +, the search, the form's
/// link name check and Create room (the new room is joined); Leave's question cancelled, then answered with fork.
/// On an iPad: the right panel's Room and Recents tabs, the sidebar's Rooms tab with its search and New Room +, the
/// Rooms screen with the rooms' details, and Leave answered with restore ("On your own").
final class RoomsUITests: XCTestCase {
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

    private func type(into field: XCUIElement, _ text: String) {
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        if let value = field.value as? String, !value.isEmpty, value != field.placeholderValue {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: value.count + 2))
        }
        if !text.isEmpty { field.typeText(text) }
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
        return visible()
    }

    func testNarrowThisRoomRoomsNewRoomAndLeave() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The narrow Room tab runs on an iPhone") }
        try launch("/rooms/testroom")
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))

        // Two songs queued from All My Songs (the song menu's Add to Queue while the room is open here).
        app.tabBars.buttons["Library"].tap()
        let songsBar = app.navigationBars["All My Songs"]
        let songsLink = element("narrow.lib./songs")
        let end = Date().addingTimeInterval(15)
        while !songsBar.exists && !songsLink.exists && Date() < end {
            if !app.tabBars.buttons["Library"].isSelected { app.tabBars.buttons["Library"].tap() }
            Thread.sleep(forTimeInterval: 0.5)
        }
        if !songsBar.exists { songsLink.tap() }
        XCTAssertTrue(songsBar.waitForExistence(timeout: 10))
        for i in 1...2 {
            let more = element("list.more.\(i)")
            XCTAssertTrue(more.waitForExistence(timeout: 15))
            more.tap()
            let add = app.buttons["Add to Queue"]
            XCTAssertTrue(add.waitForExistence(timeout: 5))
            add.tap()
            XCTAssertTrue(add.waitForNonExistence(timeout: 5))
            if i == 1 {
                // The fixture's songs are short: pause the first one so it stays Now Playing.
                let play = element("mini.play")
                XCTAssertTrue(play.waitForExistence(timeout: 10))
                // (Paused already when an earlier run left the room paused.)
                if waitFor(5, { play.label == "Pause" }) { play.tap() }
                XCTAssertTrue(waitFor { play.label == "Play" })
            }
            sleep(1)
        }

        // This Room: Now Playing, the request with its vote and ×, the people.
        app.tabBars.buttons["Room"].tap()
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 10))
        // The request parts come first under the video: the queue is further down.
        let list = element("narrow.list")
        _ = waitFor(10) { self.element("narrow.list").exists }
        scrollTo(prefixed("entry.open.now:").firstMatch, in: list)
        if !prefixed("entry.open.now:").firstMatch.waitForExistence(timeout: 20) {
            let a = XCTAttachment(string: app.debugDescription)
            a.name = "tree"
            a.lifetime = .keepAlways
            add(a)
            XCTFail("something plays")
        }
        let vote = prefixed("entry.vote.q:").firstMatch
        scrollTo(vote, in: list)
        XCTAssertTrue(vote.waitForExistence(timeout: 15), "the request has its vote (vote mode)")
        XCTAssertEqual(vote.label, "Vote up")
        shot("this-room-queue")
        let remove = prefixed("entry.remove.q:").firstMatch
        XCTAssertTrue(remove.exists)
        // × each request (earlier runs on the same server may have left some).
        var removed = 0
        // Watched by its id: the list makes rows lazily, so another request may come into it as one goes (the
        // count of × buttons then stays), and the × is scrolled clear of the mini player first.
        while removed < 10, prefixed("entry.remove.q:").firstMatch.exists {
            let button = prefixed("entry.remove.q:").firstMatch
            let id = button.identifier
            let x = element(id)
            scrollTo(x, in: list)
            x.tap()
            XCTAssertTrue(waitFor { !self.element(id).exists }, "the request went")
            removed += 1
        }
        XCTAssertTrue(element("panel.requests.empty").waitForExistence(timeout: 10), "No requests. after ×")
        let person = prefixed("person.user:").firstMatch
        scrollTo(person, in: list)
        XCTAssertTrue(person.waitForExistence(timeout: 10), "alice is in the people")
        XCTAssertTrue(element("panel.presence").exists)
        shot("this-room-people")

        // Rooms: New Room +, the search by the exact link name, the rooms.
        let subtabs = app.segmentedControls["narrow.subtabs"]
        var tries = 0
        while !subtabs.exists && tries < 12 {
            list.swipeDown()
            tries += 1
        }
        subtabs.buttons["Rooms"].tap()
        XCTAssertTrue(element("narrow.rooms.newRoom").waitForExistence(timeout: 10))
        type(into: element("narrow.rooms.search"), "testroom")
        XCTAssertTrue(prefixed("narrow.room.").firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'narrow.room.' AND label CONTAINS 'Test Room'")).firstMatch.exists)
        shot("rooms")

        // New Room +: the Rooms screen with the form; a bad link name is caught while typed; Create room joins.
        element("narrow.rooms.newRoom").tap()
        let name = element("rooms.form.name")
        XCTAssertTrue(name.waitForExistence(timeout: 10))
        type(into: element("rooms.form.slug"), "A")
        XCTAssertTrue(element("rooms.form.slug.error").waitForExistence(timeout: 5))
        type(into: element("rooms.form.slug"), "")
        XCTAssertTrue(element("rooms.form.slug.error").waitForNonExistence(timeout: 5))
        type(into: name, "Phone Room")
        shot("new-room-form")
        element("rooms.form.create").tap()
        XCTAssertTrue(app.navigationBars["Phone Room"].waitForExistence(timeout: 20), "the new room's view")
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 10))
        shot("new-room")

        // Leave: the question; Cancel stays, fork leaves (the room's view then offers Join).
        element("narrow.leave").tap()
        let alert = app.alerts["Leave the room"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        XCTAssertTrue(alert.buttons["Take its song and queue with me"].exists)
        XCTAssertTrue(alert.buttons["Go back to what I was playing before"].exists)
        shot("leave-question")
        alert.buttons["Cancel"].firstMatch.tap()
        XCTAssertTrue(alert.waitForNonExistence(timeout: 5))
        XCTAssertTrue(element("narrow.leave").exists)
        element("narrow.leave").tap()
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["Take its song and queue with me"].firstMatch.tap()
        XCTAssertTrue(element("narrow.join").waitForExistence(timeout: 15), "left: the room's view offers Join")
        shot("left")
    }

    func testWidePanelSidebarRoomsScreenAndLeave() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The wide panel runs on an iPad") }
        try launch("/rooms/testroom")
        // The room's link opens its room view (the right panel hidden); All My Songs brings the panel back.
        XCTAssertTrue(element("rv.leave").waitForExistence(timeout: 30))
        let songs = element("sidebar./songs")
        XCTAssertTrue(songs.waitForExistence(timeout: 10))
        songs.tap()
        XCTAssertTrue(element("panel.leave").waitForExistence(timeout: 10))
        let tabs = app.segmentedControls["panel.tabs"]
        XCTAssertTrue(tabs.exists)
        XCTAssertTrue(element("panel.requests.empty").waitForExistence(timeout: 10) || prefixed("entry.open.q:").firstMatch.exists)
        shot("panel-queue")

        // Room: the presence line and alice; Recents: Now Playing and Earlier.
        tabs.buttons["Room"].tap()
        XCTAssertTrue(prefixed("person.user:").firstMatch.waitForExistence(timeout: 10))
        XCTAssertTrue(element("panel.presence").exists)
        XCTAssertTrue(prefixed("person.letter.").firstMatch.exists || prefixed("person.avatar.").firstMatch.exists)
        shot("panel-room")
        tabs.buttons["Recents"].tap()
        XCTAssertTrue(app.staticTexts["Earlier"].waitForExistence(timeout: 5))
        tabs.buttons["Queue"].tap()

        // The sidebar's Rooms tab: New Room +, the search, the room open here.
        app.segmentedControls["sidebar.tabs"].buttons["Rooms"].tap()
        XCTAssertTrue(element("sidebar.rooms.newRoom").waitForExistence(timeout: 10))
        type(into: element("sidebar.rooms.search"), "testroom")
        XCTAssertTrue(prefixed("sidebar.room:").firstMatch.waitForExistence(timeout: 10))
        shot("sidebar-rooms")

        // New Room +: the Rooms screen with the form and every room's details.
        element("sidebar.rooms.newRoom").tap()
        XCTAssertTrue(element("rooms.form.name").waitForExistence(timeout: 10))
        XCTAssertTrue(element("rooms.form.create").exists)
        let row = prefixed("roomsScreen.room.").firstMatch
        let screen = element("roomsScreen")
        scrollTo(row, in: screen)
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        XCTAssertTrue(row.label.contains("Listening"), "the row: \(row.label)")
        shot("rooms-screen")

        // Leave: restore; the panel is "On your own" without Leave.
        element("panel.leave").tap()
        let alert = app.alerts["Leave the room"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        alert.buttons["Go back to what I was playing before"].firstMatch.tap()
        XCTAssertTrue(element("panel.leave").waitForNonExistence(timeout: 15))
        XCTAssertTrue(app.buttons["On your own"].waitForExistence(timeout: 10))
        shot("alone")
    }
}
