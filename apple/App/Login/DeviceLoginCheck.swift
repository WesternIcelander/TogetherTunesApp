#if DEBUG
import Shared
import SwiftUI

/// Debug builds only: with the launch arguments `-deviceLoginCheck <baseUrl>`, the app shows the sign-in choices
/// and "Sign in with a code" against that server instead of the debug screen, and prints
/// `DeviceLoginCheck: OK user=<username>` or `DeviceLoginCheck: FAILED <code>` (for an agent driving the simulator;
/// `-deviceLoginCode` opens the code screen at once). Scaffolding until the real sign-in screen; nothing secret is
/// printed and the token isn't stored.
struct DeviceLoginCheckView: View {
    static var baseUrl: String? {
        let args = ProcessInfo.processInfo.arguments
        guard let index = args.firstIndex(of: "-deviceLoginCheck"), index + 1 < args.count else { return nil }
        return args[index + 1]
    }

    let baseUrl: String
    @State private var info: ServerInfo?
    @State private var model: DeviceCodeLoginModel?

    var body: some View {
        ScrollView {
            Group {
                if let model {
                    ModelView(model: model) { model.cancel(); self.model = nil }
                } else if info != nil {
                    SignInOptionsView(choices: SignInChoices(leadWithCode: false)) { method in
                        if method == .code { openCode() }
                    }
                } else {
                    ProgressView()
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.top, 80)
        }
        .task {
            do {
                let checker = ServerChecker(engine: nil)
                defer { checker.close() }
                info = try await checker.check(input: baseUrl).info
                if ProcessInfo.processInfo.arguments.contains("-deviceLoginCode") { openCode() }
            } catch {
                print("DeviceLoginCheck: FAILED server")
                fflush(stdout)
            }
        }
    }

    private func openCode() {
        guard let info else { return }
        let model = DeviceCodeLoginModel(baseUrl: info.publicBaseUrl, appLogin: info.appLogin, deviceName: "Simulator check") { result in
            print("DeviceLoginCheck: OK user=\(result.user.username)")
            fflush(stdout)
        }
        model.start()
        self.model = model
    }

    private struct ModelView: View {
        @ObservedObject var model: DeviceCodeLoginModel
        let onCancel: () -> Void

        var body: some View {
            DeviceCodeLoginView(state: model.state, onStartAgain: model.start, onCancel: onCancel)
                .onChange(of: model.state) { state in
                    if let failed = state as? DeviceLoginState.Failed {
                        print("DeviceLoginCheck: FAILED \(failed.code)")
                        fflush(stdout)
                    }
                }
        }
    }
}
#endif
