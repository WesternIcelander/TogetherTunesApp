import AVFoundation
import CoreMedia
import Shared

/// The shared `PlatformPlayer` on `AVPlayer` (iOS, iPadOS and macOS), for the shared sync engine.
///
/// - **Exact starts** (`scheduledStart`): `startAt` seeks with zero tolerance, prerolls (`preroll(atRate:)`) and
///   starts the clock with `setRate(_:time:atHostTime:)` at a host time given relative to now, so the given media
///   position is played at exactly that moment (late: as if it had started then). Every seek has zero tolerance.
/// - **Pitch** is kept at every rate (`audioTimePitchAlgorithm = .spectral`).
/// - **Output latency** (iOS): `AVAudioSession.outputLatency`, read again on every route change (Bluetooth), which
///   sends `OutputLatencyChanged`. macOS reports 0.
/// - **Media URLs carry no headers** (AVPlayer can't send them): rooms play signed media URLs (`SignedMediaUrls` in
///   shared); `MediaSource.Url.headers` are ignored. Local files play from their path.
/// - **Play while downloading** (PLAN.md A10): a `MediaSource.Cached` file is read through the shared range reader by
///   a resource loader (`CachedResourceLoader`, `ttcache://`), so it is stored while it plays and fetched once; the
///   reader sends the bearer header itself.
/// - Interruptions (a call, another app's audio) pause it (`PausedChanged(true)`); while one lasts `play` and
///   `startAt` do nothing, so the sync engine starts it again once the interruption is over.
///
/// The `PlatformPlayer` contract: used from the main thread only; nothing blocks; events and callbacks arrive later
/// on the main thread, never from inside the call that caused them. Errors carry no URL (`sig` is a credential).
/// A Swift root class, not an `NSObject`: the protocol's `release()` would clash with NSObject's `release`.
final class AVPlatformPlayer: PlatformPlayer {
    /// The AVPlayer, for an `AVPlayerLayer` (`PlayerVideoView`).
    let avPlayer = AVPlayer()

    var listener: (any PlayerListener)?
    private(set) var source: MediaSource?
    private(set) var readyState: ReadyState = .none
    private(set) var ended = false
    private(set) var error: PlayerError?
    private(set) var outputLatencyMs: Double = AudioSession.outputLatencyMs
    let maxGain: Double = 1
    let scheduledStart = true

    /// Told when what the video view should show may have changed (loaded, emptied, gain, paused).
    var onVisualChange: (() -> Void)?

    private var item: AVPlayerItem?
    /// The current item's resource loader when it reads through the range cache (the asset holds its delegate weakly).
    private var loader: CachedResourceLoader?
    private var playerObservations: [NSKeyValueObservation] = []
    private var itemObservations: [NSKeyValueObservation] = []
    private var itemNotes: [NSObjectProtocol] = []
    private var sessionNotes: [NSObjectProtocol] = []

    /// Asked to play (`play`/`startAt`) and not paused since (by a call, the end, an error or the system).
    private var wantsPlay = false

    /// Where to go once the item is ready (a seek or a load's start position before the metadata were known).
    private var pendingSeekMs: Double?

    /// A `startAt` waiting for the item to be ready.
    private var pendingStart: (positionMs: Double, hostTime: CMTime)?

    /// Counts seeks, starts, loads and unloads: a completion of an older one is ignored (and reported `false`).
    private var generation = 0
    private var seekCallback: ((KotlinBoolean) -> Void)?
    private var prerollCallbacks: [(KotlinBoolean) -> Void] = []
    private(set) var seeking = false

    /** A `startAt` runs (seeking, prerolling or waiting for the item): a `pause` cancels it. */
    private var starting = false
    private var interrupted = false
    /// Released: unusable, and no longer one of the factory's players.
    private(set) var released = false

    /// The rate the player plays at once asked to play (and is playing at while it plays).
    private var rateValue = 1.0

    /// This player's name in the sync log (`av1`, `av2`, …).
    private let tag: String
    private static var count = 0
    private var gainValue = 1.0

    init() {
        Self.count += 1
        tag = "av\(Self.count)"
        AudioSession.configure()
        avPlayer.automaticallyWaitsToMinimizeStalling = true
        avPlayer.actionAtItemEnd = .pause
        #if os(iOS)
        avPlayer.audiovisualBackgroundPlaybackPolicy = .continuesIfPossible
        #endif
        playerObservations.append(avPlayer.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            let status = player.timeControlStatus
            let reason = player.reasonForWaitingToPlay
            DispatchQueue.main.async {
                guard let self else { return }
                self.logStatus(status, reason: reason)
                self.updateReadyState()
            }
        })
        playerObservations.append(avPlayer.observe(\.rate, options: [.new]) { [weak self] player, _ in
            let rate = player.rate
            DispatchQueue.main.async { self?.rateChanged(to: rate) }
        })
        #if os(iOS)
        let center = NotificationCenter.default
        let session = AVAudioSession.sharedInstance()
        sessionNotes.append(center.addObserver(forName: AVAudioSession.routeChangeNotification, object: session, queue: .main) { [weak self] _ in
            self?.updateOutputLatency()
        })
        sessionNotes.append(center.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: .main) { [weak self] note in
            guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
            self?.interruption(began: type == .began)
        })
        #endif
    }

    deinit {
        for n in itemNotes + sessionNotes { NotificationCenter.default.removeObserver(n) }
    }

    // MARK: Loading

    func load(source: MediaSource, startMs: Double) {
        guard !released else { return }
        cancelPending()
        detachItem()
        self.source = source
        ended = false
        error = nil
        setWantsPlay(false)
        avPlayer.pause()
        let asset: AVURLAsset
        if let cached = source as? MediaSource.Cached {
            // Read through the app's range cache (PLAN.md A10 "Play while downloading").
            let loader = CachedResourceLoader(source: cached)
            self.loader = loader
            asset = loader.makeAsset()
        } else {
            guard let url = Self.url(of: source) else {
                fail(PlayerError(kind: .other, httpStatus: nil, message: "not a URL"))
                return
            }
            asset = AVURLAsset(url: url)
        }
        SyncDiagnostics.player("\(tag) load \(Self.fileName(of: source)) start=\(Self.f1(startMs))")
        let item = AVPlayerItem(asset: asset, automaticallyLoadedAssetKeys: ["duration", "playable"])
        item.audioTimePitchAlgorithm = .spectral
        self.item = item
        pendingSeekMs = startMs > 0 ? startMs : nil
        attach(item)
        avPlayer.replaceCurrentItem(with: item)
        setReadyState(.none)
        onVisualChange?()
    }

    func unload() {
        guard !released else { return }
        if item != nil { SyncDiagnostics.player("\(tag) unload") }
        cancelPending()
        detachItem()
        avPlayer.pause()
        avPlayer.replaceCurrentItem(with: nil) // stops every download
        source = nil
        ended = false
        error = nil
        setWantsPlay(false)
        setReadyState(.none)
        onVisualChange?()
    }

    func preroll(onComplete: @escaping (KotlinBoolean) -> Void) {
        guard !released, item != nil, error == nil else {
            deliver { onComplete(KotlinBoolean(bool: false)) }
            return
        }
        if canPreroll {
            let gen = generation
            avPlayer.preroll(atRate: Float(rateValue)) { [weak self] finished in
                DispatchQueue.main.async {
                    guard let self else { return }
                    onComplete(KotlinBoolean(bool: finished && gen == self.generation))
                }
            }
        } else if avPlayer.rate != 0 {
            deliver { onComplete(KotlinBoolean(bool: true)) } // already playing: nothing to fill
        } else {
            prerollCallbacks.append(onComplete) // when ready
        }
    }

    // MARK: Transport

    func seek(positionMs: Double, onComplete: ((KotlinBoolean) -> Void)?) {
        guard !released else { return }
        cancelPending()
        guard item != nil, error == nil else {
            if let onComplete { deliver { onComplete(KotlinBoolean(bool: false)) } }
            return
        }
        ended = false
        let ms = clamp(positionMs)
        if !isItemReady {
            // Before the metadata: only where playback will start.
            pendingSeekMs = ms
            if let onComplete { deliver { onComplete(KotlinBoolean(bool: true)) } }
            return
        }
        generation += 1
        let gen = generation
        seeking = true
        seekCallback = onComplete
        avPlayer.seek(to: Self.time(ms), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] finished in
            DispatchQueue.main.async {
                guard let self, gen == self.generation else { return }
                self.seeking = false
                let cb = self.seekCallback
                self.seekCallback = nil
                cb?(KotlinBoolean(bool: finished))
                if finished { self.resolvePrerolls() }
                self.updateReadyState()
            }
        }
    }

    func startAt(positionMs: Double, inMs: Double, onComplete: ((KotlinBoolean) -> Void)?) {
        guard !released else { return }
        cancelPending()
        guard item != nil, error == nil, !interrupted else {
            if let onComplete { deliver { onComplete(KotlinBoolean(bool: false)) } }
            return
        }
        if avPlayer.isExternalPlaybackActive {
            // AirPlay video: no scheduled starts there.
            seek(positionMs: positionMs, onComplete: onComplete)
            play()
            return
        }
        ended = false
        let host = CMTimeAdd(CMClockGetTime(CMClockGetHostTimeClock()), CMTime(seconds: inMs / 1000, preferredTimescale: 1_000_000_000))
        let ms = clamp(positionMs)
        setWantsPlay(true)
        generation += 1
        seeking = true
        starting = true
        seekCallback = onComplete
        if isItemReady {
            runStart(positionMs: ms, hostTime: host, generation: generation)
        } else {
            pendingStart = (ms, host)
        }
    }

    /// How often a start that became ready too late (its host time already past) is tried again.
    static let startRetries = 2
    /// The lead (ms) of a retried start: how long the late attempt took, times 1.5, within these limits.
    static let minRetryLeadMs = 100.0
    static let maxRetryLeadMs = 1500.0

    /// Seek, preroll, then start the clock at `hostTime` at `positionMs`.
    ///
    /// A start that is ready only after its host time (an unbuffered stream: the seek waits for the first bytes) is
    /// tried again at where the media will be a moment later ([startRetries], with a lead of what the attempt took),
    /// since the data there is usually buffered by then. Moving `setRate`'s time instead (the last resort) makes the
    /// AVPlayer seek again on its own, unprerolled, and its position stays at the old place until it does: the sync
    /// engine then measured the start as lost and hard-seeked (PLAN.md A12, the cut-outs at the start of streamed
    /// originals). That last resort reports the start only once its host time has passed.
    private func runStart(positionMs: Double, hostTime: CMTime, generation gen: Int, attempt: Int = 0) {
        avPlayer.rate = 0
        let began = Self.hostNow()
        let time = Self.time(positionMs)
        avPlayer.seek(to: time, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] finished in
            DispatchQueue.main.async {
                guard let self, gen == self.generation else { return }
                guard finished else {
                    self.finishStart(landed: false)
                    return
                }
                let go = { [weak self] in
                    guard let self, gen == self.generation, self.wantsPlay else { return }
                    let soon = CMTimeAdd(Self.hostNow(), CMTime(value: 30, timescale: 1000))
                    let late = CMTimeCompare(hostTime, soon) < 0
                    if late, attempt < Self.startRetries {
                        let now = Self.hostNow()
                        let tookMs = CMTimeGetSeconds(CMTimeSubtract(now, began)) * 1000
                        let leadMs = min(Self.maxRetryLeadMs, max(Self.minRetryLeadMs, tookMs * 1.5))
                        let at = CMTimeAdd(now, CMTime(seconds: leadMs / 1000, preferredTimescale: 1_000_000_000))
                        let lateMs = CMTimeGetSeconds(CMTimeSubtract(at, hostTime)) * 1000
                        let pos = self.clamp(positionMs + lateMs * self.rateValue)
                        SyncDiagnostics.player("\(self.tag) start late (took \(Self.f1(tookMs))): again at=\(Self.f1(pos)) in=\(Self.f1(leadMs)) attempt=\(attempt + 1)")
                        self.runStart(positionMs: pos, hostTime: at, generation: gen, attempt: attempt + 1)
                        return
                    }
                    // setRate(_:time:atHostTime:) needs automaticallyWaitsToMinimizeStalling off; it is turned on
                    // again once the start has passed, so a later stall waits for data as usual.
                    self.avPlayer.automaticallyWaitsToMinimizeStalling = false
                    // A host time already past starts at the given time right away (AVPlayer doesn't jump ahead),
                    // so a late start is moved: a moment from now, at where the media would be by then.
                    var at = hostTime
                    var from = time
                    if late {
                        let lateMs = CMTimeGetSeconds(CMTimeSubtract(soon, at)) * 1000
                        from = Self.time(self.clamp(positionMs + lateMs * self.rateValue))
                        at = soon
                    }
                    let inMs = CMTimeGetSeconds(CMTimeSubtract(at, Self.hostNow())) * 1000
                    SyncDiagnostics.player("\(self.tag) setRate \(self.rateValue) at=\(Self.f1(CMTimeGetSeconds(from) * 1000)) in=\(Self.f1(inMs)) moved=\(late) attempt=\(attempt)")
                    self.avPlayer.setRate(Float(self.rateValue), time: from, atHostTime: at)
                    let wait = max(0, CMTimeGetSeconds(CMTimeSubtract(at, Self.hostNow())))
                    if late {
                        // The AVPlayer seeks to `from` by itself: report the start once it plays from there.
                        DispatchQueue.main.asyncAfter(deadline: .now() + wait + 0.1) { [weak self] in
                            guard let self, gen == self.generation else { return }
                            self.finishStart(landed: true)
                        }
                    } else {
                        self.finishStart(landed: true)
                    }
                    DispatchQueue.main.asyncAfter(deadline: .now() + wait + 0.2) { [weak self] in
                        guard let self, gen == self.generation else { return }
                        self.avPlayer.automaticallyWaitsToMinimizeStalling = true
                    }
                }
                if self.canPreroll {
                    self.avPlayer.preroll(atRate: Float(self.rateValue)) { _ in DispatchQueue.main.async(execute: go) }
                } else {
                    go()
                }
            }
        }
    }

    private static func hostNow() -> CMTime { CMClockGetTime(CMClockGetHostTimeClock()) }

    private func finishStart(landed: Bool) {
        seeking = false
        starting = false
        let cb = seekCallback
        seekCallback = nil
        cb?(KotlinBoolean(bool: landed))
        if landed { resolvePrerolls() }
        updateReadyState()
    }

    func play() {
        guard !released, item != nil, error == nil, !interrupted else { return }
        if starting { return } // starts on its own
        ended = false
        setWantsPlay(true)
        avPlayer.rate = Float(rateValue)
    }

    func pause() {
        guard !released else { return }
        if starting { cancelPending() }
        avPlayer.pause()
        setWantsPlay(false)
    }

    var paused: Bool { !wantsPlay }

    var rate: Double {
        get { rateValue }
        set {
            guard newValue.isFinite, newValue > 0, newValue != rateValue else { return }
            rateValue = newValue
            if #available(iOS 16.0, macOS 13.0, *) { avPlayer.defaultRate = Float(newValue) }
            if wantsPlay, !starting, avPlayer.rate != 0 {
                SyncDiagnostics.player("\(tag) rate -> \(newValue) status=\(avPlayer.timeControlStatus.rawValue)")
                avPlayer.rate = Float(newValue)
            }
        }
    }

    var gain: Double {
        get { gainValue }
        set {
            let g = newValue.isFinite ? min(max(newValue, 0), maxGain) : 1
            guard g != gainValue else { return }
            gainValue = g
            avPlayer.volume = Float(g)
            onVisualChange?()
        }
    }

    var muted: Bool {
        get { avPlayer.isMuted }
        set { avPlayer.isMuted = newValue }
    }

    // MARK: State

    var positionMs: Double {
        if !isItemReady, let pending = pendingStart?.positionMs ?? pendingSeekMs { return pending }
        let t = avPlayer.currentTime()
        return t.isNumeric ? max(0, CMTimeGetSeconds(t) * 1000) : 0
    }

    var durationMs: Double {
        guard let item, isItemReady else { return .nan }
        let d = item.duration
        return d.isNumeric ? CMTimeGetSeconds(d) * 1000 : .nan
    }

    var buffered: [TimeRange] {
        guard let item else { return [] }
        return item.loadedTimeRanges
            .map { $0.timeRangeValue }
            .filter { $0.start.isNumeric && $0.duration.isNumeric }
            .sorted { CMTimeCompare($0.start, $1.start) < 0 }
            .map { TimeRange(startMs: CMTimeGetSeconds($0.start) * 1000, endMs: CMTimeGetSeconds($0.end) * 1000) }
    }

    func release() {
        guard !released else { return }
        unload()
        released = true
        listener = nil
        let changed = onVisualChange
        onVisualChange = nil
        changed?()
        for o in playerObservations { o.invalidate() }
        playerObservations = []
        for n in sessionNotes { NotificationCenter.default.removeObserver(n) }
        sessionNotes = []
    }

    // MARK: Internals

    private var isItemReady: Bool { item?.status == .readyToPlay }
    private var canPreroll: Bool { avPlayer.status == .readyToPlay && isItemReady && avPlayer.rate == 0 }

    private func attach(_ item: AVPlayerItem) {
        itemObservations.append(item.observe(\.status, options: [.new]) { [weak self, weak item] _, _ in
            DispatchQueue.main.async {
                guard let self, let item, item === self.item else { return }
                self.itemStatusChanged(item)
            }
        })
        for (name, path) in [("keepUp", \AVPlayerItem.isPlaybackLikelyToKeepUp), ("full", \AVPlayerItem.isPlaybackBufferFull), ("empty", \AVPlayerItem.isPlaybackBufferEmpty)] {
            itemObservations.append(item.observe(path, options: [.new]) { [weak self] item, change in
                let value = change.newValue ?? false
                DispatchQueue.main.async {
                    guard let self else { return }
                    if item === self.item { SyncDiagnostics.player("\(self.tag) \(name)=\(value) pos=\(Self.f1(self.positionMs)) \(self.bufferText(item))") }
                    self.updateReadyState()
                }
            })
        }
        let center = NotificationCenter.default
        itemNotes.append(center.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            self?.reachedEnd()
        })
        itemNotes.append(center.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self, weak item] note in
            guard let self, let item, item === self.item else { return }
            self.fail(Self.playerError(note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error, item: item))
        })
        itemNotes.append(center.addObserver(forName: .AVPlayerItemPlaybackStalled, object: item, queue: .main) { [weak self, weak item] _ in
            guard let self, let item, item === self.item else { return }
            SyncDiagnostics.player("\(self.tag) stalled pos=\(Self.f1(self.positionMs)) \(self.bufferText(item))")
        })
        itemNotes.append(center.addObserver(forName: AVPlayerItem.newAccessLogEntryNotification, object: item, queue: .main) { [weak self, weak item] _ in
            guard let self, let item, item === self.item, let e = item.accessLog()?.events.last else { return }
            SyncDiagnostics.player("\(self.tag) access stalls=\(e.numberOfStalls) bytes=\(e.numberOfBytesTransferred) segments=\(e.numberOfMediaRequests) transferMs=\(Self.f1(e.transferDuration * 1000)) startupMs=\(Self.f1(e.startupTime * 1000)) dropped=\(e.numberOfDroppedVideoFrames)")
        })
        itemNotes.append(center.addObserver(forName: AVPlayerItem.newErrorLogEntryNotification, object: item, queue: .main) { [weak self, weak item] _ in
            if let self, let item, item === self.item, let e = item.errorLog()?.events.last {
                SyncDiagnostics.player("\(self.tag) errorLog status=\(e.errorStatusCode) domain=\(e.errorDomain)")
            }
            // A refused signed URL shows up here (the item may still play from its buffer for a while).
            guard let self, let item, item === self.item, self.error == nil,
                  let status = item.errorLog()?.events.last?.errorStatusCode, status == 401 || status == 403 else { return }
            self.fail(PlayerError(kind: .http, httpStatus: KotlinInt(int: Int32(status)), message: "HTTP \(status)"))
        })
    }

    private func detachItem() {
        loader?.close()
        loader = nil
        for o in itemObservations { o.invalidate() }
        itemObservations = []
        for n in itemNotes { NotificationCenter.default.removeObserver(n) }
        itemNotes = []
        item = nil
        pendingSeekMs = nil
    }

    private func itemStatusChanged(_ item: AVPlayerItem) {
        SyncDiagnostics.player("\(tag) item status=\(item.status.rawValue)")
        switch item.status {
        case .readyToPlay:
            if let start = pendingStart {
                pendingStart = nil
                pendingSeekMs = nil
                runStart(positionMs: clamp(start.positionMs), hostTime: start.hostTime, generation: generation)
            } else if let ms = pendingSeekMs {
                pendingSeekMs = nil
                let gen = generation
                avPlayer.seek(to: Self.time(clamp(ms)), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
                    DispatchQueue.main.async {
                        guard let self, gen == self.generation else { return }
                        self.updateReadyState()
                        self.resolvePrerolls()
                    }
                }
            }
            updateReadyState()
            if pendingSeekMs == nil { resolvePrerolls() }
        case .failed:
            fail(Self.playerError(item.error, item: item))
        default:
            break
        }
    }

    private func updateReadyState() {
        guard let item, error == nil else {
            setReadyState(.none)
            return
        }
        guard item.status == .readyToPlay else {
            setReadyState(.none)
            return
        }
        let playing = avPlayer.timeControlStatus == .playing
        let enough = item.isPlaybackLikelyToKeepUp || item.isPlaybackBufferFull || playing
        let stalled = wantsPlay && avPlayer.timeControlStatus == .waitingToPlayAtSpecifiedRate && !seeking
        setReadyState(enough && !stalled ? .ready : .metadata)
    }

    private func setReadyState(_ state: ReadyState) {
        guard state != readyState else { return }
        readyState = state
        emit(PlayerEvent.ReadyStateChanged(state: state))
        if state == .ready, !seeking { resolvePrerolls() }
    }

    /// The AVPlayer stopped by itself (an interruption, another app's audio, the end, an output gone away).
    private func rateChanged(to rate: Float) {
        SyncDiagnostics.player("\(tag) avRate=\(rate) pos=\(Self.f1(positionMs)) wants=\(wantsPlay) seeking=\(seeking) starting=\(starting)")
        if rate == 0, wantsPlay, !seeking, !starting, item != nil {
            SyncDiagnostics.player("\(tag) stopped by itself: paused")
            setWantsPlay(false)
        }
        updateReadyState()
    }

    private func reachedEnd() {
        guard !ended else { return }
        ended = true
        setWantsPlay(false)
        emit(PlayerEvent.Ended())
    }

    private func interruption(began: Bool) {
        interrupted = began
        if began {
            cancelPending()
            avPlayer.pause()
            setWantsPlay(false)
        }
    }

    private func updateOutputLatency() {
        let latency = AudioSession.outputLatencyMs
        guard abs(latency - outputLatencyMs) >= 0.5 else { return }
        outputLatencyMs = latency
        emit(PlayerEvent.OutputLatencyChanged(latencyMs: latency))
    }

    private func fail(_ e: PlayerError) {
        guard error == nil else { return }
        // The error's domain and code and its underlying one (the message carries no path or URL), e.g. a stored file
        // AVFoundation couldn't open: AVFoundationErrorDomain -11800 (NSOSStatusErrorDomain -17913).
        SyncDiagnostics.player("\(tag) error \(e.kind) \(e.message)")
        cancelPending()
        avPlayer.pause()
        setWantsPlay(false)
        error = e
        setReadyState(.none)
        emit(PlayerEvent.Error(error: e))
    }

    private func setWantsPlay(_ on: Bool) {
        guard on != wantsPlay else { return }
        wantsPlay = on
        emit(PlayerEvent.PausedChanged(paused: !on))
        onVisualChange?()
    }

    /// Ends a running seek or start (`false`), and the prerolls, before something replaces them.
    private func cancelPending() {
        generation += 1
        pendingStart = nil
        starting = false
        if seeking || seekCallback != nil {
            seeking = false
            if let cb = seekCallback {
                seekCallback = nil
                deliver { cb(KotlinBoolean(bool: false)) }
            }
        }
        let cbs = prerollCallbacks
        prerollCallbacks = []
        for cb in cbs { deliver { cb(KotlinBoolean(bool: false)) } }
    }

    private func resolvePrerolls() {
        guard !prerollCallbacks.isEmpty, readyState == .ready || isItemReady else { return }
        let cbs = prerollCallbacks
        prerollCallbacks = []
        for cb in cbs { deliver { cb(KotlinBoolean(bool: true)) } }
    }

    private func clamp(_ ms: Double) -> Double {
        let d = durationMs
        var v = ms.isFinite ? max(0, ms) : 0
        if d.isFinite, d > 0 { v = min(v, d) }
        return v
    }

    private var lastStatus: AVPlayer.TimeControlStatus?

    private func logStatus(_ status: AVPlayer.TimeControlStatus, reason: AVPlayer.WaitingReason?) {
        guard status != lastStatus else { return }
        lastStatus = status
        let name = status == .playing ? "playing" : status == .paused ? "paused" : "waiting"
        let why = reason.map { " reason=\($0.rawValue)" } ?? ""
        SyncDiagnostics.player("\(tag) \(name)\(why) pos=\(Self.f1(positionMs)) wants=\(wantsPlay)\(item.map { " " + bufferText($0) } ?? "")")
    }

    /// The buffered ranges around the position (seconds), for the log.
    private func bufferText(_ item: AVPlayerItem) -> String {
        let ranges = item.loadedTimeRanges.map { $0.timeRangeValue }
            .map { String(format: "%.1f-%.1f", CMTimeGetSeconds($0.start), CMTimeGetSeconds($0.end)) }
        return "buffered=" + ranges.joined(separator: ",")
    }

    private static func f1(_ v: Double) -> String { v.isFinite ? String(format: "%.1f", v) : "\(v)" }

    /// The file's name, never its URL (a `sig` is a credential).
    private static func fileName(of source: MediaSource) -> String {
        if let c = source as? MediaSource.Cached { return "\(c.fileName) (cached)" }
        if let f = source as? MediaSource.File { return (f.path as NSString).lastPathComponent + " (local)" }
        if let u = source as? MediaSource.Url, let url = URL(string: u.url) { return url.lastPathComponent }
        return "?"
    }

    private func emit(_ event: PlayerEvent) {
        DispatchQueue.main.async { [weak self] in
            guard let self, !self.released else { return }
            self.listener?.onEvent(player: self, event: event)
        }
    }

    private func deliver(_ action: @escaping () -> Void) {
        DispatchQueue.main.async(execute: action)
    }

    private static func time(_ ms: Double) -> CMTime { CMTime(seconds: ms / 1000, preferredTimescale: 1_000_000) }

    private static func url(of source: MediaSource) -> URL? {
        if let u = source as? MediaSource.Url { return URL(string: u.url) }
        if let f = source as? MediaSource.File { return URL(fileURLWithPath: f.path) }
        return nil
    }

    /// The shared error for an AVFoundation failure: the HTTP status from the item's error log when there is one;
    /// the message without any URL (a signed URL's `sig` is a credential).
    static func playerError(_ error: Error?, item: AVPlayerItem?) -> PlayerError {
        if let status = item?.errorLog()?.events.last?.errorStatusCode, status >= 400 {
            return PlayerError(kind: .http, httpStatus: KotlinInt(int: Int32(status)), message: "HTTP \(status)")
        }
        let ns = error as NSError?
        let underlying = ns?.userInfo[NSUnderlyingErrorKey] as? NSError
        let fileCodes = [NSURLErrorFileDoesNotExist, NSURLErrorFileIsDirectory, NSURLErrorNoPermissionsToReadFile]
        let kind: PlayerError.Kind
        if let e = [ns, underlying].compactMap({ $0 }).first(where: { $0.domain == NSURLErrorDomain }) {
            kind = fileCodes.contains(e.code) ? .file : .network
        } else if [ns, underlying].contains(where: { $0?.domain == NSCocoaErrorDomain || $0?.domain == NSPOSIXErrorDomain }) {
            kind = .file
        } else if ns?.domain == AVFoundationErrorDomain {
            switch AVError.Code(rawValue: ns?.code ?? 0) {
            case .decodeFailed?, .decoderNotFound?, .formatUnsupported?, .fileFormatNotRecognized?, .fileFailedToParse?:
                kind = .decode
            default:
                kind = .other
            }
        } else {
            kind = .other
        }
        let code = ns.map { "\($0.domain) \($0.code)" } ?? "unknown"
        let inner = underlying.map { " (\($0.domain) \($0.code))" } ?? ""
        return PlayerError(kind: kind, httpStatus: nil, message: redactMediaUrl(url: code + inner))
    }
}

/// Makes `AVPlatformPlayer`s for the sync engine, and says which one's picture to show: the loaded video playing
/// loudest (during a crossfade the incoming one once it is the louder), for `PlayerVideoView`.
final class AVPlatformPlayerFactory: PlatformPlayerFactory, ObservableObject {
    private var players: [AVPlatformPlayer] = []

    /// The player whose picture is shown, or nil (nothing with video plays).
    @Published private(set) var videoPlayer: AVPlayer?

    func create() -> any PlatformPlayer {
        let p = AVPlatformPlayer()
        p.onVisualChange = { [weak self] in self?.updateVideo() }
        players.append(p)
        return p
    }

    private func updateVideo() {
        players.removeAll { $0.released }
        let shown = players
            .filter { ($0.source?.hasVideo ?? false) && $0.avPlayer.currentItem != nil }
            .max { a, b in (a.paused ? -1 : a.gain) < (b.paused ? -1 : b.gain) }
        if videoPlayer !== shown?.avPlayer { videoPlayer = shown?.avPlayer }
    }
}
