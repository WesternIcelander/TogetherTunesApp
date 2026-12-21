#if os(macOS)
import AppKit
import XCTest
@testable import TogetherTunes

/// The Mac's mouse buttons for Back and Forward (`HistoryInput`): button 4 goes back, button 5 forward, the others
/// (and other events) are left alone.
final class HistoryInputTests: XCTestCase {
    private func otherMouseDown(_ button: Int) throws -> NSEvent {
        let cg = try XCTUnwrap(CGEvent(mouseEventSource: nil, mouseType: .otherMouseDown, mouseCursorPosition: .zero,
                                       mouseButton: try XCTUnwrap(CGMouseButton(rawValue: UInt32(button)))))
        return try XCTUnwrap(NSEvent(cgEvent: cg))
    }

    func testMouseButtonsFourAndFiveGoBackAndForward() throws {
        XCTAssertEqual(HistoryInput.direction(of: try otherMouseDown(3)), false, "button 4: back")
        XCTAssertEqual(HistoryInput.direction(of: try otherMouseDown(4)), true, "button 5: forward")
        XCTAssertNil(HistoryInput.direction(of: try otherMouseDown(2)), "the middle button")
    }

    func testOtherEventsAreLeftAlone() throws {
        let key = try XCTUnwrap(NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: [], timestamp: 0, windowNumber: 0,
                                                 context: nil, characters: "[", charactersIgnoringModifiers: "[", isARepeat: false, keyCode: 33))
        XCTAssertNil(HistoryInput.direction(of: key))
        let click = try XCTUnwrap(NSEvent.mouseEvent(with: .leftMouseDown, location: .zero, modifierFlags: [], timestamp: 0, windowNumber: 0,
                                                     context: nil, eventNumber: 0, clickCount: 1, pressure: 1))
        XCTAssertNil(HistoryInput.direction(of: click))
    }
}
#endif
