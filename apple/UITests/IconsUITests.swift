import XCTest

/// Siggi's icons follow light and dark mode while the app runs: the play button (the player bar on an iPad, the mini
/// player on an iPhone) is drawn dark on the light background in light mode and light on the dark background in dark
/// mode (never the SVGs' black), switching without a restart. The appearance is switched by the debug build's
/// `debug.appearance` button (`-appearanceSwitch`; XCUIDevice's appearance doesn't switch the simulator on iOS 27.2),
/// which overrides the windows' style like the app's Appearance setting will. Screenshots of the layout in both appearances are
/// attached for review. Skipped unless the test server's base URL and a bearer token are given
/// (`TEST_RUNNER_TT_UITEST_BASE_URL` / `TEST_RUNNER_TT_UITEST_TOKEN`); the token is never printed.
final class IconsUITests: XCTestCase {
    private var app: XCUIApplication!

    override func setUpWithError() throws {
        let env = ProcessInfo.processInfo.environment
        guard let base = env["TT_UITEST_BASE_URL"], !base.isEmpty, let token = env["TT_UITEST_TOKEN"], !token.isEmpty else {
            throw XCTSkip("No test server (TT_UITEST_BASE_URL / TT_UITEST_TOKEN)")
        }
        continueAfterFailure = false
        if #available(iOS 17.0, *) { XCUIDevice.shared.appearance = .light }
        app = XCUIApplication()
        app.launch(for: self, ["-tokenSignIn", base, token, "-openLink", "/rooms/testroom", "-appearanceSwitch"])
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

    private func element(_ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot())
        a.name = name
        a.lifetime = .keepAlways
        add(a)
    }

    func testIconsFollowLightAndDarkMode() throws {
        let wide = UIDevice.current.userInterfaceIdiom == .pad
        let play = element(wide ? "pb.play" : "mini.play")
        XCTAssertTrue(play.waitForExistence(timeout: 30), "the play button")
        let layout = wide ? "wide" : "narrow"

        let light = try Pixels(play.screenshot().image)
        shot("\(layout)-light")
        XCTAssertGreaterThan(light.background, 0.7, "light: a light background")
        XCTAssertLessThan(light.darkest, 0.25, "light: the icon is drawn dark")
        XCTAssertGreaterThan(light.share { $0 < 0.4 }, 0.1, "light: the icon covers part of the button")

        switchAppearance(to: "dark")
        XCTAssertTrue(play.exists, "the same app, not restarted")
        let dark = try Pixels(play.screenshot().image)
        shot("\(layout)-dark")
        XCTAssertLessThan(dark.background, 0.3, "dark: a dark background")
        XCTAssertGreaterThan(dark.brightest, 0.75, "dark: the icon is drawn light (never the SVG's black)")
        XCTAssertGreaterThan(dark.share { $0 > 0.6 }, 0.1, "dark: the icon covers part of the button")

        switchAppearance(to: "light")
        let again = try Pixels(play.screenshot().image)
        XCTAssertLessThan(again.darkest, 0.25, "light again")
    }
}

/// The luminance (0…1) of every pixel of a screenshot.
private struct Pixels {
    let values: [Double]
    let width: Int
    let height: Int

    init(_ image: UIImage) throws {
        let cg = try XCTUnwrap(image.cgImage)
        width = cg.width
        height = cg.height
        var raw = [UInt8](repeating: 0, count: width * height * 4)
        let ctx = try XCTUnwrap(CGContext(data: &raw, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
                                          space: CGColorSpaceCreateDeviceRGB(),
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.draw(cg, in: CGRect(x: 0, y: 0, width: width, height: height))
        var v = [Double]()
        v.reserveCapacity(width * height)
        for i in stride(from: 0, to: raw.count, by: 4) {
            v.append((0.2126 * Double(raw[i]) + 0.7152 * Double(raw[i + 1]) + 0.0722 * Double(raw[i + 2])) / 255)
        }
        values = v
    }

    /// The corner's luminance (the button's background).
    var background: Double { values[0] }
    var darkest: Double { values.min() ?? 1 }
    var brightest: Double { values.max() ?? 0 }
    func share(_ test: (Double) -> Bool) -> Double { Double(values.filter(test).count) / Double(max(values.count, 1)) }
}
