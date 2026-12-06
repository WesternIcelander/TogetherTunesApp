import XCTest

/// The headphones going away (PLAN.md A12) against a running test server (`tools/testserver.sh`), signed in as the
/// fixture's alice (`TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`; skipped without them), with
/// `TEST_RUNNER_TT_UITEST_SONG` queued when the room has nothing current. The simulator has no headphones to unplug:
/// the test posts the Darwin notification of the app's debug hook (`AudioRoutes.testNotification`), which posts
/// `AVAudioSession.routeChangeNotification` with reason `.oldDeviceUnavailable` in the app. The test is also another
/// device of alice (`DeviceSocket`). One device playing: the app switches playback off here (requests-only mode) and
/// says so; several playing: the app takes only itself out, the other device keeps playing. The room isn't paused.
final class HeadphonesUITests: XCTestCase {
    private var app: XCUIApplication!
    private var other: DeviceSocket?

    override func tearDown() {
        other?.close()
        other = nil
        super.tearDown()
    }

    private func env() throws -> (base: String, token: String, song: String?) {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        return (base, token, env["TT_UITEST_SONG"])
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

    private func waitFor(_ timeout: TimeInterval = 10, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    private var pad: Bool { UIDevice.current.userInterfaceIdiom == .pad }

    /// As if the headphones were unplugged (the app's debug hook).
    private func unplug() {
        CFNotificationCenterPostNotification(
            CFNotificationCenterGetDarwinNotifyCenter(),
            CFNotificationName("io.siggi.togethertunes.test.outputGone" as CFString), nil, nil, true
        )
    }

    /// The test's device in the fixture room with something current (playing), [multi] set.
    private func otherDevice(base: String, token: String, song: String?, multi: Bool) throws -> DeviceSocket {
        let s = try DeviceSocket(base: base, token: token, room: "testroom")
        other = s
        XCTAssertTrue(waitFor(15) { s.joined }, "the test's socket joined: \(s.lastError ?? "")")
        if !s.hasCurrent {
            guard let song = song, !song.isEmpty else { throw XCTSkip("Nothing current and no TT_UITEST_SONG to queue") }
            s.send(["type": "queue.add", "rid": 3, "itemId": song])
            XCTAssertTrue(waitFor(15) { s.hasCurrent }, "something current")
        }
        s.send(["type": "play"])
        s.send(["type": "sound.multi", "rid": 4, "enabled": multi])
        s.claim()
        XCTAssertTrue(waitFor(15) { s.holdsSound && s.multiOutput == multi }, "the test's device holds the sound")
        return s
    }

    private func appRow() -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'devices.row.' AND label CONTAINS 'This device'")).firstMatch
    }

    private func openList() {
        let id = pad ? "pb.devices" : "narrow.np.devices"
        let button = element(id)
        if !button.waitForExistence(timeout: 30) {
            tree()
            XCTFail("the devices button (\(id))")
        }
        button.tap()
        if !element("devices.list").waitForExistence(timeout: 10) {
            tree()
            XCTFail("the devices list")
        }
    }

    private func closeList() {
        if pad {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
        } else {
            app.swipeDown(velocity: .fast)
            if element("devices.list").exists { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap() }
        }
        _ = waitFor(5) { !self.element("devices.list").exists }
    }

    /// The app in the room, playing here (its own row in the devices list tapped).
    private func appPlays(base: String, token: String) {
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", pad ? "/rooms/testroom" : "/rooms/testroom/now-playing"])
        // Listening here (an earlier run may have left requests-only mode on for the room).
        XCTAssertTrue(element(pad ? "pb.menu" : "narrow.np.more").waitForExistence(timeout: 30), "the ⋯ menu")
        if requestsOnlyChecked() == true { setRequestsOnly(expectOn: true) }
        openList()
        XCTAssertTrue(appRow().waitForExistence(timeout: 15), "the app's row")
        appRow().tap()
        XCTAssertTrue(waitFor(15) { self.appRow().label.hasSuffix(": plays") }, appRow().label)
        closeList()
    }

    private func checkNotice() {
        let notice = element("frame.notice")
        if !notice.waitForExistence(timeout: 10) {
            tree()
            XCTFail("the notice")
        }
        XCTAssertEqual(notice.label, "Headphones disconnected: sound stopped on this device.")
    }

    func testOneDevicePlayingSwitchesPlaybackOffHere() throws {
        let (base, token, song) = try env()
        let socket = try otherDevice(base: base, token: token, song: song, multi: false)
        appPlays(base: base, token: token)
        XCTAssertTrue(waitFor(15) { !socket.holdsSound }, "the sound moved to the app")
        unplug()
        checkNotice()
        shot("headphones-off-here")
        // The other device didn't get the sound by itself.
        XCTAssertFalse(socket.holdsSound)
        // A tap closes the notice.
        element("frame.notice").tap()
        XCTAssertTrue(waitFor(5) { !self.element("frame.notice").exists }, "the notice closed")
        // Unplugged again (nothing sounds here now): no notice.
        unplug()
        Thread.sleep(forTimeInterval: 2)
        XCTAssertFalse(element("frame.notice").exists, "nothing sounds here: nothing to stop")
        // Playback is off here as the menu's Requests-only mode, which turns it on again (the usual way).
        setRequestsOnly(expectOn: true)
        XCTAssertTrue(waitFor(10) { self.requestsOnlyChecked() == false }, "listening here again")
    }

    /// Whether the ⋯ menu's Requests-only mode is checked (the menu opened and closed again).
    private func requestsOnlyChecked() -> Bool? {
        if pad {
            element("pb.menu").tap()
            let item = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Requests-only mode'")).firstMatch
            guard item.waitForExistence(timeout: 5) else { return nil }
            let on = (item.value as? String) == "1" || item.isSelected
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
            return on
        }
        element("narrow.np.more").tap()
        let item = element("sheet.REQUESTS_ONLY")
        guard item.waitForExistence(timeout: 5) else { return nil }
        let on = item.isSelected
        element("sheet.done").tap()
        _ = waitFor(5) { !self.element("sheet.REQUESTS_ONLY").exists }
        return on
    }

    /// Checks the ⋯ menu's Requests-only mode is [expectOn] and toggles it.
    private func setRequestsOnly(expectOn: Bool) {
        if pad {
            element("pb.menu").tap()
            let item = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'Requests-only mode'")).firstMatch
            XCTAssertTrue(item.waitForExistence(timeout: 5), "Requests-only mode in the menu")
            let on = (item.value as? String) == "1" || item.isSelected
            XCTAssertEqual(on, expectOn, "Requests-only mode: \(String(describing: item.value))")
            shot("menu-requests-only")
            item.tap()
        } else {
            element("narrow.np.more").tap()
            let item = element("sheet.REQUESTS_ONLY")
            XCTAssertTrue(item.waitForExistence(timeout: 5), "Requests-only mode in the sheet")
            XCTAssertEqual(item.isSelected, expectOn, "Requests-only mode")
            shot("menu-requests-only")
            item.tap()
        }
    }

    func testSeveralDevicesPlayingTakeOnlyThisOneOut() throws {
        let (base, token, song) = try env()
        let socket = try otherDevice(base: base, token: token, song: song, multi: false)
        appPlays(base: base, token: token)
        XCTAssertTrue(waitFor(15) { !socket.holdsSound }, "the sound moved to the app")
        // Several devices at once, the test's device playing as well.
        socket.send(["type": "sound.multi", "rid": 5, "enabled": true])
        XCTAssertTrue(waitFor(10) { socket.multiOutput }, "sound.multi on")
        socket.send(["type": "sound.activate", "rid": 6, "deviceId": DeviceSocket.deviceId])
        XCTAssertTrue(waitFor(15) { socket.holdsSound }, "the test's device plays too")
        XCTAssertTrue(waitFor(10) { (socket.appDevice?["active"] as? Bool) == true }, "both play")
        XCTAssertTrue(socket.holdsSound, "the test's device plays too")
        unplug()
        checkNotice()
        XCTAssertTrue(waitFor(15) { (socket.appDevice?["active"] as? Bool) == false }, "the app's device stopped")
        XCTAssertTrue(socket.holdsSound, "the other device keeps playing")
        XCTAssertTrue(socket.multiOutput, "the option stays on")
        shot("headphones-several")
        openList()
        XCTAssertTrue(waitFor(10) { self.appRow().label.hasSuffix(": doesn't play") }, appRow().label)
        closeList()
    }
}
