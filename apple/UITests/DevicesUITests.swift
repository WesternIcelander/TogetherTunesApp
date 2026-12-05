import XCTest

/// Play on several devices against a running test server (`tools/testserver.sh`), signed in as the fixture's alice
/// (`TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`; skipped without them), with
/// `TEST_RUNNER_TT_UITEST_SONG` queued when the room has nothing current. The test itself is another device of alice (a
/// "web" device: a room socket with its own window and device id) that holds the sound. The app shows the devices button
/// (the player bar on an iPad, the Now Playing tab on an iPhone) and its list: both devices, the test's with the check;
/// tapping the app's row takes the sound, tapping the test's gives it back; with "Play on several devices at once" both
/// play. Settings → This device names the app's device, and the test's socket sees the name.
final class DevicesUITests: XCTestCase {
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

    /// The test's device in the fixture room, holding the sound, with something current (paused).
    private func otherDevice(base: String, token: String, song: String?) throws -> DeviceSocket {
        let s = try DeviceSocket(base: base, token: token, room: "testroom")
        other = s
        XCTAssertTrue(waitFor(15) { s.joined }, "the test's socket joined: \(s.lastError ?? "")")
        if !s.hasCurrent {
            guard let song = song, !song.isEmpty else { throw XCTSkip("Nothing current and no TT_UITEST_SONG to queue") }
            s.send(["type": "queue.add", "rid": 3, "itemId": song])
            XCTAssertTrue(waitFor(15) { s.hasCurrent }, "something current")
        }
        s.send(["type": "pause"])
        // One device at a time to start with (an earlier run may have left the option on).
        s.send(["type": "sound.multi", "rid": 4, "enabled": false])
        s.claim()
        XCTAssertTrue(waitFor(15) { s.holdsSound }, "the test's device holds the sound")
        return s
    }

    /// The app's row in the open list (the one whose label says "This device").
    private func appRow() -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'devices.row.' AND label CONTAINS 'This device'")).firstMatch
    }

    private func otherRow() -> XCUIElement { element("devices.row." + DeviceSocket.deviceId) }

    private func openList() {
        let id = pad ? "pb.devices" : "narrow.np.devices"
        let button = element(id)
        if !button.waitForExistence(timeout: 30) {
            tree()
            XCTFail("the devices button (\(id))")
        }
        XCTAssertEqual(button.label, "Play on a device")
        button.tap()
        if !element("devices.list").waitForExistence(timeout: 10) {
            tree()
            XCTFail("the devices list")
        }
    }

    private func closeList() {
        if pad {
            // A tap outside the popover.
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
        } else {
            app.swipeDown(velocity: .fast)
            if element("devices.list").exists { app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.1)).tap() }
        }
        _ = waitFor(5) { !self.element("devices.list").exists }
    }

    /// Empties a text field: the cursor at its end (a tap on its right edge), then deletes.
    private func clear(_ field: XCUIElement) {
        field.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5)).tap()
        let text = (field.value as? String) ?? ""
        if !text.isEmpty && text != field.placeholderValue {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: text.count + 2))
        }
    }

    private func toggleMulti() {
        let multi = element("devices.multi")
        XCTAssertTrue(multi.waitForExistence(timeout: 5), "Play on several devices at once")
        // The switch itself, at the row's right end (a tap on its text doesn't toggle it).
        multi.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
    }

    func testTheDevicesListMovesTheSoundAndPlaysOnSeveral() throws {
        let (base, token, song) = try env()
        let socket = try otherDevice(base: base, token: token, song: song)
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", pad ? "/rooms/testroom" : "/rooms/testroom/now-playing"])
        openList()
        // Both devices: the app's (This device, not playing) and the test's (Web Browser, playing).
        XCTAssertTrue(appRow().waitForExistence(timeout: 15), "the app's row")
        XCTAssertTrue(otherRow().waitForExistence(timeout: 15), "the test's row")
        XCTAssertTrue(appRow().label.hasSuffix(": doesn't play"), appRow().label)
        XCTAssertEqual(otherRow().label, "Web Browser: plays", "the same room: no subtitle")
        XCTAssertTrue(socket.appDevice != nil, "the test's socket sees the app's device")
        XCTAssertEqual(socket.appDevice?["kind"] as? String, "ios")
        shot("devices-list")

        // Option off: the app's row takes the sound here, the test's device stops.
        appRow().tap()
        XCTAssertTrue(waitFor(15) { !socket.holdsSound }, "the test's device was released")
        XCTAssertTrue(waitFor(10) { self.appRow().label.hasSuffix(": plays") }, appRow().label)
        // The test's row gives it back (sound.activate).
        otherRow().tap()
        XCTAssertTrue(waitFor(15) { socket.holdsSound }, "the test's device plays again")
        XCTAssertTrue(waitFor(10) { self.appRow().label.hasSuffix(": doesn't play") }, appRow().label)

        // Play on several devices at once: both play.
        toggleMulti()
        XCTAssertTrue(waitFor(10) { socket.multiOutput }, "sound.multi on")
        appRow().tap()
        XCTAssertTrue(waitFor(10) { self.appRow().label.hasSuffix(": plays") }, appRow().label)
        XCTAssertTrue(socket.holdsSound, "the test's device keeps playing")
        XCTAssertTrue(waitFor(10) { (socket.appDevice?["active"] as? Bool) == true }, "the app's device is active")
        shot("devices-both")
        // Turning a playing device off (two play): the test's device stops.
        otherRow().tap()
        XCTAssertTrue(waitFor(15) { !socket.holdsSound }, "the test's device turned off")
        // Option off again: the app (the sender, playing) keeps the sound.
        toggleMulti()
        XCTAssertTrue(waitFor(10) { !socket.multiOutput }, "sound.multi off")
        XCTAssertFalse(socket.holdsSound)
        closeList()
    }

    /// The two-device check with a real web client (run by hand: a headless Chrome signed in as alice in the same room,
    /// driven by a script that sets `TT_UITEST_WEB_BASE` / `TT_UITEST_WEB_TOKEN` and `TT_UITEST_WEB_DONE`, a file this
    /// test writes when it has seen everything). The script activates the app from the web's list, then turns on
    /// "Play on several devices at once" and plays in the browser as well; the app's list follows.
    func testWithAWebClient() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_WEB_BASE"], let token = env["TT_UITEST_WEB_TOKEN"], let done = env["TT_UITEST_WEB_DONE"] else {
            throw XCTSkip("Run by the two-device check's script (TT_UITEST_WEB_BASE)")
        }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", pad ? "/rooms/testroom" : "/rooms/testroom/now-playing"])
        openList()
        let web = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH 'devices.row.' AND label BEGINSWITH 'Web Browser'")).firstMatch
        XCTAssertTrue(web.waitForExistence(timeout: 60), "the web browser in the list")
        shot("web-both-listed")
        // The web activates the app (option off): the app plays, the browser doesn't.
        XCTAssertTrue(waitFor(90) { self.appRow().label.hasSuffix(": plays") && web.label.hasSuffix(": doesn't play") },
                      "the app plays: \(appRow().label) / \(web.label)")
        shot("web-activated-app")
        // Several devices at once, the browser playing as well.
        XCTAssertTrue(waitFor(90) { self.appRow().label.hasSuffix(": plays") && web.label.hasSuffix(": plays") },
                      "both play: \(appRow().label) / \(web.label)")
        shot("web-both-play")
        try "done".write(toFile: done, atomically: true, encoding: .utf8)
        closeList()
    }

    func testSettingsNamesThisDevice() throws {
        let (base, token, song) = try env()
        let socket = try otherDevice(base: base, token: token, song: song)
        continueAfterFailure = false
        app = XCUIApplication()
        // In the room first, so the app's device is in the list, then the settings.
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/rooms/testroom"])
        XCTAssertTrue(waitFor(30) { socket.appDevice != nil }, "the app joined as a device")
        app.terminate()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/account/"])
        let field = element("settings.device")
        // Below the other preferences: scrolled to.
        XCTAssertTrue(element("settings.tabs").waitForExistence(timeout: 30), "the settings")
        for _ in 0..<12 where !field.exists || !field.isHittable {
            app.swipeUp()
        }
        if !field.waitForExistence(timeout: 10) {
            tree()
            XCTFail("Settings → This device")
        }
        clear(field)
        field.typeText("UI test phone")
        element("settings.device.save").tap()
        XCTAssertTrue(element("settings.device.status").waitForExistence(timeout: 10), "Saved.")
        XCTAssertTrue(waitFor(15) { (socket.appDevice?["name"] as? String) == "UI test phone" },
                      "the other device sees the name: \(String(describing: socket.appDevice))")
        shot("settings-this-device")
        // Back to the device's own name (empty), so later runs start from it.
        clear(field)
        element("settings.device.save").tap()
        XCTAssertTrue(waitFor(15) { (socket.appDevice?["name"] as? String) != "UI test phone" }, "the name reset")
    }
}

/// A room socket of the test that is another device of alice: `auth`, `join` with its own window and device id
/// (`deviceKind` web), `sound.claim`; it keeps the `devices` list it is sent.
final class DeviceSocket: NSObject {
    static let deviceId = "uitest-web-device"
    private let task: URLSessionWebSocketTask
    private let session: URLSession
    private let lock = NSLock()
    private let room: String
    private var _joined = false
    private var _holds = false
    private var _current = false
    private var _multi = false
    private var _app: [String: Any]?
    private var _error: String?

    var joined: Bool { lock.lock(); defer { lock.unlock() }; return _joined }
    var holdsSound: Bool { lock.lock(); defer { lock.unlock() }; return _holds }
    var hasCurrent: Bool { lock.lock(); defer { lock.unlock() }; return _current }
    var multiOutput: Bool { lock.lock(); defer { lock.unlock() }; return _multi }
    /// The app's device as this socket's `devices` list has it (the first that isn't this one).
    var appDevice: [String: Any]? { lock.lock(); defer { lock.unlock() }; return _app }
    var lastError: String? { lock.lock(); defer { lock.unlock() }; return _error }

    init(base: String, token: String, room: String) throws {
        var ws = base.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if ws.hasPrefix("https://") { ws = "wss://" + ws.dropFirst(8) } else if ws.hasPrefix("http://") { ws = "ws://" + ws.dropFirst(7) }
        guard let url = URL(string: ws + "/ws") else { throw XCTSkip("bad base URL") }
        session = URLSession(configuration: .ephemeral)
        task = session.webSocketTask(with: url)
        self.room = room
        super.init()
        task.resume()
        receive()
        send(["type": "auth", "rid": 1, "token": token])
    }

    func send(_ msg: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: msg), let text = String(data: data, encoding: .utf8) else { return }
        task.send(.string(text)) { [weak self] error in
            if let error = error { self?.set { $0._error = "\(error)" } }
        }
    }

    func claim() { send(["type": "sound.claim"]) }

    func close() {
        task.cancel(with: .normalClosure, reason: nil)
        session.invalidateAndCancel()
    }

    private func set(_ change: (DeviceSocket) -> Void) {
        lock.lock()
        change(self)
        lock.unlock()
    }

    private func receive() {
        task.receive { [weak self] result in
            guard let self = self else { return }
            switch result {
            case .failure(let error):
                self.set { $0._error = "\(error)" }
                return
            case .success(let message):
                if case .string(let text) = message { self.handle(text) }
                self.receive()
            }
        }
    }

    private func handle(_ text: String) {
        guard let data = text.data(using: .utf8),
              let msg = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let type = msg["type"] as? String else { return }
        let rid = (msg["rid"] as? NSNumber)?.intValue
        switch type {
        case "ack" where rid == 1:
            send(["type": "join", "rid": 2, "room": room, "mode": "listen", "windowId": "uitest-web-window",
                  "deviceId": DeviceSocket.deviceId, "deviceKind": "web"])
        case "ack" where rid == 2:
            set { $0._joined = true }
        case "error":
            set { $0._error = msg["message"] as? String ?? "error" }
        case "sound":
            let holder = (msg["holder"] as? Bool) ?? false
            set { $0._holds = holder }
        case "sound.released":
            set { $0._holds = false }
        case "devices":
            let items = msg["items"] as? [[String: Any]] ?? []
            let app = items.first { ($0["thisDevice"] as? Bool) != true && ($0["kind"] as? String) == "ios" }
            let multi = (msg["multiOutput"] as? Bool) ?? false
            set {
                $0._app = app
                $0._multi = multi
            }
        case "state", "timeline":
            let current = msg["current"]
            set { $0._current = current != nil && !(current is NSNull) }
        default:
            break
        }
    }
}
