#if DEBUG
import Foundation
import Shared

/// Debug builds only: with the launch arguments `-appLoginCheck <baseUrl>`, runs the browser login against that
/// server and prints `AppLoginCheck: OK user=<username>` or `AppLoginCheck: FAILED <code>` (for an agent driving
/// the simulator: `xcrun simctl launch --console-pty booted io.siggi.togethertunes -appLoginCheck http://…`).
/// Nothing secret is printed and the token isn't stored.
enum AppLoginCheck {
    @MainActor
    static func runIfAsked() async {
        let args = ProcessInfo.processInfo.arguments
        guard let index = args.firstIndex(of: "-appLoginCheck"), index + 1 < args.count else { return }
        let baseUrl = args[index + 1]
        let line: String
        do {
            let checker = ServerChecker(engine: nil)
            let info = try await checker.check(input: baseUrl).info
            checker.close()
            let login = AppLogin(engine: nil)
            defer { login.close() }
            let result = try await BrowserLogin().signIn(appLogin: login, baseUrl: baseUrl, info: info.appLogin, deviceName: "Simulator check")
            line = "OK user=\(result.user.username)"
        } catch let error as BrowserLoginError {
            line = "FAILED \(error.code)"
        } catch {
            let code = (error as NSError).kotlinException.flatMap { ($0 as? AppLoginException)?.code } ?? "\(type(of: error))"
            line = "FAILED \(code)"
        }
        print("AppLoginCheck: \(line)")
        fflush(stdout)
    }
}
#endif
