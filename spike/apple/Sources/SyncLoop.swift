import AVFoundation
import Combine
import Foundation

/// The web's rate-mode drift controller (listensync.ts `DriftController`), as in the Kotlin spike.
struct DriftController {
    static let hardSeekMs = 750.0, steadyMs = 40.0, rateStep = 0.03, rateStepFast = 0.05, rateFastAboveMs = 300.0
    static let rateStopMs = 10.0, reseekMs = 150.0, maxReseeks = 2, settleFromMs = 800.0, settleSpreadMs = 20.0, settleMaxMs = 3000.0
    var rate = 1.0
    /// The position step a rate change costs (learnt by the loop): a nudge stops that much earlier.
    var changeCostMs = 0.0

    mutating func reset() { rate = 1 }

    /// True: seek to the timeline; false: play at `rate`.
    mutating func decide(_ drift: Double) -> Bool {
        let a = abs(drift)
        if a > Self.hardSeekMs { rate = 1; return true }
        if rate == 1 {
            if a > Self.steadyMs {
                let step = a > Self.rateFastAboveMs ? Self.rateStepFast : Self.rateStep
                rate = drift > 0 ? 1 - step : 1 + step
            }
        } else if rate < 1 ? drift <= Self.rateStopMs - changeCostMs : drift >= -Self.rateStopMs - changeCostMs {
            rate = 1
        }
        return false
    }
}

/// Follows the room's timeline with one AVPlayer, like the Kotlin spike's SyncLoop: zero-tolerance seeks, a seek
/// lead learnt from where seeks settle (re-seeking when a landing is more than 150 ms off), then rate nudges with the
/// pitch kept (`audioTimePitchAlgorithm = .spectral`). One `DRIFT` log line per 250 ms tick.
@MainActor
final class SyncLoop: ObservableObject {
    let player = AVPlayer()
    @Published var debugText = "connecting"
    private let follower: RoomFollower
    private let correct: Bool
    private var controller = DriftController()
    private var loadedEntry: String?
    private var leadMs = 0.0
    private var leadSamples = 0
    private var loadLeadMs = 0.0
    private var loadLeadSamples = 0
    private var rateChange: (drift: Double, rate: Double, at: Double)?
    private var costSamples = 0
    private var landingAt: Double?
    private var landingLearns = false
    private var landingFirst: Double?
    private var landingSamples: [Double] = []
    private var reseeks = 0
    private var seeking = false
    private var waitingForReady = false
    private var paused = false
    private var window: [(Double, Double)] = []
    private let started = MonoClock.now()
    private var statusObservation: NSKeyValueObservation?
    private var timer: Timer?

    init(follower: RoomFollower, correct: Bool) {
        self.follower = follower
        self.correct = correct
        player.automaticallyWaitsToMinimizeStalling = true
        #if os(iOS)
        try? AVAudioSession.sharedInstance().setCategory(.playback)
        try? AVAudioSession.sharedInstance().setActive(true)
        #endif
    }

    func start() {
        guard timer == nil else { return }
        Task { await follower.run() }
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.tick() }
        }
    }

    private func beginLanding(learns: Bool) {
        landingAt = MonoClock.now()
        landingLearns = learns
        landingFirst = nil
        landingSamples = []
        controller.reset()
    }

    private func seek(to ms: Double) {
        seeking = true
        player.seek(to: CMTime(seconds: ms / 1000, preferredTimescale: 1_000_000), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor in
                self?.seeking = false
                self?.player.isMuted = false
            }
        }
    }

    private func setRate(_ r: Double) {
        if !paused { player.rate = Float(r) }
    }

    private func position() -> Double? {
        guard !seeking, !waitingForReady, let item = player.currentItem, item.status == .readyToPlay,
              player.timeControlStatus == .playing else { return nil }
        let t = player.currentTime()
        return t.isValid ? t.seconds * 1000 : nil
    }

    private var busy = false

    private func tick() async {
        if busy { return }
        busy = true
        defer { busy = false }
        guard let tl = follower.timeline, tl.state != "idle", let entry = tl.entryId, let item = tl.item else {
            if loadedEntry != nil {
                player.replaceCurrentItem(with: nil)
                loadedEntry = nil
                spikeLog("EVENT stopped (idle)")
            }
            debugText = "AVPlayer  \(follower.timeline?.state ?? "connecting")"
            return
        }
        if follower.offsetMs == nil { return }
        if entry != loadedEntry {
            guard let url = try? await follower.signedUrl(item) else { return }
            let playerItem = AVPlayerItem(url: url)
            playerItem.audioTimePitchAlgorithm = .spectral
            loadedEntry = entry
            reseeks = 0
            paused = false
            window = []
            waitingForReady = true
            // Playing (muted) right away: on the iOS simulator an item attached to a player at rate 0 never got
            // ready. The ready handler seeks to the timeline and unmutes once the seek is done.
            player.isMuted = true
            player.replaceCurrentItem(with: playerItem)
            player.rate = 1
            let asset = playerItem.asset
            asset.loadValuesAsynchronously(forKeys: ["playable", "duration"]) {
                var err: NSError?
                let st = asset.statusOfValue(forKey: "playable", error: &err)
                spikeLog("EVENT asset playable status=\(st.rawValue) error=\(String(describing: err))")
            }
            spikeLog(String(format: "EVENT load entry=%@ title=%@ video=%@ t=%.2f lead=%.0f", String(entry.suffix(8)), item.title,
                            item.video ? "true" : "false", (MonoClock.now() - started) / 1000, loadLeadMs))
            // Seek once the item can play (an item that isn't ready can't seek), aiming at the timeline then.
            statusObservation = playerItem.observe(\.status, options: [.initial, .new]) { [weak self] it, _ in
                if it.status == .failed { spikeLog("EVENT item failed: \(it.error.map { "\($0)" } ?? "?")") }
                guard it.status == .readyToPlay else { return }
                Task { @MainActor in
                    guard let self, self.waitingForReady, self.player.currentItem === it else { return }
                    self.waitingForReady = false
                    let target = (self.follower.timeline?.position(at: self.follower.serverNow()) ?? 0) + self.loadLeadMs
                    self.seek(to: target)
                    self.player.rate = 1
                    self.beginLanding(learns: false)
                    spikeLog(String(format: "EVENT ready at=%.0f", target))
                }
            }
            return
        }
        let wantPaused = tl.state != "playing"
        if wantPaused != paused {
            paused = wantPaused
            if wantPaused { player.pause() } else { player.rate = Float(controller.rate) }
            spikeLog("EVENT paused=\(wantPaused)")
        }
        if paused { return }

        if waitingForReady, let it = player.currentItem {
            spikeLog("EVENT waiting status=\(it.status.rawValue) tcs=\(player.timeControlStatus.rawValue) reason=\(player.reasonForWaitingToPlay?.rawValue ?? "-")")
        }
        guard let pos = position() else {
            debugText = "AVPlayer  \(tl.state)  \(item.title)\nwaiting for the player"
            return
        }
        let now = MonoClock.now()
        let tlPos = tl.position(at: now + (follower.offsetMs ?? 0))
        let drift = pos - tlPos
        var act = ""
        if let rc = rateChange {
            rateChange = nil
            let cost = drift - rc.drift - (rc.rate - 1) * (now - rc.at)
            if abs(cost) < 200 {
                controller.changeCostMs = costSamples == 0 ? cost : (controller.changeCostMs + cost) / 2
                costSamples += 1
            }
        }
        if landingAt != nil {
            let first = landingFirst ?? now
            landingFirst = first
            if now - first >= DriftController.settleFromMs {
                landingSamples.append(drift)
                let recent = Array(landingSamples.suffix(3))
                let rest = recent.count == 3 && recent.max()! - recent.min()! <= DriftController.settleSpreadMs
                if rest || now - first >= DriftController.settleMaxMs {
                    let settled = recent.sorted()[recent.count / 2]
                    if abs(settled) <= 1500 {
                        if landingLearns {
                            leadMs = min(2000, max(-200, leadMs - (leadSamples == 0 ? 1 : 0.5) * settled))
                            leadSamples += 1
                        } else {
                            loadLeadMs = min(2000, max(-200, loadLeadMs - (loadLeadSamples == 0 ? 1 : 0.5) * settled))
                            loadLeadSamples += 1
                        }
                    }
                    landingAt = nil
                    act = String(format: "landed=%.0f lead=%.0f", settled, leadMs)
                    if correct && abs(settled) > DriftController.reseekMs && reseeks < DriftController.maxReseeks {
                        reseeks += 1
                        seek(to: tl.position(at: follower.serverNow()) + leadMs)
                        beginLanding(learns: true)
                        act += " reseek"
                    } else {
                        reseeks = 0
                    }
                } else { act = "settling" }
            } else { act = "settling" }
        } else if correct {
            let prev = controller.rate
            if controller.decide(drift) {
                setRate(1)
                rateChange = nil
                seek(to: tl.position(at: follower.serverNow()) + leadMs)
                beginLanding(learns: true)
                act = "hard-seek"
            } else {
                if controller.rate != prev {
                    setRate(controller.rate)
                    rateChange = (drift, controller.rate, now)
                    act = String(format: "rate=%.2f cost=%.1f", controller.rate, controller.changeCostMs)
                }
                window.append((now, abs(drift)))
            }
        } else {
            window.append((now, abs(drift)))
        }
        window.removeAll { now - $0.0 > 10000 }
        spikeLog(String(format: "DRIFT t=%.2f e=%@ tl=%.0f pos=%.0f drift=%.1f rate=%.2f lead=%.0f off=%.1f rtt=%.1f %@",
                        (now - started) / 1000, String(entry.suffix(8)), tlPos, pos, drift, controller.rate, leadMs,
                        follower.offsetMs ?? 0, follower.rttMs ?? 0, act).trimmingCharacters(in: .whitespaces))
        let sorted = window.map { $0.1 }.sorted()
        let med = sorted.isEmpty ? "-" : String(format: "%.1f", sorted[sorted.count / 2])
        let mx = sorted.last.map { String(format: "%.1f", $0) } ?? "-"
        debugText = String(format: "AVPlayer  %@  %@\ndrift %.1f ms   rate %.2f   lead %.0f ms\nlast 10 s: median |drift| %@ ms, max %@ ms\nclock offset %.1f ms, rtt %.1f ms  %@",
                           tl.state, item.title, drift, controller.rate, leadMs, med, mx, follower.offsetMs ?? 0, follower.rttMs ?? 0, act)
    }
}
