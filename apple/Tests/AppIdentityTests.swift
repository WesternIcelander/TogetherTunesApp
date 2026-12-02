import Shared
import XCTest

/// The app's identity (PLAN.md A11): the bundle ID and name, the app icon, and the version from gradle.properties
/// (shared's AppVersion and the Info.plist, through the Gradle build phase's AppVersion.h, are the same).
final class AppIdentityTests: XCTestCase {
    private var info: [String: Any] { Bundle.main.infoDictionary ?? [:] }

    func testBundleIdAndName() {
        XCTAssertEqual(Bundle.main.bundleIdentifier, "io.siggi.togethertunes")
        XCTAssertEqual(info["CFBundleName"] as? String, "TogetherTunes")
        XCTAssertEqual(info["CFBundleDisplayName"] as? String, AppVersion.shared.NAME)
    }

    func testTheVersionComesFromGradle() {
        XCTAssertEqual(info["CFBundleShortVersionString"] as? String, AppVersion.shared.VERSION)
        XCTAssertEqual(info["CFBundleVersion"] as? String, String(AppVersion.shared.BUILD))
    }

    func testTheAppIconIsInTheBundle() {
        #if os(iOS)
        let icons = (info["CFBundleIcons"] as? [String: Any])?["CFBundlePrimaryIcon"] as? [String: Any]
        XCTAssertEqual(icons?["CFBundleIconName"] as? String, "AppIcon")
        XCTAssertNotNil(UIImage(named: "AppIcon60x60") ?? UIImage(named: "AppIcon"), "the compiled app icon")
        #else
        XCTAssertEqual(info["CFBundleIconName"] as? String, "AppIcon")
        XCTAssertNotNil(Bundle.main.url(forResource: "AppIcon", withExtension: "icns"), "the compiled app icon")
        #endif
    }
}
