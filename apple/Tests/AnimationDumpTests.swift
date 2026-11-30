import XCTest
@testable import TogetherTunes

/// The UI tests' animation dump (`AnimationDump`, `-dumpAnimations`) as text: one line per layer with the owning view,
/// the layer's class when it is a sublayer, the nearest accessibility identifier and each animation's key, class, key
/// path, duration and repeat count; "none" without any.
final class AnimationDumpTests: XCTestCase {
    func testNone() {
        XCTAssertEqual(AnimationDump.format([]), "none")
    }

    func testInfiniteDuration() {
        let lens = AnimationDump.Entry(
            viewClass: "DestOutView", layerClass: nil, accessibilityId: "narrow.tabs",
            animations: [.init(key: "punchout", className: "CAMatchMoveAnimation", keyPath: nil, duration: .infinity, repeatCount: 0)]
        )
        XCTAssertEqual(AnimationDump.format([lens]), "DestOutView [narrow.tabs]: punchout=CAMatchMoveAnimation infs repeat 0")
    }

    func testLines() {
        let spinner = AnimationDump.Entry(
            viewClass: "UIActivityIndicatorView",
            layerClass: nil,
            accessibilityId: "rv.loading",
            animations: [
                .init(key: "rotation", className: "CABasicAnimation", keyPath: "transform.rotation", duration: 1, repeatCount: .infinity),
                .init(key: "forever", className: "CABasicAnimation", keyPath: "opacity", duration: 1, repeatCount: .greatestFiniteMagnitude),
            ]
        )
        let video = AnimationDump.Entry(
            viewClass: "_UIHostingView",
            layerClass: "AVPlayerLayer",
            accessibilityId: nil,
            animations: [
                .init(key: "fade", className: "CAAnimationGroup", keyPath: nil, duration: 0.25, repeatCount: 0),
                .init(key: "pulse", className: "CABasicAnimation", keyPath: "opacity", duration: 0.5, repeatCount: 2.5),
            ]
        )
        XCTAssertEqual(
            AnimationDump.format([spinner, video]),
            "UIActivityIndicatorView [rv.loading]: rotation=CABasicAnimation(transform.rotation) 1.00s repeat inf; forever=CABasicAnimation(opacity) 1.00s repeat inf\n"
                + "_UIHostingView (AVPlayerLayer) [-]: fade=CAAnimationGroup 0.25s repeat 0; pulse=CABasicAnimation(opacity) 0.50s repeat 2.50"
        )
    }
}
