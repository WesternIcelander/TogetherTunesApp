import Shared
import XCTest

/// The app links `shared` and can call into it.
final class GreetingTests: XCTestCase {
    func testGreetingComesFromShared() {
        let greeting = Greeting().greet()
        XCTAssertTrue(greeting.hasPrefix("TogetherTunes on "), greeting)
    }
}
