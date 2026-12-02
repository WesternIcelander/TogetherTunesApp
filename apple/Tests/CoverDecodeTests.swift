import ImageIO
import UniformTypeIdentifiers
import XCTest
@testable import TogetherTunes

/// Covers are decoded off the main thread at the size they are drawn (`CoverLoader.decode`, PLAN.md A12 "iOS / iPadOS
/// scrolling performance"): the shorter side covers the drawn square (the cover fills it), never larger than the
/// picture itself, and anything that isn't a picture is nil.
final class CoverDecodeTests: XCTestCase {
    private func picture(_ w: Int, _ h: Int) throws -> Data {
        let space = try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB))
        let ctx = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.setFillColor(CGColor(srgbRed: 1, green: 0, blue: 0, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        let image = try XCTUnwrap(ctx.makeImage())
        let data = NSMutableData()
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(data, UTType.jpeg.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(dest, image, nil)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return data as Data
    }

    private func size(_ image: PlatformImage) throws -> (Int, Int) {
        #if os(iOS)
        let cg = try XCTUnwrap(image.cgImage)
        #else
        let cg = try XCTUnwrap(image.cgImage(forProposedRect: nil, context: nil, hints: nil))
        #endif
        return (cg.width, cg.height)
    }

    func testASquareCoverIsDownsampledToTheDrawnSize() throws {
        let image = try XCTUnwrap(CoverLoader.decode(try picture(1200, 1200), maxPixels: 96))
        let (w, h) = try size(image)
        XCTAssertEqual(w, 96)
        XCTAssertEqual(h, 96)
    }

    func testAWideCoverKeepsItsShorterSideAtTheDrawnSize() throws {
        let image = try XCTUnwrap(CoverLoader.decode(try picture(1600, 900), maxPixels: 120))
        let (w, h) = try size(image)
        XCTAssertEqual(h, 120, accuracy: 1)
        XCTAssertEqual(w, 213, accuracy: 1)
    }

    func testASmallCoverIsNeverEnlarged() throws {
        let image = try XCTUnwrap(CoverLoader.decode(try picture(64, 64), maxPixels: 240))
        let (w, h) = try size(image)
        XCTAssertEqual(w, 64)
        XCTAssertEqual(h, 64)
    }

    func testWithoutASizeItIsDecodedWhole() throws {
        let image = try XCTUnwrap(CoverLoader.decode(try picture(800, 450), maxPixels: nil))
        let (w, h) = try size(image)
        XCTAssertEqual(w, 800)
        XCTAssertEqual(h, 450)
    }

    func testNotAPicture() {
        XCTAssertNil(CoverLoader.decode(Data("not a picture".utf8), maxPixels: 96))
    }
}
