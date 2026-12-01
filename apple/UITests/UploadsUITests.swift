import XCTest

/// "+ Upload files" against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`. The system's document picker can't be driven, so
/// the app "picks" the files named in `TT_UITEST_UPLOAD_FILES` (debug builds); `tools/ios-uitests.sh` makes them with
/// ffmpeg (`TEST_RUNNER_TT_UITEST_UPLOAD_DIR`; skipped without). Liked Songs asks for the video's type while it
/// uploads and adds both files; Movies skips the song and names it; a 24 MB video goes up in three chunks over the
/// background session while the app is in the background. Runs on an iPhone (narrow) and an iPad (wide).
final class UploadsUITests: XCTestCase {
    private var app: XCUIApplication!
    private var dir = ""

    private func launch(_ link: String, files: [String]) throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard let d = env["TT_UITEST_UPLOAD_DIR"], !d.isEmpty else { throw XCTSkip("No upload media (TT_UITEST_UPLOAD_DIR)") }
        dir = d
        continueAfterFailure = false
        app = XCUIApplication()
        app.launchEnvironment["TT_UITEST_UPLOAD_FILES"] = files.map { d + "/" + $0 }.joined(separator: "|")
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", link])
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    /// Polls `condition` for up to `timeout` seconds.
    private func waitFor(_ timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private var idiom: String { UIDevice.current.userInterfaceIdiom == .pad ? "ipad" : "iphone" }

    func testLikedSongsAsksForTheVideosTypeWhileItUploads() throws {
        try launch("/liked", files: ["upload song.wav", "upload clip.mp4"])
        let button = element("list.upload")
        XCTAssertTrue(button.waitForExistence(timeout: 30), "+ Upload files on Liked Songs")
        XCTAssertEqual(button.label, "+ Upload files")
        button.tap()

        // The question comes at once; the files upload meanwhile.
        let question = element("uploadType.question")
        XCTAssertTrue(question.waitForExistence(timeout: 15), "the Media type sheet")
        XCTAssertEqual(question.label, "upload clip.mp4: what kind of video is this? It is uploading meanwhile.")
        XCTAssertTrue(element("uploadType.leave").exists, "Leave uncategorized")
        shot("\(idiom)-upload-type")
        // Show needs its name.
        element("uploadType.type.show").tap()
        app.buttons["uploadType.ok"].tap()
        XCTAssertTrue(element("uploadType.error").waitForExistence(timeout: 5))
        element("uploadType.type.video").tap()
        app.buttons["uploadType.ok"].tap()
        XCTAssertTrue(waitFor(10) { !question.exists }, "the sheet closes")

        let summary = element("uploads.summary")
        XCTAssertTrue(summary.waitForExistence(timeout: 60), "the box's summary")
        XCTAssertEqual(summary.label, "2 files added to Liked Songs.")
        XCTAssertEqual(element("uploads.title").label, "Uploading to Liked Songs")
        XCTAssertEqual(element("uploads.line.0.text").label, "Added")
        XCTAssertEqual(element("uploads.line.1.text").label, "Added")
        XCTAssertTrue(waitFor(10) { self.element("list.notice").exists }, "the list's notice")
        shot("\(idiom)-upload-done")
        // The box goes by itself after a few seconds (no failures).
        XCTAssertTrue(waitFor(15) { !summary.exists }, "the box goes")
    }

    func testMoviesSkipsTheSongAndNamesIt() throws {
        try launch("/movies", files: ["upload song.wav", "upload clip.mp4"])
        let button = element("list.upload")
        XCTAssertTrue(button.waitForExistence(timeout: 30), "+ Upload files on Movies")
        button.tap()
        let summary = element("uploads.summary")
        XCTAssertTrue(summary.waitForExistence(timeout: 60))
        XCTAssertEqual(summary.label, "1 file added to Movies. Not added: upload song.wav: Only video files can go in Movies")
        XCTAssertFalse(element("uploadType.question").exists, "Movies gives the type: no question")
        XCTAssertFalse(element("uploads.line.1").exists, "only the video uploads")
        shot("\(idiom)-upload-movies")
        // It stays (it names a failure) until closed.
        Thread.sleep(forTimeInterval: 6)
        XCTAssertTrue(summary.exists)
        app.buttons["uploads.close"].tap()
        XCTAssertTrue(waitFor(10) { !summary.exists })
    }

    func testABigVideoGoesOnInTheBackground() throws {
        try launch("/videos", files: ["upload big.mp4"])
        let button = element("list.upload")
        XCTAssertTrue(button.waitForExistence(timeout: 30), "+ Upload files on Videos")
        button.tap()
        XCTAssertTrue(element("uploads.box").waitForExistence(timeout: 15))
        // The app leaves the screen while the chunks go up; the system carries them on (background session).
        XCUIDevice.shared.press(.home)
        Thread.sleep(forTimeInterval: 25)
        app.activate()
        // The box may have gone already (4 s after it was through); the list's notice stays.
        let notice = element("list.notice")
        XCTAssertTrue(waitFor(60) { notice.exists && notice.label == "1 file added to Videos." }, "done while away (or soon after)")
        shot("\(idiom)-upload-background")
    }
}
