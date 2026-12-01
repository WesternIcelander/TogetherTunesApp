import AVKit
import MediaPlayer
import Shared
import SwiftUI
#if os(macOS)
import AppKit
#else
import UIKit
#endif

/// The system media controls (`mediasession.ts` rules, the frame's shared `mediaSession` plan): the lock screen,
/// Control Center, the Mac's Now Playing, headphones and cars show the current song's title, artist, album (else the
/// room's name) and artwork through `MPNowPlayingInfoCenter` while this device's player is heard, shown as paused
/// while the listener is muted. Their buttons go through `MPRemoteCommandCenter` to the frame: Play / Pause are the
/// listener's own unmute / mute, Next skips only for people who may skip; previous and seeking are always off.
/// While another device of the person has the sound they mirror the room (PLAN.md A9, `SessionPlan.soundElsewhere`):
/// its state, Play / Pause pausing the room for people who may, and muting the device that has the sound for everybody
/// else (`SessionPlan.remoteMute`). macOS shows that without audio; iOS needs an audio session that plays, so
/// `SilentKeeper` loops silence while the room plays elsewhere (`roomPlaying`, also while that device is muted). Everything is cleared in
/// requests-only mode and when nothing plays.
///
/// One per app, used on the main thread (`AppModel` follows the frame shown).
final class SystemMediaControls: MediaSessionTarget {
    static let shared = SystemMediaControls()

    private var frame: FrameViewModel?
    private var sync: MediaSessionSync?
    private var observer: Task<Void, Never>?
    private var info: [String: Any] = [:]
    private var state: SessionPlaybackState = .paused
    private var position: SessionPosition?
    /// The artwork shown (or being loaded) and its picture once loaded.
    private var artworkUrl: String?
    private var artwork: MPMediaItemArtwork?
    private var artworkTask: Task<Void, Never>?
    private var commandsInstalled = false
    private let keeper = SilentKeeper()

    /// Whether the silent keeper runs (iOS, the sound elsewhere and the room playing, muted there or not); for tests.
    var silentKeeperRunning: Bool { keeper.running }

    private init() {}

    /// Follows `frame`'s plan (nil: no frame, the controls are cleared).
    func follow(_ frame: FrameViewModel?) {
        if frame === self.frame, observer != nil || frame == nil { return }
        observer?.cancel()
        observer = nil
        self.frame = frame
        installCommands()
        // A fresh sync, so the first plan is applied in full.
        let sync = MediaSessionSync(target: self)
        self.sync = sync
        guard let frame else {
            apply(SessionPlan.companion.EMPTY)
            return
        }
        apply(frame.mediaSession.value)
        observer = Task { @MainActor [weak self] in
            for await plan in frame.mediaSession {
                guard let self, self.frame === frame else { return }
                self.apply(plan)
            }
        }
    }

    /// Shows `plan` and runs the silent keeper as it needs (only while the room plays on another device).
    func apply(_ plan: SessionPlan) {
        if sync == nil { sync = MediaSessionSync(target: self) }
        sync?.apply(plan: plan)
        #if os(iOS)
        // While the room plays elsewhere, also while the remote mute shows it paused (the holder muted): the controls
        // must stay so Play can unmute it.
        if plan.soundElsewhere && plan.active && plan.roomPlaying {
            keeper.start()
        } else {
            keeper.stop()
        }
        #endif
    }

    // ---- MediaSessionTarget ----

    func showMetadata(metadata: SessionMetadata?) {
        guard let m = metadata else {
            info = [:]
            artworkUrl = nil
            artwork = nil
            artworkTask?.cancel()
            artworkTask = nil
            publish()
            return
        }
        info[MPMediaItemPropertyTitle] = m.title
        info[MPMediaItemPropertyArtist] = m.artist.isEmpty ? nil : m.artist
        info[MPMediaItemPropertyAlbumTitle] = m.album.isEmpty ? nil : m.album
        info[MPNowPlayingInfoPropertyMediaType] = MPNowPlayingInfoMediaType.audio.rawValue
        if m.artworkUrl != artworkUrl {
            artworkUrl = m.artworkUrl
            artwork = nil
            artworkTask?.cancel()
            artworkTask = nil
            if let s = m.artworkUrl, let url = URL(string: s) { loadArtwork(url, key: s) }
        }
        info[MPMediaItemPropertyArtwork] = artwork
        publish()
    }

    func showPlaybackState(state: SessionPlaybackState) {
        self.state = state
        if !info.isEmpty { info[MPNowPlayingInfoPropertyPlaybackRate] = rate }
        publish()
    }

    func showActions(actions: [SessionAction]) {
        let center = MPRemoteCommandCenter.shared()
        let playPause = actions.contains(.play) || actions.contains(.pause)
        center.playCommand.isEnabled = actions.contains(.play)
        center.pauseCommand.isEnabled = actions.contains(.pause)
        center.togglePlayPauseCommand.isEnabled = playPause
        center.nextTrackCommand.isEnabled = actions.contains(.next)
        for c in [center.previousTrackCommand, center.changePlaybackPositionCommand, center.skipForwardCommand,
                  center.skipBackwardCommand, center.seekForwardCommand, center.seekBackwardCommand] {
            c.isEnabled = false
        }
    }

    func showPosition(position: SessionPosition?) {
        self.position = position
        if !info.isEmpty {
            if let p = position {
                info[MPMediaItemPropertyPlaybackDuration] = p.durationMs / 1000
                info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = p.positionMs / 1000
            } else {
                info[MPMediaItemPropertyPlaybackDuration] = nil
                info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = nil
            }
            info[MPNowPlayingInfoPropertyPlaybackRate] = rate
        }
        publish()
    }

    // ---- Internals ----

    /// The rate the system moves the position on with: the plan's while playing for the listener, else 0.
    private var rate: Double { state == .playing ? (position?.playbackRate ?? 1) : 0 }

    private func publish() {
        let center = MPNowPlayingInfoCenter.default()
        if info.isEmpty {
            center.nowPlayingInfo = nil
            center.playbackState = .stopped
            return
        }
        // The position stays where the last plan put it unless it was sent again (see `showPosition`).
        center.nowPlayingInfo = info
        center.playbackState = state == .playing ? .playing : .paused
    }

    /// Loads the cover (`cover.jpg` needs no credentials) and shows it if it is still the current one.
    private func loadArtwork(_ url: URL, key: String) {
        artworkTask = Task { @MainActor [weak self] in
            guard let (data, response) = try? await URLSession.shared.data(from: url),
                  (response as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? true,
                  !Task.isCancelled,
                  let image = Self.image(data) else { return }
            guard let self, self.artworkUrl == key, !self.info.isEmpty else { return }
            let art = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
            self.artwork = art
            self.info[MPMediaItemPropertyArtwork] = art
            self.publish()
        }
    }

    #if os(macOS)
    private static func image(_ data: Data) -> NSImage? { NSImage(data: data) }
    #else
    private static func image(_ data: Data) -> UIImage? { UIImage(data: data) }
    #endif

    /// The command handlers (once): they go to the frame followed, which checks the plan again.
    private func installCommands() {
        guard !commandsInstalled else { return }
        commandsInstalled = true
        let center = MPRemoteCommandCenter.shared()
        center.playCommand.addTarget { [weak self] _ in self?.run(.play) ?? .commandFailed }
        center.pauseCommand.addTarget { [weak self] _ in self?.run(.pause) ?? .commandFailed }
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            guard let self else { return .commandFailed }
            return self.run(self.state == .playing ? .pause : .play)
        }
        center.nextTrackCommand.addTarget { [weak self] _ in self?.run(.next) ?? .commandFailed }
        showActions(actions: [])
    }

    private func run(_ action: SessionAction) -> MPRemoteCommandHandlerStatus {
        guard let frame, frame.mediaSession.value.offers(action: action) else { return .commandFailed }
        frame.sessionAction(action: action)
        return .success
    }
}

/// The system's output picker (AirPlay and Bluetooth routes) as a SwiftUI view: Apple's own button and menu.
struct RoutePickerView: View {
    var size: CGFloat = 22

    var body: some View {
        RoutePickerRepresentable()
            .frame(width: size + 8, height: size + 8)
    }
}

#if os(macOS)
private struct RoutePickerRepresentable: NSViewRepresentable {
    func makeNSView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.isRoutePickerButtonBordered = false
        return v
    }

    func updateNSView(_ nsView: AVRoutePickerView, context: Context) {}
}
#else
private struct RoutePickerRepresentable: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let v = AVRoutePickerView()
        v.prioritizesVideoDevices = false
        v.tintColor = .label
        v.activeTintColor = .tintColor
        return v
    }

    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}
#endif
