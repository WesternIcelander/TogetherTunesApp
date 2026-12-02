import Shared
import XCTest
@testable import TogetherTunes

/// The app's data folder (PLAN.md "App data folders"): `Application Support/io.siggi.togethertunes`, never the 2016
/// TogetherTunes's `Application Support/TogetherTunes`. Only the paths: nothing is made.
@MainActor
final class AppFoldersTests: XCTestCase {
    func testSupportAndCachesUseTheBundleIdName() {
        let support = AppModel.supportDirectory.standardizedFileURL.path
        XCTAssertTrue(support.hasSuffix("/Library/Application Support/io.siggi.togethertunes"), support)
        XCTAssertFalse(support.lowercased().hasSuffix("/application support/togethertunes"), support)
        let caches = AppleFolders.shared.cachesDir
        XCTAssertTrue(caches.hasSuffix("/Library/Caches/io.siggi.togethertunes"), caches)
        let old = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("TogetherTunes", isDirectory: true).standardizedFileURL.path
        XCTAssertNotEqual(support, old)
        XCTAssertFalse(caches.hasPrefix(old + "/"))
    }
}
