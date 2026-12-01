import AVFoundation
import Foundation

/// Keeps the app the system's Now Playing app on iOS / iPadOS while the room plays on another device (PLAN.md A9, the
/// sound elsewhere): iOS shows the lock screen and Control Center controls only for an app whose audio session plays,
/// so a short silent sound loops at volume 0 in the app's `.playback` session (not mixed with others, `AudioSession`).
/// `SystemMediaControls` runs it only while the sound is elsewhere and the room plays; it stops as soon as the sound
/// comes here, the room pauses or is left. Nothing else is ever played for it. macOS needs none (Now Playing shows
/// without audio), so there it does nothing.
final class SilentKeeper {
    private var player: AVAudioPlayer?

    /// Whether the silent sound is playing.
    var running: Bool { player?.isPlaying ?? false }

    func start() {
        #if os(iOS)
        if running { return }
        AudioSession.configure()
        if player == nil {
            guard let p = try? AVAudioPlayer(data: Self.silence, fileTypeHint: AVFileType.wav.rawValue) else { return }
            p.numberOfLoops = -1
            p.volume = 0
            p.prepareToPlay()
            player = p
        }
        player?.play()
        #endif
    }

    func stop() {
        guard let p = player else { return }
        p.stop()
        player = nil
    }

    /// One second of silence as a WAV file (8 kHz, 16-bit mono).
    private static let silence: Data = {
        let rate: UInt32 = 8000
        let samples = Int(rate)
        let dataBytes = UInt32(samples * 2)
        var d = Data()
        func u32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        func u16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        d.append(contentsOf: Array("RIFF".utf8)); u32(36 + dataBytes)
        d.append(contentsOf: Array("WAVE".utf8))
        d.append(contentsOf: Array("fmt ".utf8)); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        d.append(contentsOf: Array("data".utf8)); u32(dataBytes)
        d.append(Data(count: Int(dataBytes)))
        return d
    }()
}
