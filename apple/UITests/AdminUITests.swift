import XCTest

/// Administration against a running test server (`tools/testserver.sh`), signed in as the fixture's alice (an admin)
/// with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without; the token is never
/// printed). On an iPhone (narrow: the Account tab's screen, the sections in a menu, a user's panel in place of the
/// list) and an iPad (wide: the sections beside the open one, the users `Table` with the panel beside it): a user is
/// created through the form, disabled (asked), and deleted with the username typed (wrong, then right); Roles lists the
/// fixture's roles; the Audit log's action field suggests actions and filters by one; Settings shows the storage and
/// online video service boxes and Save settings says nothing changed; a card image is uploaded (the app "picks" the
/// PNG named in `TT_UITEST_ADMIN_FILE`) and deleted (asked); Jobs shows the encode jobs.
final class AdminUITests: XCTestCase {
    private var app: XCUIApplication!
    private var base = ""
    private var token = ""

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let b = env["TT_UITEST_BASE_URL"], !b.isEmpty, let t = env["TT_UITEST_TOKEN"], !t.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        base = b
        token = t
        continueAfterFailure = false
    }

    /// A request to the test server as alice: the status and the JSON body.
    private func request(_ method: String, _ path: String, body: String? = nil) throws -> (Int, [String: Any]) {
        var r = URLRequest(url: try XCTUnwrap(URL(string: base + path)))
        r.httpMethod = method
        r.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        if let body {
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
            r.httpBody = Data(body.utf8)
        }
        let done = DispatchSemaphore(value: 0)
        var status = 0
        var json: [String: Any] = [:]
        URLSession.shared.dataTask(with: r) { data, response, _ in
            status = (response as? HTTPURLResponse)?.statusCode ?? 0
            json = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] } ?? [:]
            done.signal()
        }.resume()
        _ = done.wait(timeout: .now() + 15)
        return (status, json)
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private var phone: Bool { UIDevice.current.userInterfaceIdiom == .phone }
    private var idiom: String { phone ? "iphone" : "ipad" }
    /// The sections are in a menu at the form's top (the iPhone; set once Administration shows).
    private var narrow = true

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = "\(idiom)-admin-\(name)"
        a.lifetime = .keepAlways
        add(a)
    }

    /// Types `text` into `field` once it has the keyboard focus: a tap right after the previous field's typing may
    /// not move the focus yet (the iPad once failed with "Neither element nor any descendant has keyboard focus"), so
    /// it waits for the focus and taps again if it didn't come.
    private func type(_ text: String, into field: XCUIElement) {
        let focused = { (field.value(forKey: "hasKeyboardFocus") as? Bool) == true }
        for _ in 0..<3 where !focused() {
            field.tap()
            if waitFor(3, focused) { break }
        }
        XCTAssertTrue(focused(), "the field has the keyboard focus")
        field.typeText(text)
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

    /// Scrolls `within` (the app by default) in small drags until `id` is on screen clear of the bars (forms draw
    /// their rows lazily; a row under the mini player or the tab bar is "hittable" but a tap there lands on the bar),
    /// down the page unless the row is above the screen.
    @discardableResult
    private func scrollTo(_ id: String, within: XCUIElement? = nil, up: Bool = false) -> XCUIElement {
        let e = element(id)
        var tries = 0
        while !clear(e) && tries < 30 {
            let area = within ?? app.windows.firstMatch
            let goUp = e.exists ? e.frame.midY < area.frame.midY : up
            let from = area.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.35 : 0.6))
            let to = area.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.6 : 0.35))
            from.press(forDuration: 0.05, thenDragTo: to)
            tries += 1
        }
        return e
    }

    /// Scrolls back to the top until `id` is on screen clear of the bars.
    @discardableResult
    private func scrollBackTo(_ id: String) -> XCUIElement { scrollTo(id, up: true) }

    /// Whether `e` is on screen between the navigation bar and the mini player / tab bar.
    private func clear(_ e: XCUIElement) -> Bool {
        guard e.exists, e.isHittable else { return false }
        let mini = element("mini.player")
        let window = app.windows.firstMatch.frame
        let bottom = mini.exists ? mini.frame.minY : window.maxY - (phone ? 150 : 90)
        let bar = app.navigationBars.firstMatch
        let top = bar.exists ? bar.frame.maxY : window.minY
        return e.frame.minY >= top && e.frame.maxY <= bottom
    }

    /// Opens a section: the menu at the form's top (narrow) or the list beside it (wide).
    private func openSection(_ name: String, _ label: String) {
        if narrow {
            scrollBackTo("admin.tabs").tap()
            let item = app.buttons[label].firstMatch
            XCTAssertTrue(item.waitForExistence(timeout: 5), "the menu's \(label)")
            item.tap()
        } else {
            let tab = element("admin.tab." + name)
            XCTAssertTrue(tab.waitForExistence(timeout: 10), "the \(label) section")
            tab.tap()
        }
    }

    /// The area that scrolls the users (the wide page beside the panel, or the narrow form).
    private var usersArea: XCUIElement { element("admin.users") }

    func testAdministration() throws {
        // A card image to "pick": a 1280×720 PNG.
        let file = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("card-\(UUID().uuidString).png")
        let image = UIGraphicsImageRenderer(size: CGSize(width: 1280, height: 720), format: {
            let f = UIGraphicsImageRendererFormat()
            f.scale = 1
            return f
        }()).image { ctx in
            UIColor.systemTeal.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 1280, height: 720))
        }
        try XCTUnwrap(image.pngData()).write(to: file)
        addTeardownBlock { try? FileManager.default.removeItem(at: file) }
        let (_, cards) = try request("GET", "/api/admin/cards")
        let screen = try XCTUnwrap(((cards["screens"] as? [[String: Any]])?.first)?["screen"] as? String, "a card screen")
        addTeardownBlock { [weak self] in _ = try? self?.request("DELETE", "/api/admin/cards/\(screen)") }
        let (_, roles) = try request("GET", "/api/admin/roles")
        let roleId = try XCTUnwrap(((roles["items"] as? [[String: Any]])?.first)?["id"] as? String, "a role")

        // The iPad in landscape: the middle is wide enough for the sections beside the open one (in portrait, with the
        // sidebar and the right panel, it gets the narrow form, as the iPhone does).
        if !phone {
            XCUIDevice.shared.orientation = .landscapeLeft
            addTeardownBlock { XCUIDevice.shared.orientation = .portrait }
        }
        app = XCUIApplication()
        app.launchEnvironment["TT_UITEST_ADMIN_FILE"] = file.path
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/admin/"])

        // ---- Users ----
        XCTAssertTrue(element("admin.users.search").waitForExistence(timeout: 25), "Administration opens on Users")
        narrow = phone
        if !narrow {
            XCTAssertTrue(element("admin.tab.USERS").exists, "the sections beside it")
            XCTAssertTrue(element("admin.users.table").waitForExistence(timeout: 10), "the users table")
        } else {
            XCTAssertTrue(element("admin.tabs").exists, "the sections' menu")
        }
        XCTAssertTrue(waitFor { self.app.staticTexts["bob"].exists }, "the fixture's bob")
        shot("users")

        // Create a user: their panel opens.
        let name = "uiadm" + String(Int(Date().timeIntervalSince1970) % 100000)
        let username = scrollTo("admin.users.create.username", within: usersArea)
        type(name, into: username)
        let password = scrollTo("admin.users.create.password", within: usersArea)
        type("correct horse battery", into: password)
        scrollTo("admin.users.create.go", within: usersArea).tap()
        let title = element("admin.user.panel.title")
        XCTAssertTrue(title.waitForExistence(timeout: 15), "the new user's panel")
        XCTAssertEqual(title.label, name)
        let panelArea = element("admin.user.panel").exists ? element("admin.user.panel") : usersArea
        if narrow { XCTAssertTrue(element("admin.user.back").exists, "All users in place of the list") }
        shot("panel")

        // Disable (asked), then the button offers Enable.
        scrollTo("admin.user.disable", within: panelArea).tap()
        let disable = app.alerts.buttons["Disable"].firstMatch
        XCTAssertTrue(disable.waitForExistence(timeout: 5), "Disable is asked")
        disable.tap()
        XCTAssertTrue(waitFor { self.element("admin.user.disable").label == "Enable account" }, "disabled")

        // Delete user…: the username typed, wrong first.
        scrollTo("admin.user.delete", within: panelArea).tap()
        let field = element("admin.user.delete.field")
        XCTAssertTrue(field.waitForExistence(timeout: 5), "the delete question")
        field.tap()
        field.typeText("nobody")
        element("admin.user.delete.ok").tap()
        XCTAssertTrue(element("admin.user.delete.error").waitForExistence(timeout: 5), "a wrong name is refused")
        field.tap()
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 6) + name)
        element("admin.user.delete.ok").tap()
        let notice = element("admin.users.notice")
        XCTAssertTrue(waitFor { self.scrollBackTo("admin.users.notice").exists }, "the notice")
        XCTAssertTrue(notice.label.contains(name), "Deleted \(name): \(notice.label)")
        XCTAssertFalse(element("admin.user.panel.title").exists, "the panel closed")

        // ---- Roles ----
        openSection("ROLES", "Roles")
        XCTAssertTrue(element("admin.role." + roleId).waitForExistence(timeout: 10), "the fixture's roles")
        shot("roles")

        // ---- Audit log ----
        openSection("AUDIT", "Audit log")
        let action = element("admin.audit.action")
        XCTAssertTrue(action.waitForExistence(timeout: 10), "the audit log")
        action.tap()
        action.typeText("admin.user")
        let suggestion = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'admin.audit.suggest.'")).firstMatch
        XCTAssertTrue(suggestion.waitForExistence(timeout: 5), "actions are suggested")
        let picked = suggestion.label
        suggestion.tap()
        XCTAssertTrue(waitFor { (self.element("admin.audit.action").value as? String) == picked }, "the suggestion fills the field")
        XCTAssertTrue(waitFor {
            self.element("admin.audit.empty").exists || self.app.descendants(matching: .any)
                .matching(NSPredicate(format: "identifier BEGINSWITH 'admin.audit.row.'")).count > 0
        }, "the filtered entries")
        shot("audit")
        if narrow { app.swipeDown() }

        // ---- Settings ----
        openSection("SETTINGS", "Settings")
        XCTAssertTrue(element("admin.storage.line").waitForExistence(timeout: 15), "the storage box")
        XCTAssertTrue(element("admin.service.status").exists, "the online video service box")
        shot("settings")
        scrollTo("admin.settings.save").tap()
        XCTAssertTrue(waitFor { self.element("admin.settings.notice").exists }, "Save settings answers")
        XCTAssertEqual(element("admin.settings.notice").label, "Nothing changed.")

        // ---- Card images ----
        openSection("CARDS", "Card images")
        let upload = element("admin.card.\(screen).upload")
        XCTAssertTrue(upload.waitForExistence(timeout: 10), "the card screens")
        scrollTo("admin.card.\(screen).upload").tap()
        let delete = element("admin.card.\(screen).delete")
        XCTAssertTrue(waitFor(20) { delete.exists }, "the card is uploaded")
        XCTAssertTrue(element("admin.card.\(screen).image").exists, "its preview")
        shot("cards")
        scrollTo("admin.card.\(screen).delete").tap()
        let ok = app.alerts.buttons["Delete"].firstMatch
        XCTAssertTrue(ok.waitForExistence(timeout: 5), "Delete is asked")
        ok.tap()
        XCTAssertTrue(waitFor { !self.element("admin.card.\(screen).delete").exists }, "the card is deleted")

        // ---- Jobs ----
        openSection("JOBS", "Jobs")
        XCTAssertTrue(element("encodes.intro").waitForExistence(timeout: 10), "the encode jobs")
        XCTAssertTrue(waitFor { !self.element("encodes.active.loading").exists }, "loaded")
        shot("jobs")
    }
}
