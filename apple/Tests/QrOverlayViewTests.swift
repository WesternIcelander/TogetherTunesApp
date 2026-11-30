import Shared
import SwiftUI
import XCTest
@testable import TogetherTunes

/// The Now Playing View's QR overlay (`QrOverlayView`) drawn from a layout and read back pixel by pixel: the QR
/// square's translucent backdrop, its modules white where the matrix has a `1`, nothing outside the overlay, and the
/// text drawn on its backdrop and stretched to the stream's advance width (scaled to the output frame's rectangle).
@MainActor
final class QrOverlayViewTests: XCTestCase {
    /// The output frame 1280×720 drawn at half size (640×360 px).
    private let scale = 0.5

    private func layout() -> OverlayLayout {
        // 37 modules of 4 px: row 0 starts "1 0 1 1", the rest empty.
        let row0 = "1011" + String(repeating: "0", count: 33)
        let rows = [row0] + Array(repeating: String(repeating: "0", count: 37), count: 36)
        let qr = OverlayQr(x: 1110, y: 510, width: 148, height: 148, radius: 7, modules: 37, modulePx: 4, quietZone: 0, rows: rows)
        let text = OverlayText(
            value: "Requests at example", font: "sans", bold: true, size: 28, x: 720, baseline: 690, advance: 380,
            backdrop: OverlayBackdrop(x: 710, y: 662, width: 400, height: 36, radius: 6))
        return OverlayLayout(
            version: 3, mode: "always", enabled: true, available: true, frame: OverlayFrame(width: 1280, height: 720),
            corner: "br", url: "http://example.invalid/r/x", bounds: OverlayRect(x: 710, y: 510, width: 548, height: 188),
            qr: qr, text: text,
            colors: OverlayColors(backdrop: "rgba(0, 0, 0, 0.6902)", modules: "rgba(255, 255, 255, 1)", text: "rgba(255, 255, 255, 1)"))
    }

    /// The view rendered into RGBA bytes (premultiplied, row 0 at the top).
    private struct Pixels {
        let width: Int
        let height: Int
        let bytes: [UInt8]

        func at(_ x: Double, _ y: Double) -> (r: Int, g: Int, b: Int, a: Int) {
            let i = (Int(y) * width + Int(x)) * 4
            return (Int(bytes[i]), Int(bytes[i + 1]), Int(bytes[i + 2]), Int(bytes[i + 3]))
        }
    }

    private func render() throws -> Pixels {
        guard #available(iOS 16, macOS 13, *) else { throw XCTSkip("ImageRenderer needs iOS 16 / macOS 13") }
        let w = 1280 * scale, h = 720 * scale
        let renderer = ImageRenderer(content: QrOverlayView(layout: layout()).frame(width: w, height: h))
        renderer.scale = 1
        let image = try XCTUnwrap(renderer.cgImage)
        let width = image.width, height = image.height
        var bytes = [UInt8](repeating: 0, count: width * height * 4)
        let ctx = try XCTUnwrap(CGContext(
            data: &bytes, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.draw(image, in: CGRect(x: 0, y: 0, width: width, height: height))
        return Pixels(width: width, height: height, bytes: bytes)
    }

    func testModulesBackdropAndText() throws {
        let p = try render()
        XCTAssertEqual(p.width, 640)
        XCTAssertEqual(p.height, 360)
        // A module's centre: white, opaque.
        func module(_ mx: Int, _ my: Int) -> (r: Int, g: Int, b: Int, a: Int) {
            p.at((1110 + Double(mx) * 4 + 2) * scale, (510 + Double(my) * 4 + 2) * scale)
        }
        for m in [module(0, 0), module(2, 0), module(3, 0)] {
            XCTAssertGreaterThan(m.r, 240)
            XCTAssertGreaterThan(m.a, 240)
        }
        // A `0` module and the square's middle: the dark translucent backdrop.
        for b in [module(1, 0), module(18, 18)] {
            XCTAssertLessThan(b.r, 10)
            XCTAssertEqual(Double(b.a), 0.6902 * 255, accuracy: 6)
        }
        // Outside the overlay: nothing drawn.
        XCTAssertEqual(p.at(100, 100).a, 0)
        XCTAssertEqual(p.at(1100 * scale, 600 * scale).a, 0)
        // The text: bright pixels on its backdrop, from its x to about x + advance (stretched to the stream's width).
        var minX = Int.max, maxX = Int.min
        for y in Int(668 * scale)..<Int(696 * scale) {
            for x in Int(705 * scale)..<Int(1115 * scale) where p.at(Double(x), Double(y)).r > 160 {
                minX = min(minX, x)
                maxX = max(maxX, x)
            }
        }
        XCTAssertLessThan(minX, Int.max, "the text is drawn")
        XCTAssertEqual(Double(minX), 720 * scale, accuracy: 4)
        XCTAssertEqual(Double(maxX), (720 + 380) * scale, accuracy: 6)
        // The text backdrop beside the text.
        XCTAssertEqual(Double(p.at(712 * scale, 680 * scale).a), 0.6902 * 255, accuracy: 6)
    }
}
