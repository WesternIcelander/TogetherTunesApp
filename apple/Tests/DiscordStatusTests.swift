#if os(macOS)
import Darwin
import Foundation
import Shared
import XCTest
@testable import TogetherTunes

/// The Mac's Discord status (PLAN.md A9) on the shared controller and the `macosMain` transport, against a fake
/// Discord on a Unix socket in a folder of its own: the first-time question's Show and Don't show, the Settings switch,
/// and a build without an application ID.
@MainActor
final class DiscordStatusTests: XCTestCase {
    private var fake: FakeDiscord?
    private var model: DiscordStatusModel?

    override func tearDown() {
        model?.close()
        model = nil
        fake?.close()
        fake = nil
        super.tearDown()
    }

    private func start(_ initial: [String: String] = [:]) throws -> (DiscordStatusModel, MemoryKeyValueStore, FakeDiscord) {
        let fake = try FakeDiscord()
        self.fake = fake
        let store = MemoryKeyValueStore(initial: initial)
        let controller = try XCTUnwrap(MacDiscordStatus.shared.start(
            store: store, applicationId: "1576739349901606933", transport: MacDiscordStatus.shared.transportIn(dir: fake.dir)
        ))
        let model = DiscordStatusModel(controller: controller)
        self.model = model
        return (model, store, fake)
    }

    private func activity(_ title: String) -> PresenceActivity {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        return PresenceActivity(
            type: PresenceRules.shared.LISTENING, details: title, state: "Band", startMs: now - 5_000, endMs: KotlinLong(value: now + 200_000),
            largeImage: PresenceRules.shared.ICON_ASSET, largeText: nil, party: nil
        )
    }

    private func waitUntil(_ what: String, timeout: TimeInterval = 10, _ check: () -> Bool) async throws {
        let end = Date().addingTimeInterval(timeout)
        while !check() {
            if Date() > end { XCTFail("timed out waiting for \(what)"); return }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
    }

    func testTheQuestionIsAskedOnceDiscordIsSeenAndShowSendsTheStatus() async throws {
        let (model, store, fake) = try start()
        XCTAssertEqual(model.setting, .unset)
        try await waitUntil("the question") { model.prompt }
        XCTAssertTrue(model.connected)
        XCTAssertEqual(fake.handshakeClientId, "1576739349901606933")
        // Nothing is sent before the answer.
        model.controller.show(activity: activity("Song"))
        XCTAssertTrue(fake.activities.isEmpty)
        model.answerPrompt(true)
        try await waitUntil("the answer") { !model.prompt && model.setting == .on }
        XCTAssertTrue(model.enabled)
        XCTAssertEqual(store.get(key: PresenceController.companion.SETTING_KEY), "on")
        try await waitUntil("the status") { fake.activities.count == 1 }
        XCTAssertEqual(fake.activities.first??["details"] as? String, "Song")
        // The Settings switch off clears it.
        model.enabled = false
        try await waitUntil("the clearing") { fake.activities.count == 2 }
        XCTAssertNil(fake.activities[1])
        XCTAssertEqual(store.get(key: PresenceController.companion.SETTING_KEY), "off")
    }

    func testDontShowSwitchesItOffAndNothingIsSent() async throws {
        let (model, store, fake) = try start()
        model.controller.show(activity: activity("Song"))
        try await waitUntil("the question") { model.prompt }
        model.answerPrompt(false)
        try await waitUntil("the answer") { !model.prompt && model.setting == .off }
        XCTAssertFalse(model.enabled)
        XCTAssertEqual(store.get(key: PresenceController.companion.SETTING_KEY), "off")
        try await waitUntil("disconnected") { !model.connected }
        XCTAssertTrue(fake.activities.isEmpty)
    }

    func testOnAlreadyAsksNothingAndTheSwitchShowsIt() async throws {
        let (model, _, fake) = try start([PresenceController.companion.SETTING_KEY: "on"])
        XCTAssertTrue(model.enabled)
        model.controller.show(activity: activity("Tune"))
        try await waitUntil("the status") { fake.activities.count == 1 }
        XCTAssertFalse(model.prompt)
        XCTAssertEqual(fake.activities.first??["details"] as? String, "Tune")
        // No frame (signed out): cleared.
        model.follow(nil)
        try await waitUntil("the clearing") { fake.activities.count == 2 }
        XCTAssertNil(fake.activities[1])
    }

    func testNoApplicationIdIsNoDiscordStatus() {
        XCTAssertNil(MacDiscordStatus.shared.start(
            store: MemoryKeyValueStore(initial: [:]), applicationId: "", transport: MacDiscordStatus.shared.transportIn(dir: "/nonexistent")
        ))
    }
}

/// A fake Discord on `<dir>/discord-ipc-0`: READY for the handshake and a reply with the nonce for every command. It
/// records the handshake's client ID and each `SET_ACTIVITY`'s activity (nil: cleared).
private final class FakeDiscord: @unchecked Sendable {
    let dir: String
    private let path: String
    private let fd: Int32
    private let lock = NSLock()
    private var peer: Int32 = -1
    private var clientId: String?
    private var sets: [[String: Any]?] = []

    var handshakeClientId: String? { lock.lock(); defer { lock.unlock() }; return clientId }
    var activities: [[String: Any]?] { lock.lock(); defer { lock.unlock() }; return sets }

    init() throws {
        var template = Array("/tmp/ttsXXXXXX".utf8CString)
        guard mkdtemp(&template) != nil else { throw POSIXError(.EIO) }
        dir = String(cString: template)
        path = dir + "/discord-ipc-0"
        fd = socket(AF_UNIX, SOCK_STREAM, 0)
        var addr = sockaddr_un()
        addr.sun_family = sa_family_t(AF_UNIX)
        addr.sun_len = UInt8(MemoryLayout<sockaddr_un>.size)
        withUnsafeMutableBytes(of: &addr.sun_path) { buf in
            let bytes = Array(path.utf8)
            for (i, b) in bytes.enumerated() { buf[i] = b }
            buf[bytes.count] = 0
        }
        let bound = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(fd, $0, socklen_t(MemoryLayout<sockaddr_un>.size)) }
        }
        guard bound == 0, listen(fd, 1) == 0 else { throw POSIXError(.EADDRINUSE) }
        let t = Thread { [weak self] in self?.serve() }
        t.start()
    }

    private func serve() {
        let p = accept(fd, nil, nil)
        guard p >= 0 else { return }
        lock.lock(); peer = p; lock.unlock()
        while let header = read(p, 8) {
            let op = header.withUnsafeBytes { Int32(littleEndian: $0.load(fromByteOffset: 0, as: Int32.self)) }
            let len = header.withUnsafeBytes { Int(Int32(littleEndian: $0.load(fromByteOffset: 4, as: Int32.self))) }
            guard let body = read(p, len) else { return }
            let json = (try? JSONSerialization.jsonObject(with: body)) as? [String: Any] ?? [:]
            if op == 0 {
                lock.lock(); clientId = json["client_id"] as? String; lock.unlock()
                send(p, op: 1, #"{"cmd":"DISPATCH","evt":"READY"}"#)
            } else if op == 1 {
                let args = json["args"] as? [String: Any]
                lock.lock(); sets.append(args?["activity"] as? [String: Any]); lock.unlock()
                let nonce = json["nonce"] as? String ?? ""
                send(p, op: 1, #"{"cmd":"SET_ACTIVITY","nonce":"\#(nonce)"}"#)
            }
        }
    }

    private func read(_ p: Int32, _ n: Int) -> Data? {
        var out = Data(count: n)
        var at = 0
        while at < n {
            let r = out.withUnsafeMutableBytes { recv(p, $0.baseAddress! + at, n - at, 0) }
            if r <= 0 { return nil }
            at += r
        }
        return out
    }

    private func send(_ p: Int32, op: Int32, _ json: String) {
        var frame = Data()
        withUnsafeBytes(of: op.littleEndian) { frame.append(contentsOf: $0) }
        let body = Data(json.utf8)
        withUnsafeBytes(of: Int32(body.count).littleEndian) { frame.append(contentsOf: $0) }
        frame.append(body)
        _ = frame.withUnsafeBytes { Darwin.send(p, $0.baseAddress!, frame.count, 0) }
    }

    func close() {
        lock.lock(); let p = peer; lock.unlock()
        if p >= 0 { shutdown(p, SHUT_RDWR); Darwin.close(p) }
        shutdown(fd, SHUT_RDWR)
        Darwin.close(fd)
        unlink(path)
        rmdir(dir)
    }
}
#endif
