import XCTest

/// The Encodes screen against a running test server (`tools/testserver.sh`), signed in as the fixture's alice with
/// `TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN` (skipped without; the token is never printed). The
/// fixture's jobs are older than a day, so the test makes its own: an audio trim of the uncategorized clip
/// (`TEST_RUNNER_TT_UITEST_CLIP`) through the API. On an iPhone (narrow: the Account tab's screen) and an iPad (wide:
/// the middle): the intro and the lists show, Finished in the last 24 hours folds open with the trim's job (Trim, Done,
/// its times), a second trim made while the screen shows appears without a tap (the screen polls), and the item's
/// title opens its page.
final class EncodesUITests: XCTestCase {
    private var app: XCUIApplication!
    private var base = ""
    private var token = ""
    private var clip = ""

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let b = env["TT_UITEST_BASE_URL"], !b.isEmpty, let t = env["TT_UITEST_TOKEN"], !t.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        guard let c = env["TT_UITEST_CLIP"], !c.isEmpty else { throw XCTSkip("No clip (TT_UITEST_CLIP)") }
        base = b
        token = t
        clip = c
        continueAfterFailure = false
    }

    /// A request to the test server as alice: the status and the JSON body.
    private func request(_ method: String, _ path: String, body: String? = nil) throws -> (Int, [String: Any]) {
        var r = URLRequest(url: try XCTUnwrap(URL(string: base + path)))
        r.httpMethod = method
        r.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        if let body {
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
            r.httpBody = Data(body.utf8)
        }
        let done = DispatchSemaphore(value: 0)
        var status = 0
        var json: [String: Any] = [:]
        URLSession.shared.dataTask(with: r) { data, response, _ in
            status = (response as? HTTPURLResponse)?.statusCode ?? 0
            json = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] } ?? [:]
            done.signal()
        }.resume()
        _ = done.wait(timeout: .now() + 15)
        return (status, json)
    }

    /// Queues an audio trim of the clip (a `trim` job) and returns the time just before it, in epoch ms. The end
    /// alternates, since the same trim again is refused as no change; an encode still running is waited for.
    private func trimClip() throws -> Int64 {
        let start = Int64(Date().timeIntervalSince1970 * 1000) - 2000
        let end = Date().addingTimeInterval(60)
        var ends = [3000, 2500]
        while Date() < end {
            let (status, json) = try request("POST", "/api/items/\(clip)/trim", body: #"{"audioStartMs":0,"audioEndMs":\#(ends[0])}"#)
            if status == 202 { return start }
            let code = (json["error"] as? [String: Any])?["code"] as? String ?? (json["code"] as? String ?? "")
            if status == 409 && code == "no_change" {
                ends.reverse()
            } else if !(status == 409 && (code == "item_busy" || code == "item_not_ready")) {
                XCTFail("trim: \(status) \(code)")
                return start
            } else {
                Thread.sleep(forTimeInterval: 1)
            }
        }
        XCTFail("the clip stayed busy")
        return start
    }

    /// The clip's newest trim job made since `since` (its id and state), from the active and done lists.
    private func trimJob(since: Int64) throws -> (id: String, state: String)? {
        var best: (id: String, state: String, created: Int64)?
        for list in ["active", "done"] {
            let (_, json) = try request("GET", "/api/jobs?state=\(list)&limit=200")
            for row in json["items"] as? [[String: Any]] ?? [] {
                guard let item = row["item"] as? [String: Any], item["id"] as? String == clip,
                      row["kind"] as? String == "trim",
                      let created = (row["createdAt"] as? NSNumber)?.int64Value, created >= since,
                      let id = row["id"] as? String, let state = row["state"] as? String else { continue }
                if best == nil || created > best!.created { best = (id, state, created) }
            }
        }
        return best.map { ($0.id, $0.state) }
    }

    /// Waits for the trim made since `since` to show up in the lists (and, with `done`, to finish).
    private func waitForTrimJob(since: Int64, done: Bool) throws -> String {
        var found: (id: String, state: String)?
        XCTAssertTrue(waitFor(120) {
            found = try? self.trimJob(since: since)
            return found != nil && (!done || found!.state == "done")
        }, "the trim job \(done ? "finished" : "listed")")
        return try XCTUnwrap(found?.id)
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private var narrow: Bool { UIDevice.current.userInterfaceIdiom == .phone }
    private var idiom: String { narrow ? "iphone" : "ipad" }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = "\(idiom)-\(name)"
        a.lifetime = .keepAlways
        add(a)
    }

    /// Polls `condition` for up to `timeout` seconds.
    private func waitFor(_ timeout: TimeInterval = 15, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// Scrolls the screen until `id` is on screen (lists draw their rows lazily).
    private func scrollTo(_ id: String) -> XCUIElement {
        let e = element(id)
        var tries = 0
        while !(e.exists && e.isHittable) && tries < 8 {
            app.swipeUp()
            tries += 1
        }
        return e
    }

    func testTheListsAndAFinishedTrim() throws {
        let first = try waitForTrimJob(since: try trimClip(), done: true)
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/encodes/"])

        XCTAssertTrue(element("encodes.intro").waitForExistence(timeout: 20), "the Encodes screen")
        XCTAssertTrue(element("encodes.intro").label.hasPrefix("The encode jobs of the items in your library"))
        // Running and queued, and Failed: loaded (their rows or what an empty list says).
        XCTAssertTrue(waitFor { !self.element("encodes.active.loading").exists && !self.element("encodes.failed.loading").exists })
        XCTAssertTrue(element("encodes.failed.empty").exists || app.descendants(matching: .any)
            .matching(NSPredicate(format: "identifier BEGINSWITH 'encodes.job.'")).count > 0)
        XCTAssertFalse(element("encodes.job.\(first)").exists, "Finished in the last 24 hours starts folded away")

        // Fold the finished jobs open: the trim, done, with its times.
        let toggle = scrollTo("encodes.done.toggle")
        XCTAssertEqual(toggle.value as? String, "Collapsed")
        toggle.tap()
        let row = "encodes.job.\(first)"
        XCTAssertTrue(waitFor { self.scrollTo(row).exists }, "the finished trim")
        XCTAssertEqual(element(row + ".kind").label, "Trim")
        XCTAssertEqual(element(row + ".state").label, "Done")
        XCTAssertEqual(element(row + ".item").label, "Uncategorized Clip")
        XCTAssertEqual(element("encodes.done.toggle").value as? String, "Expanded")
        shot("encodes")

        // A trim made while the screen shows appears by itself (the lists poll every few seconds).
        let second = try waitForTrimJob(since: try trimClip(), done: false)
        XCTAssertTrue(waitFor(30) { self.element("encodes.job.\(second)").exists }, "the new job shows without a tap")
        XCTAssertTrue(waitFor(120) { self.element("encodes.job.\(second).state").exists
            && self.element("encodes.job.\(second).state").label == "Done" }, "and finishes")
        shot("encodes-polled")

        // The item's title opens its page.
        scrollTo(row + ".item").tap()
        // (Narrow: the title is the navigation bar's.)
        XCTAssertTrue(element("item.page").waitForExistence(timeout: 15), "the item page")
        XCTAssertTrue(app.staticTexts["Uncategorized Clip"].waitForExistence(timeout: 5), "the item's title")
        XCTAssertFalse(element("encodes.intro").isHittable, "Encodes is behind it")
    }
}
