import XCTest

/// The offline UI (PLAN.md A10 "Offline UI, SwiftUI") against a running test server (`tools/testserver.sh`), signed in
/// as the fixture's alice with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without; the
/// token is never printed). On an iPhone (narrow: the list rows) and an iPad (wide: the table):
/// - Liked Songs' "Available offline" switch: on, "Videos too" shows, the progress line ends at "… available offline"
///   and the rows get their Offline badges; off again, the option and the line go;
/// - Settings → Storage: the sizes, a pre-cache count changed and put back, Clear cache → "Cache cleared.".
/// The offline banner and the greyed rows need the server gone; the shared and Compose tests cover their rules, and
/// the manual offline check (PLAN.md) covers them on devices.
final class OfflineUITests: XCTestCase {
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

    private var idiom: String { UIDevice.current.userInterfaceIdiom == .phone ? "iphone" : "ipad" }

    /// Polls `condition` for up to `timeout` seconds.
    private func waitFor(_ timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = "\(idiom)-\(name)"
        a.lifetime = .keepAlways
        add(a)
    }

    /// Whether the switch `s` is on.
    private func isOn(_ s: XCUIElement) -> Bool { (s.value as? String) == "1" }

    /// Flips the switch `s` (its knob: a tap on the label of a SwiftUI toggle doesn't always reach it).
    private func flip(_ s: XCUIElement) {
        s.coordinate(withNormalizedOffset: CGVector(dx: 0.92, dy: 0.5)).tap()
    }

    func testLikedSongsAvailableOffline() throws {
        if UIDevice.current.userInterfaceIdiom == .pad {
            // Landscape: the table's time column has room for the badge (a portrait middle shows the time alone).
            XCUIDevice.shared.orientation = .landscapeLeft
            addTeardownBlock { XCUIDevice.shared.orientation = .portrait }
        }
        try launch("/liked")
        let toggle = app.switches["list.offline.switch"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 30), "Liked Songs has the Available offline switch")
        // An earlier run may have left it on.
        if isOn(toggle) {
            flip(toggle)
            XCTAssertTrue(waitFor(10) { !isOn(toggle) })
        }
        XCTAssertFalse(element("list.offline.video").exists, "Videos too only while on")
        shot("offline-off")

        flip(toggle)
        XCTAssertTrue(waitFor(10) { isOn(toggle) }, "the switch turns on")
        addTeardownBlock { [weak self] in
            guard let self, let app = self.app, app.state == .runningForeground else { return }
            let t = app.switches["list.offline.switch"]
            if t.exists, self.isOn(t) { self.flip(t) }
        }
        XCTAssertTrue(element("list.offline.video").waitForExistence(timeout: 5), "Videos too shows while on")
        let progress = element("list.offline.progress")
        XCTAssertTrue(progress.waitForExistence(timeout: 10), "the progress line shows")
        // The fixture's two liked songs download from the test server.
        XCTAssertTrue(waitFor(90) { progress.label.hasSuffix("available offline") || progress.label.contains("available offline ·") },
                      "the download finishes: \(progress.label)")
        let badges = prefixed("list.badge.")
        XCTAssertTrue(waitFor(15) { badges.count >= 2 }, "both rows have their badge")
        XCTAssertTrue(badges.allElementsBoundByIndex.allSatisfy { $0.label.hasPrefix("Available offline") },
                      "the badges say Offline: \(badges.allElementsBoundByIndex.map(\.label))")
        shot("offline-on")

        flip(toggle)
        XCTAssertTrue(waitFor(10) { !isOn(toggle) }, "the switch turns off")
        XCTAssertTrue(element("list.offline.video").waitForNonExistence(timeout: 5))
        XCTAssertTrue(progress.waitForNonExistence(timeout: 5))
    }

    func testSettingsStorage() throws {
        try launch("/account/")
        let tabs = element("settings.tabs")
        XCTAssertTrue(tabs.waitForExistence(timeout: 30))
        let storageTab = tabs.buttons["Storage"]
        XCTAssertTrue(storageTab.waitForExistence(timeout: 5), "the Storage tab")
        storageTab.tap()
        let pinned = element("settings.storage.pinned")
        XCTAssertTrue(pinned.waitForExistence(timeout: 15), "the offline playlists' size")
        let cache = element("settings.storage.cache")
        XCTAssertTrue(cache.exists)
        XCTAssertTrue(waitFor(10) { cache.label.contains(" of ") }, "the cache's size of its limit: \(cache.label)")
        XCTAssertTrue(element("settings.storage.limit").exists)
        XCTAssertTrue(app.switches["settings.storage.mobileData"].exists)
        shot("storage")

        // The mobile data pre-cache: 1 song (the default) → 3 songs, then back.
        func pickMetered(_ label: String) {
            let picker = element("settings.storage.precacheMetered")
            XCTAssertTrue(picker.waitForExistence(timeout: 5))
            // iPhone: the choice is low in the form, under the mini player; scrolled up into view first.
            if UIDevice.current.userInterfaceIdiom == .phone { element("settings.storage.cache").swipeUp() }
            picker.tap()
            let option = app.buttons[label].firstMatch
            XCTAssertTrue(option.waitForExistence(timeout: 5), "the choice \(label)")
            option.tap()
            XCTAssertTrue(waitFor(10) { element("settings.storage.status").label == "Saved." }, "saved")
        }
        pickMetered("3 songs")
        XCTAssertTrue(waitFor(5) { element("settings.storage.precacheMetered").label.contains("3 songs") || (element("settings.storage.precacheMetered").value as? String) == "3 songs" },
                      "the choice shows: \(element("settings.storage.precacheMetered").debugDescription)")
        pickMetered("1 song")

        let clear = element("settings.storage.clear")
        XCTAssertTrue(clear.exists)
        clear.tap()
        XCTAssertTrue(waitFor(15) { element("settings.storage.status").label == "Cache cleared." }, "Cache cleared.")
        shot("storage-cleared")
    }
}
