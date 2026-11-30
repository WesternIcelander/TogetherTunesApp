import AVFoundation

/// The app's audio session (iOS / iPadOS): the `.playback` category, so rooms keep playing with the silent switch on,
/// with the screen locked and in the background (`UIBackgroundModes` `audio` in the Info.plist, `project.yml`).
/// macOS has no audio session; there it does nothing.
enum AudioSession {
    #if os(iOS)
    private static var configured = false
    #endif

    /// Sets the category and activates the session (once; again after it failed). Called at app start and before
    /// the first player is made.
    static func configure() {
        #if os(iOS)
        if configured { return }
        let session = AVAudioSession.sharedInstance()
        do {
            try session.setCategory(.playback, mode: .default)
            try session.setActive(true)
            configured = true
        } catch {
            // Another app holds an exclusive session: the next player tries again.
        }
        #endif
    }

    /// How long (ms) it takes from the player's position until it is heard: `AVAudioSession.outputLatency` (the
    /// device's output path, much longer over Bluetooth). 0 on macOS, where it isn't known (yet).
    static var outputLatencyMs: Double {
        #if os(iOS)
        let s = AVAudioSession.sharedInstance().outputLatency
        return s.isFinite && s > 0 ? s * 1000 : 0
        #else
        return 0
        #endif
    }
}
