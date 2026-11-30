import XCTest

/// Move player here against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without them; the token is never
/// printed), plus `TEST_RUNNER_TT_UITEST_SONG` (a ready song, queued when the room has nothing current). The test
/// itself is another window of alice: a room socket with its own window id that holds the sound. The app then loads
/// nothing and shows the card with **Move player here** (the room view; the Now Playing View on an iPad, the Now
/// Playing tab on an iPhone); tapping it takes the sound, and the test's socket gets `sound.released`.
final class MovePlayerHereUITests: XCTestCase {
    private var app: XCUIApplication!
    private var holder: SoundHolderSocket?

    override func tearDown() {
        holder?.close()
        holder = nil
        super.tearDown()
    }

    private func env() throws -> (base: String, token: String, song: String?) {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        return (base, token, env["TT_UITEST_SONG"])
    }

    private func launch(_ link: String, base: String, token: String) {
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

    private func waitFor(_ timeout: TimeInterval = 10, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// Another window of alice in the fixture room that holds the sound, with something current to play.
    private func holdTheSound(base: String, token: String, song: String?) throws -> SoundHolderSocket {
        let s = try SoundHolderSocket(base: base, token: token, room: "testroom")
        holder = s
        XCTAssertTrue(waitFor(15) { s.joined }, "the test's socket joined: \(s.lastError ?? "")")
        if !s.hasCurrent {
            guard let song = song, !song.isEmpty else { throw XCTSkip("Nothing current and no TT_UITEST_SONG to queue") }
            s.send(["type": "queue.add", "rid": 3, "itemId": song])
            XCTAssertTrue(waitFor(15) { s.hasCurrent }, "something current")
        }
        // Paused, so a short song doesn't end during the test (Move player here shows while paused too).
        s.send(["type": "pause"])
        XCTAssertTrue(waitFor(15) { s.paused && s.hasCurrent }, "paused with something current")
        s.claim()
        XCTAssertTrue(waitFor(15) { s.holdsSound }, "the test's window holds the sound")
        return s
    }

    /// Taps the button `id` and checks the sound moved to the app (the test's socket released, the button gone).
    private func moveHere(_ id: String, socket: SoundHolderSocket) {
        let button = element(id)
        if !button.waitForExistence(timeout: 30) {
            tree()
            XCTFail("Move player here (\(id))")
        }
        XCTAssertEqual(button.label, "Move player here")
        shot(id)
        button.tap()
        XCTAssertTrue(waitFor(15) { !socket.holdsSound }, "the test's window was released")
        XCTAssertTrue(waitFor(10) { !self.element(id).exists }, "no button once the sound is here")
    }

    func testRoomViewCardOffersMovePlayerHere() throws {
        let (base, token, song) = try env()
        let socket = try holdTheSound(base: base, token: token, song: song)
        launch("/rooms/testroom", base: base, token: token)
        if !element("rv.card").waitForExistence(timeout: 30) {
            tree()
            XCTFail("the room view's card (nothing loads here)")
        }
        moveHere("rv.moveHere", socket: socket)
        shot("room-view-moved")
        // The test's window takes the sound back: the button returns.
        socket.claim()
        XCTAssertTrue(element("rv.moveHere").waitForExistence(timeout: 15), "the button again")
        // And back to the app, so the room isn't left to the test's window (closed in tearDown, the server keeps its
        // sound for 10 s and then nobody has it): the tests after this one would get the card with Move player here.
        moveHere("rv.moveHere", socket: socket)
    }

    func testNowPlayingOffersMovePlayerHere() throws {
        let (base, token, song) = try env()
        let socket = try holdTheSound(base: base, token: token, song: song)
        launch("/rooms/testroom/now-playing", base: base, token: token)
        let id = UIDevice.current.userInterfaceIdiom == .pad ? "now.moveHere" : "narrow.np.moveHere"
        moveHere(id, socket: socket)
        shot("now-playing-moved")
    }
}

/// A room socket of the test (another window of alice): `auth`, `join` with its own window id, `sound.claim`.
final class SoundHolderSocket: NSObject {
    private let task: URLSessionWebSocketTask
    private let session: URLSession
    private let lock = NSLock()
    private var _joined = false
    private var _holds = false
    private var _current = false
    private var _paused = false
    private var _error: String?

    var joined: Bool { lock.lock(); defer { lock.unlock() }; return _joined }
    var holdsSound: Bool { lock.lock(); defer { lock.unlock() }; return _holds }
    var hasCurrent: Bool { lock.lock(); defer { lock.unlock() }; return _current }
    var paused: Bool { lock.lock(); defer { lock.unlock() }; return _paused }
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

    private let room: String

    func send(_ msg: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: msg), let text = String(data: data, encoding: .utf8) else { return }
        task.send(.string(text)) { [weak self] error in
            if let error = error { self?.set { $0._error = "\(error)" } }
        }
    }

    func claim() {
        send(["type": "sound.claim"])
    }

    func close() {
        task.cancel(with: .normalClosure, reason: nil)
        session.invalidateAndCancel()
    }

    private func set(_ change: (SoundHolderSocket) -> Void) {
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
            send(["type": "join", "rid": 2, "room": room, "mode": "listen", "windowId": "uitest-holder-window"])
        case "ack" where rid == 2:
            set { $0._joined = true }
        case "error":
            set { $0._error = msg["message"] as? String ?? "error" }
        case "sound":
            let holder = (msg["holder"] as? Bool) ?? false
            set { $0._holds = holder }
        case "sound.released":
            set { $0._holds = false }
        case "state", "timeline":
            // The full state and the timeline delta carry the current entry (left out: none).
            let current = msg["current"]
            let timeline = (msg["timeline"] as? [String: Any])?["state"] as? String
            set {
                $0._current = current != nil && !(current is NSNull)
                $0._paused = timeline == "paused"
            }
        default:
            break
        }
    }
}
