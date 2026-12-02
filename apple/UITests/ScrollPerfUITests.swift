import XCTest

/// The scrolling measurement (PLAN.md A12 "iOS / iPadOS scrolling performance"), run by `tools/ios-scrollperf.sh`
/// against the Release build (the `TogetherTunes-iOS-ScrollPerf` scheme): it flings the long playlist, the Rooms list
/// and the queue down and up while XCTest records the scrolls' hitches (`XCTOSSignpostMetric`'s hitch time ratio,
/// hitch count, frame rate) and the app's CPU time, with and without something playing. Skipped unless the script
/// set `TT_UITEST_LONG_PLAYLIST` (the 300-entry playlist that `tools/android-scrollperf.py --lists-only` makes), so
/// the ordinary UI test runs skip it.
///
/// iPhone (narrow): the playlist's list, the Room tab's Rooms and This Room. iPad (wide): the playlist's table, the
/// sidebar's Rooms tab and the right panel's Queue.
final class ScrollPerfUITests: XCTestCase {
    private var app: XCUIApplication!
    private var wide: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    /// Signs in on the test server and opens the long playlist.
    private func launch() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty,
              let playlist = env["TT_UITEST_LONG_PLAYLIST"], !playlist.isEmpty else {
            throw XCTSkip("Only in tools/ios-scrollperf.sh (TT_UITEST_LONG_PLAYLIST)")
        }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchArguments = ["-tokenSignIn", base, token, "-openLink", "/playlists/" + playlist]
        app.launch()
        // On a device the first connection to the test server on the local network asks for permission.
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow"]
        let row = firstRow("list.title.")
        // The sign-in's first request fails while the question shows ("Could not reach the server"): once allowed,
        // the app starts again and signs in.
        let failed = element("servers.addError")
        var allowed = false
        var relaunched = false
        let end = Date().addingTimeInterval(90)
        while !row.exists && Date() < end {
            if allow.exists {
                allow.tap()
                allowed = true
            } else if allowed && !relaunched && failed.exists {
                relaunched = true
                app.terminate()
                app.launch()
            }
            Thread.sleep(forTimeInterval: 0.5)
        }
        XCTAssertTrue(row.waitForExistence(timeout: 5), "the long playlist's rows")
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func firstRow(_ prefix: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", prefix)).firstMatch
    }

    /// Add All: In Order on the playlist (alone: it plays), then waits until the player has a song.
    private func play() {
        let addAll = element("list.addAll.inOrder")
        XCTAssertTrue(addAll.waitForExistence(timeout: 15))
        addAll.tap()
        let playing = wide ? element("pb.title") : element("mini.title")
        XCTAssertTrue(playing.waitForExistence(timeout: 30), "something plays")
        Thread.sleep(forTimeInterval: 2)
    }

    /// The Rooms list: the sidebar's Rooms tab (wide), the Room tab's Rooms (narrow).
    private func openRooms() -> CGRect {
        if wide {
            app.segmentedControls["sidebar.tabs"].buttons["Rooms"].tap()
            XCTAssertTrue(firstRow("sidebar.room:").waitForExistence(timeout: 15))
            return element("frame.sidebar").frame
        }
        app.tabBars.buttons["Room"].tap()
        let rooms = app.segmentedControls["narrow.subtabs"].buttons["Rooms"]
        if rooms.waitForExistence(timeout: 5) { rooms.tap() }
        XCTAssertTrue(firstRow("narrow.room.").waitForExistence(timeout: 15))
        return element("narrow.list").frame
    }

    /// The queue: the right panel's Queue (wide), the Room tab's This Room (narrow).
    private func openQueue() -> CGRect {
        if wide {
            let queue = app.segmentedControls["panel.tabs"].buttons["Queue"]
            XCTAssertTrue(queue.waitForExistence(timeout: 15))
            queue.tap()
            XCTAssertTrue(firstRow("entry.open.").waitForExistence(timeout: 15))
            return element("frame.panel").frame
        }
        app.tabBars.buttons["Room"].tap()
        let thisRoom = app.segmentedControls["narrow.subtabs"].buttons["This Room"]
        XCTAssertTrue(thisRoom.waitForExistence(timeout: 10))
        thisRoom.tap()
        XCTAssertTrue(firstRow("entry.open.").waitForExistence(timeout: 15))
        return element("narrow.list").frame
    }

    /// The playlist's rows: the middle (wide: the table beside the sidebar and the panel), the list (narrow).
    private func playlistArea() -> CGRect {
        let window = app.windows.firstMatch.frame
        if wide {
            let title = firstRow("list.title.").frame
            return CGRect(x: title.minX, y: window.minY, width: max(title.width, 1), height: window.height)
        }
        return element("list.rows").frame
    }

    /// Flings `area` down `count` times, then up as often, while XCTest measures the scrolls and the app's CPU time.
    private func measureFlings(in area: CGRect, count: Int = 4) {
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let x = area.midX
        let low = origin.withOffset(CGVector(dx: x, dy: area.minY + area.height * 0.78))
        let high = origin.withOffset(CGVector(dx: x, dy: area.minY + area.height * 0.32))
        let options = XCTMeasureOptions()
        options.iterationCount = 5
        measure(metrics: [XCTOSSignpostMetric.scrollingAndDecelerationMetric, XCTCPUMetric(application: app)], options: options) {
            for _ in 0..<count {
                low.press(forDuration: 0.01, thenDragTo: high, withVelocity: .fast, thenHoldForDuration: 0)
                Thread.sleep(forTimeInterval: 0.4)
            }
            for _ in 0..<count {
                high.press(forDuration: 0.01, thenDragTo: low, withVelocity: .fast, thenHoldForDuration: 0)
                Thread.sleep(forTimeInterval: 0.4)
            }
        }
    }

    func test1PlaylistIdle() throws {
        try launch()
        measureFlings(in: playlistArea())
    }

    func test2RoomsIdle() throws {
        try launch()
        measureFlings(in: openRooms())
    }

    func test3PlaylistPlaying() throws {
        try launch()
        play()
        measureFlings(in: playlistArea())
    }

    func test4RoomsPlaying() throws {
        try launch()
        play()
        measureFlings(in: openRooms())
    }

    func test5QueuePlaying() throws {
        try launch()
        play()
        measureFlings(in: openQueue())
    }
}
