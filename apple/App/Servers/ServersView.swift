import Shared
import SwiftUI

/// The servers screen's texts (shared).
private let T = ServersViewModel.companion

/// The shared `ServersViewModel` (the app's one: the sign-in, and Servers and accounts from the account menu) for
/// SwiftUI: its state, and the browser sign-in through `ASWebAuthenticationSession`.
@MainActor
final class ServersModel: ObservableObject {
    @Published private(set) var state: ServersState
    let viewModel: ServersViewModel
    private let deviceName: String?
    private var observer: Task<Void, Never>?
    private var signIn: Task<Void, Never>?

    init(viewModel: ServersViewModel) {
        self.viewModel = viewModel
        state = viewModel.state.value
        deviceName = DebugModel.currentDeviceName()
        observer = Task { [weak self, viewModel] in
            for await _ in viewModel.state { self?.state = viewModel.state.value }
        }
    }

    /// Calls `action` on the view model and takes its state at once.
    func run(_ action: (ServersViewModel) -> Void) {
        action(viewModel)
        state = viewModel.state.value
    }

    /// "Sign in" in the browser; the result goes back to the shared view model.
    func signInWithBrowser() {
        guard let server = viewModel.signInServer() else { return }
        run { $0.signInStarted() }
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
                // Left signing in, or started again.
            } catch {
                let message = (error as NSError).kotlinException.flatMap { ($0 as? KotlinThrowable)?.message } ?? error.localizedDescription
                viewModel.signInFailed(message: message)
            }
        }
    }

    /// Leaves signing in (the browser sheet closes).
    func closeSignIn() {
        signIn?.cancel()
        signIn = nil
        run { $0.closeSignIn() }
    }

    deinit {
        observer?.cancel()
        signIn?.cancel()
    }
}

/// What the list asks before it acts.
private enum ServersQuestion: Identifiable {
    case logOut(ServerAccountRow, ServerRow)
    case remove(ServerRow)

    var id: String {
        switch self {
        case .logOut(let a, let s): return "logOut:" + s.id + "/" + a.userId
        case .remove(let s): return "remove:" + s.id
        }
    }

    var text: String {
        switch self {
        case .logOut(let a, let s): return T.logOutQuestion(account: a, server: s)
        case .remove(let s): return T.removeQuestion(server: s)
        }
    }

    var button: String {
        switch self {
        case .logOut: return T.LOG_OUT
        case .remove: return T.REMOVE
        }
    }
}

/// The servers and accounts screen: the sign-in when `onClose` is nil (with the logo), else a sheet over the frame
/// with Done. Every server with who is signed in on it (in use, signed in, or signed out with Sign in again), Switch,
/// Log out, a server's menu (Sign in to another account, Rename, Remove server), Add server, and the sign-in page.
struct ServersScreen: View {
    @ObservedObject var model: ServersModel
    let onClose: (() -> Void)?

    var body: some View {
        #if os(iOS)
        NavigationView {
            content
                .navigationTitle(T.TITLE)
                .toolbar {
                    // Over the frame only (the sign-in has nothing to close to).
                    ToolbarItem(placement: .confirmationAction) {
                        if let onClose {
                            Button(T.DONE, action: onClose).accessibilityIdentifier("servers.done")
                        }
                    }
                }
        }
        .navigationViewStyle(.stack)
        #else
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(T.TITLE).font(.title2.weight(.semibold))
                Spacer()
                if let onClose {
                    Button(T.DONE, action: onClose)
                        .keyboardShortcut(.defaultAction)
                        .accessibilityIdentifier("servers.done")
                }
            }
            .padding()
            content
        }
        .frame(minWidth: 520, idealWidth: 600, minHeight: 520, idealHeight: 640)
        #endif
    }

    @ViewBuilder
    private var content: some View {
        if model.state.loading {
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if let signIn = model.state.signIn {
            ServersSignInView(model: model, signIn: signIn)
        } else {
            ServersListView(model: model, logo: onClose == nil)
        }
    }
}

private struct ServersListView: View {
    @ObservedObject var model: ServersModel
    let logo: Bool
    @State private var question: ServersQuestion?
    @State private var renaming: ServerRow?

    var body: some View {
        let s = model.state
        List {
            if logo {
                Section {
                    // The sign-in shows the logo (the colour or the flat one, as the last account chose).
                    TTLogo(size: 64).frame(maxWidth: .infinity)
                }
                .listRowBackground(Color.clear)
            }
            if let notice = s.notice {
                Section { Text(notice).accessibilityIdentifier("servers.notice") }
            }
            if let error = s.error {
                Section { Text(error).foregroundColor(.red).accessibilityIdentifier("servers.error") }
            }
            if s.servers.isEmpty {
                Section { Text(T.NO_SERVERS).foregroundColor(.secondary) }
            }
            ForEach(s.servers, id: \.id) { server in
                serverSection(server, busy: s.busy)
            }
            AddServerSection(model: model)
        }
        .disabled(s.busy)
        .alert(question?.text ?? "", isPresented: Binding(get: { question != nil }, set: { if !$0 { question = nil } }), presenting: question) { q in
            Button(q.button, role: .destructive) {
                switch q {
                case .logOut(let a, _): model.run { $0.logOut(serverId: a.serverId, userId: a.userId) }
                case .remove(let server): model.run { $0.removeServer(serverId: server.id) }
                }
            }
            .accessibilityIdentifier("servers.confirm")
            Button(T.CANCEL, role: .cancel) {}
        }
        .sheet(item: Binding(get: { renaming.map(RenameItem.init) }, set: { renaming = $0?.server })) { item in
            RenameServerView(server: item.server) { name in
                model.run { $0.rename(serverId: item.server.id, name: name) }
            }
        }
    }

    private func serverSection(_ server: ServerRow, busy: Bool) -> some View {
        Section {
            if server.accounts.isEmpty {
                Text(T.NO_ACCOUNTS).foregroundColor(.secondary)
            }
            ForEach(server.accounts, id: \.userId) { a in
                AccountRowView(model: model, account: a) { question = .logOut(a, server) }
            }
            Button(server.accounts.isEmpty ? T.SIGN_IN : T.SIGN_IN_ANOTHER) {
                model.run { $0.signIn(serverId: server.id) }
            }
            .accessibilityIdentifier("servers.signIn")
        } header: {
            HStack(spacing: 8) {
                if let icon = server.iconUrl, let url = URL(string: icon) {
                    AsyncImage(url: url) { image in
                        image.resizable().scaledToFit()
                    } placeholder: {
                        Color.clear
                    }
                    .frame(width: 20, height: 20)
                    .clipShape(RoundedRectangle(cornerRadius: 4))
                }
                VStack(alignment: .leading, spacing: 0) {
                    Text(server.name).lineLimit(1)
                    if server.address != server.name {
                        Text(server.address).font(.caption2).lineLimit(1)
                    }
                }
                Spacer()
                Menu {
                    Button(T.SIGN_IN_ANOTHER) { model.run { $0.signIn(serverId: server.id) } }
                    Button(T.RENAME) { renaming = server }
                        .accessibilityIdentifier("servers.rename")
                    Button(T.REMOVE_SERVER, role: .destructive) { question = .remove(server) }
                        .accessibilityIdentifier("servers.remove")
                } label: {
                    TTIcon(.more, size: 20)
                        .accessibilityLabel(server.name)
                }
                .menuStyle(.borderlessButton)
                .fixedSize()
                .accessibilityIdentifier("servers.menu")
            }
            .textCase(nil)
        }
    }
}

/// `.sheet(item:)` needs an identifiable item.
private struct RenameItem: Identifiable {
    let server: ServerRow
    var id: String { server.id }
}

private struct AccountRowView: View {
    @ObservedObject var model: ServersModel
    let account: ServerAccountRow
    let onLogOut: () -> Void

    var body: some View {
        HStack(spacing: 12) {
            HStack(spacing: 12) {
                AvatarCircleView(url: nil, letter: account.letter, colour: Int(account.colour), size: 36, headers: nil, id: "servers.avatar")
                VStack(alignment: .leading, spacing: 2) {
                    Text(account.name).lineLimit(1)
                    Text(account.username + " · " + account.status)
                        .font(.caption)
                        .foregroundColor(account.signedIn ? .secondary : .red)
                        .accessibilityIdentifier("servers.status")
                }
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
            .onTapGesture { choose() }
            if !account.signedIn {
                Button(T.SIGN_IN_AGAIN) { choose() }.buttonStyle(.borderless)
            } else if !account.inUse {
                Button(T.SWITCH) { choose() }
                    .buttonStyle(.borderless)
                    .accessibilityIdentifier("servers.switch")
            }
            Button(T.LOG_OUT, action: onLogOut)
                .buttonStyle(.borderless)
                .accessibilityIdentifier("servers.logOut")
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("servers.account")
    }

    private func choose() {
        if account.inUse { return }
        model.run { $0.choose(serverId: account.serverId, userId: account.userId) }
    }
}

private struct AddServerSection: View {
    @ObservedObject var model: ServersModel
    @State private var input = ""

    var body: some View {
        let s = model.state
        Section {
            HStack {
                TextField(T.SERVER_ADDRESS, text: $input)
                    .disableAutocorrection(true)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                    #endif
                    .onSubmit(add)
                    .accessibilityIdentifier("servers.address")
                if s.adding {
                    ProgressView()
                } else {
                    Button(T.ADD_SERVER, action: add)
                        .buttonStyle(.borderless)
                        .disabled(input.trimmingCharacters(in: .whitespaces).isEmpty)
                        .accessibilityIdentifier("servers.add")
                }
            }
            if let error = s.addError {
                Text(error).foregroundColor(.red).accessibilityIdentifier("servers.addError")
            }
        } header: {
            Text(T.ADD_SERVER)
        } footer: {
            Text(T.ADDRESS_HINT)
        }
    }

    private func add() {
        model.run { $0.addServer(input: input) }
    }
}

private struct ServersSignInView: View {
    @ObservedObject var model: ServersModel
    let signIn: ServersSignIn

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                HStack {
                    Button {
                        model.closeSignIn()
                    } label: {
                        Label(T.BACK, systemImage: "chevron.backward")
                    }
                    .accessibilityIdentifier("servers.back")
                    Spacer()
                }
                VStack(spacing: 4) {
                    Text(signIn.server.name).font(.title2.weight(.semibold)).lineLimit(1)
                    Text(signIn.server.address).font(.caption).foregroundColor(.secondary)
                }
                if let code = signIn.code {
                    ServersCodeView(code: code) { model.run { $0.cancelCode() } }
                } else {
                    Text(signIn.hint)
                        .multilineTextAlignment(.center)
                        .accessibilityIdentifier("servers.hint")
                    if signIn.busy { ProgressView() }
                    SignInOptionsView(choices: signIn.choices) { method in
                        if method == .code { model.run { $0.signInWithCode() } } else { model.signInWithBrowser() }
                    }
                }
                if let error = signIn.error {
                    Text(error).foregroundColor(.red).accessibilityIdentifier("servers.signInError")
                }
            }
            .padding()
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
    }
}

/// "Sign in with a code" on the code screen the shared view model made.
private struct ServersCodeView: View {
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

/// Rename server: the name (blank goes back to the address).
private struct RenameServerView: View {
    let server: ServerRow
    let onSave: (String) -> Void
    @State private var name: String
    @Environment(\.dismiss) private var dismiss

    init(server: ServerRow, onSave: @escaping (String) -> Void) {
        self.server = server
        self.onSave = onSave
        _name = State(initialValue: server.name)
    }

    var body: some View {
        #if os(iOS)
        NavigationView {
            form
                .navigationTitle(T.RENAME_SERVER)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { Button(T.CANCEL) { dismiss() } }
                    ToolbarItem(placement: .confirmationAction) { Button(T.SAVE, action: save).accessibilityIdentifier("servers.save") }
                }
        }
        .navigationViewStyle(.stack)
        #else
        VStack(alignment: .leading, spacing: 12) {
            Text(T.RENAME_SERVER).font(.headline)
            form
            HStack {
                Spacer()
                Button(T.CANCEL) { dismiss() }.keyboardShortcut(.cancelAction)
                Button(T.SAVE, action: save).keyboardShortcut(.defaultAction).accessibilityIdentifier("servers.save")
            }
        }
        .padding()
        .frame(minWidth: 360)
        #endif
    }

    private var form: some View {
        Form {
            TextField(T.SERVER_NAME, text: $name, prompt: Text(server.address))
                .disableAutocorrection(true)
                .onSubmit(save)
                .accessibilityIdentifier("servers.name")
        }
    }

    private func save() {
        onSave(name)
        dismiss()
    }
}
