import Shared
import SwiftUI

/// The app's window: signing in (the debug screen's server and sign-in screens for now), the frame of the signed-in
/// account, or the debug screen from the account menu (with "Close debug screen").
struct RootView: View {
    @ObservedObject var app: AppModel
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        content
            .onChange(of: scenePhase) { phase in
                if phase == .active { app.onForeground() }
            }
            #if os(iOS)
            .statusBarHidden(app.fullscreen)
            #endif
    }

    @ViewBuilder
    private var content: some View {
        switch onEnum(of: app.screen) {
        case .loading:
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        case .signIn(let s):
            DebugHost(viewModel: s.debug, players: app.players)
                .id(ObjectIdentifier(s.debug))
        case .debug(let s):
            VStack(alignment: .leading, spacing: 0) {
                Button(AppViewModel.companion.CLOSE_DEBUG) { app.closeDebug() }
                    .padding(.horizontal)
                    .padding(.top, 8)
                    .accessibilityIdentifier("app.closeDebug")
                DebugHost(viewModel: s.debug, players: app.players)
                    .id(ObjectIdentifier(s.debug))
            }
        case .frame:
            if let frame = app.frame {
                FrameView(model: frame)
            }
        }
    }
}

/// The debug screen of one `DebugViewModel` (closed when the screen goes).
private struct DebugHost: View {
    @StateObject private var model: DebugModel

    init(viewModel: DebugViewModel, players: AVPlatformPlayerFactory) {
        _model = StateObject(wrappedValue: DebugModel(viewModel: viewModel, players: players))
    }

    var body: some View {
        DebugScreenView(model: model)
            #if DEBUG
            .task { await TokenSignInCheck.run(on: model.viewModel) }
            #endif
    }
}

/// The frame: the wide layout. (The narrow layout for iPhones and narrow iPad windows is the next step; until then a
/// compact window shows the same split view, which the system collapses into a stack.) The room and its players
/// belong to the app, not the layout, so a size change doesn't touch playback.
struct FrameView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        WideFrameView(model: model)
            #if DEBUG
            .onAppear { TokenSignInCheck.openLink(on: model.viewModel) }
            #endif
    }
}
