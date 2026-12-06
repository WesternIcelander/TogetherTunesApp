import Shared
import SwiftUI

/// The app's window: signing in (the servers and accounts screen), the frame of the account in use (Servers and
/// accounts as a sheet over it), or the debug screen from the account menu (with "Close debug screen").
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
            // A link the system handed over that couldn't be opened (PLAN.md A9 "Links into the app").
            .alert(
                AppViewModel.companion.LINK_TITLE,
                isPresented: Binding(get: { app.linkMessage != nil }, set: { if !$0 { app.dismissLinkMessage() } })
            ) {
                Button(AppViewModel.companion.OK) { app.dismissLinkMessage() }
            } message: {
                Text(app.linkMessage ?? "")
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
        case .signIn:
            ServersScreen(model: app.servers, onClose: nil)
                #if DEBUG || TT_TEST_HOOKS
                .task { await TokenSignInCheck.run(on: app.servers.viewModel) }
                #endif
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
                    // A new frame is a new view tree: the pages' state objects (an item page's, Manage Room's) belong
                    // to the frame they were made on, and would stay on its closed view models (Gate A9: "Loading…").
                    .id(ObjectIdentifier(frame))
                    // Servers and accounts from the account menu; the room plays on until another account is chosen.
                    .sheet(isPresented: Binding(get: { app.serversOpen }, set: { if !$0 { app.closeServers() } })) {
                        ServersScreen(model: app.servers, onClose: { app.closeServers() })
                            .ttAppearance()
                            .environment(\.ttAppearance, app.appearance)
                    }
                    #if DEBUG || TT_TEST_HOOKS
                    .task { await TokenSignInCheck.addAccount(on: app.servers.viewModel) }
                    #endif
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
            // The Rooms tab's Open link (PLAN.md A9 "Links into the app"), whichever layout shows the list.
            .sheet(isPresented: Binding(
                get: { model.rooms.openLink != nil },
                set: { if !$0 { model.roomsRun { $0.closeOpenLink() } } }
            )) {
                OpenLinkSheet(model: model)
            }
            #if DEBUG || TT_TEST_HOOKS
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
            .overlay(alignment: .bottom) { FrameNoticeView(model: model).padding(.bottom, narrow ? 120 : 96) }
            .onAppear { model.viewModel.setNarrow(narrow: narrow) }
            .onChange(of: narrow) { model.viewModel.setNarrow(narrow: $0) }
            // The room view keeps its video in place on tall windows.
            .environment(\.windowHeight, geo.size.height)
        }
        #else
        GeometryReader { geo in
            WideFrameView(model: model)
                .overlay(alignment: .bottom) { FrameNoticeView(model: model).padding(.bottom, 96) }
                .environment(\.windowHeight, geo.size.height)
        }
        #endif
    }
}

/// The frame's short notice (`FrameState.notice`, e.g. the headphones went away: PLAN.md A12), above the player: gone
/// after a few seconds or when tapped.
private struct FrameNoticeView: View {
    @ObservedObject var model: FrameModel

    var body: some View {
        if let text = model.state.notice {
            Text(text)
                .font(.callout)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .background(.regularMaterial, in: Capsule())
                .shadow(radius: 4)
                .padding(.horizontal, 16)
                .frame(maxWidth: 560)
                .onTapGesture { model.viewModel.dismissNotice() }
                .accessibilityAddTraits(.isStaticText)
                .accessibilityIdentifier("frame.notice")
                .task(id: text) {
                    try? await Task.sleep(nanoseconds: 6_000_000_000)
                    if !Task.isCancelled { model.viewModel.dismissNotice() }
                }
                .transition(.opacity)
        }
    }
}
