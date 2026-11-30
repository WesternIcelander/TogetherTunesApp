import AVFoundation
import SwiftUI

/// The room's picture: the video of the player `AVPlatformPlayerFactory` says to show, through an `AVPlayerLayer`
/// (no system controls). Black while nothing with video plays. During a crossfade between two players the picture
/// moves to the incoming one once it is the louder.
struct PlayerVideoView: View {
    @ObservedObject var players: AVPlatformPlayerFactory

    var body: some View {
        PlayerLayerView(player: players.videoPlayer)
            .background(Color.black)
            .accessibilityHidden(players.videoPlayer == nil)
    }
}

/// One `AVPlayerLayer` showing `player` (nil: empty), aspect-fit.
#if os(iOS)
struct PlayerLayerView: UIViewRepresentable {
    let player: AVPlayer?

    final class LayerView: UIView {
        override class var layerClass: AnyClass { AVPlayerLayer.self }
        var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    }

    func makeUIView(context: Context) -> LayerView {
        let v = LayerView()
        v.playerLayer.videoGravity = .resizeAspect
        v.backgroundColor = .black
        v.playerLayer.player = player
        return v
    }

    func updateUIView(_ view: LayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }
}
#else
struct PlayerLayerView: NSViewRepresentable {
    let player: AVPlayer?

    final class LayerView: NSView {
        let playerLayer = AVPlayerLayer()

        override init(frame: NSRect) {
            super.init(frame: frame)
            wantsLayer = true
            layer = CALayer()
            layer?.backgroundColor = NSColor.black.cgColor
            playerLayer.videoGravity = .resizeAspect
            layer?.addSublayer(playerLayer)
        }

        @available(*, unavailable)
        required init?(coder: NSCoder) { fatalError("not used") }

        override func layout() {
            super.layout()
            playerLayer.frame = bounds
        }
    }

    func makeNSView(context: Context) -> LayerView {
        let v = LayerView()
        v.playerLayer.player = player
        return v
    }

    func updateNSView(_ view: LayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
    }
}
#endif
