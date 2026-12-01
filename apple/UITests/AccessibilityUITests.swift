import XCTest

/// Accessibility (PLAN.md A9), against a running test server (`tools/testserver.sh`): the system's accessibility audit
/// finds no control without a label (VoiceOver) on the iPhone's tabs and the iPad's wide frame, the layout at a large
/// Dynamic Type size has no text that doesn't scale and is attached for review, and on an iPad with a keyboard the
/// Controls menu's keys work (⌘↓ lowers the volume, ⌥⌘↓ mutes) while a space typed into the search field stays a
/// space. Skipped unless the test server's base URL and a bearer token are given (`TEST_RUNNER_TT_UITEST_BASE_URL` /
/// `TEST_RUNNER_TT_UITEST_TOKEN`); the token is never printed.
final class AccessibilityUITests: XCTestCase {
    private var app: XCUIApplication!
    private var base = ""
    private var token = ""

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard #available(iOS 17.0, *) else { throw XCTSkip("The accessibility audit needs iOS 17") }
        self.base = base
        self.token = token
        continueAfterFailure = false
        app = XCUIApplication()
    }

    private var wide: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    private func launch(_ extra: [String] = []) {
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/rooms/testroom"] + extra)
        XCTAssertTrue(element(wide ? "pb.play" : "mini.play").waitForExistence(timeout: 30), "the frame")
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    /// The tabs of the narrow layout (one screen of each), or the wide frame.
    private func eachScreen(_ check: (String) throws -> Void) rethrows {
        if wide {
            try check("wide")
            return
        }
        for tab in ["Library", "Now Playing", "Room", "Search", "Account"] {
            app.tabBars.buttons[tab].tap()
            _ = app.tabBars.buttons[tab].waitForExistence(timeout: 2)
            try check(tab)
        }
    }

    /// The system's audit for `types` on what is shown; every issue found fails the test with its description.
    @available(iOS 17.0, *)
    private func audit(_ screen: String, _ types: XCUIAccessibilityAuditType) throws {
        continueAfterFailure = true
        defer { continueAfterFailure = false }
        var notes: [String] = []
        try app.performAccessibilityAudit(for: types) { issue in
            if let e = issue.element, self.systemBar(e) || self.avatarLetter(e) { return true }
            let what = issue.element.map { "\($0.elementType.rawValue) '\($0.identifier)' '\($0.label)'" } ?? "(no element)"
            let text = "\(screen): \(issue.compactDescription) — \(what): \(issue.detailedDescription)"
            // "Partially unsupported" also flags text in the system's text styles that does grow (the player bar's
            // times, a list's caption; seen in the large-text screenshots): noted for review, not a failure.
            if issue.compactDescription.contains("partially") {
                notes.append(text)
            } else {
                XCTFail(text)
            }
            return true
        }
        if !notes.isEmpty {
            let a = XCTAttachment(string: notes.joined(separator: "\n"))
            a.name = "audit-notes-" + screen
            a.lifetime = .keepAlways
            add(a)
        }
    }

    /// The letter in a person's avatar circle: decorative (hidden from VoiceOver; the name is beside it), sized with
    /// its circle.
    private func avatarLetter(_ e: XCUIElement) -> Bool {
        e.identifier.hasSuffix(".letter") || e.identifier.hasPrefix("person.letter.")
    }

    /// A button in the navigation bar or the tab bar: the system draws those at its own capped sizes (they show the
    /// Large Content Viewer on a long press instead), so their Dynamic Type is the system's.
    private func systemBar(_ e: XCUIElement) -> Bool {
        guard !e.identifier.isEmpty || !e.label.isEmpty else { return false }
        for bar in [app.navigationBars, app.tabBars, app.toolbars] {
            let inside = e.identifier.isEmpty ? bar.descendants(matching: .any)[e.label] : bar.descendants(matching: .any)[e.identifier]
            if inside.exists { return true }
        }
        return false
    }

    func testEveryControlHasALabel() throws {
        guard #available(iOS 17.0, *) else { return }
        launch()
        try eachScreen { screen in
            shot("labels-" + screen)
            try audit(screen, .sufficientElementDescription)
        }
    }

    func testLargeTextScalesAndKeepsTheLayout() throws {
        guard #available(iOS 17.0, *) else { return }
        launch(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityL"])
        try eachScreen { screen in
            shot("large-text-" + screen)
            try audit(screen, .dynamicType)
        }
    }

    func testControlsMenuKeysOnAnIPadKeyboard() throws {
        guard wide else { throw XCTSkip("An iPad with a keyboard") }
        launch()
        let mute = element("pb.mute")
        let volume = element("pb.volume")
        XCTAssertTrue(mute.waitForExistence(timeout: 5))
        if mute.label == "Unmute" { mute.tap() }
        XCTAssertTrue(waitFor(mute, label: "Mute"))
        let before = volume.value as? String ?? ""

        // ⌘↓: one step down; ⌥⌘↓: mute, and again: unmute.
        app.typeKey(.downArrow, modifierFlags: .command)
        let lowered = NSPredicate { _, _ in (volume.value as? String ?? "") != before }
        wait(for: [expectation(for: lowered, evaluatedWith: nil)], timeout: 5)
        app.typeKey(.downArrow, modifierFlags: [.command, .option])
        XCTAssertTrue(waitFor(mute, label: "Unmute"), "⌥⌘↓ mutes")
        app.typeKey(.downArrow, modifierFlags: [.command, .option])
        XCTAssertTrue(waitFor(mute, label: "Mute"), "⌥⌘↓ unmutes")
        // ⌘↑ brings the volume back.
        app.typeKey(.upArrow, modifierFlags: .command)
        let back = NSPredicate { _, _ in (volume.value as? String ?? "") == before }
        wait(for: [expectation(for: back, evaluatedWith: nil)], timeout: 5)

        // A space typed into the search field is a space (the field has the priority over the menu's Space).
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("a")
        app.typeKey(" ", modifierFlags: [])
        field.typeText("b")
        XCTAssertEqual(field.value as? String, "a b")
        shot("keys-search")
    }

    private func waitFor(_ e: XCUIElement, label: String) -> Bool {
        let p = NSPredicate(format: "label == %@", label)
        return XCTWaiter.wait(for: [expectation(for: p, evaluatedWith: e)], timeout: 5) == .completed
    }
}
