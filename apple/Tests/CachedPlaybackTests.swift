import AVFoundation
import QuartzCore
import Shared
import XCTest
@testable import TogetherTunes

/// Play while downloading on Apple (PLAN.md A10): `AVPlatformPlayer` reads a `MediaSource.Cached` file through the
/// shared range reader via `CachedResourceLoader` (`ttcache://`), against the test server. From an empty cache (a
/// `PlayerCacheRig` of its own) a fixture song starts about as fast as streaming it from a signed URL, A3's checks hold
/// through the reader (exact seeks, a scheduled start on time, the end), the cached copy is complete afterwards and
/// every byte came from the server once. Skipped without `TT_TEST_BASE_URL` and `TT_TEST_TOKEN` (a bearer token of a
/// fixture user; through `xcodebuild` as `TEST_RUNNER_TT_TEST_BASE_URL` / `TEST_RUNNER_TT_TEST_TOKEN`). Prints
/// `TTMEASURE cache …` lines.
final class CachedPlaybackTests: XCTestCase {
    private var players: [AVPlatformPlayer] = []
    private var rig: PlayerCacheRig?
    private var dir: URL?

    override func tearDown() {
        for p in players { p.release() }
        players = []
        rig?.close()
        rig = nil
        if let dir { try? FileManager.default.removeItem(at: dir) }
        super.tearDown()
    }

    private func makeRig() throws -> PlayerCacheRig {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_TEST_BASE_URL"], let token = env["TT_TEST_TOKEN"] else {
            throw XCTSkip("TT_TEST_BASE_URL / TT_TEST_TOKEN not set")
        }
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("tt-cache-test-\(UUID().uuidString)")
        dir = d
        let r = PlayerCacheRig(dir: d.path, baseUrl: base, token: token, drivers: NativeOfflineDriverFactory())
        rig = r
        return r
    }

    private func makePlayer() -> AVPlatformPlayer {
        let p = AVPlatformPlayer()
        p.muted = true
        players.append(p)
        return p
    }

    private func waitUntil(_ what: String, timeout: TimeInterval = 15, _ cond: () -> Bool) {
        let end = Date().addingTimeInterval(timeout)
        while !cond() {
            if Date() > end {
                XCTFail("timed out waiting for \(what)")
                return
            }
            RunLoop.main.run(until: Date().addingTimeInterval(0.005))
        }
    }

    private func spin(_ seconds: TimeInterval) {
        RunLoop.main.run(until: Date().addingTimeInterval(seconds))
    }

    private final class Box<T> { var value: Result<T, Error>? }

    /// Runs a Kotlin suspend call while the main run loop spins (the players need it).
    private func run<T>(_ what: String, _ op: @escaping () async throws -> T) throws -> T {
        let box = Box<T>()
        Task.detached {
            do { box.value = .success(try await op()) } catch { box.value = .failure(error) }
        }
        waitUntil(what, timeout: 40) { box.value != nil }
        guard let v = box.value else { throw XCTSkip("\(what) didn't finish") }
        return try v.get()
    }

    /// Loads, waits until ready, plays, waits until it moves: ms to ready and to moving.
    private func start(_ p: AVPlatformPlayer, _ source: MediaSource) -> (Double, Double) {
        let t0 = CACurrentMediaTime()
        p.load(source: source, startMs: 0)
        waitUntil("ready") { p.readyState == .ready || p.error != nil }
        XCTAssertNil(p.error, "\(String(describing: p.error))")
        let ready = (CACurrentMediaTime() - t0) * 1000
        p.play()
        waitUntil("moving") { p.positionMs > 100 || p.error != nil }
        return (ready, (CACurrentMediaTime() - t0) * 1000)
    }

    func testASongFromAnEmptyCacheStartsLikeAStreamAndIsStoredOnce() throws {
        let rig = try makeRig()
        let ref = try run("a song") { try await rig.firstReady(kind: "audio", fileName: "audio.m4a") }
        let signed = try run("signed URLs") { try await rig.signedUrl(ref: ref) }

        // Warm up AVFoundation's decoder and output once.
        let warm = makePlayer()
        _ = start(warm, MediaSource.Url(url: signed, headers: [:], hasVideo: false))
        warm.release()

        let streamed = makePlayer()
        let (streamReady, streamMoving) = start(streamed, MediaSource.Url(url: signed, headers: [:], hasVideo: false))
        streamed.unload()
        let cached = makePlayer()
        let (cacheReady, cacheMoving) = start(cached, rig.source(ref: ref, hasVideo: false))
        print("TTMEASURE cache start: stream ready \(Int(streamReady)) ms, moving \(Int(streamMoving)) ms; cache ready \(Int(cacheReady)) ms, moving \(Int(cacheMoving)) ms")
        XCTAssertLessThan(cacheMoving, streamMoving * 2 + 300, "through the cache \(cacheMoving) ms, streamed \(streamMoving) ms")
        cached.pause()

        // A3 through the reader: exact seeks, a scheduled start on time, the end.
        let p = makePlayer()
        p.load(source: rig.source(ref: ref, hasVideo: false), startMs: 0)
        waitUntil("ready") { p.readyState == .ready || p.error != nil }
        XCTAssertNil(p.error)
        for target in [1234.0, 2501.0, 377.0, 3333.0] {
            var landed: Bool?
            p.seek(positionMs: target) { landed = $0.boolValue }
            waitUntil("the seek to \(target)") { landed != nil }
            XCTAssertEqual(landed, true)
            XCTAssertEqual(p.positionMs, target, accuracy: 1, "seek to \(target)")
        }
        var started: Bool?
        let t0 = CACurrentMediaTime()
        p.startAt(positionMs: 500, inMs: 300) { started = $0.boolValue }
        waitUntil("the start") { started != nil }
        XCTAssertEqual(started, true)
        spin(1.2)
        let expected = 500 + (CACurrentMediaTime() - t0) * 1000 - 300
        print("TTMEASURE cache scheduled start off=\(p.positionMs - expected)")
        XCTAssertLessThan(abs(p.positionMs - expected), 25, "position \(p.positionMs), expected \(expected)")
        var ended = false
        p.seek(positionMs: p.durationMs - 400, onComplete: nil)
        p.play()
        waitUntil("the end") { ended = p.ended; return ended }
        XCTAssertTrue(p.paused)

        // The rest follows in the background: complete, and every byte came once.
        let path = try run("the complete copy") { try await rig.awaitComplete(ref: ref, timeoutMs: 30_000) }
        XCTAssertNotNil(path, "the cached copy is complete")
        let length = try run("the length") { try await rig.completeLength(ref: ref).int64Value }
        let served = try run("served") { try await rig.bytesServed(ref: ref).int64Value }
        let twice = try run("twice") { try await rig.bytesServedTwice(ref: ref).int64Value }
        let requests = try run("requests") { try await rig.requests(ref: ref).int32Value }
        print("TTMEASURE cache bytes: file \(length), served \(served) (twice \(twice)) in \(requests) requests")
        XCTAssertGreaterThan(length, 0)
        XCTAssertEqual(served, length, "each byte once")
        XCTAssertEqual(twice, 0, "no byte twice")
        if let path, let signedUrl = URL(string: signed) {
            let whole = try Data(contentsOf: signedUrl)
            XCTAssertEqual(try Data(contentsOf: URL(fileURLWithPath: path)), whole, "the cached copy is the file")
        }

        // Unloading lets the file go.
        p.unload()
        cached.unload()
    }

    func testAFileThatCantBeReadFailsThePlayer() throws {
        let rig = try makeRig()
        let p = makePlayer()
        p.load(source: rig.source(ref: rig.ref(itemId: "01a2238a-0000-7000-8000-000000000000", mediaVersion: 1, fileName: "audio.m4a"), hasVideo: false), startMs: 0)
        waitUntil("the error", timeout: 40) { p.error != nil }
        print("TTMEASURE cache missing file: \(String(describing: p.error))")
        XCTAssertEqual(p.error?.kind, .network)
    }
}
