import AuthenticationServices
import Shared
import XCTest
@testable import TogetherTunes

/// The Apple login launcher's pieces that run without a person: the scheme, its registration, and the error mapping.
final class BrowserLoginTests: XCTestCase {
    func testSchemeMatchesTheSharedRedirect() {
        let redirect = URL(string: AppLogin.companion.APP_SCHEME_REDIRECT)
        XCTAssertEqual(redirect?.scheme, BrowserLogin.callbackScheme)
        XCTAssertEqual(redirect?.host, "auth")
        XCTAssertEqual(redirect?.path, "/callback")
    }

    func testSchemeIsRegisteredInTheInfoPlist() throws {
        let types = try XCTUnwrap(Bundle.main.object(forInfoDictionaryKey: "CFBundleURLTypes") as? [[String: Any]])
        let schemes = types.flatMap { ($0["CFBundleURLSchemes"] as? [String]) ?? [] }
        XCTAssertTrue(schemes.contains("togethertunes"), "\(types)")
    }

    func testErrorMapping() {
        let cancelled = ASWebAuthenticationSessionError(.canceledLogin)
        XCTAssertEqual(BrowserLogin.mapError(cancelled) as? BrowserLoginError, .cancelled)
        let noContext = ASWebAuthenticationSessionError(.presentationContextNotProvided)
        XCTAssertEqual(BrowserLogin.mapError(noContext) as? BrowserLoginError, .noBrowser)
        XCTAssertEqual(BrowserLogin.mapError(nil) as? BrowserLoginError, .noBrowser)
        XCTAssertEqual(BrowserLoginError.cancelled.code, "cancelled")
        XCTAssertEqual(BrowserLoginError.noBrowser.code, "no_browser")
        XCTAssertEqual(BrowserLoginError.cancelled.errorDescription, "Signing in was cancelled.")
    }

    @MainActor
    func testCancellingTheTaskEndsTheWait() async throws {
        // Cancelled before the sheet appears: the wait ends with CancellationError, and no sheet stays open.
        let login = BrowserLogin()
        let task = Task { @MainActor in try await login.authorize(url: URL(string: "https://tunes.example/authorize")!) }
        task.cancel()
        do {
            _ = try await task.value
            XCTFail("expected an error")
        } catch {
            XCTAssertTrue(error is CancellationError || (error as? BrowserLoginError) != nil, "\(error)")
        }
    }
}
