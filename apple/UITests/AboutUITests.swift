import XCTest

/// Settings → About (PLAN.md A11) against a running test server (`tools/testserver.sh`), signed in as the fixture's
/// alice with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without; the token is never
/// printed): the app's name and version, the server's address and version.
final class AboutUITests: XCTestCase {
    func testAboutShowsTheAppAndServerVersions() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/account/"])
        func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

        let tabs = element("settings.tabs")
        XCTAssertTrue(tabs.waitForExistence(timeout: 30))
        let about = tabs.buttons["About"]
        XCTAssertTrue(about.waitForExistence(timeout: 5), "the About tab")
        about.tap()
        XCTAssertTrue(element("settings.about.name").waitForExistence(timeout: 10))
        let appVersion = element("settings.about.appVersion")
        XCTAssertTrue(appVersion.exists)
        XCTAssertTrue(appVersion.label.range(of: #"\d+\.\d+\.\d+ \(\d+\)"#, options: .regularExpression) != nil, appVersion.label)
        let server = element("settings.about.server")
        XCTAssertTrue(server.label.contains(base.trimmingCharacters(in: CharacterSet(charactersIn: "/"))), server.label)
        let serverVersion = element("settings.about.serverVersion")
        let end = Date().addingTimeInterval(15)
        while Date() < end && (serverVersion.label.contains("Loading") || serverVersion.label.isEmpty) { Thread.sleep(forTimeInterval: 0.25) }
        XCTAssertFalse(serverVersion.label.contains("Loading"), serverVersion.label)
        XCTAssertFalse(serverVersion.label.contains("Unknown"), serverVersion.label)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = (UIDevice.current.userInterfaceIdiom == .phone ? "iphone" : "ipad") + "-about"
        shot.lifetime = .keepAlways
        add(shot)

        // The third-party notices (PLAN.md A12): the bundle's file, shown in a sheet, and closed again.
        let noticesButton = element("settings.about.notices")
        if !noticesButton.isHittable { app.swipeUp() }
        XCTAssertTrue(noticesButton.waitForExistence(timeout: 5), "the Third-party notices button")
        noticesButton.tap()
        let text = element("settings.about.notices.text")
        XCTAssertTrue(text.waitForExistence(timeout: 10), "the notices' text (missing: \(element("settings.about.notices.missing").exists))")
        let title = text.staticTexts.containing(NSPredicate(format: "label CONTAINS %@", "TogetherTunes for iOS and iPadOS: third-party notices")).firstMatch
        XCTAssertTrue(title.waitForExistence(timeout: 5), "the generated notices' title")
        let header = text.staticTexts.containing(NSPredicate(format: "label BEGINSWITH %@", "This file lists the third-party software")).firstMatch
        XCTAssertTrue(header.exists, "the header (notices/header.txt)")
        let notices = XCTAttachment(screenshot: app.screenshot())
        notices.name = (UIDevice.current.userInterfaceIdiom == .phone ? "iphone" : "ipad") + "-notices"
        notices.lifetime = .keepAlways
        add(notices)
        element("settings.about.notices.close").tap()
        XCTAssertTrue(text.waitForNonExistence(timeout: 5), "the sheet closes")
    }
}
