import AVFoundation
import Shared
import SwiftUI
#if os(iOS)
import UIKit
#endif

/// The debug screen's texts (shared).
private let T = DebugViewModel.companion

/// Runs the shared `DebugViewModel` (the A3 debug screen: add a server, sign in, pick a room, listen with the debug
/// overlay, play / pause / next where allowed) for SwiftUI. Temporary scaffolding: A4's frame replaces it and keeps
/// it in a debug menu.
@MainActor
final class DebugModel: ObservableObject {
    @Published private(set) var state: DebugScreen = DebugScreen.Loading.shared
    let viewModel: DebugViewModel
    let players = AVPlatformPlayerFactory()
    private let deviceName: String?
    private var observer: Task<Void, Never>?
    private var signIn: Task<Void, Never>?

    init() {
        AudioSession.configure()
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("TogetherTunes", isDirectory: true)
        deviceName = DebugModel.currentDeviceName()
        viewModel = DebugViewModel(
            serverListPath: support.appendingPathComponent("servers.json").path,
            tokens: KeychainTokenStore(),
            players: players,
            // AVPlayer can't send the bearer header: signed media URLs.
            signedUrls: true,
            canPlay: { mime in KotlinBoolean(value: AVURLAsset.isPlayableExtendedMIMEType(mime)) },
            prefs: FileKeyValueStore(dir: support.appendingPathComponent("prefs", isDirectory: true).path),
            deviceName: deviceName
        )
        observer = Task { [weak self, viewModel] in
            for await state in viewModel.state {
                self?.state = state
            }
        }
        viewModel.start()
    }

    /// "Sign in" in the browser (`ASWebAuthenticationSession`); the result goes back to the shared view model.
    func signInWithBrowser() {
        guard let server = viewModel.signInServer() else { return }
        signIn?.cancel()
        signIn = Task { [viewModel, deviceName] in
            let login = AppLogin(engine: nil)
            defer { login.close() }
            do {
                let result = try await BrowserLogin().signIn(appLogin: login, baseUrl: server.baseUrl, info: server.appLogin, deviceName: deviceName)
                viewModel.finishSignIn(result: result)
            } catch let error as BrowserLoginError {
                viewModel.signInFailed(message: error.errorDescription ?? error.code)
            } catch is CancellationError {
                // Left the screen.
            } catch {
                let message = (error as NSError).kotlinException.flatMap { ($0 as? KotlinThrowable)?.message } ?? error.localizedDescription
                viewModel.signInFailed(message: message)
            }
        }
    }

    private static func currentDeviceName() -> String? {
        #if os(iOS)
        return UIDevice.current.name
        #else
        return Host.current().localizedName
        #endif
    }

    deinit {
        observer?.cancel()
        signIn?.cancel()
        viewModel.close()
    }
}

/// The debug screen for `DebugModel`'s state.
struct DebugScreenView: View {
    @StateObject private var model = DebugModel()
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            switch onEnum(of: model.state) {
            case .loading:
                ProgressView().frame(maxWidth: .infinity)
            case .servers(let s):
                ServersView(state: s, vm: model.viewModel)
            case .signIn(let s):
                header(s.server.name)
                SignInView(state: s, vm: model.viewModel, onBrowser: model.signInWithBrowser)
            case .rooms(let s):
                header(s.server.name + " · " + T.ROOMS)
                RoomsView(state: s, vm: model.viewModel)
            case .listening(let s):
                header(s.roomName)
                ListeningView(state: s, vm: model.viewModel, players: model.players)
            }
            Spacer(minLength: 0)
        }
        .padding()
        .frame(maxWidth: 720)
        .frame(maxWidth: .infinity)
        .onChange(of: scenePhase) { phase in
            if phase == .active { model.viewModel.onForeground() }
        }
    }

    private func header(_ title: String) -> some View {
        HStack {
            Button(T.BACK) { model.viewModel.back() }
                .accessibilityIdentifier("debug.back")
            Text(title).font(.title2.weight(.semibold)).lineLimit(1)
        }
    }
}

private struct ErrorText: View {
    let error: String?
    var body: some View {
        if let error {
            Text(error).foregroundColor(.red).accessibilityIdentifier("debug.error")
        }
    }
}

private struct ServersView: View {
    let state: DebugScreen.Servers
    let vm: DebugViewModel
    @State private var input = ""
    var body: some View {
        Text(T.TITLE + " · " + T.SERVERS).font(.title2.weight(.semibold))
        HStack {
            TextField(T.SERVER_ADDRESS, text: $input)
                .textFieldStyle(.roundedBorder)
                .disableAutocorrection(true)
                #if os(iOS)
                .textInputAutocapitalization(.never)
                .keyboardType(.URL)
                #endif
                .onSubmit { vm.addServer(input: input) }
                .accessibilityIdentifier("debug.address")
            Button(T.ADD_SERVER) { vm.addServer(input: input) }
                .buttonStyle(.borderedProminent)
                .disabled(state.busy || input.trimmingCharacters(in: .whitespaces).isEmpty)
                .accessibilityIdentifier("debug.add")
        }
        if state.busy { ProgressView() }
        ErrorText(error: state.error)
        if state.servers.isEmpty { Text(T.NO_SERVERS).foregroundColor(.secondary) }
        List {
            ForEach(state.servers, id: \.id) { s in
                HStack {
                    VStack(alignment: .leading) {
                        Text(s.name).font(.headline)
                        Text(s.signedIn ? (s.account ?? "") : T.NOT_SIGNED_IN).font(.caption).foregroundColor(.secondary)
                    }
                    Spacer()
                    Button(T.REMOVE) { vm.removeServer(serverId: s.id) }.buttonStyle(.borderless)
                }
                .contentShape(Rectangle())
                .onTapGesture { vm.openServer(serverId: s.id) }
                .accessibilityIdentifier("debug.server")
            }
        }
        .listStyle(.plain)
    }
}

private struct SignInView: View {
    let state: DebugScreen.SignIn
    let vm: DebugViewModel
    let onBrowser: () -> Void

    var body: some View {
        if let code = state.code {
            ScrollView {
                CodeView(code: code, onCancel: vm.cancelCode).frame(maxWidth: .infinity)
            }
        } else {
            if state.busy { ProgressView() }
            SignInOptionsView(choices: state.choices) { method in
                if method == .code { vm.signInWithCode() } else { onBrowser() }
            }
            .frame(maxWidth: .infinity)
        }
        ErrorText(error: state.error)
    }
}

/// "Sign in with a code" on the code screen the shared view model made.
private struct CodeView: View {
    let code: DeviceLoginViewModel
    let onCancel: () -> Void
    @State private var state: DeviceLoginState = DeviceLoginState.Idle.shared

    var body: some View {
        DeviceCodeLoginView(state: state, onStartAgain: code.start, onCancel: onCancel)
            .task(id: ObjectIdentifier(code)) {
                for await s in code.state { state = s }
            }
    }
}

private struct RoomsView: View {
    let state: DebugScreen.Rooms
    let vm: DebugViewModel
    var body: some View {
        HStack {
            Text(state.server.account ?? "")
            Spacer()
            Button(T.REFRESH) { vm.refreshRooms() }
            Button(T.SIGN_OUT) { vm.signOut() }
        }
        if state.loading { ProgressView() }
        ErrorText(error: state.error)
        if !state.loading && state.rooms.isEmpty && state.error == nil { Text(T.NO_ROOMS).foregroundColor(.secondary) }
        List {
            ForEach(state.rooms, id: \.id) { r in
                VStack(alignment: .leading) {
                    Text(r.name).font(.headline)
                    Text(r.slug + " · " + r.details).font(.caption).foregroundColor(.secondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
                .onTapGesture { vm.join(room: r) }
                .accessibilityIdentifier("debug.room")
            }
        }
        .listStyle(.plain)
    }
}

private struct ListeningView: View {
    let state: DebugScreen.Listening
    let vm: DebugViewModel
    let players: AVPlatformPlayerFactory
    var body: some View {
        ZStack(alignment: .topLeading) {
            PlayerVideoView(players: players)
            // The debug overlay over the picture.
            VStack(alignment: .leading, spacing: 1) {
                ForEach(Array(state.debugLines.enumerated()), id: \.offset) { _, line in
                    Text(line).font(.system(size: 11, design: .monospaced)).foregroundColor(.white)
                }
            }
            .padding(6)
            .background(Color.black.opacity(0.55))
            .accessibilityIdentifier("debug.overlay")
        }
        .aspectRatio(16 / 9, contentMode: .fit)
        .background(Color.black)
        Text(state.title ?? (state.connected ? T.NOTHING_PLAYING : T.CONNECTING)).font(.headline)
        HStack {
            if state.canControl {
                if state.playing {
                    Button(T.PAUSE) { vm.pause() }.buttonStyle(.borderedProminent).accessibilityIdentifier("debug.pause")
                } else {
                    Button(T.PLAY) { vm.play() }.buttonStyle(.borderedProminent).accessibilityIdentifier("debug.play")
                }
                Button(T.NEXT) { vm.next() }.buttonStyle(.bordered).accessibilityIdentifier("debug.next")
            }
            if state.soundElsewhere {
                Button(T.MOVE_PLAYER_HERE) { vm.moveSoundHere() }.buttonStyle(.bordered).accessibilityIdentifier("debug.moveHere")
            }
        }
        if state.audioOnlyToggle {
            Toggle(T.AUDIO_ONLY, isOn: Binding(get: { state.audioOnly }, set: { vm.setAudioOnly(on: $0) }))
                .accessibilityIdentifier("debug.audioOnly")
        }
        ErrorText(error: state.error)
    }
}
