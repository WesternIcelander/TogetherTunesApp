import XCTest

/// Manage Room against a running test server (`tools/testserver.sh`), signed in as the fixture's alice (owner of its
/// Test Room) with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the token is
/// never printed). On an iPad (wide: the name in the page) and an iPhone (narrow: the large title, the Room tab's
/// sub-tabs): the role line and Back to the room; Settings: a switch saved ("Saved.") and put back, Delete room's
/// question cancelled; Members: bob added by username, his time out's minutes checked in the sheet and cancelled, his
/// Remove; Bans: the empty text; Outputs: MP3 turned on, its URL copied ("Copied.") with Share beside it, then removed
/// after its question. Everything is put back.
final class ManageRoomUITests: XCTestCase {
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

    private var wide: Bool { UIDevice.current.userInterfaceIdiom == .pad }
    private var idiom: String { wide ? "ipad" : "iphone" }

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
    private func waitFor(_ timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// Scrolls the page in small drags until `id` is on screen clear of the bars (a form's rows are made as they
    /// scroll in), up when it is above the screen or `up`.
    @discardableResult
    private func scrollTo(_ id: String, up: Bool = false) -> XCUIElement {
        let e = element(id)
        var tries = 0
        while !clear(e) && tries < 30 {
            let page = element("manage.page")
            let goUp = e.exists ? e.frame.midY < page.frame.midY : up
            let from = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.35 : 0.6))
            let to = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.6 : 0.35))
            from.press(forDuration: 0.05, thenDragTo: to)
            tries += 1
        }
        if !clear(e) { tree() }
        return e
    }

    /// Whether `e` is on screen between the navigation bar and the mini player / tab bar.
    private func clear(_ e: XCUIElement) -> Bool {
        guard e.exists, e.isHittable else { return false }
        let mini = element("mini.player")
        let bottom = mini.exists ? mini.frame.minY : app.windows.firstMatch.frame.maxY - (wide ? 90 : 150)
        let top = app.navigationBars.firstMatch.exists ? app.navigationBars.firstMatch.frame.maxY : 0
        return e.frame.minY >= top && e.frame.maxY <= bottom
    }

    private func tab(_ label: String) {
        let tabs = app.segmentedControls["manage.tabs"]
        if !clear(tabs) { scrollTo("manage.tabs", up: true) }
        tabs.buttons[label].tap()
    }

    private func switchValue(_ s: XCUIElement) -> String { (s.value as? String) ?? "" }

    func testManageRoomTabs() throws {
        try launch("/rooms/testroom/manage")
        let tabs = app.segmentedControls["manage.tabs"]
        if !tabs.waitForExistence(timeout: 30) {
            tree()
            XCTFail("Manage Room's tabs")
        }
        XCTAssertEqual(element("manage.role").label, "You own this room")
        XCTAssertTrue(element("manage.back").exists, "Back to the room")
        if wide {
            XCTAssertTrue(element("manage.title").exists, "the room's name in the page")
            XCTAssertNotEqual(element("manage.title").label, "Manage Room")
        } else {
            XCTAssertTrue(element("narrow.subtabs").exists, "the Room tab's sub-tabs")
            XCTAssertFalse(element("manage.title").exists, "narrow: the name is the large title")
            XCTAssertFalse(app.navigationBars["Manage Room"].exists, "the large title is the room's name")
        }
        XCTAssertTrue(element("manage.field.name").exists)
        sleep(1)
        shot("\(idiom)-manage-settings")

        // Settings: a switch saved, then put back.
        let downvotes = app.switches["manage.setting.allowDownvotes"]
        scrollTo("manage.setting.allowDownvotes")
        let before = switchValue(downvotes)
        downvotes.tap()
        if switchValue(downvotes) == before {
            // The label's part of the row didn't toggle it: the switch itself.
            downvotes.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        }
        XCTAssertTrue(waitFor(5) { self.switchValue(downvotes) != before }, "the switch moved")
        XCTAssertTrue(element("manage.setting.allowDownvotes.default").exists, "its default under it")
        scrollTo("manage.settings.save").tap()
        let saved = element("manage.settings.saved")
        XCTAssertTrue(saved.waitForExistence(timeout: 15), "saved")
        XCTAssertEqual(saved.label, "Saved.")
        shot("\(idiom)-manage-saved")
        scrollTo("manage.setting.allowDownvotes", up: true)
        downvotes.tap()
        if switchValue(downvotes) != before {
            downvotes.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        }
        XCTAssertTrue(waitFor(5) { self.switchValue(downvotes) == before }, "the switch is back")
        scrollTo("manage.settings.save").tap()
        XCTAssertTrue(waitFor(15) { self.element("manage.settings.saved").exists && !self.element("manage.settings.error").exists })

        // Delete room asks; Cancel keeps the room.
        scrollTo("manage.delete.button").tap()
        let alert = app.alerts.firstMatch
        XCTAssertTrue(alert.waitForExistence(timeout: 5), "Delete room's question")
        shot("\(idiom)-manage-delete-question")
        alert.buttons["Cancel"].firstMatch.tap()
        XCTAssertTrue(alert.waitForNonExistence(timeout: 5))
        XCTAssertTrue(element("manage.delete.button").exists, "still here")

        // Members: bob added by username, his time out's minutes checked, then removed.
        tab("Members")
        XCTAssertTrue(prefixed("manage.member.").firstMatch.waitForExistence(timeout: 15), "the members")
        let rowsBefore = prefixed("manage.member.").matching(NSPredicate(format: "identifier ENDSWITH '.role'")).count
        let field = scrollTo("manage.add.username")
        field.tap()
        field.typeText("bob")
        scrollTo("manage.add").tap()
        let roles = prefixed("manage.member.").matching(NSPredicate(format: "identifier ENDSWITH '.role'"))
        XCTAssertTrue(waitFor(15) { roles.count == rowsBefore + 1 }, "bob is a member: \(roles.count) rows")
        let timeOut = prefixed("manage.member.").matching(NSPredicate(format: "identifier ENDSWITH '.timeOut'")).firstMatch
        XCTAssertTrue(timeOut.waitForExistence(timeout: 5), "Time out on bob's row")
        let bobId = String(timeOut.identifier.dropFirst("manage.member.".count).dropLast(".timeOut".count))
        shot("\(idiom)-manage-members")
        scrollTo("manage.member.\(bobId).timeOut").tap()
        let minutes = element("manage.question.input")
        XCTAssertTrue(minutes.waitForExistence(timeout: 5), "the minutes' sheet")
        XCTAssertEqual(minutes.value as? String, "10")
        // The sheet focuses its field: a tap into it would open the edit menu, which takes the next tap (OK).
        if (minutes.value(forKey: "hasKeyboardFocus") as? Bool) != true { minutes.tap() }
        minutes.typeText("x")
        element("manage.question.ok").tap()
        let problem = element("manage.question.error")
        XCTAssertTrue(problem.waitForExistence(timeout: 5), "the minutes are checked")
        XCTAssertEqual(problem.label, "Enter a number of minutes greater than 0.")
        shot("\(idiom)-manage-timeout")
        let cancel = element("manage.question.cancel")
        XCTAssertTrue(cancel.isHittable, "Cancel isn't covered by the keyboard")
        cancel.tap()
        XCTAssertTrue(minutes.waitForNonExistence(timeout: 5))
        XCTAssertFalse(app.alerts.firstMatch.exists)
        scrollTo("manage.member.\(bobId).remove").tap()
        XCTAssertTrue(waitFor(15) { roles.count == rowsBefore }, "bob was removed")

        // Bans: nobody.
        tab("Bans")
        let empty = element("manage.bans.empty")
        XCTAssertTrue(empty.waitForExistence(timeout: 15))
        XCTAssertEqual(empty.label, "Nobody is banned or timed out in this room.")

        // Outputs: MP3 turned on, its URL copied with Share beside it, then removed after the question.
        tab("Outputs")
        let turnOn = element("manage.output.mp3.turnOn")
        let copy = element("manage.copy.mp3.url.copy")
        XCTAssertTrue(waitFor(15) { self.element("manage.outputs.intro").exists }, "the Outputs tab")
        XCTAssertTrue(waitFor(15) { !self.element("manage.outputs.loading").exists }, "the outputs loaded")
        sleep(1)
        shot("\(idiom)-manage-outputs-top")
        scrollTo("manage.output.mp3")
        // The list is lazy: its title can be on screen while its buttons below aren't made yet (the iPad's portrait
        // middle), so it scrolls on until one of them is there.
        var drags = 0
        while !(turnOn.exists || copy.exists) && drags < 10 {
            let page = element("manage.page")
            page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6))
                .press(forDuration: 0.05, thenDragTo: page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35)))
            drags += 1
        }
        if !(turnOn.exists || copy.exists) { tree() }
        XCTAssertTrue(turnOn.exists || copy.exists, "the MP3 output")
        if !copy.exists {
            scrollTo("manage.output.mp3.turnOn").tap()
        }
        XCTAssertTrue(waitFor(15) { copy.exists }, "the MP3 URL")
        scrollTo("manage.copy.mp3.url.copy").tap()
        let copied = element("manage.copy.mp3.url.copied")
        XCTAssertTrue(copied.waitForExistence(timeout: 5))
        XCTAssertEqual(copied.label, "Copied.")
        XCTAssertTrue(element("manage.copy.mp3.url.share").exists, "Share beside Copy")
        XCTAssertTrue(element("manage.copy.mp3.url").label.contains("/"), "the URL")
        shot("\(idiom)-manage-outputs")
        scrollTo("manage.output.mp3.remove").tap()
        let question = app.alerts.firstMatch
        XCTAssertTrue(question.waitForExistence(timeout: 5), "Remove's question")
        XCTAssertTrue(question.label.hasPrefix("Remove the MP3 audio output?"), question.label)
        question.buttons["Remove"].firstMatch.tap()
        XCTAssertTrue(waitFor(15) { !copy.exists }, "removed")
        XCTAssertTrue(scrollTo("manage.output.mp3.turnOn").exists, "Turn on again")
        // The output settings follow the outputs.
        XCTAssertTrue(scrollTo("manage.outputSettings.save").exists, "Save output settings")
        shot("\(idiom)-manage-output-settings")
    }
}
