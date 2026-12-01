import Shared
import SwiftUI

/// The sign-in screen's two ways in (`SignInChoices` from shared): the leading one as a prominent button, the
/// other as a smaller borderless button under it. On Apple devices the browser always leads; "Sign in with a code"
/// is the smaller option.
struct SignInOptionsView: View {
    let choices: SignInChoices
    let onChoose: (SignInMethod) -> Void

    var body: some View {
        VStack(spacing: 12) {
            Button(choices.primaryLabel) { onChoose(choices.primary) }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
            Button(choices.secondaryLabel) { onChoose(choices.secondary) }
                .buttonStyle(.borderless)
        }
    }
}

/// Runs the shared `DeviceLoginViewModel` for SwiftUI: its state as a published value.
@MainActor
final class DeviceCodeLoginModel: ObservableObject {
    @Published private(set) var state: DeviceLoginState = DeviceLoginState.Idle.shared
    let viewModel: DeviceLoginViewModel
    private var observer: Task<Void, Never>?

    /// `onSignedIn` gets the token (storing it is up to the caller).
    init(baseUrl: String, appLogin: AppLoginInfo, deviceName: String?, onSignedIn: @escaping (AppLoginResult) -> Void) {
        viewModel = DeviceLoginViewModel(baseUrl: baseUrl, appLogin: appLogin, deviceName: deviceName) { result in
            onSignedIn(result)
        }
        observer = Task { [weak self, viewModel] in
            for await state in viewModel.state {
                self?.state = state
            }
        }
    }

    func start() { viewModel.start() }
    func cancel() { viewModel.cancel() }

    deinit {
        observer?.cancel()
        viewModel.close()
    }
}

/// "Sign in with a code": the user code large, the link to open, and a QR code of the link with the code filled in.
struct DeviceCodeLoginView: View {
    let state: DeviceLoginState
    let onStartAgain: () -> Void
    let onCancel: () -> Void

    var body: some View {
        VStack(spacing: 14) {
            Text(DeviceLoginViewModel.companion.TITLE).font(.title2.weight(.semibold))
            switch onEnum(of: state) {
            case .idle, .requestingCode:
                ProgressView()
                Text(DeviceLoginViewModel.companion.REQUESTING).font(.callout)
            case .showingCode(let showing):
                ShowingCodeView(state: showing)
            case .signedIn:
                ProgressView()
            case .failed(let failed):
                Text(failed.message)
                    .foregroundColor(.red)
                    .multilineTextAlignment(.center)
                if let again = failed.startAgainLabel {
                    Button(again, action: onStartAgain).buttonStyle(.borderedProminent)
                }
            }
            if !(state is DeviceLoginState.SignedIn) {
                Button(DeviceLoginViewModel.companion.CANCEL, action: onCancel).buttonStyle(.borderless)
            }
        }
        .padding(24)
        .frame(maxWidth: 560)
    }
}

private struct ShowingCodeView: View {
    let state: DeviceLoginState.ShowingCode
    /// The code's size follows Dynamic Type.
    @ScaledMetric(relativeTo: .largeTitle) private var codeSize: CGFloat = 48

    var body: some View {
        let vm = DeviceLoginViewModel.companion
        Text("\(vm.OPEN_LINK) \(state.linkText) \(vm.ENTER_CODE)")
            .multilineTextAlignment(.center)
        Text(state.userCode)
            .font(.system(size: codeSize, weight: .bold, design: .monospaced))
            .minimumScaleFactor(0.5)
            .lineLimit(1)
            .textSelection(.enabled)
            .accessibilityIdentifier("deviceLogin.userCode")
        Text(vm.HINT)
            .font(.callout)
            .foregroundColor(.secondary)
            .multilineTextAlignment(.center)
        if let qr = state.qr {
            QrCodeView(qr: qr)
                .frame(width: 200, height: 200)
                .accessibilityLabel(vm.QR_DESCRIPTION)
            Text(vm.SCAN).font(.footnote)
        }
        HStack(spacing: 8) {
            ProgressView().controlSize(.small)
            Text(state.connectionProblem ? vm.CONNECTION_PROBLEM : vm.WAITING).font(.footnote)
        }
    }
}

/// A shared `QrCode` drawn natively: black modules on white with the standard quiet zone (always dark on light,
/// also in dark mode, so every scanner reads it).
struct QrCodeView: View {
    let qr: QrCode

    var body: some View {
        Canvas { context, size in
            let side = min(size.width, size.height)
            context.fill(Path(CGRect(x: 0, y: 0, width: side, height: side)), with: .color(.white))
            let count = Int(qr.size)
            let total = CGFloat(count + 2 * Int(QrCode.companion.QUIET_ZONE))
            let module = side / total
            let origin = (side - module * CGFloat(count)) / 2
            var path = Path()
            for y in 0..<count {
                for x in 0..<count where qr.isDark(x: Int32(x), y: Int32(y)) {
                    path.addRect(CGRect(x: origin + CGFloat(x) * module, y: origin + CGFloat(y) * module, width: module, height: module))
                }
            }
            context.fill(path, with: .color(.black))
        }
        .aspectRatio(1, contentMode: .fit)
    }
}
