import XCTest

/// Servers and accounts against a running test server (`tools/testserver.sh`): signed in as the fixture's alice
/// (`TEST_RUNNER_TT_UITEST_TOKEN`), then bob on the same server (`TEST_RUNNER_TT_UITEST_TOKEN_B`, the debug build's
/// `-addAccount`), which switches the app to bob without a restart. The account menu (wide) or the Account tab (narrow)
/// opens Servers and accounts: bob in use, alice signed in; Switch goes back to alice; bob is logged out (asked first)
/// and leaves the list. Skipped without the test server; the tokens are never printed.
final class ServersUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty,
              let tokenB = env["TT_UITEST_TOKEN_B"], !tokenB.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN / TT_UITEST_TOKEN_B)")
        }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-addAccount", tokenB])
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

    /// Whose frame shows: the account button's name (wide) or the Account tab's header (narrow).
    private func showing(_ name: String) -> Bool {
        if narrow {
            if !app.tabBars.buttons["Account"].isSelected { app.tabBars.buttons["Account"].tap() }
            return app.staticTexts[name].firstMatch.waitForExistence(timeout: 2)
        }
        return element("frame.account").label.contains(name)
    }

    /// The account menu's (or the Account tab's) Servers and accounts.
    private func openServers() {
        if narrow {
            app.tabBars.buttons["Account"].tap()
            let row = element("narrow.account.SERVERS")
            XCTAssertTrue(row.waitForExistence(timeout: 10), "Servers and accounts on the Account tab")
            row.tap()
        } else {
            element("frame.account").tap()
            let item = element("account.SERVERS")
            XCTAssertTrue(item.waitForExistence(timeout: 10), "Servers and accounts in the account menu")
            item.tap()
        }
        XCTAssertTrue(element("servers.done").waitForExistence(timeout: 10), "the Servers and accounts sheet")
    }

    /// The account rows' status lines (e.g. "alice · In use"), in order, from one snapshot (rows may come and go
    /// between the queries of an element-by-element read).
    private func statuses() -> [String] {
        guard let root = try? app.snapshot() else { return [] }
        var found: [String] = []
        func walk(_ s: XCUIElementSnapshot) {
            if s.identifier == "servers.status" { found.append(s.label) }
            for c in s.children { walk(c) }
        }
        walk(root)
        return found
    }

    func testSwitchesAccountsAndLogsOneOut() throws {
        // Signed in as alice, then bob: the app switched to bob by itself.
        XCTAssertTrue(waitFor(40) { self.showing("Bob") }, "bob's frame after the second sign-in")
        openServers()
        XCTAssertTrue(waitFor { self.statuses() == ["alice · Signed in", "bob · In use"] }, "who is signed in: \(statuses())")
        shot("servers")

        // Switch to alice: the sheet closes and her frame shows.
        let switchButton = app.buttons.matching(identifier: "servers.switch").firstMatch
        XCTAssertTrue(switchButton.exists, "Switch on alice's row")
        switchButton.tap()
        XCTAssertTrue(element("servers.done").waitForNonExistence(timeout: 10), "the sheet closes on a switch")
        XCTAssertTrue(waitFor(20) { self.showing("Alice") }, "alice's frame")

        // Log bob out (asked first): he leaves the list, alice stays in use.
        openServers()
        XCTAssertTrue(waitFor { self.statuses() == ["alice · In use", "bob · Signed in"] }, "after the switch: \(statuses())")
        app.buttons.matching(identifier: "servers.logOut").element(boundBy: 1).tap()
        let confirm = app.alerts.buttons["Log out"].firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5), "Log out Bob on …?")
        confirm.tap()
        XCTAssertTrue(waitFor { self.statuses() == ["alice · In use"] }, "bob logged out: \(statuses())")
        shot("servers-after-logout")
        element("servers.done").tap()
        XCTAssertTrue(element("servers.done").waitForNonExistence(timeout: 10))
        XCTAssertTrue(waitFor { self.showing("Alice") }, "still alice")
    }
}
