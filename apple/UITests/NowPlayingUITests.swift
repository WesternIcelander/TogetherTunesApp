import XCTest

/// Now Playing against a running test server (`tools/testserver.sh`), signed in as the fixture's alice (owner of its
/// Test Room) with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the token
/// is never printed). On an iPad: the room's Now Playing View link fills the window (no sidebar, no right panel) with
/// the card or the video in the output frame, the player bar and Close; both hide after 5 s and a tap brings them
/// back; Close goes back to the screen before; the player bar's ⋯ opens the view again, where its Exit Now Playing
/// View leaves it. (Escape isn't checked here: the simulator's synthesized key presses don't reach the app's keyboard
/// shortcuts.) On an iPhone: a song queued, then the Now Playing tab as the
/// full-screen player (artwork or video above, title, artist, the seek bar with the times under its ends,
/// previous / play-pause / next, ⋯ opening the sheet).
final class NowPlayingUITests: XCTestCase {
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
    private func waitFor(_ timeout: TimeInterval = 10, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// The red channel (0–255) of `image` at the point (`x`, `y`) in points.
    private func brightness(_ image: UIImage, x: CGFloat, y: CGFloat) -> Int {
        guard let cg = image.cgImage else { return -1 }
        let px = Int(x * image.scale), py = Int(y * image.scale)
        var pixel = [UInt8](repeating: 0, count: 4)
        guard let ctx = CGContext(data: &pixel, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4,
                                  space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
        else { return -1 }
        ctx.draw(cg, in: CGRect(x: -px, y: py - cg.height + 1, width: cg.width, height: cg.height))
        return Int(pixel[0])
    }

    /// The Close button and the player bar are shown (hittable).
    private func barShown() -> Bool { element("now.close").exists && element("now.close").isHittable }

    func testWideNowPlayingView() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The wide Now Playing View runs on an iPad") }
        XCUIDevice.shared.orientation = .portrait
        try launch("/rooms/testroom/now-playing")
        if !element("now.view").waitForExistence(timeout: 30) {
            tree()
            XCTFail("the Now Playing View")
        }
        // The window filled: the card or the video in the output frame, the player bar and Close; no sidebar or panel.
        if !waitFor(10, { self.element("now.card").exists || self.element("now.video").exists }) {
            tree()
            XCTFail("card or video")
        }
        // Another window of alice may hold the sound (an earlier test's, `MovePlayerHereUITests`): the card is then
        // dimmed under Move player here. Take the sound, so the card is read as it is.
        let moveHere = element("now.moveHere")
        if moveHere.waitForExistence(timeout: 3) {
            moveHere.tap()
            XCTAssertTrue(moveHere.waitForNonExistence(timeout: 15), "the sound moved here")
        }
        XCTAssertTrue(element("now.close").exists)
        XCTAssertTrue(element("pb.menu").exists, "the player bar")
        // The output picker in the player bar, or (in a room) the devices button, whose list holds it.
        XCTAssertTrue(element("pb.route").exists || element("pb.devices").exists, "the output picker or the devices button")
        XCTAssertFalse(element("frame.sidebar").exists)
        XCTAssertFalse(element("panel.tabs").exists)
        // The card fills the output frame, 16:9 and as wide as the window (an iPad: letterboxed above and below in
        // black); read from the screenshot (the card is dark grey, the letterbox black).
        let window = app.windows.firstMatch.frame
        let frameHeight = window.width * 9 / 16
        let top = (window.height - frameHeight) / 2
        let image = app.screenshot().image
        func grey(_ y: CGFloat) -> Int { brightness(image, x: window.width * 0.3, y: y) }
        let samples = [top - 8, top + 8, top + frameHeight - 8, top + frameHeight + 8].map(grey)
        let frames = XCTAttachment(string: "window \(window) top \(top) samples \(samples)")
        frames.name = "frames"
        frames.lifetime = .keepAlways
        add(frames)
        XCTAssertLessThan(samples[0], 4, "black above the frame")
        XCTAssertGreaterThan(samples[1], 10, "the card")
        XCTAssertGreaterThan(samples[2], 10, "the card")
        XCTAssertLessThan(samples[3], 4, "black below the frame")
        shot("ipad-now-bar")

        // 5 s without a touch: the bar and Close hide; a tap brings them back.
        XCTAssertTrue(waitFor(9) { !self.barShown() }, "the bar hides")
        XCTAssertFalse(element("pb.menu").isHittable)
        shot("ipad-now-hidden")
        app.windows.firstMatch.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.3)).tap()
        XCTAssertTrue(waitFor(3) { self.barShown() }, "a tap shows the bar")

        // Close: back to the screen before (`-openLink` opens the view over All My Songs, the app's start; opened
        // directly by a link it would be the room view, `FrameViewModelTest`).
        element("now.close").tap()
        XCTAssertTrue(element("now.view").waitForNonExistence(timeout: 10), "Close leaves the view")
        XCTAssertTrue(element("frame.sidebar").waitForExistence(timeout: 10), "the frame again")
        XCTAssertTrue(element("sidebar./songs").isSelected, "All My Songs")

        // The player bar's ⋯ → Now Playing View, where it offers Exit Now Playing View.
        element("pb.menu").tap()
        let open = app.buttons["Now Playing View"]
        XCTAssertTrue(open.waitForExistence(timeout: 5))
        open.tap()
        XCTAssertTrue(element("now.view").waitForExistence(timeout: 10))
        element("pb.menu").tap()
        // (Close has the same label.)
        let exit = app.buttons.matching(NSPredicate(format: "label == %@ AND identifier != %@", "Exit Now Playing View", "now.close")).firstMatch
        XCTAssertTrue(exit.waitForExistence(timeout: 5))
        shot("ipad-now-menu")
        exit.tap()
        XCTAssertTrue(element("now.view").waitForNonExistence(timeout: 10), "Exit Now Playing View leaves the view")
        XCTAssertTrue(element("frame.sidebar").waitForExistence(timeout: 10), "back to where it was opened")
    }

    func testNarrowNowPlayingTab() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The Now Playing tab runs on an iPhone") }
        try launch("/rooms/testroom")
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))

        // A song queued from All My Songs (paused so it stays: the fixture's songs are short).
        app.tabBars.buttons["Library"].tap()
        let songsBar = app.navigationBars["All My Songs"]
        let songsLink = element("narrow.lib./songs")
        let end = Date().addingTimeInterval(15)
        while !songsBar.exists && !songsLink.exists && Date() < end {
            if !app.tabBars.buttons["Library"].isSelected { app.tabBars.buttons["Library"].tap() }
            Thread.sleep(forTimeInterval: 0.5)
        }
        if !songsBar.exists { songsLink.tap() }
        XCTAssertTrue(songsBar.waitForExistence(timeout: 10))
        let more = element("list.more.1")
        XCTAssertTrue(more.waitForExistence(timeout: 15))
        more.tap()
        let add = app.buttons["Add to Queue"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.tap()
        let miniPlay = element("mini.play")
        XCTAssertTrue(miniPlay.waitForExistence(timeout: 10))
        if waitFor(5, { miniPlay.label == "Pause" }) { miniPlay.tap() }
        XCTAssertTrue(waitFor { miniPlay.label == "Play" })

        // The Now Playing tab: the full-screen player.
        app.tabBars.buttons["Now Playing"].tap()
        XCTAssertTrue(element("narrow.now").waitForExistence(timeout: 10))
        XCTAssertFalse(element("mini.menu").exists, "no mini player on Now Playing")
        let media = element("narrow.np.artwork").exists ? element("narrow.np.artwork") : element("narrow.video")
        XCTAssertTrue(media.exists, "artwork or video")
        let title = element("narrow.np.title")
        let seek = element("narrow.np.seek")
        let pos = element("narrow.np.pos")
        let dur = element("narrow.np.dur")
        let play = element("narrow.np.play")
        let prev = element("narrow.np.prev")
        let next = element("narrow.np.next")
        for e in [title, element("narrow.np.artist"), seek, pos, dur, play, prev, next, element("narrow.np.more")] {
            XCTAssertTrue(e.exists, e.identifier)
        }
        // The output picker, or (in a room) the devices button, whose list holds it.
        XCTAssertTrue(element("narrow.np.route").exists || element("narrow.np.devices").exists, "the output picker or the devices button")
        XCTAssertTrue(prev.isEnabled)
        XCTAssertTrue(next.isEnabled)
        XCTAssertEqual(play.label, "Play")
        // The picture above the controls; the times under the seek bar's ends; previous / play / next in a row at
        // the bottom, above the tab bar.
        XCTAssertLessThanOrEqual(media.frame.maxY, title.frame.minY + 1)
        XCTAssertLessThan(title.frame.maxY, seek.frame.minY + 1)
        XCTAssertGreaterThan(pos.frame.minY, seek.frame.midY)
        XCTAssertEqual(pos.frame.minX, seek.frame.minX, accuracy: 8)
        XCTAssertEqual(dur.frame.maxX, seek.frame.maxX, accuracy: 8)
        XCTAssertLessThan(prev.frame.maxX, play.frame.minX)
        XCTAssertLessThan(play.frame.maxX, next.frame.minX)
        XCTAssertEqual(prev.frame.midY, play.frame.midY, accuracy: 2)
        XCTAssertLessThan(play.frame.maxY, app.tabBars.firstMatch.frame.minY + 1)
        if media.identifier == "narrow.np.artwork" {
            XCTAssertEqual(media.frame.width, media.frame.height, accuracy: 1, "square artwork")
        }
        XCTAssertTrue(media.frame.width > 200, "artwork or video fills the space: \(media.frame)")
        shot("iphone-now-player")

        // Play and pause again from here.
        play.tap()
        XCTAssertTrue(waitFor { play.label == "Pause" })
        play.tap()
        XCTAssertTrue(waitFor { play.label == "Play" })

        // ⋯: the sheet with the player menu (Now Playing View is offered; no Exit or Show QR code here).
        element("narrow.np.more").tap()
        XCTAssertTrue(element("sheet.FULLSCREEN").waitForExistence(timeout: 5))
        XCTAssertTrue(element("sheet.AUDIO_ONLY").exists)
        XCTAssertFalse(element("sheet.SHOW_QR").exists)
        shot("iphone-now-sheet")
        element("sheet.done").tap()
        XCTAssertTrue(element("sheet.FULLSCREEN").waitForNonExistence(timeout: 5))
    }
}
