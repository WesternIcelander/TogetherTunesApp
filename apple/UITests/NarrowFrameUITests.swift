import XCTest

/// The narrow layout on an iPhone simulator, against a running test server (`tools/testserver.sh`): the bottom tabs,
/// a push and the system back button on a tab's stack, the Room tab's sub-tabs, the mini player's ⋯ sheet and the
/// mini player opening Now Playing. Skipped unless the test server's base URL and a bearer token are given
/// (`TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` for `xcodebuild test`); the token is never
/// printed.
final class NarrowFrameUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The narrow layout check runs on an iPhone") }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-tokenSignIn", base, token, "-openLink", "/rooms/testroom"]
        app.launch()
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    func testTabsStacksSheetAndNowPlaying() {
        // Opened on the room's view: the Room tab, This Room, Leave.
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))
        XCTAssertTrue(app.tabBars.buttons["Room"].isSelected)
        shot("this-room")

        // Library: the app starts on All My Songs above the Library pane (the shared Navigator's start); the system
        // back button pops the shared stack, and a row pushes again.
        app.tabBars.buttons["Library"].tap()
        let songsBar = app.navigationBars["All My Songs"]
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        songsBar.buttons["Library"].tap()
        let songs = element("narrow.lib./songs")
        XCTAssertTrue(songs.waitForExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars["Library"].exists)
        shot("library")
        songs.tap()
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        songsBar.buttons["Library"].tap()
        XCTAssertTrue(songs.waitForExistence(timeout: 5))

        // Room tab: This Room again (its stack kept), then the Rooms sub-tab shows the room list.
        app.tabBars.buttons["Room"].tap()
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 5))
        app.segmentedControls["narrow.subtabs"].buttons["Rooms"].tap()
        XCTAssertTrue(app.staticTexts["Test Room"].waitForExistence(timeout: 5))
        XCTAssertFalse(element("narrow.leave").exists)
        shot("rooms")

        // The mini player's ⋯: the sheet with the player menu and the mute choices.
        element("mini.menu").tap()
        XCTAssertTrue(element("sheet.AUDIO_ONLY").waitForExistence(timeout: 5))
        XCTAssertTrue(element("sheet.FULLSCREEN").exists)
        shot("sheet")
        element("sheet.done").tap()
        XCTAssertTrue(element("sheet.AUDIO_ONLY").waitForNonExistence(timeout: 5))

        // The mini player opens Now Playing (and isn't shown there).
        element("mini.open").tap()
        XCTAssertTrue(element("narrow.now").waitForExistence(timeout: 5))
        XCTAssertTrue(app.tabBars.buttons["Now Playing"].isSelected)
        XCTAssertFalse(element("mini.menu").exists)
        shot("now-playing")
    }
}
