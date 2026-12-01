import XCTest
@testable import TogetherTunes

/// When a network path counts as a change (`NetworkPathTracker`): not the first one, not the same one again; another
/// interface first in line (Wi-Fi ↔ mobile data), going offline and coming back are.
final class AppLifecycleTests: XCTestCase {
    private func sig(_ online: Bool, _ interfaces: [String]) -> String {
        NetworkPathTracker.signature(online: online, interfaces: interfaces)
    }

    func testTheFirstPathIsTheStartingPoint() {
        var t = NetworkPathTracker()
        XCTAssertFalse(t.update(sig(true, ["en0:wifi"])))
        XCTAssertFalse(t.update(sig(true, ["en0:wifi"])), "the same path again")
    }

    func testWifiToMobileDataOfflineAndBack() {
        var t = NetworkPathTracker()
        _ = t.update(sig(true, ["en0:wifi", "pdp_ip0:cellular"]))
        XCTAssertTrue(t.update(sig(true, ["pdp_ip0:cellular"])), "Wi-Fi gone")
        XCTAssertTrue(t.update(sig(false, [])), "offline")
        XCTAssertFalse(t.update(sig(false, ["pdp_ip0:cellular"])), "still offline")
        XCTAssertTrue(t.update(sig(true, ["en0:wifi"])), "back online")
    }

    @MainActor
    func testTheMonitorStartsAndStops() {
        // A real NWPathMonitor on this machine: its first path is only the starting point.
        let expectation = expectation(description: "no change")
        expectation.isInverted = true
        var lifecycle: AppLifecycle? = AppLifecycle(onNetworkChanged: { expectation.fulfill() }, onWake: {})
        wait(for: [expectation], timeout: 1)
        XCTAssertNotNil(lifecycle)
        lifecycle = nil
    }
}
