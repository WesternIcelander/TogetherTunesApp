import ImageIO
import Shared
import UniformTypeIdentifiers
import XCTest
@testable import TogetherTunes

/// The profile picture's decoding and the cropped square's PNG (`PictureCodec`): the EXIF orientation is applied, the
/// square is cut where the crop says and scaled to at most 512 px, and anything that isn't a picture is refused.
final class PictureCodecTests: XCTestCase {
    /// A `w`×`h` picture: red on the left half, blue on the right; encoded as `type` with an EXIF `orientation`.
    private func picture(_ w: Int, _ h: Int, type: UTType = .png, orientation: Int = 1) throws -> Data {
        let space = try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB))
        let ctx = try XCTUnwrap(CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.setFillColor(CGColor(srgbRed: 1, green: 0, blue: 0, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w / 2, height: h))
        ctx.setFillColor(CGColor(srgbRed: 0, green: 0, blue: 1, alpha: 1))
        ctx.fill(CGRect(x: w / 2, y: 0, width: w - w / 2, height: h))
        let image = try XCTUnwrap(ctx.makeImage())
        let data = NSMutableData()
        let dest = try XCTUnwrap(CGImageDestinationCreateWithData(data, type.identifier as CFString, 1, nil))
        CGImageDestinationAddImage(dest, image, [kCGImagePropertyOrientation: orientation] as CFDictionary)
        XCTAssertTrue(CGImageDestinationFinalize(dest))
        return data as Data
    }

    /// The colour at (x, y) from the top-left of `image`.
    private func pixel(_ image: CGImage, _ x: Int, _ y: Int) throws -> (r: UInt8, g: UInt8, b: UInt8) {
        var bytes = [UInt8](repeating: 0, count: 4)
        let space = try XCTUnwrap(CGColorSpace(name: CGColorSpace.sRGB))
        let ctx = try XCTUnwrap(CGContext(data: &bytes, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: space,
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        ctx.draw(image, in: CGRect(x: -x, y: y - image.height + 1, width: image.width, height: image.height))
        return (bytes[0], bytes[1], bytes[2])
    }

    func testDecodesAPicture() throws {
        let image = try XCTUnwrap(PictureCodec.decode(try picture(400, 200)))
        XCTAssertEqual(image.width, 400)
        XCTAssertEqual(image.height, 200)
    }

    func testAppliesTheExifOrientation() throws {
        // Orientation 6: shown turned 90° clockwise, so a 400×200 picture shows 200×400 with red on top.
        let image = try XCTUnwrap(PictureCodec.decode(try picture(400, 200, type: .jpeg, orientation: 6)))
        XCTAssertEqual(image.width, 200)
        XCTAssertEqual(image.height, 400)
        let top = try pixel(image, 100, 50)
        XCTAssertGreaterThan(top.r, 200)
        XCTAssertLessThan(top.b, 60)
    }

    func testRefusesWhatIsntAPicture() {
        XCTAssertNil(PictureCodec.decode(Data("not a picture".utf8)))
        XCTAssertNil(PictureCodec.decode(Data()))
    }

    func testTheCentredSquareOfAWidePicture() throws {
        let image = try XCTUnwrap(PictureCodec.decode(try picture(400, 200)))
        let crop = AvatarCrop.shared.initialCrop(iw: 400, ih: 200)
        XCTAssertEqual(crop, Crop(x: 100, y: 0, size: 200))
        let png = try XCTUnwrap(PictureCodec.png(image, crop: crop))
        XCTAssertEqual(Array(png.prefix(4)), [0x89, 0x50, 0x4e, 0x47], "PNG")
        let out = try XCTUnwrap(PictureCodec.decode(png))
        XCTAssertEqual(out.width, 200)
        XCTAssertEqual(out.height, 200)
        // Left half red, right half blue, as in the middle of the picture.
        XCTAssertGreaterThan(try pixel(out, 20, 100).r, 200)
        XCTAssertGreaterThan(try pixel(out, 180, 100).b, 200)
    }

    func testACropOfOneSideOnly() throws {
        let image = try XCTUnwrap(PictureCodec.decode(try picture(400, 200)))
        let out = try XCTUnwrap(PictureCodec.decode(try XCTUnwrap(PictureCodec.png(image, crop: Crop(x: 250, y: 50, size: 100)))))
        XCTAssertEqual(out.width, 100)
        let p = try pixel(out, 50, 50)
        XCTAssertGreaterThan(p.b, 200)
        XCTAssertLessThan(p.r, 60)
    }

    func testABigSquareIsScaledTo512() throws {
        let image = try XCTUnwrap(PictureCodec.decode(try picture(1200, 900)))
        let out = try XCTUnwrap(PictureCodec.decode(try XCTUnwrap(PictureCodec.png(image, crop: AvatarCrop.shared.initialCrop(iw: 1200, ih: 900)))))
        XCTAssertEqual(out.width, 512)
        XCTAssertEqual(out.height, 512)
    }
}
