import AVFoundation
import Shared
import SwiftUI

/// The item page's own players (the trim preview, ui.md "Item page"): `AVPreviewPlayer`s apart from the room's
/// players, so their picture is never the room's and the room's sync never touches them. `videoPlayer` is the one
/// whose picture the page shows. Used on the main thread.
final class AVPreviewPlayers: ObservableObject {
    @Published fileprivate(set) var videoPlayer: AVPlayer?

    /// A new page player (the shared `ItemTools` makes one per page, at its first play).
    func make() -> PreviewPlayer { AVPreviewPlayer(owner: self) }
}

/// The shared `PreviewPlayer` on one plain `AVPlayer`: a normal player (it waits to buffer, seeks exactly), not the
/// room's scheduled-start player. Used on the main thread. The URL is a signed media URL (no headers).
final class AVPreviewPlayer: PreviewPlayer {
    private weak var owner: AVPreviewPlayers?
    private let player = AVPlayer()
    private var wantsPlay = false
    private var released = false
    private var lastError: PlayerError?
    private var statusObservation: NSKeyValueObservation?
    private var rateObservation: NSKeyValueObservation?
    private var endObserver: NSObjectProtocol?

    init(owner: AVPreviewPlayers) {
        self.owner = owner
        player.automaticallyWaitsToMinimizeStalling = true
        // Stopped by the system (an interruption, another app's audio, an output gone away): reported as paused.
        rateObservation = player.observe(\.timeControlStatus) { [weak self] p, _ in
            DispatchQueue.main.async {
                guard let self, p.timeControlStatus == .paused, p.rate == 0, self.wantsPlay,
                      p.currentItem?.status == .readyToPlay else { return }
                self.wantsPlay = false
            }
        }
    }

    func load(source: MediaSource) {
        guard !released else { return }
        detach()
        wantsPlay = false
        lastError = nil
        player.pause()
        guard let u = source as? MediaSource.Url, let url = URL(string: u.url) else {
            lastError = PlayerError(kind: .other, httpStatus: nil, message: "not a URL")
            return
        }
        let item = AVPlayerItem(url: url)
        item.audioTimePitchAlgorithm = .spectral
        statusObservation = item.observe(\.status) { [weak self] it, _ in
            guard it.status == .failed else { return }
            DispatchQueue.main.async {
                guard let self else { return }
                self.wantsPlay = false
                self.lastError = PlayerError(kind: .other, httpStatus: nil, message: "can't be played")
            }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            self?.wantsPlay = false
        }
        player.replaceCurrentItem(with: item)
        owner?.videoPlayer = u.hasVideo ? player : nil
    }

    func play() {
        guard !released, let item = player.currentItem, lastError == nil else { return }
        // At the end: from the start again.
        if item.duration.isNumeric, CMTimeCompare(item.currentTime(), item.duration) >= 0 {
            player.seek(to: .zero, toleranceBefore: .zero, toleranceAfter: .zero)
        }
        wantsPlay = true
        player.play()
    }

    func pause() {
        guard !released else { return }
        wantsPlay = false
        player.pause()
    }

    func seek(positionMs: Double) {
        guard !released, positionMs.isFinite else { return }
        player.seek(to: CMTime(seconds: max(0, positionMs) / 1000, preferredTimescale: 90_000), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    func setGain(gain: Double) {
        player.volume = Float(min(max(gain, 0), 1))
    }

    func refresh() {}

    var positionMs: Double {
        let s = CMTimeGetSeconds(player.currentTime())
        return s.isFinite ? s * 1000 : 0
    }

    var durationMs: Double {
        guard let d = player.currentItem?.duration, d.isNumeric else { return .nan }
        return CMTimeGetSeconds(d) * 1000
    }

    var playing: Bool { wantsPlay }

    var error: PlayerError? { lastError }

    func release() {
        guard !released else { return }
        released = true
        wantsPlay = false
        player.pause()
        detach()
        player.replaceCurrentItem(with: nil)
        rateObservation = nil
        if owner?.videoPlayer === player { owner?.videoPlayer = nil }
    }

    private func detach() {
        statusObservation = nil
        if let o = endObserver { NotificationCenter.default.removeObserver(o) }
        endObserver = nil
    }
}

/// The item page player's picture (black while nothing with video is loaded).
struct PreviewVideoView: View {
    @ObservedObject var players: AVPreviewPlayers

    var body: some View {
        PlayerLayerView(player: players.videoPlayer)
            .background(Color.black)
    }
}
