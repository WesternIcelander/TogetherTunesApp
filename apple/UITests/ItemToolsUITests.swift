import XCTest

/// The item tools against a running test server (`tools/testserver.sh`), signed in as the fixture's alice (an admin)
/// with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` and the fixture's item ids as
/// `TEST_RUNNER_TT_UITEST_SONG` (`audioCover`), `TEST_RUNNER_TT_UITEST_SONG2` (`audioNoCover`, whose trim is saved and
/// undone) and `TEST_RUNNER_TT_UITEST_MV` (`mvLandscape`); skipped without them (the token is never printed). Covers
/// the audio trim (typed times, a typo's problem, Preview / Stop through the page's player), Delete record's question,
/// an external link added in Edit details, saved, shown under Linked media and removed again, Find a music video's
/// sheet with the server's refusal (the fixture has no video service), a trim saved and undone, and a music video's
/// two trim parts with the picture and Play / Pause.
final class ItemToolsUITests: XCTestCase {
    private var app: XCUIApplication!

    private func launch(_ key: String) throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty,
              let id = env[key], !id.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN / \(key))")
        }
        continueAfterFailure = false
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/items/" + id])
        XCTAssertTrue(element("item.cover").waitForExistence(timeout: 30), "the page loads")
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func waitFor(_ timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// Scrolls the page until `id` is on screen and clear of the bars.
    @discardableResult
    private func scrollTo(_ id: String, up: Bool = false) -> XCUIElement {
        let e = element(id)
        var tries = 0
        while !clear(of: e) && tries < 40 {
            let page = element("item.page")
            let goUp = e.exists ? e.frame.midY < page.frame.midY : up
            // Small drags near it, so a row isn't skipped over; larger ones while it isn't made yet.
            let d = e.exists ? 0.125 : 0.25
            let from = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.475 - d : 0.475 + d))
            let to = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.475 + d : 0.475 - d))
            from.press(forDuration: 0.05, thenDragTo: to)
            tries += 1
        }
        return e
    }

    private func clear(of e: XCUIElement) -> Bool {
        guard e.exists, e.isHittable else { return false }
        let mini = element("mini.player")
        let bottom = mini.exists ? mini.frame.minY : app.windows.firstMatch.frame.maxY - 150
        let top = app.navigationBars.firstMatch.exists ? app.navigationBars.firstMatch.frame.maxY : 0
        return e.frame.minY >= top && e.frame.maxY <= bottom
    }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    private func dump(_ name: String) {
        let a = XCTAttachment(string: app.debugDescription)
        a.name = name + "-tree"
        a.lifetime = .keepAlways
        add(a)
        shot(name + "-fail")
    }

    /// The page player's position in whole seconds ("m:ss" before " / "), or -1.
    private func playerSeconds() -> Int {
        let text = element("item.player.time").label.components(separatedBy: " / ").first ?? ""
        let parts = text.split(separator: ":").compactMap { Int($0) }
        return parts.count == 2 ? parts[0] * 60 + parts[1] : -1
    }

    private var wide: Bool { UIDevice.current.userInterfaceIdiom == .pad }
    private var idiom: String { wide ? "ipad" : "iphone" }

    /// Focuses `field` with one tap at its right end (the cursor after its text), unless it has the focus already: a
    /// tap into a focused field opens the edit menu (Paste, once an earlier test copied something), which then takes
    /// the next tap and keeps the app from going idle.
    private func focus(_ field: XCUIElement) {
        if (field.value(forKey: "hasKeyboardFocus") as? Bool) == true { return }
        field.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5)).tap()
    }

    /// Replaces a text field's text with `text` and presses Return.
    private func retype(_ field: XCUIElement, _ text: String) {
        focus(field)
        let value = (field.value as? String) ?? ""
        if !value.isEmpty, value != field.placeholderValue {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: value.count + 2))
        }
        field.typeText(text + "\n")
    }

    /// The length in "Times are on the original file (m:ss.mmm long)." in seconds, or nil when the note doesn't say it so.
    private func originalLength(_ note: String) -> Double? {
        let prefix = "Times are on the original file (", suffix = " long)."
        guard let open = note.range(of: prefix), let close = note.range(of: suffix, range: open.upperBound..<note.endIndex)
        else { return nil }
        let time = note[open.upperBound..<close.lowerBound]
        let parts = time.split(separator: ":")
        guard parts.count == 2, let minutes = Int(parts[0]), parts[1].count == 6,
              parts[1].dropFirst(2).first == ".", let seconds = Double(parts[1]) else { return nil }
        return Double(minutes) * 60 + seconds
    }

    func testASongsTools() throws {
        try launch("TT_UITEST_SONG")

        // The audio trim: its note, a typed start, a typo's problem.
        let audio = "item.trim.audio"
        XCTAssertTrue(scrollTo(audio + ".note").exists, "the Trim section")
        // The fixture's tone is about 4 s; its exact length depends on the server's ffmpeg (4.010 s with ffmpeg 9), so
        // the note's format is checked and its length only roughly.
        let note = element(audio + ".note").label
        let length = originalLength(note)
        XCTAssertNotNil(length, "the note names the original's length as m:ss.mmm: \(note)")
        if let length { XCTAssertTrue((3.5...4.5).contains(length), "the fixture song is about 4 s long: \(note)") }
        XCTAssertFalse(element("item.trim.video.note").exists, "a song has no video trim")
        let hintBefore = scrollTo(audio + ".hint").label
        let start = scrollTo(audio + ".start")
        retype(start, "0:01.000")
        XCTAssertTrue(waitFor(5) { (self.element(audio + ".start").value as? String) == "0:01.000" })
        XCTAssertNotEqual(scrollTo(audio + ".hint").label, hintBefore, "what Save does changed")
        XCTAssertTrue(element(audio + ".save").isEnabled)
        shot("\(idiom)-tools-trim")
        retype(scrollTo(audio + ".end"), "abc")
        XCTAssertTrue(scrollTo(audio + ".error").waitForExistence(timeout: 5))
        XCTAssertEqual(element(audio + ".error").label, "Type a time as m:ss.mmm, e.g. 1:05.250.")
        retype(scrollTo(audio + ".end"), "0:03.500")
        XCTAssertTrue(waitFor(5) { !self.element(audio + ".error").exists }, "the next typed time clears it")
        XCTAssertTrue(waitFor(5) { (self.element(audio + ".end").value as? String) == "0:03.500" })

        // Preview plays through the page's player, Stop stops it. The selection is only 2.5 s (0:01 to 0:03.5) of the
        // 4 s song, so on a busy simulator (each query takes a while) it may end by itself before Stop and Pause are
        // seen: then the player's position (past the start) shows that it played.
        let preview = scrollTo(audio + ".preview")
        preview.tap()
        let played = waitFor(15) {
            (self.element(audio + ".preview").label == "Stop" && self.element("item.player.play").label == "Pause")
                || self.playerSeconds() >= 2
        }
        if !played { dump("preview") }
        XCTAssertTrue(played, "Preview plays the page's player (Stop and Pause, or its position moved)")
        if element(audio + ".preview").label == "Stop" {
            shot("\(idiom)-tools-preview")
            element(audio + ".preview").tap()
        }
        XCTAssertTrue(waitFor(10) { self.element(audio + ".preview").label == "Preview" }, "Stop (or the selection's end) stops it")
        XCTAssertTrue(waitFor(10) { self.element("item.player.play").label == "Play" })

        // Delete record asks; Cancel leaves it.
        scrollTo("item.action.DELETE_RECORD", up: true).tap()
        let alert = app.alerts.firstMatch
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        XCTAssertTrue(alert.label.hasPrefix("Delete this item entirely"))
        shot("\(idiom)-tools-delete")
        alert.buttons["Cancel"].firstMatch.tap()
        XCTAssertTrue(alert.waitForNonExistence(timeout: 5))
        XCTAssertTrue(element("item.action.DELETE_RECORD").exists)

        // Find a music video: the sheet, the server's refusal (no video service in the fixture), Cancel.
        let find = scrollTo("item.action.FIND_VIDEO", up: true)
        if find.exists {
            find.tap()
            XCTAssertTrue(element("item.videoSearch.song").waitForExistence(timeout: 10), "the sheet")
            XCTAssertTrue(element("item.videoSearch.error").waitForExistence(timeout: 20), "the server's refusal")
            shot("\(idiom)-tools-findvideo")
            element("item.videoSearch.cancel").tap()
            XCTAssertTrue(waitFor(5) { !self.element("item.videoSearch.song").exists })
        }

        // An external link in Edit details: added, saved, shown under Linked media, then removed and saved.
        XCTAssertTrue(scrollTo("item.edit.links").exists)
        XCTAssertTrue(element("item.edit.links.none").exists, "no links yet")
        let type = scrollTo("item.edit.links.type")
        type.tap()
        let external = app.buttons["External link"].firstMatch
        if external.waitForExistence(timeout: 3) {
            external.tap()
        } else {
            // iOS 15: the picker opens its own list.
            app.cells.staticTexts["External link"].firstMatch.tap()
        }
        let url = scrollTo("item.edit.links.url")
        XCTAssertTrue(url.waitForExistence(timeout: 5))
        url.tap()
        url.typeText("https://shop.example/ui-test")
        let label = scrollTo("item.edit.links.label")
        label.tap()
        label.typeText("UI test shop")
        scrollTo("item.edit.links.add").tap()
        XCTAssertTrue(waitFor(5) { self.element("item.edit.link.0").exists }, "the link in the editor")
        scrollTo("item.edit.save").tap()
        XCTAssertTrue(scrollTo("item.links.0", up: true).waitForExistence(timeout: 10), "the Linked media section")
        XCTAssertTrue(element("item.links.0").label.contains("UI test shop"))
        shot("\(idiom)-tools-links")
        scrollTo("item.edit.link.0.remove").tap()
        scrollTo("item.edit.save").tap()
        XCTAssertTrue(waitFor(10) { !self.element("item.links.0").exists }, "removed again")
    }

    func testBTrimSavedAndUndone() throws {
        try launch("TT_UITEST_SONG2")
        let audio = "item.trim.audio"
        // An earlier run may have left it trimmed to 0:03: then 0:02.500.
        retype(scrollTo(audio + ".end"), "0:03.000")
        if !element(audio + ".save").isEnabled { retype(scrollTo(audio + ".end"), "0:02.500") }
        scrollTo(audio + ".save").tap()
        XCTAssertTrue(scrollTo("item.notice", up: true).waitForExistence(timeout: 10))
        XCTAssertTrue(element("item.notice").label.hasPrefix("Trim saved"))
        // The Trim section is back once the encode is done (none while the job runs).
        XCTAssertTrue(waitFor(10) { !self.element(audio + ".save").exists }, "no Trim section while it encodes")
        XCTAssertTrue(waitFor(90) { self.scrollTo(audio + ".end").exists }, "the encode finished")
        let undo = scrollTo("item.action.UNDO", up: true)
        XCTAssertTrue(undo.exists, "Undo after the encode")
        XCTAssertTrue(undo.label.hasPrefix("Undo the change from "))
        shot("\(idiom)-tools-undo")
        undo.tap()
        XCTAssertTrue(waitFor(10) { self.element("item.notice").label == "Undone." })
        // Undone: the Trim section is back once the version is in place (an undo can be undone too).
        XCTAssertTrue(waitFor(90) { self.scrollTo(audio + ".end").exists }, "the Trim section again")
    }

    func testCMusicVideosTrim() throws {
        try launch("TT_UITEST_MV")
        XCTAssertTrue(scrollTo("item.trim.video.note").exists, "the video trim")
        XCTAssertTrue(element("item.player.video").exists, "the picture of the page's player")
        XCTAssertTrue(scrollTo("item.trim.audio.note").exists, "and the audio trim for audio-only rooms")
        XCTAssertTrue(element("item.trim.audio.note").label.hasPrefix("Audio-only rooms play this range"))
        let play = scrollTo("item.player.play", up: true)
        play.tap()
        if !waitFor(10, { self.element("item.player.play").label == "Pause" }) { dump("play") }
        XCTAssertEqual(element("item.player.play").label, "Pause")
        XCTAssertTrue(waitFor(10) { !self.element("item.player.time").label.hasPrefix("0:00") }, "the time moves")
        shot("\(idiom)-tools-video")
        element("item.player.play").tap()
        XCTAssertTrue(waitFor(10) { self.element("item.player.play").label == "Play" })
        // The end handle drags: the End time follows it.
        let end = scrollTo("item.trim.video.endHandle")
        let before = (scrollTo("item.trim.video.end").value as? String) ?? ""
        let timeline = element("item.trim.video.timeline")
        let from = end.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        let to = timeline.coordinate(withNormalizedOffset: CGVector(dx: 0.6, dy: 0.5))
        from.press(forDuration: 0.2, thenDragTo: to)
        XCTAssertTrue(waitFor(5) { ((self.element("item.trim.video.end").value as? String) ?? "") != before }, "the end moved")
        XCTAssertTrue(element("item.trim.video.save").isEnabled)
        shot("\(idiom)-tools-video-dragged")
    }
}
