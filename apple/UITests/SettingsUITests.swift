import XCTest

/// The user settings against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without; the token is never printed). On
/// an iPhone (narrow: the Account tab's screen) and an iPad (wide: the middle):
/// - Preferences: Appearance → Dark Mode turns the app dark at once and is saved (`GET /api/me/settings`);
/// - Account: Change picture… opens the crop sheet with its circle preview (the photo picker can't be driven, so the app
///   "picks" the picture in `TT_UITEST_AVATAR_FILE`), Save uploads it (`GET /api/me` has an `avatarUrl`) and the
///   picture shows in the settings and on the account button / the Account tab; Remove picture puts the letter back;
/// - Sessions: this device's session is marked; Invites: a new invite's link shows once and it can be revoked.
/// The theme and the picture are put back afterwards.
final class SettingsUITests: XCTestCase {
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
        addTeardownBlock { [weak self] in
            guard let self else { return }
            _ = try? self.request("PATCH", "/api/me/settings", body: #"{"theme":"system"}"#)
            _ = try? self.request("DELETE", "/api/me/avatar")
        }
        // A 300×200 picture (red left, blue right) for the app to "pick".
        let file = URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("avatar-\(UUID().uuidString).png")
        let image = UIGraphicsImageRenderer(size: CGSize(width: 300, height: 200), format: {
            let f = UIGraphicsImageRendererFormat()
            f.scale = 1
            return f
        }()).image { ctx in
            UIColor.red.setFill()
            ctx.fill(CGRect(x: 0, y: 0, width: 150, height: 200))
            UIColor.blue.setFill()
            ctx.fill(CGRect(x: 150, y: 0, width: 150, height: 200))
        }
        try XCTUnwrap(image.pngData()).write(to: file)
        addTeardownBlock { try? FileManager.default.removeItem(at: file) }
        app = XCUIApplication()
        app.launchEnvironment["TT_UITEST_AVATAR_FILE"] = file.path
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/account/"])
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

    private var narrow: Bool { UIDevice.current.userInterfaceIdiom == .phone }
    private var idiom: String { narrow ? "iphone" : "ipad" }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = "\(idiom)-\(name)"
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

    /// Scrolls the settings' form until `e` is on screen.
    private func scrollTo(_ e: XCUIElement, up: Bool = false) {
        var n = 0
        while (!e.exists || !e.isHittable) && n < 12 {
            if up { app.swipeDown() } else { app.swipeUp() }
            n += 1
        }
    }

    private func tab(_ label: String) {
        let tabs = app.segmentedControls["settings.tabs"]
        if !tabs.isHittable { scrollTo(tabs, up: true) }
        tabs.buttons[label].tap()
    }

    /// The brightness of the screenshot's pixel at the middle of `e` (0 black … 255 white).
    private func brightness(around e: XCUIElement) -> CGFloat {
        let shot = app.screenshot().image
        guard let cg = shot.cgImage else { return -1 }
        let scale = shot.scale
        let x = Int((e.frame.minX - 6) * scale), y = Int(e.frame.midY * scale)
        var px = [UInt8](repeating: 0, count: 4)
        let ctx = CGContext(data: &px, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(),
                            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
        ctx.draw(cg, in: CGRect(x: -x, y: y - cg.height + 1, width: cg.width, height: cg.height))
        return (CGFloat(px[0]) + CGFloat(px[1]) + CGFloat(px[2])) / 3
    }

    func testPreferencesAccountSessionsAndInvites() throws {
        let tabs = app.segmentedControls["settings.tabs"]
        XCTAssertTrue(tabs.waitForExistence(timeout: 30), "the settings' tabs")
        XCTAssertTrue(tabs.buttons["Preferences"].isSelected)
        let theme = element("settings.theme")
        XCTAssertTrue(theme.waitForExistence(timeout: 15), "the Appearance picker")
        shot("prefs-light")

        // Appearance → Dark Mode: the app turns dark at once and the choice is saved.
        let before = brightness(around: theme)
        theme.tap()
        let dark = app.buttons["Dark Mode"].firstMatch
        XCTAssertTrue(dark.waitForExistence(timeout: 5), "Dark Mode in the menu")
        dark.tap()
        XCTAssertTrue(waitFor { (try? self.request("GET", "/api/me/settings").1["theme"] as? String) == "dark" }, "theme saved as dark")
        XCTAssertTrue(waitFor(5) { self.brightness(around: theme) < 90 }, "the app turned dark (was \(before))")
        shot("prefs-dark")
        theme.tap()
        app.buttons["Match System"].firstMatch.tap()
        XCTAssertTrue(waitFor { (try? self.request("GET", "/api/me/settings").1["theme"] as? String) == "system" }, "theme saved as system")

        // Account: the letter, then a picture through the crop sheet.
        tab("Account")
        XCTAssertTrue(element("settings.avatar.letter").waitForExistence(timeout: 10), "the letter avatar")
        XCTAssertTrue(element("settings.username").exists)
        element("settings.avatar.change").tap()
        XCTAssertTrue(element("crop.stage").waitForExistence(timeout: 10), "the crop sheet")
        XCTAssertTrue(element("crop.preview").exists, "the circle preview")
        XCTAssertEqual(element("crop.stage").value as? String, "200 by 200 pixels at 50, 0 of 300 by 200")
        // Drag the square to the right edge.
        let stage = element("crop.stage")
        let from = stage.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.1, thenDragTo: stage.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)))
        XCTAssertEqual(stage.value as? String, "200 by 200 pixels at 100, 0 of 300 by 200")
        shot("crop")
        element("crop.save").tap()
        XCTAssertTrue(element("crop.stage").waitForNonExistence(timeout: 15), "the crop sheet closes once saved")
        XCTAssertTrue(waitFor { (try? self.request("GET", "/api/me").1["avatarUrl"] as? String) != nil }, "the picture is saved")
        XCTAssertTrue(element("settings.avatar.picture").waitForExistence(timeout: 10), "the picture in the settings")
        XCTAssertTrue(element("settings.avatar.status").exists, "Picture saved.")
        shot("account-picture")
        if narrow {
            XCTAssertTrue(app.navigationBars.buttons["Account"].firstMatch.waitForExistence(timeout: 5))
            app.navigationBars.buttons["Account"].firstMatch.tap()
            XCTAssertTrue(element("narrow.account.avatar.picture").waitForExistence(timeout: 10), "the picture on the Account tab")
            shot("account-tab")
            element("narrow.account.SETTINGS").tap()
            XCTAssertTrue(tabs.waitForExistence(timeout: 10))
        }
        // Remove picture: the letter again.
        tab("Account")
        let remove = element("settings.avatar.remove")
        XCTAssertTrue(remove.waitForExistence(timeout: 10))
        remove.tap()
        let confirm = app.alerts.buttons["Remove"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5), "Remove your profile picture?")
        confirm.tap()
        XCTAssertTrue(element("settings.avatar.letter").waitForExistence(timeout: 10), "the letter again")
        XCTAssertTrue(waitFor { (try? self.request("GET", "/api/me").1["avatarUrl"]) == nil })

        // Sessions: this device is marked.
        tab("Sessions")
        XCTAssertTrue(app.staticTexts["This device"].waitForExistence(timeout: 10), "this device's session")
        shot("sessions")

        // Invites: create one, its link shows once; revoke it.
        tab("Invites")
        let create = element("settings.invite.create")
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let link = element("settings.invite.link")
        XCTAssertTrue(link.waitForExistence(timeout: 10), "the new invite's link")
        XCTAssertTrue((link.label).contains("/register"), "a registration link: \(link.label)")
        shot("invites")
        let revoke = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH 'settings.invite.' AND identifier ENDSWITH '.revoke'")).firstMatch
        scrollTo(revoke)
        XCTAssertTrue(revoke.waitForExistence(timeout: 10))
        revoke.tap()
        XCTAssertTrue(app.staticTexts["Revoked"].waitForExistence(timeout: 10), "revoked")
    }
}
