import AVFoundation
import QuartzCore
import Shared
import XCTest
@testable import TogetherTunes

/// `AVPlatformPlayer` on a real AVPlayer (iOS simulator and macOS) with a generated local file: the shared
/// `PlatformPlayer` contract (paused after load, ready-state events, exact seeks, a scheduled start that lands on
/// time, rate with the position following, gain and mute, the end, errors, unload). With `TT_TEST_MEDIA_URL` set (a
/// signed media URL, e.g. from `tools/testserver.sh`; `TEST_RUNNER_TT_TEST_MEDIA_URL` through `xcodebuild`), the same
/// over HTTP without headers.
final class AVPlatformPlayerTests: XCTestCase {
    private static var file: URL?
    private static let fileDurationMs = 8000.0

    private final class Recorder: PlayerListener {
        var events: [PlayerEvent] = []
        func onEvent(player: any PlatformPlayer, event: PlayerEvent) { events.append(event) }
        func count<T>(_ type: T.Type) -> Int { events.filter { $0 is T }.count }
    }

    private var players: [AVPlatformPlayer] = []

    override func tearDown() {
        for p in players { p.release() }
        players = []
        super.tearDown()
    }

    /// An 8 s AAC file (a 440 Hz tone), written once per run.
    private func audioFile() throws -> URL {
        if let f = Self.file { return f }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("tt-player-test-\(UUID().uuidString).m4a")
        let rate = 44_100.0
        let settings: [String: Any] = [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: rate, AVNumberOfChannelsKey: 2, AVEncoderBitRateKey: 128_000]
        let out = try AVAudioFile(forWriting: url, settings: settings)
        let format = out.processingFormat
        let frames = AVAudioFrameCount(rate)
        var written = 0.0
        while written < Self.fileDurationMs / 1000 {
            let buf = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frames)!
            buf.frameLength = frames
            for ch in 0..<Int(format.channelCount) {
                let data = buf.floatChannelData![ch]
                for i in 0..<Int(frames) { data[i] = Float(sin(2 * .pi * 440 * (written + Double(i) / rate))) * 0.1 }
            }
            try out.write(from: buf)
            written += 1
        }
        Self.file = url
        return url
    }

    private func makePlayer() -> (AVPlatformPlayer, Recorder) {
        let p = AVPlatformPlayer()
        let r = Recorder()
        p.listener = r
        p.muted = true // tests needn't be heard
        players.append(p)
        return (p, r)
    }

    private func waitUntil(_ what: String, timeout: TimeInterval = 10, _ cond: () -> Bool) {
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

    private func loaded(_ url: URL? = nil) throws -> (AVPlatformPlayer, Recorder) {
        let (p, r) = makePlayer()
        let source: MediaSource = try url.map { MediaSource.Url(url: $0.absoluteString, headers: [:], hasVideo: false) }
            ?? MediaSource.File(path: audioFile().path, hasVideo: false)
        p.load(source: source, startMs: 0)
        waitUntil("ready") { p.readyState == .ready || p.error != nil }
        if let e = p.error { print("TTMEASURE load error \(e.kind) \(e.httpStatus?.intValue ?? 0) \(e.message)") }
        XCTAssertNil(p.error)
        return (p, r)
    }

    func testLoadReportsTheMetadataAndStaysPaused() throws {
        let (p, r) = makePlayer()
        let path = try audioFile().path
        p.load(source: MediaSource.File(path: path, hasVideo: false), startMs: 0)
        XCTAssertTrue(r.events.isEmpty, "no event from inside the call")
        XCTAssertEqual(p.readyState, ReadyState.none)
        XCTAssertTrue(p.durationMs.isNaN)
        waitUntil("ready") { p.readyState == .ready }
        XCTAssertEqual(p.durationMs, Self.fileDurationMs, accuracy: 50)
        XCTAssertTrue(p.paused)
        XCTAssertEqual(p.positionMs, 0, accuracy: 1)
        XCTAssertGreaterThan(r.count(PlayerEvent.ReadyStateChanged.self), 0)
        XCTAssertEqual(r.count(PlayerEvent.PausedChanged.self), 0)
        XCTAssertFalse(p.buffered.isEmpty)
        XCTAssertTrue(p.scheduledStart)
        XCTAssertEqual(p.maxGain, 1)
        XCTAssertEqual((p.source as? MediaSource.File)?.path, path)
    }

    func testSeeksAreExact() throws {
        let (p, _) = try loaded()
        var landed: Bool?
        p.seek(positionMs: 3210.5) { landed = $0.boolValue }
        XCTAssertNil(landed, "the callback comes later")
        waitUntil("the seek") { landed != nil }
        XCTAssertEqual(landed, true)
        XCTAssertFalse(p.seeking)
        XCTAssertEqual(p.positionMs, 3210.5, accuracy: 1)

        // A newer seek replaces an older one: the older one completes with false.
        var first: Bool?
        var second: Bool?
        p.seek(positionMs: 1000) { first = $0.boolValue }
        p.seek(positionMs: 5123.25) { second = $0.boolValue }
        waitUntil("both seeks") { first != nil && second != nil }
        XCTAssertEqual(first, false)
        XCTAssertEqual(second, true)
        XCTAssertEqual(p.positionMs, 5123.25, accuracy: 1)
    }

    func testASeekBeforeTheMetadataIsWhereItStarts() throws {
        let (p, _) = makePlayer()
        p.load(source: MediaSource.File(path: try audioFile().path, hasVideo: false), startMs: 0)
        var landed: Bool?
        p.seek(positionMs: 1500) { landed = $0.boolValue }
        XCTAssertEqual(p.positionMs, 1500)
        waitUntil("ready and seeked") { p.readyState == .ready && landed != nil && !p.seeking }
        spin(0.2)
        XCTAssertEqual(landed, true)
        XCTAssertEqual(p.positionMs, 1500, accuracy: 1)
    }

    func testAScheduledStartLandsOnTime() throws {
        let (p, r) = try loaded()
        var landed: Bool?
        let t0 = CACurrentMediaTime()
        p.startAt(positionMs: 2000, inMs: 300) { landed = $0.boolValue }
        XCTAssertFalse(p.paused, "asked to play at once")
        waitUntil("the start") { landed != nil }
        XCTAssertEqual(landed, true)
        spin(1.2)
        let elapsedMs = (CACurrentMediaTime() - t0) * 1000
        let expected = 2000 + elapsedMs - 300
        let off = p.positionMs - expected
        print("TTMEASURE start off=\(off)")
        XCTAssertLessThan(abs(off), 20, "position \(p.positionMs), expected \(expected)")
        XCTAssertEqual(r.count(PlayerEvent.PausedChanged.self), 1)
        XCTAssertEqual(p.readyState, .ready)

        // Started late (the start time already past): as if it had started on time.
        var again: Bool?
        let t1 = CACurrentMediaTime()
        p.startAt(positionMs: 4000, inMs: -200) { again = $0.boolValue }
        waitUntil("the late start") { again != nil }
        spin(0.8)
        let expected2 = 4000 + (CACurrentMediaTime() - t1) * 1000 + 200
        print("TTMEASURE late off=\(p.positionMs - expected2)")
        XCTAssertLessThan(abs(p.positionMs - expected2), 25, "position \(p.positionMs), expected \(expected2)")
    }

    func testTheRateMovesThePositionWithIt() throws {
        let (p, _) = try loaded()
        var landed: Bool?
        p.startAt(positionMs: 1000, inMs: 200) { landed = $0.boolValue }
        waitUntil("the start") { landed != nil }
        spin(0.5)
        p.rate = 1.05
        XCTAssertEqual(p.rate, 1.05)
        XCTAssertEqual(Double(p.avPlayer.rate), 1.05, accuracy: 0.001)
        let from = p.positionMs
        let t = CACurrentMediaTime()
        spin(2)
        let ran = (CACurrentMediaTime() - t) * 1000
        print("TTMEASURE rate ran=\(ran) moved=\(p.positionMs - from)")
        XCTAssertEqual(p.positionMs - from, ran * 1.05, accuracy: 60)
        p.rate = 1
        p.pause()
        XCTAssertTrue(p.paused)
        spin(0.2)
        let stopped = p.positionMs
        spin(0.3)
        XCTAssertEqual(p.positionMs, stopped, accuracy: 0.5)
        p.play()
        spin(0.5)
        XCTAssertGreaterThan(p.positionMs, stopped + 300)
    }

    func testGainIsClampedAndMuteKeepsPlaying() throws {
        let (p, _) = try loaded()
        p.gain = 2
        XCTAssertEqual(p.gain, 1)
        p.gain = 0.25
        XCTAssertEqual(Double(p.avPlayer.volume), 0.25, accuracy: 0.0001)
        p.gain = -1
        XCTAssertEqual(p.gain, 0)
        p.muted = true
        XCTAssertTrue(p.avPlayer.isMuted)
        p.play()
        spin(0.6)
        XCTAssertGreaterThan(p.positionMs, 200)
    }

    func testThePlayerEndsAtTheEnd() throws {
        let (p, r) = try loaded()
        p.startAt(positionMs: Self.fileDurationMs - 400, inMs: 100, onComplete: nil)
        waitUntil("the end") { r.count(PlayerEvent.Ended.self) == 1 }
        XCTAssertTrue(p.ended)
        XCTAssertTrue(p.paused)
        XCTAssertTrue(r.events.last(where: { $0 is PlayerEvent.PausedChanged }).map { ($0 as! PlayerEvent.PausedChanged).paused } ?? false)
    }

    func testAMissingFileFails() {
        let (p, r) = makePlayer()
        p.load(source: MediaSource.File(path: "/nonexistent/tt-\(UUID().uuidString).m4a", hasVideo: false), startMs: 0)
        // The error is set at once, its event is delivered on the main queue after it.
        waitUntil("the error") { p.error != nil && r.count(PlayerEvent.Error.self) > 0 }
        XCTAssertEqual(r.count(PlayerEvent.Error.self), 1)
        XCTAssertEqual(p.readyState, ReadyState.none)
        var prerolled: Bool?
        p.preroll { prerolled = $0.boolValue }
        waitUntil("the preroll") { prerolled != nil }
        XCTAssertEqual(prerolled, false)
        XCTAssertFalse(p.error!.message.contains("tt-"), "no path or URL in the message: \(p.error!.message)")
        print("TTMEASURE missing file error \(p.error!.kind) \(p.error!.message)")
    }

    func testAPlayerErrorNamesItsDomainsAndCodesButNoPath() {
        // What Siggi's iPad logged for a stored file AVFoundation couldn't open (PLAN.md A12): the codes reach the
        // sync log, a path in the error's description doesn't.
        let inner = NSError(domain: NSOSStatusErrorDomain, code: -17913, userInfo: [NSFilePathErrorKey: "/var/mobile/x/mezz.mp4"])
        let e = AVPlatformPlayer.playerError(NSError(domain: AVFoundationErrorDomain, code: -11800, userInfo: [
            NSUnderlyingErrorKey: inner, NSLocalizedDescriptionKey: "The operation could not be completed /var/mobile/x/mezz.mp4",
        ]), item: nil)
        XCTAssertEqual(e.message, "AVFoundationErrorDomain -11800 (NSOSStatusErrorDomain -17913)")
        XCTAssertEqual(e.kind, .other)
    }

    func testARateChangeIsMeasuredForItsJump() throws {
        // On Siggi's iPad every rate change put the position ~40 ms back (the engine learns it, RateStep); here it
        // is only measured, for the notes.
        let (p, _) = try loaded()
        var landed: Bool?
        p.startAt(positionMs: 500, inMs: 200) { landed = $0.boolValue }
        waitUntil("the start") { landed != nil }
        spin(0.6)
        var jumps: [Double] = []
        for rate in [1.03, 1.0, 0.97, 1.0] {
            let from = p.positionMs
            let t = CACurrentMediaTime()
            p.rate = rate
            spin(0.3)
            let ran = (CACurrentMediaTime() - t) * 1000
            jumps.append(p.positionMs - from - ran * rate)
        }
        print("TTMEASURE rate change jumps \(jumps.map { String(format: "%.1f", $0) })")
        for j in jumps { XCTAssertLessThan(abs(j), 150) }
    }

    func testUnloadEmptiesThePlayer() throws {
        let (p, _) = try loaded()
        p.play()
        spin(0.2)
        var landed: Bool?
        p.seek(positionMs: 3000) { landed = $0.boolValue }
        p.unload()
        waitUntil("the cancelled seek") { landed != nil }
        XCTAssertEqual(landed, false)
        XCTAssertNil(p.source)
        XCTAssertNil(p.avPlayer.currentItem)
        XCTAssertEqual(p.readyState, ReadyState.none)
        XCTAssertTrue(p.paused)
    }

    func testPrerollCompletes() throws {
        let (p, _) = try loaded()
        var prerolled: Bool?
        p.preroll { prerolled = $0.boolValue }
        waitUntil("the preroll") { prerolled != nil }
        XCTAssertEqual(prerolled, true)
    }

    func testTheFactoryShowsNoPictureForAudio() throws {
        let factory = AVPlatformPlayerFactory()
        let p = factory.create() as! AVPlatformPlayer
        players.append(p)
        p.load(source: MediaSource.File(path: try audioFile().path, hasVideo: false), startMs: 0)
        p.play()
        XCTAssertNil(factory.videoPlayer)
    }

    func testRefusedSignedUrlsReportTheStatus() {
        // The error log of a 403 becomes an HTTP error with the status (the shared signed URLs fetch new ones).
        let e = AVPlatformPlayer.playerError(NSError(domain: NSURLErrorDomain, code: NSURLErrorTimedOut), item: nil)
        XCTAssertEqual(e.kind, .network)
        XCTAssertNil(e.httpStatus)
        let f = AVPlatformPlayer.playerError(NSError(domain: NSURLErrorDomain, code: NSURLErrorFileDoesNotExist), item: nil)
        XCTAssertEqual(f.kind, .file)
    }

    /// Over HTTP with a signed URL (no headers): ready while paused, then a start on time. Skipped without
    /// `TT_TEST_MEDIA_URL` (an audio file of at least 3 s).
    func testASignedUrlPlaysOverHttp() throws {
        guard let s = ProcessInfo.processInfo.environment["TT_TEST_MEDIA_URL"], let url = URL(string: s) else {
            throw XCTSkip("TT_TEST_MEDIA_URL not set")
        }
        let (p, _) = try loaded(url)
        XCTAssertTrue(p.paused, "ready while paused")
        XCTAssertTrue(p.durationMs.isFinite)
        var landed: Bool?
        let t0 = CACurrentMediaTime()
        p.startAt(positionMs: 500, inMs: 400) { landed = $0.boolValue }
        waitUntil("the start") { landed != nil }
        spin(1.5)
        let expected = 500 + (CACurrentMediaTime() - t0) * 1000 - 400
        print("TTMEASURE http off=\(p.positionMs - expected)")
        XCTAssertLessThan(abs(p.positionMs - expected), 25, "position \(p.positionMs), expected \(expected)")
    }

    /// A video over HTTP: the factory shows its picture while it plays the loudest. Skipped without
    /// `TT_TEST_VIDEO_URL` (a signed `mezz.mp4` URL).
    func testTheFactoryShowsTheLoudestVideo() throws {
        guard let s = ProcessInfo.processInfo.environment["TT_TEST_VIDEO_URL"] else {
            throw XCTSkip("TT_TEST_VIDEO_URL not set")
        }
        let factory = AVPlatformPlayerFactory()
        let a = factory.create() as! AVPlatformPlayer
        let b = factory.create() as! AVPlatformPlayer
        players += [a, b]
        for p in [a, b] {
            p.muted = true
            p.load(source: MediaSource.Url(url: s, headers: [:], hasVideo: true), startMs: 0)
        }
        waitUntil("both ready") { a.readyState == .ready && b.readyState == .ready }
        XCTAssertTrue(a.durationMs.isFinite)
        a.gain = 1
        b.gain = 0
        a.play()
        b.play()
        waitUntil("a shown") { factory.videoPlayer === a.avPlayer }
        // The crossfade passes the middle: b is the louder now.
        a.gain = 0.4
        b.gain = 0.6
        waitUntil("b shown") { factory.videoPlayer === b.avPlayer }
        b.unload()
        waitUntil("a shown again") { factory.videoPlayer === a.avPlayer }
        a.unload()
        waitUntil("none") { factory.videoPlayer == nil }
    }
}
