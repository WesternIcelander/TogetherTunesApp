import XCTest

/// The item page against a running test server (`tools/testserver.sh`), signed in as the fixture's alice (an admin)
/// with `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`, and the fixture's item ids as
/// `TEST_RUNNER_TT_UITEST_SONG` (`audioCover`: in the fixture playlist and alice's Liked Songs) and
/// `TEST_RUNNER_TT_UITEST_MOVIE` (`movie`); skipped without them (the token is never printed). On an iPhone (narrow,
/// the large title) and an iPad (wide, the title in the page): the details, the actions, Copy link, Pin / Unpin,
/// Purge's question cancelled, the playlists holding it, Edit details open with a field's problem and a saved genre
/// (put back after), and a movie's media type picker.
final class ItemPageUITests: XCTestCase {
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

    /// Scrolls the page until `id` is on screen and clear of the bars (the form's rows are made as they scroll in;
    /// a row under the mini player counts as hittable, but a tap there goes to the mini player).
    @discardableResult
    private func scrollTo(_ id: String, up: Bool = false) -> XCUIElement {
        let e = element(id)
        var tries = 0
        while !clear(of: e) && tries < 20 {
            let page = element("item.page")
            // Small drags, so a row isn't skipped over; down when it is above the screen.
            let goUp = e.exists ? e.frame.midY < page.frame.midY : up
            let from = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.35 : 0.6))
            let to = page.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: goUp ? 0.6 : 0.35))
            from.press(forDuration: 0.05, thenDragTo: to)
            tries += 1
        }
        return e
    }

    /// Whether `e` is on screen between the navigation bar and the mini player / tab bar.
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

    private var wide: Bool { UIDevice.current.userInterfaceIdiom == .pad }
    private var idiom: String { wide ? "ipad" : "iphone" }

    func testASongsPage() throws {
        try launch("TT_UITEST_SONG")
        XCTAssertTrue(element("item.cover").waitForExistence(timeout: 30), "the page loads")
        if wide {
            XCTAssertEqual(element("item.title").label, "Test Tone With Cover")
        } else {
            XCTAssertTrue(app.navigationBars["Test Tone With Cover"].waitForExistence(timeout: 10), "the large title")
        }
        XCTAssertEqual(element("item.artist").label, "Test Artist")
        XCTAssertTrue(element("item.field.Kind").exists)
        XCTAssertTrue(element("item.field.Source").exists)
        shot("\(idiom)-item-top")

        // The actions alice may use.
        let remove = scrollTo("item.action.REMOVE_FROM_LIBRARY")
        XCTAssertTrue(remove.exists)
        XCTAssertEqual(remove.label, "Remove from my library")
        XCTAssertTrue(element("item.action.COPY_LINK").exists)
        // (Further down the lazily made form since Share… came in: scrolled to.)
        XCTAssertTrue(scrollTo("item.action.PURGE").exists)
        XCTAssertTrue(scrollTo("item.addToPlaylist").exists)
        XCTAssertFalse(element("item.openInBrowser").exists, "an upload has no source page")

        // Copy link says so.
        scrollTo("item.action.COPY_LINK", up: true).tap()
        let notice = scrollTo("item.notice")
        if !notice.waitForExistence(timeout: 5) { dump("copy") }
        XCTAssertTrue(notice.exists)
        XCTAssertEqual(element("item.notice").label, "Link copied.")

        // Pin, then Unpin (a run that stopped halfway may have left it pinned).
        if element("item.action.UNPIN").exists {
            scrollTo("item.action.UNPIN").tap()
            if !waitFor(10, { self.element("item.action.PIN").exists }) { dump("unpin") }
            XCTAssertTrue(element("item.action.PIN").exists)
        }
        let pin = scrollTo("item.action.PIN", up: true)
        XCTAssertTrue(pin.exists)
        pin.tap()
        XCTAssertTrue(waitFor(10) { self.element("item.action.UNPIN").exists }, "Pin turns into Unpin")
        scrollTo("item.notice")
        XCTAssertEqual(element("item.notice").label, "Pinned: its media is never deleted automatically.")
        shot("\(idiom)-item-pinned")
        scrollTo("item.action.UNPIN").tap()
        XCTAssertTrue(waitFor(10) { self.element("item.action.PIN").exists })
        scrollTo("item.notice")
        XCTAssertEqual(element("item.notice").label, "Unpinned.")

        // Purge asks; Cancel leaves it.
        scrollTo("item.action.PURGE").tap()
        let alert = app.alerts.firstMatch
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        XCTAssertTrue(alert.label.hasPrefix("Delete this item's media files from the server now?"))
        XCTAssertTrue(alert.buttons["Delete"].firstMatch.exists)
        shot("\(idiom)-item-purge")
        alert.buttons["Cancel"].firstMatch.tap()
        XCTAssertTrue(alert.waitForNonExistence(timeout: 5))
        XCTAssertTrue(element("item.action.PURGE").exists, "nothing was purged")

        // The playlists holding it.
        let playlist = scrollTo("item.playlists")
        XCTAssertTrue(playlist.exists || element("item.playlists.none").exists)
        XCTAssertTrue(waitFor(10) { self.app.buttons.matching(NSPredicate(format: "label CONTAINS 'Test Playlist'")).count > 0 }, "the fixture playlist")

        // Edit details is open: a bad date shows beside its field; a genre is saved and put back.
        let date = scrollTo("item.edit.date")
        XCTAssertTrue(date.exists, "Edit details is open by default")
        date.tap()
        date.typeText("2020-13-45")
        let save = scrollTo("item.edit.save")
        save.tap()
        let editError = scrollTo("item.edit.error")
        if !editError.exists { dump("save") }
        XCTAssertTrue(editError.exists)
        XCTAssertEqual(element("item.edit.error").label, "Check the fields marked above.")
        XCTAssertTrue(scrollTo("item.edit.date.error", up: true).exists, "the date's problem beside it")
        shot("\(idiom)-item-edit-problem")
        let dateField = scrollTo("item.edit.date")
        clear(dateField)
        // Typed keys can reach a busy app late: Save only once the fields show them.
        XCTAssertTrue(waitFor(10) { self.isEmpty(self.element("item.edit.date")) }, "the date is cleared")

        let genre = scrollTo("item.edit.genre")
        clear(genre)
        genre.typeText("UITestGenre")
        XCTAssertTrue(waitFor(10) { (self.element("item.edit.genre").value as? String) == "UITestGenre" }, "the genre is typed")
        scrollTo("item.edit.save").tap()
        XCTAssertTrue(scrollTo("item.notice", up: true).waitForExistence(timeout: 10))
        XCTAssertTrue(waitFor(10) { self.element("item.notice").label == "Saved." })
        XCTAssertTrue(scrollTo("item.field.Genre", up: true).exists)
        XCTAssertEqual(element("item.field.Genre").label, "Genre, UITestGenre")
        shot("\(idiom)-item-saved")

        let genre2 = scrollTo("item.edit.genre")
        clear(genre2)
        XCTAssertTrue(waitFor(10) { self.isEmpty(self.element("item.edit.genre")) }, "the genre is cleared")
        scrollTo("item.edit.save").tap()
        XCTAssertTrue(waitFor(10) { !self.element("item.field.Genre").exists }, "the genre is put back")
    }

    func testAMoviesMediaType() throws {
        try launch("TT_UITEST_MOVIE")
        XCTAssertTrue(element("item.cover").waitForExistence(timeout: 30), "the page loads")
        let type = scrollTo("item.edit.mediaType")
        if !type.exists { dump("movie") }
        XCTAssertTrue(type.exists, "a video has the media type picker")
        XCTAssertTrue(type.label.contains("Movie") || app.buttons.matching(NSPredicate(format: "label CONTAINS 'Movie'")).count > 0)
        XCTAssertFalse(element("item.edit.showName").exists, "no show fields for a movie")
        shot("\(idiom)-item-movie")
    }

    private func dump(_ name: String) {
        let a = XCTAttachment(string: app.debugDescription)
        a.name = name + "-tree"
        a.lifetime = .keepAlways
        add(a)
        shot(name + "-fail")
    }

    /// Whether a text field shows no text (only its placeholder).
    private func isEmpty(_ field: XCUIElement) -> Bool {
        let value = (field.value as? String) ?? ""
        return value.isEmpty || value == field.placeholderValue
    }

    /// Focuses `field` with one tap at its right end (the cursor after its text), unless it has the focus already: a
    /// tap into a focused field opens the edit menu (Paste, once an earlier test copied something), which then takes
    /// the next tap and keeps the app from going idle.
    private func focus(_ field: XCUIElement) {
        if (field.value(forKey: "hasKeyboardFocus") as? Bool) == true { return }
        field.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5)).tap()
    }

    /// Empties a text field.
    private func clear(_ field: XCUIElement) {
        // The cursor at the end, then delete everything.
        focus(field)
        let value = (field.value as? String) ?? ""
        if !value.isEmpty, value != field.placeholderValue {
            field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: value.count + 2))
        }
    }
}
