import MediaPlayer
import Shared
import XCTest
@testable import TogetherTunes
#if os(macOS)
import AppKit
#else
import UIKit
#endif

/// The system media controls on the shared plan (`MediaSessionSync` → `SystemMediaControls`): what
/// `MPNowPlayingInfoCenter` holds (title, artist, album, artwork, duration, position, rate) and which
/// `MPRemoteCommandCenter` commands are on, for a playing song, the listener's mute, a voter without Next and a
/// player that isn't heard.
@MainActor
final class SystemMediaControlsTests: XCTestCase {
    private var controls: SystemMediaControls { SystemMediaControls.shared }

    override func tearDown() {
        controls.follow(nil)
        super.tearDown()
    }

    private func plan(
        state: SessionPlaybackState = .playing,
        actions: [SessionAction] = [.play, .pause, .next],
        artwork: String? = nil,
        album: String = "Lounge",
        key: String = "e1|playing",
        elsewhere: Bool = false,
        remoteMute: Bool = false,
        roomPlaying: Bool? = nil
    ) -> SessionPlan {
        SessionPlan(
            metadata: SessionMetadata(title: "Song", artist: "Band", album: album, artworkUrl: artwork),
            playbackState: state,
            actions: actions,
            position: SessionPosition(durationMs: 200_000, positionMs: 7_000, playbackRate: 1),
            positionKey: key,
            soundElsewhere: elsewhere,
            remoteMute: remoteMute,
            roomPlaying: roomPlaying ?? (state == .playing)
        )
    }

    /// The sound elsewhere (PLAN.md A9): the room's song shows with its buttons, and on iOS the silent keeper runs
    /// while the room plays there; it stops when the room pauses, when the sound comes here and when the room is left.
    func testTheSoundElsewhereShowsTheRoomAndKeepsTheSessionWithSilence() {
        controls.follow(nil)
        controls.apply(plan(key: "e1|playing|e", elsewhere: true))
        let info = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
        XCTAssertEqual(info[MPMediaItemPropertyTitle] as? String, "Song")
        XCTAssertEqual(info[MPNowPlayingInfoPropertyPlaybackRate] as? Double, 1)
        let c = MPRemoteCommandCenter.shared()
        XCTAssertTrue(c.togglePlayPauseCommand.isEnabled)
        XCTAssertTrue(c.nextTrackCommand.isEnabled)
        #if os(iOS)
        XCTAssertTrue(controls.silentKeeperRunning, "silence keeps the audio session playing")
        #else
        XCTAssertFalse(controls.silentKeeperRunning, "macOS shows Now Playing without audio")
        XCTAssertEqual(MPNowPlayingInfoCenter.default().playbackState, .playing)
        #endif

        // The room paused: shown paused, no silence.
        controls.apply(plan(state: .paused, key: "e1|paused|e", elsewhere: true))
        XCTAssertEqual(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPNowPlayingInfoPropertyPlaybackRate] as? Double, 0)
        XCTAssertFalse(controls.silentKeeperRunning)

        // Without the right to pause: the song, no buttons; the keeper still runs while the room plays.
        controls.apply(plan(actions: [], key: "e1|playing|e", elsewhere: true))
        XCTAssertFalse(c.togglePlayPauseCommand.isEnabled)
        XCTAssertFalse(c.nextTrackCommand.isEnabled)
        #if os(iOS)
        XCTAssertTrue(controls.silentKeeperRunning)
        #endif

        // The remote mute (no right to pause): the device with the sound is muted, shown paused, but the room plays,
        // so the silence keeps the controls up for Play to unmute it.
        controls.apply(plan(state: .paused, actions: [.play, .pause], key: "e1|muted|e", elsewhere: true,
                            remoteMute: true, roomPlaying: true))
        XCTAssertEqual(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPNowPlayingInfoPropertyPlaybackRate] as? Double, 0)
        XCTAssertTrue(c.togglePlayPauseCommand.isEnabled)
        #if os(iOS)
        XCTAssertTrue(controls.silentKeeperRunning, "the controls must stay while the holder is muted")
        #else
        XCTAssertFalse(controls.silentKeeperRunning)
        #endif

        // The sound comes here: the real player takes over, the controls stay, the silence stops.
        controls.apply(plan(key: "e1|playing|h"))
        XCTAssertEqual(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyTitle] as? String, "Song")
        XCTAssertFalse(controls.silentKeeperRunning)

        // Elsewhere again, then the room is left: cleared, no silence.
        controls.apply(plan(key: "e1|playing|e", elsewhere: true))
        #if os(iOS)
        XCTAssertTrue(controls.silentKeeperRunning)
        #endif
        controls.apply(SessionPlan.companion.EMPTY)
        XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo)
        XCTAssertFalse(controls.silentKeeperRunning)
    }

    func testAPlayingSongMuteVoterAndNotHeard() {
        controls.follow(nil)
        let sync = MediaSessionSync(target: controls)
        sync.apply(plan: plan())
        var info = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
        XCTAssertEqual(info[MPMediaItemPropertyTitle] as? String, "Song")
        XCTAssertEqual(info[MPMediaItemPropertyArtist] as? String, "Band")
        XCTAssertEqual(info[MPMediaItemPropertyAlbumTitle] as? String, "Lounge")
        XCTAssertEqual(info[MPMediaItemPropertyPlaybackDuration] as? Double, 200)
        XCTAssertEqual(info[MPNowPlayingInfoPropertyElapsedPlaybackTime] as? Double, 7)
        XCTAssertEqual(info[MPNowPlayingInfoPropertyPlaybackRate] as? Double, 1)
        XCTAssertNil(info[MPMediaItemPropertyArtwork])
        let c = MPRemoteCommandCenter.shared()
        XCTAssertTrue(c.playCommand.isEnabled)
        XCTAssertTrue(c.pauseCommand.isEnabled)
        XCTAssertTrue(c.togglePlayPauseCommand.isEnabled)
        XCTAssertTrue(c.nextTrackCommand.isEnabled)
        for off in [c.previousTrackCommand, c.changePlaybackPositionCommand, c.skipForwardCommand, c.skipBackwardCommand,
                    c.seekForwardCommand, c.seekBackwardCommand] {
            XCTAssertFalse(off.isEnabled)
        }
        #if os(macOS)
        XCTAssertEqual(MPNowPlayingInfoCenter.default().playbackState, .playing)
        #endif

        // The listener's mute: paused (rate 0), the song stays.
        sync.apply(plan: plan(state: .paused, key: "e1|muted"))
        info = MPNowPlayingInfoCenter.default().nowPlayingInfo ?? [:]
        XCTAssertEqual(info[MPMediaItemPropertyTitle] as? String, "Song")
        XCTAssertEqual(info[MPNowPlayingInfoPropertyPlaybackRate] as? Double, 0)
        #if os(macOS)
        XCTAssertEqual(MPNowPlayingInfoCenter.default().playbackState, .paused)
        #endif

        // A voter in vote mode, in an alone room: no Next, no album.
        sync.apply(plan: plan(actions: [.play, .pause], album: ""))
        XCTAssertFalse(c.nextTrackCommand.isEnabled)
        XCTAssertTrue(c.togglePlayPauseCommand.isEnabled)
        XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyAlbumTitle])

        // Not heard (another device has the sound): cleared, every command off.
        sync.apply(plan: SessionPlan.companion.EMPTY)
        XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo)
        XCTAssertFalse(c.playCommand.isEnabled)
        XCTAssertFalse(c.pauseCommand.isEnabled)
        XCTAssertFalse(c.togglePlayPauseCommand.isEnabled)
        XCTAssertFalse(c.nextTrackCommand.isEnabled)
    }

    func testTheArtworkLoadsAndShows() throws {
        controls.follow(nil)
        let size = CGSize(width: 40, height: 30)
        #if os(macOS)
        let image = NSImage(size: size, flipped: false) { r in NSColor.red.setFill(); r.fill(); return true }
        let tiff = try XCTUnwrap(image.tiffRepresentation)
        let data = try XCTUnwrap(NSBitmapImageRep(data: tiff)?.representation(using: .png, properties: [:]))
        #else
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let data = try XCTUnwrap(UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor.red.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
        }.pngData())
        #endif
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("tt-cover-\(UUID().uuidString).png")
        try data.write(to: file)
        defer { try? FileManager.default.removeItem(at: file) }

        let sync = MediaSessionSync(target: controls)
        sync.apply(plan: plan(artwork: file.absoluteString))
        let shown = expectation(description: "artwork shown")
        Task { @MainActor in
            for _ in 0..<100 {
                if let art = MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork] as? MPMediaItemArtwork {
                    XCTAssertEqual(art.bounds.size.width, 40, accuracy: 1)
                    shown.fulfill()
                    return
                }
                try? await Task.sleep(nanoseconds: 50_000_000)
            }
        }
        wait(for: [shown], timeout: 10)
        // Another song without a cover: no artwork.
        sync.apply(plan: plan(artwork: nil, key: "e2|playing"))
        XCTAssertNil(MPNowPlayingInfoCenter.default().nowPlayingInfo?[MPMediaItemPropertyArtwork])
    }
}
