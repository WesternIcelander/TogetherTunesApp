import AuthenticationServices
import Shared
#if os(iOS)
import UIKit
#else
import AppKit
#endif

/// The Apple app login (iOS, iPadOS and macOS): the server's `/authorize` page in an
/// `ASWebAuthenticationSession`, which shares the system browser's sign-in (never an in-app web view), and comes
/// back on `togethertunes://auth/callback`. The shared `AppLogin` builds the request and exchanges the code
/// (`auth.md#app-login`); this only runs the browser round trip.
///
/// The `togethertunes` scheme is also registered in the Info.plist (`project.yml`), though the session catches its
/// callback itself.
@MainActor
final class BrowserLogin {
    /// The custom scheme of `AppLogin.APP_SCHEME_REDIRECT`.
    static let callbackScheme = "togethertunes"

    private var session: ASWebAuthenticationSession?
    private var anchorProvider: AnchorProvider?

    /// Signs in on the server at `baseUrl` (its `publicBaseUrl`, with `info` from its server-info): the browser
    /// round trip, then the code exchange (sent at most once). Storing the token is up to the caller.
    /// Throws `BrowserLoginError` for the browser part, and the shared `AppLoginException`s (as `NSError`) for
    /// the redirect check and the exchange.
    func signIn(appLogin: AppLogin, baseUrl: String, info: AppLoginInfo, deviceName: String?) async throws -> AppLoginResult {
        let request = appLogin.start(
            baseUrl: baseUrl,
            appLogin: info,
            redirectUri: AppLogin.companion.APP_SCHEME_REDIRECT,
            deviceName: deviceName
        )
        guard let url = URL(string: request.authorizeUrl) else { throw BrowserLoginError.noBrowser }
        let callback = try await authorize(url: url)
        return try await appLogin.finish(request: request, callbackUrl: callback.absoluteString)
    }

    /// Opens `url` in an `ASWebAuthenticationSession` and returns the `togethertunes:` URL it came back with.
    /// Cancelling the task closes the sheet.
    func authorize(url: URL) async throws -> URL {
        session?.cancel()
        let resume = OneShot<URL>()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<URL, Error>) in
                resume.continuation = continuation
                if resume.isDone { return } // cancelled before it began
                let session = ASWebAuthenticationSession(url: url, callbackURLScheme: Self.callbackScheme) { callbackURL, error in
                    if let callbackURL {
                        resume.succeed(callbackURL)
                    } else {
                        resume.fail(Self.mapError(error))
                    }
                }
                let provider = AnchorProvider(anchor: Self.currentAnchor())
                session.presentationContextProvider = provider
                // Share the browser's cookies, so an existing sign-in on the server is reused.
                session.prefersEphemeralWebBrowserSession = false
                self.session = session
                self.anchorProvider = provider
                if !session.start() {
                    resume.fail(BrowserLoginError.noBrowser)
                }
            }
        } onCancel: {
            resume.fail(CancellationError())
            Task { @MainActor in self.session?.cancel() }
        }
    }

    /// The error a session's completion handler reports, as the app's own.
    nonisolated static func mapError(_ error: Error?) -> Error {
        if let error = error as? ASWebAuthenticationSessionError, error.code == .canceledLogin {
            return BrowserLoginError.cancelled
        }
        return BrowserLoginError.noBrowser
    }

    /// The window the sign-in sheet is shown over.
    private static func currentAnchor() -> ASPresentationAnchor {
        #if os(iOS)
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let active = scenes.filter { $0.activationState == .foregroundActive } + scenes
        let windows = active.flatMap(\.windows)
        return windows.first(where: \.isKeyWindow) ?? windows.first ?? ASPresentationAnchor()
        #else
        return NSApp.keyWindow ?? NSApp.mainWindow ?? NSApp.windows.first ?? ASPresentationAnchor()
        #endif
    }
}

/// A browser-side failure of the app login. The messages are the shared module's, so every app says the same.
enum BrowserLoginError: LocalizedError, Equatable {
    /// The user closed the sign-in sheet (or chose Cancel on the system's prompt). Nothing was sent.
    case cancelled
    /// The sign-in sheet couldn't be shown.
    case noBrowser

    /// The same codes as the shared `AppLoginException`s.
    var code: String {
        switch self {
        case .cancelled: return AppLoginCancelledException().code
        case .noBrowser: return AppLoginBrowserException(cause: nil).code
        }
    }

    var errorDescription: String? {
        switch self {
        case .cancelled: return AppLoginCancelledException().message
        case .noBrowser: return AppLoginBrowserException(cause: nil).message
        }
    }
}

/// Gives the session the window it was started from.
private final class AnchorProvider: NSObject, ASWebAuthenticationPresentationContextProviding {
    let anchor: ASPresentationAnchor
    init(anchor: ASPresentationAnchor) { self.anchor = anchor }
    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor { anchor }
}

/// Resumes a continuation once, whoever comes first (the session, a failed start, or task cancellation).
private final class OneShot<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var done = false
    private var pending: Result<T, Error>?
    var continuation: CheckedContinuation<T, Error>? {
        get { lock.lock(); defer { lock.unlock() }; return stored }
        set {
            lock.lock()
            stored = newValue
            let early = pending
            pending = nil
            lock.unlock()
            if let early, let newValue { newValue.resume(with: early) }
        }
    }
    private var stored: CheckedContinuation<T, Error>?

    var isDone: Bool { lock.lock(); defer { lock.unlock() }; return done }

    func succeed(_ value: T) { finish(.success(value)) }
    func fail(_ error: Error) { finish(.failure(error)) }

    private func finish(_ result: Result<T, Error>) {
        lock.lock()
        if done { lock.unlock(); return }
        done = true
        guard let continuation = stored else {
            // Cancelled before the continuation existed: resume as soon as it is set.
            pending = result
            lock.unlock()
            return
        }
        stored = nil
        lock.unlock()
        continuation.resume(with: result)
    }
}
