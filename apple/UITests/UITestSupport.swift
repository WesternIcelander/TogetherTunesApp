import XCTest

extension XCUIApplication {
    /// Launches the app for `test` with `arguments` plus `-dumpAnimations` (the app's debug animation dump,
    /// `debug.animations`), so a failure or an idle stall of `test` comes with the list of what was animating.
    func launch(for test: XCTestCase, _ arguments: [String]) {
        launchArguments = arguments + ["-dumpAnimations"]
        AnimationWatch.shared.watch(self, in: test)
        launch()
    }
}

extension XCTestCase {
    /// Attaches the app's animation dump (`debug.animations`) and a screenshot, named after `reason`.
    func attachAnimationDump(_ app: XCUIApplication, _ reason: String) {
        let element = app.descendants(matching: .any)["debug.animations"].firstMatch
        let dump = element.exists ? (element.value as? String ?? "(no value)") : "(no debug.animations element)"
        let text = XCTAttachment(string: dump)
        text.name = "animations-" + reason
        text.lifetime = .keepAlways
        add(text)
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "animations-" + reason
        shot.lifetime = .keepAlways
        add(shot)
    }
}

/// Watches the running UI test: a recorded failure attaches the animation dump, and so does an idle stall, at the
/// test's end. A stall is XCUITest giving up its wait for the app to idle ("App animations complete notification not
/// received"; an action then took ≥ 60 s). XCTest writes its activity log to the runner's stdout / stderr, so they
/// are passed through a pipe that is read for that line. (A heartbeat on the main queue can't see a stall: the main
/// run loop keeps running while an action waits. The dump is attached at the end rather than at the stall, since the
/// app can't be queried from inside a waiting action; the app logs every change of its dump with a time stamp, see
/// `AnimationDump`.)
final class AnimationWatch: NSObject, XCTestObservation {
    static let shared = AnimationWatch()

    private weak var app: XCUIApplication?
    private weak var test: XCTestCase?
    private var attaching = false
    private let lock = NSLock()
    private var stallsSeen = 0
    private var stallsAtStart = 0

    private override init() {
        super.init()
        XCTestObservationCenter.shared.addTestObserver(self)
        teeOutput()
    }

    func watch(_ app: XCUIApplication, in test: XCTestCase) {
        let first = self.test !== test
        self.app = app
        self.test = test
        if first {
            stallsAtStart = stalls
            test.addTeardownBlock { [weak self, weak test, weak app] in
                guard let self, let test else { return }
                let n = self.stalls - self.stallsAtStart
                guard n > 0 else { return }
                NSLog("AnimationWatch: %d idle stall(s) in %@", n, test.name)
                if let app { self.attach(test, app, "idle-stalls-\(n)") }
            }
        }
    }

    private var stalls: Int {
        lock.lock()
        defer { lock.unlock() }
        return stallsSeen
    }

    /// Passes stdout and stderr through a pipe, on to where they went, counting the idle stalls in them.
    private func teeOutput() {
        let pipe = Pipe()
        fflush(stdout)
        fflush(stderr)
        let out = dup(1)
        dup2(pipe.fileHandleForWriting.fileDescriptor, 1)
        dup2(pipe.fileHandleForWriting.fileDescriptor, 2)
        setvbuf(stdout, nil, _IOLBF, 0)
        let reader = pipe.fileHandleForReading
        let marker = Array("animations complete notification not received".utf8)
        Thread.detachNewThread { [weak self] in
            var line: [UInt8] = []
            while true {
                let data = reader.availableData
                if data.isEmpty { return }
                data.withUnsafeBytes { raw in _ = write(out, raw.baseAddress, raw.count) }
                for byte in data {
                    if byte == 10 {
                        if line.count >= marker.count, Self.contains(line, marker) {
                            self?.lock.lock()
                            self?.stallsSeen += 1
                            self?.lock.unlock()
                        }
                        line.removeAll(keepingCapacity: true)
                    } else if line.count < 4096 {
                        line.append(byte)
                    }
                }
            }
        }
    }

    private static func contains(_ line: [UInt8], _ marker: [UInt8]) -> Bool {
        guard line.count >= marker.count else { return false }
        for start in 0...(line.count - marker.count) where line[start] == marker[0] {
            if Array(line[start..<(start + marker.count)]) == marker { return true }
        }
        return false
    }

    private func attach(_ test: XCTestCase, _ app: XCUIApplication, _ reason: String) {
        guard !attaching, app.state == .runningForeground || app.state == .runningBackground else { return }
        attaching = true
        defer { attaching = false }
        test.attachAnimationDump(app, reason)
    }

    func testCase(_ testCase: XCTestCase, didRecord issue: XCTIssue) {
        guard testCase === test, let app else { return }
        attach(testCase, app, "failure")
    }

    func testCaseDidFinish(_ testCase: XCTestCase) {
        if testCase === test {
            app = nil
            test = nil
        }
    }
}
