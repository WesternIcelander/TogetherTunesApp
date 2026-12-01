import XCTest

/// The account's accent colour, heart colours and logo (`PATCH /api/me/settings` before the app starts, put back to the
/// defaults afterwards) in light and dark mode, switched while the app runs (the debug build's `debug.appearance`,
/// `-appearanceSwitch`, as in `IconsUITests`):
/// - on an iPad, the sidebar's "+ New Playlist" link and the flat logo in the wide header are drawn in the custom accent;
/// - on an iPhone, a song queued from All My Songs: its title in the list is drawn in the accent (the song playing for
///   the user) and the mini player's heart in the custom heart colour.
/// The expected colours are the shared colour module's (../plan/docs/api.md#user-preference-colours): accent simple
/// `h 120, s 80` → light `#0f8a0f`, dark `#19e619`; hearts simple `h 300, s 85` → light `#cb10cb`, dark `#ec13ec`.
/// Skipped unless the test server's base URL and a bearer token are given (`TEST_RUNNER_TT_UITEST_BASE_URL` /
/// `TEST_RUNNER_TT_UITEST_TOKEN`); the token is never printed.
final class AppearanceUITests: XCTestCase {
    private var app: XCUIApplication!

    private static let custom = """
        {"accent":{"mode":"simple","h":120,"s":80},"heartLiked":{"mode":"simple","h":300,"s":85},\
        "heartUnliked":{"mode":"simple","h":300,"s":85},"logo":"flat"}
        """
    private static let defaults = """
        {"accent":"default","heartLiked":"pink","heartUnliked":"text","logo":"default"}
        """
    private let accent = (light: RGB(0x0f, 0x8a, 0x0f), dark: RGB(0x19, 0xe6, 0x19))
    private let heart = (light: RGB(0xcb, 0x10, 0xcb), dark: RGB(0xec, 0x13, 0xec))

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        continueAfterFailure = false
        try patchSettings(base, token, Self.custom)
        addTeardownBlock { [weak self] in try? self?.patchSettings(base, token, Self.defaults) }
        if #available(iOS 17.0, *) { XCUIDevice.shared.appearance = .light }
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/rooms/testroom", "-appearanceSwitch"])
    }

    /// `PATCH /api/me/settings` with `json` as the test server's user.
    private func patchSettings(_ base: String, _ token: String, _ json: String) throws {
        var request = URLRequest(url: try XCTUnwrap(URL(string: base + "/api/me/settings")))
        request.httpMethod = "PATCH"
        request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data(json.utf8)
        let done = expectation(description: "PATCH /api/me/settings")
        var status = 0
        URLSession.shared.dataTask(with: request) { _, response, _ in
            status = (response as? HTTPURLResponse)?.statusCode ?? 0
            done.fulfill()
        }.resume()
        wait(for: [done], timeout: 15)
        XCTAssertEqual(status, 200, "PATCH /api/me/settings")
    }

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    /// Switches the app to `scheme` ("light" / "dark") and waits for it to redraw.
    private func switchAppearance(to scheme: String) {
        let button = element("debug.appearance")
        XCTAssertTrue(button.waitForExistence(timeout: 5), "the debug appearance switch")
        button.tap()
        let done = expectation(for: NSPredicate(format: "value == %@", scheme), evaluatedWith: button)
        wait(for: [done], timeout: 5)
        let drawn = expectation(description: scheme)
        DispatchQueue.main.asyncAfter(deadline: .now() + 1) { drawn.fulfill() }
        wait(for: [drawn], timeout: 5)
    }

    /// Polls `condition` for up to `timeout` seconds.
    private func waitFor(_ timeout: TimeInterval = 10, _ condition: () -> Bool) -> Bool {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if condition() { return true }
            Thread.sleep(forTimeInterval: 0.25)
        }
        return condition()
    }

    /// Waits until `element`'s most saturated colour is `expected` (the server's preferences arrive after the launch).
    private func assertDrawn(_ element: XCUIElement, _ expected: RGB, _ message: String) throws {
        var drawn = RGB(0, 0, 0)
        let ok = waitFor(15) {
            guard let image = try? Colours(element.screenshot().image) else { return false }
            drawn = image.mostSaturated
            return drawn.near(expected)
        }
        XCTAssertTrue(ok, "\(message): expected \(expected), drawn \(drawn)")
    }

    func testAccentAndFlatLogoOnTheWideLayout() throws {
        guard UIDevice.current.userInterfaceIdiom == .pad else { throw XCTSkip("The wide layout runs on an iPad") }
        // The toolbar button carrying the logo (a toolbar item takes its label's place in the accessibility tree), and
        // the sidebar's "+ New Playlist" link (plain text in the accent).
        let logo = element("frame.logo")
        let link = element("sidebar.newPlaylist")
        XCTAssertTrue(logo.waitForExistence(timeout: 30), "the logo button")
        XCTAssertTrue(link.waitForExistence(timeout: 10), "+ New Playlist")
        try assertDrawn(link, accent.light, "light: the link in the accent")
        try assertDrawn(logo, accent.light, "light: the flat logo in the accent")
        shot("wide-light")
        switchAppearance(to: "dark")
        try assertDrawn(link, accent.dark, "dark: the link in the accent")
        // The toolbar's glass brightens what it carries in dark mode, so the logo is checked for the accent's hue only.
        let drawn = try Colours(logo.screenshot().image).mostSaturated
        XCTAssertTrue(drawn.g > drawn.r + 80 && drawn.g > drawn.b + 80, "dark: the flat logo is the green accent, drawn \(drawn)")
        shot("wide-dark")
        switchAppearance(to: "light")
        try assertDrawn(link, accent.light, "light again")
    }

    func testPlayingTitleInTheAccentAndTheHeartsColour() throws {
        guard UIDevice.current.userInterfaceIdiom == .phone else { throw XCTSkip("The mini player runs on an iPhone") }
        XCTAssertTrue(element("narrow.leave").waitForExistence(timeout: 30))

        // A song queued from All My Songs (paused so it stays: the fixture's songs are short).
        app.tabBars.buttons["Library"].tap()
        let songsBar = app.navigationBars["All My Songs"]
        let songsLink = element("narrow.lib./songs")
        let end = Date().addingTimeInterval(15)
        while !songsBar.exists && !songsLink.exists && Date() < end {
            if !app.tabBars.buttons["Library"].isSelected { app.tabBars.buttons["Library"].tap() }
            Thread.sleep(forTimeInterval: 0.5)
        }
        if !songsBar.exists { songsLink.tap() }
        XCTAssertTrue(songsBar.waitForExistence(timeout: 10))
        let more = element("list.more.1")
        XCTAssertTrue(more.waitForExistence(timeout: 15))
        more.tap()
        let add = app.buttons["Add to Queue"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.tap()
        let miniPlay = element("mini.play")
        XCTAssertTrue(miniPlay.waitForExistence(timeout: 10))
        if waitFor(5, { miniPlay.label == "Pause" }) { miniPlay.tap() }
        XCTAssertTrue(waitFor { miniPlay.label == "Play" })

        let title = element("list.title.1")
        let heartButton = element("mini.heart")
        XCTAssertTrue(heartButton.waitForExistence(timeout: 10), "the mini player's heart")
        try assertDrawn(title, accent.light, "light: the playing song's title in the accent")
        try assertDrawn(heartButton, heart.light, "light: the heart's colour")
        shot("narrow-light")
        switchAppearance(to: "dark")
        try assertDrawn(title, accent.dark, "dark: the playing song's title in the accent")
        try assertDrawn(heartButton, heart.dark, "dark: the heart's colour")
        shot("narrow-dark")
    }
}

/// An sRGB colour, 0–255 per channel.
private struct RGB: CustomStringConvertible {
    let r: Int
    let g: Int
    let b: Int

    init(_ r: Int, _ g: Int, _ b: Int) {
        self.r = r
        self.g = g
        self.b = b
    }

    /// Within a screenshot's rounding and colour conversion.
    func near(_ o: RGB, tolerance: Int = 18) -> Bool { abs(r - o.r) <= tolerance && abs(g - o.g) <= tolerance && abs(b - o.b) <= tolerance }

    var saturation: Int { max(r, g, b) - min(r, g, b) }

    var description: String { String(format: "#%02x%02x%02x", r, g, b) }
}

/// The pixels of a screenshot (sRGB).
private struct Colours {
    let pixels: [RGB]

    init(_ image: UIImage) throws {
        let cg = try XCTUnwrap(image.cgImage)
        let width = cg.width
        let height = cg.height
        var raw = [UInt8](repeating: 0, count: width * height * 4)
        let ctx = try XCTUnwrap(CGContext(data: &raw, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                          space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: width, height: height))
        var p = [RGB]()
        p.reserveCapacity(width * height)
        for i in stride(from: 0, to: raw.count, by: 4) { p.append(RGB(Int(raw[i]), Int(raw[i + 1]), Int(raw[i + 2]))) }
        pixels = p
    }

    /// The most saturated pixel (a coloured shape's own colour, not its antialiased edge or the background).
    var mostSaturated: RGB { pixels.max { $0.saturation < $1.saturation } ?? RGB(0, 0, 0) }
}
