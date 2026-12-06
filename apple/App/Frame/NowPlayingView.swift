import Shared
import SwiftUI
#if os(macOS)
import AppKit
#endif

// Now Playing (ui.md "Now Playing View", "Show QR code", the Now Playing tab): the wide Now Playing View filling the
// window (the video letterboxed in the output frame's shape, or a card like the stream's item card), with the player
// bar over it that hides itself 5 s after the last pointer move or tap (the cursor hides with it on the Mac), the
// Close button and Escape, and the QR overlay drawn natively from the room's overlay layout exactly where the stream
// shows it; and the narrow Now Playing tab's full-screen player (artwork or video above, the controls at the bottom,
// the ⋯ menu as the mini player's sheet). What it shows is the shared `FrameViewModel`'s (`FrameState.nowView`,
// `NowPlayingRules`).

/// The wide Now Playing View for `now`: fills the window. The player bar (on translucent black) and the Close button
/// show while the pointer moved or the screen was tapped in the last `NOW_VIEW_HIDE_MS`, or while the pointer is over
/// the bar; otherwise they fade out (and the Mac's cursor hides until it moves). Escape (or Close) leaves the view.
struct NowPlayingWideView: View {
    @ObservedObject var model: FrameModel
    let now: NowViewState
    /// Counts pointer moves, taps and key presses: the hide timer starts again from each.
    @State private var activity = 0
    @State private var hover = false
    @State private var shown = true

    var body: some View {
        GeometryReader { geo in
            let frame = now.qr?.frame ?? OverlayFrame(width: 1280, height: 720)
            // The output frame's rectangle: the video is letterboxed in it as the stream fits it, and the card fills
            // it (ingest makes every video a 16:9 mezzanine, the frame's shape).
            let r = NowPlayingRulesKt.frameRect(
                box: LayoutRect(x: 0, y: 0, width: geo.size.width, height: geo.size.height), frame: frame, media: nil)
            ZStack {
                Color.black
                ZStack {
                    if now.stage.video {
                        PlayerVideoView(players: model.players)
                            .accessibilityLabel(FT.VIDEO)
                            .accessibilityIdentifier("now.video")
                    } else {
                        NowCardView(stage: now.stage, headers: model.imageHeaders)
                        if now.stage.moveHere {
                            MovePlayerOverlay(label: now.stage.moveHereLabel, id: "now.moveHere") { model.viewModel.moveSoundHere() }
                        }
                    }
                    if let qr = now.qr {
                        QrOverlayView(layout: qr).accessibilityIdentifier("now.qr")
                    }
                }
                .frame(width: max(0, r.width), height: max(0, r.height))
                .position(x: r.x + r.width / 2, y: r.y + r.height / 2)
            }
        }
        // The picture uses the whole window; Close and the bar stay clear of the status bar and the home indicator.
        .ignoresSafeArea()
        .contentShape(Rectangle())
        .pointerActivity { activity += 1 }
        .overlay(alignment: .topTrailing) { closeButton }
        .overlay(alignment: .bottom) { bar }
        // A tap anywhere (also on the bar's buttons) counts as activity, beside what it does.
        .simultaneousGesture(TapGesture().onEnded { activity += 1 })
        .animation(.easeInOut(duration: 0.25), value: shown)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("now.view")
        .task(id: HideKey(activity: activity, hover: hover)) {
            // Entering the view counts as activity; the bar hides NOW_VIEW_HIDE_MS after the last one unless held.
            shown = true
            guard !hover else { return }
            try? await Task.sleep(nanoseconds: UInt64(NowPlayingRulesKt.NOW_VIEW_HIDE_MS) * 1_000_000)
            guard !Task.isCancelled, !hover else { return }
            shown = false
            #if os(macOS)
            NSCursor.setHiddenUntilMouseMoves(true)
            #endif
        }
    }

    private struct HideKey: Equatable {
        let activity: Int
        let hover: Bool
    }

    private var closeButton: some View {
        Button { model.viewModel.exitNowPlaying() } label: {
            Image(systemName: "xmark")
                .font(.title3.weight(.semibold))
                .foregroundColor(.white)
                .frame(width: 44, height: 44)
                .background(Circle().fill(Color.black.opacity(0.6)))
        }
        .buttonStyle(.plain)
        .help(now.closeLabel)
        .accessibilityLabel(now.closeLabel)
        .accessibilityIdentifier("now.close")
        .padding(16)
        .opacity(shown ? 1 : 0)
        .allowsHitTesting(shown)
        .background(escapeKey)
    }

    /// Escape leaves the view also while Close is hidden (an invisible button with the shortcut).
    private var escapeKey: some View {
        Button("") { model.viewModel.exitNowPlaying() }
            .keyboardShortcut(.escape, modifiers: [])
            .opacity(0)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }

    private var bar: some View {
        VStack(spacing: 0) {
            if let e = model.state.error {
                Text(e).font(.caption).foregroundColor(.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, 16)
                    .padding(.top, 4)
                    .accessibilityIdentifier("now.error")
            }
            PlayerBarView(model: model, overlay: true)
        }
        .background(Color.black.opacity(0.6).ignoresSafeArea(edges: .bottom))
        .ttAppearance()
        .environment(\.colorScheme, .dark)
        .onHover { hover = $0 }
        .opacity(shown ? 1 : 0)
        .allowsHitTesting(shown)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("now.bar")
    }
}

private extension View {
    /// Pointer moves over the view (the Mac's mouse, an iPad's pointer) call `action`.
    @ViewBuilder
    func pointerActivity(_ action: @escaping () -> Void) -> some View {
        if #available(iOS 16, macOS 13, *) {
            onContinuousHover { phase in
                if case .active = phase { action() }
            }
        } else {
            self
        }
    }
}

/// The card for audio items and Audio Only, like the stream's item card: the cover, the title and the artist.
private struct NowCardView: View {
    let stage: RoomStage
    let headers: [String: String]?

    var body: some View {
        GeometryReader { g in
            VStack(spacing: 16) {
                CoverView(url: stage.cardCoverUrl, size: max(24, min(g.size.height * 0.55, g.size.width * 0.45)), headers: headers, kind: stage.cardCoverKind)
                VStack(spacing: 4) {
                    Text(stage.cardTitle)
                        .font(.largeTitle.weight(.semibold))
                        .foregroundColor(.white)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                        .accessibilityIdentifier("now.card.title")
                    if !stage.cardArtist.isEmpty {
                        Text(stage.cardArtist)
                            .font(.title3)
                            .foregroundColor(Color(white: 0.74))
                            .lineLimit(1)
                            .accessibilityIdentifier("now.card.artist")
                    }
                }
            }
            .padding(24)
            .frame(width: g.size.width, height: g.size.height)
        }
        .background(Color(white: 0.07))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("now.card")
    }
}

/// The stream's QR overlay drawn from `layout` in output-frame coordinates, scaled to this view (the output frame's
/// rectangle): the QR square's rounded translucent backdrop, its modules (one rectangle per run), and the text on its
/// own backdrop, stretched to the stream's advance width.
struct QrOverlayView: View {
    let layout: OverlayLayout

    var body: some View {
        let runs = NowPlayingRulesKt.moduleRuns(rows: layout.qr.rows)
        let backdrop = Self.color(layout.colors.backdrop, CssColor(red: 0, green: 0, blue: 0, alpha: 0.6902))
        let modules = Self.color(layout.colors.modules, CssColor(red: 255, green: 255, blue: 255, alpha: 1))
        let textColor = Self.color(layout.colors.text, CssColor(red: 255, green: 255, blue: 255, alpha: 1))
        Canvas { ctx, size in
            guard layout.frame.width > 0, layout.frame.height > 0 else { return }
            let s = size.width / layout.frame.width
            let q = layout.qr
            ctx.fill(Path(roundedRect: CGRect(x: q.x * s, y: q.y * s, width: q.width * s, height: q.height * s),
                          cornerRadius: q.radius * s), with: .color(backdrop))
            let m = q.modulePx * s
            var path = Path()
            for run in runs {
                path.addRect(CGRect(x: q.x * s + Double(run.x) * m, y: q.y * s + Double(run.y) * m, width: Double(run.length) * m, height: m))
            }
            ctx.fill(path, with: .color(modules))
            let t = layout.text
            let b = t.backdrop
            ctx.fill(Path(roundedRect: CGRect(x: b.x * s, y: b.y * s, width: b.width * s, height: b.height * s),
                          cornerRadius: b.radius * s), with: .color(backdrop))
            if !t.value.isEmpty, t.size > 0 {
                let text = ctx.resolve(
                    Text(t.value)
                        .font(.system(size: t.size * s, weight: t.bold ? .bold : .regular))
                        .foregroundColor(textColor)
                )
                let measured = text.measure(in: CGSize(width: CGFloat.greatestFiniteMagnitude, height: CGFloat.greatestFiniteMagnitude))
                let stretch = measured.width > 0 && t.advance > 0 ? t.advance * s / measured.width : 1
                var c = ctx
                c.translateBy(x: t.x * s, y: t.baseline * s)
                c.scaleBy(x: stretch, y: 1)
                // Drawn with its baseline at the layout's.
                let ascent = text.firstBaseline(in: measured)
                c.draw(text, at: CGPoint(x: 0, y: -ascent), anchor: .topLeading)
            }
        }
        .allowsHitTesting(false)
        .accessibilityElement()
        .accessibilityLabel(layout.text.value)
    }

    private static func color(_ css: String, _ fallback: CssColor) -> Color {
        let c = NowPlayingRulesKt.parseCssRgba(css: css, fallback: fallback)
        return Color(.sRGB, red: Double(c.red) / 255, green: Double(c.green) / 255, blue: Double(c.blue) / 255, opacity: c.alpha)
    }
}

#if os(iOS)
// ---- The narrow Now Playing tab ----

/// The Now Playing tab as the full-screen player (ui.md, the Now Playing tab, drawings/mobile_now_playing.png): the
/// artwork (or the video, edge to edge) centred in the space above the controls, shrunk to fit (`nowPlayerSize`);
/// the controls at the bottom: title and artist with the heart and ⋯ (the mini player's sheet), the seek bar with the
/// elapsed time under its left end and the length under its right end, then previous / play-pause / next
/// (play-pause in a circle). Without control previous and next are greyed out and the middle button mutes, as on the
/// web. Nothing else is on this pane (the queue and the request parts are in the Room tab).
struct NowPlayerScreen: View {
    @ObservedObject var model: FrameModel
    @Binding var menuShown: Bool

    var body: some View {
        let isVideo = model.state.panel?.video == true
        let player = model.state.player
        GeometryReader { outer in
            let margin = CGFloat(NowPlayingRulesKt.nowPlayerMargin(windowHeight: outer.size.height))
            VStack(spacing: 0) {
                GeometryReader { geo in
                    // The space above the controls (their height is already taken by the stack).
                    let size = NowPlayingRulesKt.nowPlayerSize(
                        width: geo.size.width, available: geo.size.height, controls: 0, margin: margin, video: isVideo, media: nil)
                    ZStack {
                        if isVideo {
                            PlayerVideoView(players: model.players)
                                .frame(width: geo.size.width, height: CGFloat(size.height))
                                .accessibilityLabel(FT.VIDEO)
                                .accessibilityIdentifier("narrow.video")
                        } else {
                            CoverView(url: player.coverUrl, size: CGFloat(size.artwork), headers: model.imageHeaders, kind: player.coverKind)
                                .accessibilityElement()
                                // VoiceOver: the cover of what plays (the title and artist follow below it).
                                .accessibilityLabel(player.title)
                                .accessibilityAddTraits(.isImage)
                                .accessibilityIdentifier("narrow.np.artwork")
                                .overlay {
                                    if player.moveHere {
                                        MovePlayerOverlay(label: player.moveHereLabel, id: "narrow.np.moveHere") {
                                            model.viewModel.moveSoundHere()
                                        }
                                    }
                                }
                        }
                    }
                    .frame(width: geo.size.width, height: geo.size.height)
                }
                NowControlsView(model: model, menuShown: $menuShown)
                    .padding(.horizontal, margin)
                    .padding(.bottom, 12)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("narrow.now")
    }
}

private struct NowControlsView: View {
    @ObservedObject var model: FrameModel
    @Binding var menuShown: Bool
    var body: some View {
        let player = model.state.player
        let vm = model.viewModel
        let controls = player.controls == .controls
        VStack(spacing: 6) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Button { vm.navigate(route: player.titleRoute) } label: {
                        Text(player.title).font(.title2.weight(.semibold)).foregroundColor(.primary).lineLimit(1)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("narrow.np.title")
                    Text(player.artist).font(.body).foregroundColor(.secondary).lineLimit(1)
                        .accessibilityIdentifier("narrow.np.artist")
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                // Where the sound goes (AirPlay, Bluetooth): the system's own picker; in the devices list while there is one.
                if player.devices == nil {
                    RoutePickerView(size: 24)
                        .accessibilityIdentifier("narrow.np.route")
                }
                if player.heart {
                    Button { vm.toggleLike() } label: {
                        TTHeart(liked: player.liked, size: 24)
                    }
                    .accessibilityLabel(player.heartLabel)
                    .accessibilityIdentifier("narrow.np.heart")
                }
                Button { menuShown = true } label: {
                    TTIcon(.more, size: 24).frame(minWidth: 32, minHeight: 32)
                }
                .accessibilityLabel(FT.MORE)
                .accessibilityIdentifier("narrow.np.more")
            }
            NowSeekView(canSeek: player.canSeek, source: model.progress, vm: vm)
            // The gaps are 36 pt where there is room and shrink on a small phone (a 320 pt iPod touch), so the row never
            // gets wider than the screen and pushes the seek bar and times off it.
            HStack(spacing: 0) {
                Button { vm.previous() } label: {
                    TTIcon(.prev, size: npIcon).frame(minWidth: 56, minHeight: 56)
                }
                .disabled(!controls)
                .accessibilityLabel(FT.PREVIOUS)
                .accessibilityIdentifier("narrow.np.prev")
                Spacer(minLength: 4)
                if controls {
                    // Siggi's play / pause is a circle: 2.56 times its neighbours (as on the web).
                    Button { vm.playPause() } label: {
                        TTIcon(TTIcon.play(player.playing), size: TTIcon.playSize(npIcon))
                            .foregroundColor(.primary)
                    }
                    .accessibilityLabel(player.playLabel)
                    .accessibilityIdentifier("narrow.np.play")
                } else {
                    Button { vm.toggleMute() } label: {
                        TTIcon(TTIcon.speaker(player.muted), size: 30)
                            .foregroundColor(.white)
                            .frame(width: 64, height: 64)
                            .background(Circle().fill(Color.accentColor))
                    }
                    .accessibilityLabel(player.muteLabel)
                    .accessibilityIdentifier("narrow.np.mute")
                }
                Spacer(minLength: 4)
                Button { vm.next() } label: {
                    TTIcon(.next, size: npIcon).frame(minWidth: 56, minHeight: 56)
                }
                .disabled(!controls)
                .accessibilityLabel(FT.NEXT)
                .accessibilityIdentifier("narrow.np.next")
                // Play on several devices: right of the controls (as on the web's phone layout).
                if player.devices != nil {
                    Spacer(minLength: 4)
                    DevicesButton(model: model, size: 26, id: "narrow.np.devices")
                }
            }
            .frame(maxWidth: npRowWidth(devices: player.devices != nil))
            .buttonStyle(.borderless)
            .padding(.top, 4)
            if let e = model.state.error {
                Text(e).font(.caption).foregroundColor(.red).accessibilityIdentifier("narrow.error")
            }
        }
        .buttonStyle(.borderless)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("narrow.np.controls")
    }
}

/// Now Playing's seek bar and times: the only part of the screen that observes the position.
private struct NowSeekView: View {
    let canSeek: Bool
    @ObservedObject var source: ProgressModel
    let vm: FrameViewModel
    /// Where the knob is while it is dragged (the room isn't told until it is let go).
    @State private var dragging: Double?

    var body: some View {
        let progress = source.progress
        let duration = max(progress.durationMs, 1)
        Slider(
            value: Binding(
                get: { dragging ?? min(max(progress.positionMs, 0), duration) },
                set: { dragging = $0 }
            ),
            in: 0...duration,
            onEditingChanged: { editing in
                if !editing, let d = dragging {
                    vm.seek(positionMs: d)
                    dragging = nil
                }
            }
        )
        .disabled(!canSeek)
        .accessibilityLabel(FT.POSITION)
        .accessibilityIdentifier("narrow.np.seek")
        HStack {
            Text(progress.position).accessibilityIdentifier("narrow.np.pos")
            Spacer()
            Text(progress.duration).accessibilityIdentifier("narrow.np.dur")
        }
        .font(.caption.monospacedDigit())
        .foregroundColor(.secondary)
    }
}
#endif

/// The narrow Now Playing screen's previous / next icons; play / pause is `TTIcon.playSize` of it.
private let npIcon: CGFloat = 28

/// The controls row's width with its 36 pt gaps: previous and next (56), play / pause, and the devices button (30).
private func npRowWidth(devices: Bool) -> CGFloat {
    let gap: CGFloat = 36
    let base = 56 * 2 + max(TTIcon.playSize(npIcon), 64) + gap * 2
    return devices ? base + gap + 30 : base
}
