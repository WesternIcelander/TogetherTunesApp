import Shared
import SwiftUI

/// The app's window: signing in (the debug screen's server and sign-in screens for now), the frame of the signed-in
/// account, or the debug screen from the account menu (with "Close debug screen").
struct RootView: View {
    @ObservedObject var app: AppModel
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        content
            .ttAppearance()
            .environment(\.ttAppearance, app.appearance)
            // The Appearance preference (Match System / Light / Dark) for the whole app, at once.
            .onAppear { applyTheme(app.appearance.theme) }
            .onChange(of: app.appearance.theme) { applyTheme($0) }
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

/// The frame in the layout the window calls for: the wide one from `NARROW_MAX_WIDTH` (800 pt), the narrow one below,
/// and also in a horizontally compact size class (an iPhone in landscape is wider than 800 pt on the larger models,
/// but a split view there would collapse into one column). The Mac always shows the wide layout. The view model is
/// told when it changes (the layout coming in catches up with the other one's place); the room and its players
/// belong to the app, not the layout, so a size change doesn't touch playback.
struct FrameView: View {
    @ObservedObject var model: FrameModel
    #if os(iOS)
    @Environment(\.horizontalSizeClass) private var sizeClass
    #endif

    var body: some View {
        content
            #if DEBUG
            .onAppear { TokenSignInCheck.openLink(on: model.viewModel) }
            #endif
    }

    @ViewBuilder
    private var content: some View {
        #if os(iOS)
        GeometryReader { geo in
            let narrow = sizeClass == .compact || isNarrow(width: Float(geo.size.width))
            Group {
                if narrow {
                    NarrowFrameView(model: model)
                } else {
                    WideFrameView(model: model)
                }
            }
            .onAppear { model.viewModel.setNarrow(narrow: narrow) }
            .onChange(of: narrow) { model.viewModel.setNarrow(narrow: $0) }
            // The room view keeps its video in place on tall windows.
            .environment(\.windowHeight, geo.size.height)
        }
        #else
        GeometryReader { geo in
            WideFrameView(model: model)
                .environment(\.windowHeight, geo.size.height)
        }
        #endif
    }
}
