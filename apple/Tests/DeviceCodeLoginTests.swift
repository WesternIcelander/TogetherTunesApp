import Shared
import SwiftUI
import XCTest
@testable import TogetherTunes

/// The device code login's Swift side: the shared view model, its state and the QR code through SKIE.
final class DeviceCodeLoginTests: XCTestCase {
    func testSignInChoicesLeadWithTheBrowserOnApple() {
        let choices = SignInChoices(leadWithCode: false)
        XCTAssertEqual(choices.primary, .browser)
        XCTAssertEqual(choices.primaryLabel, "Sign in")
        XCTAssertEqual(choices.secondaryLabel, "Sign in with a code")
    }

    func testQrCodeFromShared() throws {
        let qr = try XCTUnwrap(QrCode.companion.encode(text: "https://tunes.example/link?code=BCDF-GHJK", ecc: .m, minVersion: 1, mask: nil))
        XCTAssertEqual(qr.size, 29)
        XCTAssertTrue(qr.isDark(x: 0, y: 0))
        XCTAssertFalse(qr.isDark(x: 1, y: 1))
    }

    @MainActor
    func testViewsRenderEveryState() throws {
        let qr = QrCode.companion.encode(text: "https://tunes.example/link?code=BCDF-GHJK", ecc: .m, minVersion: 1, mask: nil)
        let states: [DeviceLoginState] = [
            DeviceLoginState.Idle.shared,
            DeviceLoginState.ShowingCode(userCode: "BCDF-GHJK", link: "https://tunes.example/link", linkText: "tunes.example/link",
                                         qrLink: "https://tunes.example/link?code=BCDF-GHJK", qr: qr, connectionProblem: false),
            DeviceLoginState.Failed(code: "expired_token", message: DeviceLoginViewModel.companion.EXPIRED,
                                    startAgainLabel: DeviceLoginViewModel.companion.GET_NEW_CODE),
        ]
        for state in states {
            let view = DeviceCodeLoginView(state: state, onStartAgain: {}, onCancel: {})
            #if os(iOS)
            let host = UIHostingController(rootView: view)
            host.view.frame = CGRect(x: 0, y: 0, width: 400, height: 800)
            host.view.layoutIfNeeded()
            #else
            let host = NSHostingView(rootView: view)
            host.frame = CGRect(x: 0, y: 0, width: 400, height: 800)
            host.layoutSubtreeIfNeeded()
            #endif
        }
    }

    @MainActor
    func testModelGetsACodeFromAnUnreachableServerAndFails() async throws {
        // Nothing listens on port 9: getting a code fails with a network error that can be tried again.
        let model = DeviceCodeLoginModel(baseUrl: "http://127.0.0.1:9", appLogin: AppLoginInfo(authorize: "", token: "", deviceAuthorization: "", scheme: "", tokenIdleSeconds: 0),
                                         deviceName: "Test", onSignedIn: { _ in })
        model.start()
        for _ in 0..<100 {
            if model.state is DeviceLoginState.Failed { break }
            try await Task.sleep(nanoseconds: 100_000_000)
        }
        let failed = try XCTUnwrap(model.state as? DeviceLoginState.Failed)
        XCTAssertEqual(failed.code, "network_error")
        XCTAssertEqual(failed.startAgainLabel, DeviceLoginViewModel.companion.TRY_AGAIN)
    }
}
