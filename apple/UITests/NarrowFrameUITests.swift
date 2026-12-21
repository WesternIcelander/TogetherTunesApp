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
        launchArguments = ["-tokenSignIn", base, token, "-openLink", "/rooms/testroom"]
    }

    private var launchArguments: [String] = []

    /// Launches the app on the room's view; `extra` arguments (e.g. `-legacyNavStack`) go along.
    private func launch(_ extra: [String] = []) {
        app.launch(for: self, launchArguments + extra)
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    func testTabsStacksSheetAndNowPlaying() {
        launch()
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

    /// A long list scrolled to its end shows its last row clear of the mini player (Settings; A12, where iOS 15
    /// hid the last rows under it). On the simulators (iOS 26.1 and newer) the mini player is the tab bar's
    /// accessory, so this checks that nothing moved there.
    func testLastRowsScrollClearOfTheMiniPlayer() {
        launch()
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))
        app.tabBars.buttons["Account"].tap()
        let settings = element("narrow.account.SETTINGS")
        XCTAssertTrue(settings.waitForExistence(timeout: 5))
        settings.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 10))
        // The mini player's open button (the whole player isn't an element of its own in every layout).
        let mini = element("mini.open")
        XCTAssertTrue(mini.waitForExistence(timeout: 5))
        let list = app.collectionViews.firstMatch.exists ? app.collectionViews.firstMatch : app.tables.firstMatch
        XCTAssertTrue(list.exists)
        for _ in 0..<12 { list.swipeUp(velocity: .fast) }
        // Let the scroll settle.
        _ = app.staticTexts["no-such-text"].waitForExistence(timeout: 2)
        let cells = list.cells.allElementsBoundByIndex.filter { $0.exists && !$0.frame.isEmpty }
        let last = cells.max { $0.frame.maxY < $1.frame.maxY }
        XCTAssertNotNil(last)
        shot("settings-end")
        if let last {
            XCTAssertLessThanOrEqual(last.frame.maxY, mini.frame.minY + 1,
                                     "the last row (\(last.frame)) ends above the mini player (\(mini.frame))")
        }
    }

    /// A swipe from the left edge of the screen to the right (the system's back gesture).
    private func edgeSwipeBack() {
        let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0, dy: 0.5)).withOffset(CGVector(dx: 2, dy: 0))
        let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5))
        start.press(forDuration: 0.05, thenDragTo: end)
    }

    /// iOS 16+'s stack (`NavigationStack`): the edge swipe goes back in the shared stack, a row pushes again.
    func testEdgeSwipeGoesBack() {
        launch()
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))
        app.tabBars.buttons["Library"].tap()
        let songsBar = app.navigationBars["All My Songs"]
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        XCTAssertFalse(element("narrow.stack.LIBRARY").exists, "the iOS 16 stack, not the iOS 15 one")
        edgeSwipeBack()
        let songs = element("narrow.lib./songs")
        XCTAssertTrue(songs.waitForExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars["Library"].exists)
        songs.tap()
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        shot("ios16-pushed-again")
    }

    /// Only the screen's own bar shows, right below the status bar: no UIKit bar ("‹ Back") above it, and at most the
    /// screen's own back button (`narrow.back`).
    private func assertNoUIKitBar(_ bar: XCUIElement, _ context: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(bar.waitForExistence(timeout: 5), context, file: file, line: line)
        let back = app.buttons.matching(NSPredicate(format: "label == 'Back'"))
        XCTAssertEqual(back.count, 0, "no UIKit back button (\(context))", file: file, line: line)
        XCTAssertLessThanOrEqual(app.buttons.matching(identifier: "narrow.back").count, 1, context, file: file, line: line)
        // The status bar is at most 62 pt tall on the iPhones; a UIKit bar would push the screen's bar 44 pt lower.
        XCTAssertLessThan(bar.frame.minY, 70, "the screen's bar is at the top (\(context)): \(bar.frame)", file: file, line: line)
    }

    /// iOS 15's stack (`LegacyNavStack`, forced on this newer system with `-legacyNavStack`; the real check is on
    /// iOS 15 itself): the shared stack's pushes and pops animate (the stack's debug value: its screens, animated or
    /// not), the back button goes one screen back, the edge swipe goes back in the shared stack, and the Room tab's
    /// sub-tabs and the search field work as before.
    /// `-legacyNavStackUnhide` makes the screens try to show the UIKit bar as iOS 15's hosting controllers do: it must
    /// stay hidden.
    func testLegacyStackSlidesAndSwipesBack() {
        launch(["-legacyNavStack", "-legacyNavStackUnhide"])
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))
        shot("legacy-this-room")

        // Library: All My Songs above the Library pane (the start).
        app.tabBars.buttons["Library"].tap()
        let stack = element("narrow.stack.LIBRARY")
        XCTAssertTrue(stack.waitForExistence(timeout: 5), "the iOS 15 stack is used")
        let songsBar = app.navigationBars["All My Songs"]
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        assertNoUIKitBar(songsBar, "start")
        shot("legacy-songs")

        // The back button: one screen back, animated.
        let back = element("narrow.back")
        XCTAssertTrue(back.waitForExistence(timeout: 5))
        XCTAssertEqual(back.label, "Library")
        back.tap()
        let songs = element("narrow.lib./songs")
        XCTAssertTrue(songs.waitForExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars["Library"].exists)
        XCTAssertEqual(stack.value as? String, "1 animated")
        XCTAssertFalse(element("narrow.back").exists)
        assertNoUIKitBar(app.navigationBars["Library"], "after the back button")

        // A row pushes, animated.
        songs.tap()
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        XCTAssertEqual(stack.value as? String, "2 animated")
        assertNoUIKitBar(songsBar, "after a push")

        // The edge swipe goes back (the shared stack follows: the Library pane, with no back button).
        edgeSwipeBack()
        XCTAssertTrue(songs.waitForExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars["Library"].exists)
        XCTAssertFalse(element("narrow.back").exists)
        assertNoUIKitBar(app.navigationBars["Library"], "after the edge swipe")
        shot("legacy-swiped-back")
        // The shared stack went back: the row pushes All My Songs again.
        songs.tap()
        XCTAssertTrue(songsBar.waitForExistence(timeout: 5))
        XCTAssertEqual(stack.value as? String, "2 animated")
        assertNoUIKitBar(songsBar, "after the second push")

        // The Room tab: This Room, then the Rooms sub-tab.
        app.tabBars.buttons["Room"].tap()
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 5))
        app.segmentedControls["narrow.subtabs"].buttons["Rooms"].tap()
        XCTAssertTrue(app.staticTexts["Test Room"].waitForExistence(timeout: 5))
        shot("legacy-rooms")

        // Search: the field in the screen's own bar.
        app.tabBars.buttons["Search"].tap()
        XCTAssertTrue(app.searchFields.firstMatch.waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "label == 'Back'")).count, 0, "no UIKit back button (Search)")
        shot("legacy-search")

        // Back to Library (a tab switch): still only the screen's own bar.
        app.tabBars.buttons["Library"].tap()
        assertNoUIKitBar(songsBar, "after tab switches")
    }
}
