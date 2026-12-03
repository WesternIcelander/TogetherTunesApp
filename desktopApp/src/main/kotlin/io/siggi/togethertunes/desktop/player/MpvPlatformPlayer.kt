package io.siggi.togethertunes.desktop.player

import io.siggi.togethertunes.desktop.mpv.LibMpv
import io.siggi.togethertunes.desktop.mpv.Mpv
import io.siggi.togethertunes.desktop.mpv.MpvCacheStreams
import io.siggi.togethertunes.desktop.mpv.MpvEventInfo
import io.siggi.togethertunes.desktop.mpv.MpvSoftwareRenderer
import io.siggi.togethertunes.desktop.mpv.MpvVideoFrames
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlatformPlayer
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlayerEvent
import io.siggi.togethertunes.shared.player.PlayerListener
import io.siggi.togethertunes.shared.player.ReadyState
import io.siggi.togethertunes.shared.player.TimeRange
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.pow

/**
 * The shared [PlatformPlayer] on one libmpv instance ([Mpv]), for the shared sync engine on Windows, Linux (and macOS
 * for development).
 *
 * - **Exact seeks**: `hr-seek=yes` and `seek <s> absolute+exact`; a seek has landed at the first
 *   `MPV_EVENT_PLAYBACK_RESTART` after the command's reply that is at the target.
 * - **Scheduled starts** ([scheduledStart]): [startAt] seeks while paused and unpauses at the moment, ahead by a learnt
 *   unpause latency, so starts and resumes land on the timeline without the seek lead the engine otherwise learns.
 * - **Rate**: `speed`, with `audio-pitch-correction=yes` (mpv's `scaletempo2` keeps the pitch).
 * - **Volume**: `volume` is cubic in mpv (gain = (volume / 100)³), so the linear [gain] is set as `100 · ∛gain`;
 *   `volume-max=1000` lets an original's `originalGainDb` amplify (up to ×1000, +60 dB: [maxGain]).
 * - **Output latency**: mpv's audio position (`audio-pts`, the position used here) is the decoder's written position
 *   minus the audio output's delay (the device buffer and the latency the OS reports), so it already is what is heard
 *   and [outputLatencyMs] is 0; adding a latency here would count it twice. `audio-delay` stays 0. A change of the
 *   output (`audio-device-list`, an audio reconfiguration) still sends [PlayerEvent.OutputLatencyChanged], so the
 *   engine looks again.
 * - **No audio device**: `ao` is the platform's outputs ending in `null` ([defaultAudioOutputs]), so without a device
 *   mpv plays silently in time instead of failing the file (`MPV_ERROR_AO_INIT_FAILED`, which would be
 *   [PlayerError.Kind.AUDIO_OUTPUT]); when the device list changes while it plays to `null`, `ao-reload` lets a
 *   device that appeared take over. `audio-device-list` is observed as a string, since mpv only listens for device
 *   changes once the property has been read.
 * - **Play while downloading** (PLAN.md A10): a [MediaSource.Cached] file is read through the shared range reader
 *   over mpv's stream callbacks ([MpvCacheStreams], `ttcache://`), so it is stored while it plays and fetched once.
 * - **HTTP**: the source's headers (the bearer header) go into `http-header-fields` before each `loadfile`. The HTTP
 *   status of a refused request is read from ffmpeg's log line (`HTTP error 403 …`), which is never logged itself.
 * - **Ready state**: [ReadyState.NONE] until the file has started once (the first `PLAYBACK_RESTART` after it opened,
 *   at the load's start position), so the engine's first seek is an ordinary one and teaches it the right lead;
 *   [ReadyState.METADATA] while a seek runs or the cache refills (`paused-for-cache`).
 * - **Video** through the software render API ([MpvSoftwareRenderer]) into [frames], drawn by `PlayerVideo`; sources
 *   without video load with `vid=no`, so nothing is decoded or rendered for them. `audio-display=no`: embedded cover
 *   art is never shown as video.
 *
 * **Threading** (the [PlatformPlayer] contract): the player is used from one thread, the factory's [thread]. Writes
 * to mpv are asynchronous commands sent in order ([Mpv.enqueue]), so no call blocks on the playback core; reads
 * (position, duration, cache) are mpv's thread-safe property getters. mpv's events, observed properties and command
 * replies come on its event thread in the order mpv emitted them and are handed to [thread] in that order; the state
 * here is only changed on [thread], and listener events and callbacks are always posted there, never delivered from
 * inside a call. Because a command's reply has its place in the event stream, the events of an older file or seek
 * are told apart from the current one's without guessing.
 */
class MpvPlatformPlayer internal constructor(
    lib: LibMpv,
    private val thread: Executor,
    private val host: Host,
    options: MpvPlayerOptions,
) : PlatformPlayer {
    /** What the factory gives a player: a place to say that something changed (for the video view's choice). */
    internal interface Host {
        fun changed(player: MpvPlatformPlayer)

        /**
         * How long before a scheduled start's moment `pause=no` is sent: what mpv and the audio output take to get
         * going, learnt from each start and shared by the factory's players (they play on the same output).
         */
        var unpauseLeadMs: Double
    }

    private val mpv = Mpv(lib)

    /**
     * mpv's `ao`: the chosen list, else the platform's real outputs ending in `null` ([defaultAudioOutputs]), so a
     * computer without an audio device still plays (in time, silently) instead of failing every file.
     */
    private val audioOutputs: String? = options.audioOutput ?: defaultAudioOutputs(System.getProperty("os.name").orEmpty())

    /** Whether a real output may take over from `null` ([reloadAudioOutputIfSilent]). */
    private val hasRealOutput = audioOutputs?.split(',')?.any { it.isNotBlank() && it.trim() != "null" } ?: false
    private val videoSize = AtomicReference<Pair<Int, Int>?>()

    /** The device list the last `ao-reload` was sent for, and the last one logged ([onAudioDevices]). */
    private var lastReloadDeviceList: String? = null
    private var lastLoggedDeviceList: String? = null

    /** mpv has sent the device list as a value (tests: it was read, so mpv listens for device changes). */
    internal var audioDeviceListSeen = false
        private set

    /** This player's video frames (drawn by `PlayerVideo` when it's the factory's [MpvPlatformPlayerFactory.videoPlayer]). */
    val frames = MpvVideoFrames()
    private val renderer: MpvSoftwareRenderer

    init {
        try {
            mpv.setOption("vo", "libmpv") // frames only through the render API, never a window of mpv's own
            audioOutputs?.let { mpv.setOption("ao", it) }
            // `null` pretends to have a 200 ms device buffer by default, which a paused seek doesn't empty and which
            // goes when a device takes over (`ao-reload`): the position jumped by it. A small one keeps both close.
            if (audioOutputs?.split(',')?.any { it.trim() == "null" } == true) mpv.setOption("ao-null-buffer", "0.02")
            mpv.setOption("hwdec", options.hwdec)
            mpv.setOption("terminal", "no")
            mpv.setOption("config", "no")
            mpv.setOption("load-scripts", "no")
            mpv.setOption("ytdl", "no")
            mpv.setOption("input-default-bindings", "no")
            mpv.setOption("idle", "yes") // stays alive with nothing loaded
            mpv.setOption("keep-open", "yes") // stops (paused) at the end instead of unloading
            mpv.setOption("pause", "yes")
            mpv.setOption("hr-seek", "yes")
            mpv.setOption("audio-pitch-correction", "yes")
            mpv.setOption("audio-display", "no")
            mpv.setOption("volume-max", "1000")
            mpv.setOption("audio-client-name", "TogetherTunes") // not-ui (the name in the OS's audio mixer)
            // The audio stream's name in the mixer (PipeWire / Pulse `media.name`) is mpv's `title`, by default
            // "<media-title> - mpv": the song's title alone ([mediaTitle] sets `force-media-title`).
            mpv.setOption("title", "\${media-title}") // not-ui
            mpv.setOption("user-agent", "TogetherTunes") // not-ui
            mpv.setOption("network-timeout", "20")
            mpv.setOption("cache", "yes")
            for ((k, v) in options.extra) mpv.setOption(k, v)
            mpv.initialize()
            MpvCacheStreams.install(mpv)
            renderer = MpvSoftwareRenderer(mpv, { videoSize.get() }, frames::publish)

            mpv.addEventInfoListener { e -> post { onMpvEvent(e) } }
            mpv.addLogListener { _, _, text -> httpStatusIn(text)?.let { status -> post { onHttpStatus(status) } } }
            mpv.requestLogMessages("warn")
            mpv.observe("eof-reached", LibMpv.FORMAT_FLAG) { v -> post { onEof(v == true) } }
            mpv.observe("paused-for-cache", LibMpv.FORMAT_FLAG) { v -> post { onCacheWait(v == true) } }
            mpv.observe("duration", LibMpv.FORMAT_DOUBLE) { v -> post { onDuration(v as? Double) } }
            // Observed as a string, not FORMAT_NONE: mpv starts its device hotplug listener (`ao_hotplug`) only when
            // the property is read, and without it the list never changes (seen on Windows: no change for 25 s+
            // after a device appeared while the file played to `null`).
            mpv.observe("audio-device-list", LibMpv.FORMAT_STRING) { v ->
                post {
                    onAudioDevices(v as? String)
                    outputChanged()
                }
            }
            mpv.observe("dwidth", LibMpv.FORMAT_INT64) { updateVideoSize() }
            mpv.observe("dheight", LibMpv.FORMAT_INT64) { updateVideoSize() }
            mpv.startEventLoop()
            mpv.enqueue("set", "volume", "100")
        } catch (e: Exception) {
            // Nothing else holds this instance: free mpv here (the factory turns the failure into a player error).
            runCatching { mpv.close() }
            throw e
        }
    }

    override var listener: PlayerListener? = null

    override var source: MediaSource? = null
        private set
    override var readyState: ReadyState = ReadyState.NONE
        private set
    override var ended = false
        private set
    override var error: PlayerError? = null
        private set
    override val outputLatencyMs: Double = 0.0
    override val maxGain: Double = MAX_GAIN
    override val scheduledStart: Boolean = true

    /** Released: unusable, and no longer one of the factory's players. */
    var released = false
        private set

    /** Asked to play and not paused since (by a call, the end or an error). */
    private var wantsPlay = false

    // ---- The current load (all reset by load/unload) ----------------------------------------
    /** Counts loads and unloads: replies for older ones are ignored. */
    private var loadGen = 0

    /** The current `loadfile` has replied: from here on, the next START_FILE is its file. */
    private var loadReplied = false

    /** The current file's playlist entry (from its START_FILE), or 0. */
    private var entryId = 0L

    /** The current file is open (FILE_LOADED): duration and tracks known. */
    private var fileLoaded = false

    /** The current file has (re)started playback at least once since it opened (the first PLAYBACK_RESTART). */
    private var restarted = false
    private var cacheWait = false
    private var duration = Double.NaN

    /** Where playback starts (`start` as sent with the load) and where it should start (moved by a seek before FILE_LOADED). */
    private var issuedStartMs = 0.0
    private var desiredStartMs = 0.0

    /** The status of the last refused HTTP request since the current load (from the log). */
    private var httpStatus: Int? = null

    /** The `ttcache://` URI of the current [MediaSource.Cached] source ([MpvCacheStreams]), or null. */
    private var cacheUri: String? = null

    /** The last position read from mpv, for the moments it has none. */
    private var lastPositionMs = 0.0

    // ---- The current seek ---------------------------------------------------------------------
    override var seeking = false
        private set
    private var seekGen = 0
    private var seekTargetMs = 0.0
    private var seekReplied = false

    /** A seek was sent that hasn't landed (replaced, or cut short by a load): its restart may still come. */
    private var unlandedSeek = false

    /** The running seek may still see a restart that isn't its own (see [unlandedSeek]; the file's first start). */
    private var staleRestartPossible = false
    private var seekCallback: ((Boolean) -> Unit)? = null
    private var prerollCallbacks = mutableListOf<(Boolean) -> Unit>()

    // ---- The current scheduled start ([startAt]) ----------------------------------------------
    private var startGen = 0
    private var startCallback: ((Boolean) -> Unit)? = null
    private var startTimer: ScheduledFuture<*>? = null
    private var startPosMs = 0.0
    private var startMoment = 0.0
    private var startRetries = 0

    /** How long before a start's moment `pause=no` is sent ([Host.unpauseLeadMs]). */
    internal val unpauseLeadMs: Double get() = host.unpauseLeadMs

    private var rateValue = 1.0
    private var gainValue = 1.0
    private var mutedValue = false

    // ---- Loading ------------------------------------------------------------------------------

    override fun load(source: MediaSource, startMs: Double) {
        if (released) return
        cancelPending()
        resetLoad()
        this.source = source
        ended = false
        error = null
        setWantsPlay(false)
        val start = maxOf(0.0, startMs.finiteOr(0.0))
        issuedStartMs = start
        desiredStartMs = start
        lastPositionMs = start
        frames.clear()
        val gen = loadGen
        mpv.enqueue("set", "pause", "yes")
        mpv.enqueue("change-list", "http-header-fields", "clr", "")
        if (source is MediaSource.Url) {
            for ((name, value) in source.headers) {
                if (!validHeader(name, value)) continue
                mpv.enqueue("change-list", "http-header-fields", "append", "$name: $value")
            }
        }
        mpv.enqueue("set", "vid", if (source.hasVideo) "auto" else "no")
        mpv.enqueue("set", "start", seconds(start))
        val target = when (source) {
            is MediaSource.Url -> source.url
            is MediaSource.File -> source.path
            is MediaSource.Cached -> MpvCacheStreams.register(source).also { cacheUri = it }
        }
        mpv.enqueue("loadfile", target, "replace") { err -> post { onLoadReply(gen, err) } }
        updateReadyState()
        host.changed(this)
    }

    override fun unload() {
        if (released) return
        cancelPending()
        resetLoad()
        val had = source != null
        source = null
        ended = false
        error = null
        setWantsPlay(false)
        frames.clear()
        if (had) {
            mpv.enqueue("set", "pause", "yes")
            mpv.enqueue("stop") // stops every download
        }
        updateReadyState()
        host.changed(this)
    }

    override fun preroll(onComplete: (Boolean) -> Unit) {
        if (released || source == null || error != null) {
            post { onComplete(false) }
            return
        }
        // mpv fills its buffers while paused: prerolled once it's ready at the current position.
        if (readyState == ReadyState.READY && !seeking) post { onComplete(true) } else prerollCallbacks += onComplete
    }

    // ---- Transport ----------------------------------------------------------------------------

    override fun seek(positionMs: Double, onComplete: ((Boolean) -> Unit)?) {
        if (released) return
        cancelPending()
        if (source == null || error != null) {
            onComplete?.let { cb -> post { cb(false) } }
            return
        }
        ended = false
        val ms = clamp(positionMs)
        if (!fileLoaded) {
            // Before the metadata: only where playback will start (sent as a seek once the file is open).
            desiredStartMs = ms
            lastPositionMs = ms
            onComplete?.let { cb -> post { cb(true) } }
            return
        }
        startSeek(ms, onComplete)
    }

    /**
     * Seeks exactly to [positionMs] while paused, and once that has landed unpauses so that playback runs from it at
     * the moment [inMs] from now: `pause=no` is sent [unpauseLeadMs] early, the time mpv and the audio output take to
     * get going, learnt from where each start actually was 400 ms later. If the seek lands too late for the moment,
     * it seeks again to where the moment's start would be by then (up to [MAX_START_RETRIES] times).
     */
    override fun startAt(positionMs: Double, inMs: Double, onComplete: ((Boolean) -> Unit)?) {
        if (released) return
        if (source == null || error != null || !fileLoaded || !restarted) {
            super.startAt(positionMs, inMs, onComplete)
            return
        }
        cancelPending()
        ended = false
        val gen = ++startGen
        startCallback = onComplete
        startRetries = 0
        mpv.enqueue("set", "pause", "yes") // held until the moment
        setWantsPlay(true)
        startSeekFor(gen, clamp(positionMs), nowMs() + maxOf(0.0, inMs.finiteOr(0.0)))
    }

    override fun play() {
        if (released || source == null || error != null) return
        cancelStart()
        ended = false
        setWantsPlay(true)
        mpv.enqueue("set", "pause", "no")
    }

    override fun pause() {
        if (released) return
        cancelStart()
        if (source != null) mpv.enqueue("set", "pause", "yes")
        setWantsPlay(false)
    }

    override val paused: Boolean get() = !wantsPlay

    override var rate: Double
        get() = rateValue
        set(value) {
            if (released || !value.isFinite() || value <= 0 || value == rateValue) return
            rateValue = value
            mpv.enqueue("set", "speed", number(value))
        }

    // ---- Volume -------------------------------------------------------------------------------

    override var gain: Double
        get() = gainValue
        set(value) {
            if (released) return
            val g = if (value.isFinite()) value.coerceIn(0.0, maxGain) else 1.0
            if (g == gainValue) return
            gainValue = g
            mpv.enqueue("set", "volume", number(mpvVolumeFor(g)))
            host.changed(this)
        }

    override var muted: Boolean
        get() = mutedValue
        set(value) {
            if (released || value == mutedValue) return
            mutedValue = value
            mpv.enqueue("set", "mute", if (value) "yes" else "no")
        }

    private var mediaTitleValue: String? = null

    /**
     * The title the OS's mixer shows for this player's audio stream (`force-media-title`); null: the file's name (mpv
     * keeps showing the last title until the next file).
     * Player thread.
     */
    var mediaTitle: String?
        get() = mediaTitleValue
        set(value) {
            val t = value?.takeIf { it.isNotBlank() }
            if (released || t == mediaTitleValue) return
            mediaTitleValue = t
            mpv.enqueue("set", "force-media-title", t ?: "")
        }

    // ---- State --------------------------------------------------------------------------------

    override val positionMs: Double
        get() {
            if (source == null) return 0.0
            if (seeking) return seekTargetMs
            if (!restarted) return desiredStartMs
            // The audio position moves smoothly (and is what is heard); time-pos moves in video frame steps.
            val s = mpv.getDouble("audio-pts") ?: mpv.getDouble("time-pos")
            if (s != null && s.isFinite()) lastPositionMs = maxOf(0.0, s * 1000)
            return lastPositionMs
        }

    override val durationMs: Double
        get() = if (source != null && fileLoaded) duration else Double.NaN

    override val buffered: List<TimeRange>
        get() {
            val src = source
            if (src == null || error != null || !fileLoaded) return emptyList()
            val d = duration
            // A local file is all there.
            if (src is MediaSource.File) return if (d.isFinite() && d > 0) listOf(TimeRange(0.0, d)) else emptyList()
            // A stream: from the position to what the demuxer has read ahead.
            val from = positionMs
            val to = (mpv.getDouble("demuxer-cache-time") ?: return emptyList()) * 1000
            return if (to > from) listOf(TimeRange(from, if (d.isFinite()) minOf(to, d) else to)) else emptyList()
        }

    override fun release() {
        if (released) return
        unload()
        released = true
        listener = null
        host.changed(this)
        // mpv_terminate_destroy waits for mpv's threads, so not on the player's thread.
        Thread({
            renderer.close()
            mpv.close()
            frames.close()
        }, "mpv-release").apply { isDaemon = true }.start()
    }

    // ---- Called by the factory ----------------------------------------------------------------

    /** Playing (asked to), for the factory's choice of what to show. */
    val wantsToPlay: Boolean get() = wantsPlay

    /** An mpv property as a string (tests and the debug screen), or null. */
    internal fun mpvProperty(name: String): String? = if (released) null else mpv.getString(name)

    // ---- mpv's events (on the player's thread, in mpv's order) --------------------------------

    private fun onLoadReply(gen: Int, err: Int) {
        if (released || gen != loadGen || source == null) return
        loadReplied = true
        httpStatus = null
        if (err < 0) fail(errorFor(err, LibMpv.END_FILE_REASON_ERROR))
    }

    private fun onMpvEvent(e: MpvEventInfo) {
        if (released || source == null || !loadReplied || error != null) return
        when (e.id) {
            LibMpv.EVENT_START_FILE -> if (entryId == 0L) entryId = e.playlistEntryId
            LibMpv.EVENT_FILE_LOADED -> if (entryId != 0L && !fileLoaded) {
                fileLoaded = true
                mpv.getDouble("duration")?.let { onDuration(it) }
                if (desiredStartMs != issuedStartMs) {
                    // A seek came before the file was open: go there now (no one waits for it).
                    restarted = true
                    startSeek(clamp(desiredStartMs), null)
                }
            }
            LibMpv.EVENT_PLAYBACK_RESTART -> if (fileLoaded) {
                if (seeking) {
                    if (seekReplied) {
                        // Only an older seek (or the file's first start) can still send a restart after this seek's
                        // reply; then the position tells them apart, and the restart after that one is this seek's.
                        if (!staleRestartPossible || nearSeekTarget()) landed() else staleRestartPossible = false
                    }
                } else {
                    restarted = true
                }
            }
            LibMpv.EVENT_END_FILE -> if (e.playlistEntryId == entryId && e.endReason == LibMpv.END_FILE_REASON_ERROR) {
                fail(errorFor(e.error, e.endReason))
            }
            LibMpv.EVENT_AUDIO_RECONFIG -> outputChanged()
        }
        updateReadyState()
        host.changed(this)
    }

    private fun onEof(eof: Boolean) {
        if (released || !eof || source == null || !fileLoaded || error != null) return
        // keep-open: mpv stopped (paused) on the last frame.
        if (seeking && seekReplied) landed()
        if (ended) return
        ended = true
        setWantsPlay(false)
        emit(PlayerEvent.Ended)
        updateReadyState()
        host.changed(this)
    }

    private fun onCacheWait(waiting: Boolean) {
        if (released) return
        cacheWait = waiting && source != null
        updateReadyState()
    }

    private fun onDuration(s: Double?) {
        if (released || source == null || !loadReplied || entryId == 0L) return
        if (s != null && s.isFinite() && s > 0) duration = s * 1000
    }

    private fun onHttpStatus(status: Int) {
        if (released || source == null || !loadReplied) return
        httpStatus = status
    }

    /**
     * The device list ([list], mpv's JSON) changed. While mpv plays to `null` (it had no device when the audio
     * started), `ao-reload` goes through the `ao` list again, so a device that appeared takes over without waiting for
     * the next file ([shouldReloadAudioOutput]). Nothing happens while a real output plays (mpv moves between devices
     * itself) or nothing is loaded. Logged once per change of the list.
     */
    private fun onAudioDevices(list: String?) {
        if (released) return
        if (list != null) audioDeviceListSeen = true
        val currentAo = mpv.getString("current-ao")
        val reload = shouldReloadAudioOutput(currentAo, list, lastReloadDeviceList, hasRealOutput, source != null && fileLoaded)
        if (list != lastLoggedDeviceList) {
            lastLoggedDeviceList = list
            val names = list?.let(::audioDeviceNames)?.distinct()?.joinToString() ?: "none"
            System.err.println("Player: audio devices: $names; output ${currentAo ?: "none"}${if (reload) ", ao-reload" else ""}") // not-ui (log)
        }
        if (reload) {
            lastReloadDeviceList = list
            mpv.enqueue("ao-reload")
        }
    }

    private fun outputChanged() {
        if (!released) emit(PlayerEvent.OutputLatencyChanged(outputLatencyMs))
    }

    private fun updateVideoSize() {
        val w = mpv.getLong("dwidth")
        val h = mpv.getLong("dheight")
        videoSize.set(if (w != null && h != null && w > 0 && h > 0) w.toInt() to h.toInt() else null)
    }

    // ---- Internals ----------------------------------------------------------------------------

    private fun startSeek(ms: Double, onComplete: ((Boolean) -> Unit)?) {
        val gen = ++seekGen
        staleRestartPossible = unlandedSeek || !restarted
        unlandedSeek = true
        seeking = true
        seekTargetMs = ms
        seekReplied = false
        seekCallback = onComplete
        lastPositionMs = ms
        mpv.enqueue("seek", seconds(ms), "absolute+exact") { err ->
            post {
                if (gen != seekGen || !seeking) return@post
                if (err < 0) landed() else seekReplied = true
            }
        }
        updateReadyState()
    }

    /** Whether mpv now is where the running seek asked for (an older seek's restart can still come after the reply). */
    private fun nearSeekTarget(): Boolean {
        val s = mpv.getDouble("audio-pts") ?: mpv.getDouble("time-pos") ?: return true
        val ms = s * 1000
        return ms >= seekTargetMs - SEEK_TOLERANCE_BEFORE_MS && ms <= seekTargetMs + SEEK_TOLERANCE_AFTER_MS
    }

    /** The running seek landed. */
    private fun landed() {
        seeking = false
        unlandedSeek = false
        restarted = true
        val cb = seekCallback
        seekCallback = null
        cb?.let { post { it(true) } }
        updateReadyState()
    }

    private fun resetLoad() {
        cacheUri?.let(MpvCacheStreams::unregister)
        cacheUri = null
        loadGen++
        unlandedSeek = false
        loadReplied = false
        entryId = 0L
        fileLoaded = false
        restarted = false
        cacheWait = false
        duration = Double.NaN
        httpStatus = null
        videoSize.set(null)
    }

    private fun updateReadyState() {
        val state = when {
            // Not before the file has started once: the first start opens the decoders and the audio output, so a
            // seek sent before then would land late by that one-time cost and teach the engine a wrong lead.
            source == null || error != null || !fileLoaded || !restarted -> ReadyState.NONE
            seeking || cacheWait -> ReadyState.METADATA
            else -> ReadyState.READY
        }
        if (state == readyState) return
        readyState = state
        emit(PlayerEvent.ReadyStateChanged(state))
        if (state == ReadyState.READY && !seeking) resolvePrerolls(true)
    }

    private fun errorFor(code: Int, reason: Int): PlayerError =
        mpvPlayerError(code, reason, httpStatus, local = source is MediaSource.File)

    private fun fail(e: PlayerError) {
        if (released || error != null) return
        cancelPending()
        setWantsPlay(false)
        error = e
        mpv.enqueue("set", "pause", "yes")
        updateReadyState()
        emit(PlayerEvent.Error(e))
        host.changed(this)
    }

    private fun setWantsPlay(on: Boolean) {
        if (on == wantsPlay) return
        wantsPlay = on
        emit(PlayerEvent.PausedChanged(!on))
        host.changed(this)
    }

    // ---- Scheduled starts ---------------------------------------------------------------------

    private fun startSeekFor(gen: Int, pos: Double, moment: Double) {
        startPosMs = pos
        startMoment = moment
        startSeek(pos) { landed -> if (landed && gen == startGen) startLanded(gen) }
    }

    private fun startLanded(gen: Int) {
        startCallback?.let { cb ->
            startCallback = null
            post { cb(true) } // the position is set; the start may still lie ahead
        }
        val wait = startMoment - nowMs() - unpauseLeadMs
        if (wait < 0 && startRetries < MAX_START_RETRIES) {
            // Not ready in time: start as if it had started then, a little ahead of now.
            startRetries++
            val moment = nowMs() + LATE_START_AHEAD_MS
            startSeekFor(gen, clamp(startPosMs + (moment - startMoment) * rateValue), moment)
            return
        }
        startTimer = TIMERS.schedule(
            { post { if (gen == startGen) unpauseForStart(gen) } },
            (maxOf(0.0, wait) * 1000).toLong(), TimeUnit.MICROSECONDS,
        )
    }

    private fun unpauseForStart(gen: Int) {
        startTimer = null
        mpv.enqueue("set", "pause", "no")
        val pos = startPosMs
        val moment = startMoment
        val rate = rateValue
        startTimer = TIMERS.schedule(
            { post { if (gen == startGen) learnUnpauseLead(pos, moment, rate) } },
            UNPAUSE_CHECK_MS, TimeUnit.MILLISECONDS,
        )
    }

    /** How late (or early) the last start was, 400 ms after it: moves [unpauseLeadMs] by most of it. */
    private fun learnUnpauseLead(pos: Double, moment: Double, rate: Double) {
        startTimer = null
        if (!wantsPlay || seeking || rateValue != rate || error != null || ended || cacheWait) return
        val err = positionMs - (pos + (nowMs() - moment) * rate) // < 0: started late
        if (!err.isFinite() || abs(err) > 250) return // something else happened (e.g. buffering)
        host.unpauseLeadMs = (host.unpauseLeadMs - err * 0.7).coerceIn(0.0, MAX_UNPAUSE_LEAD_MS)
    }

    /** Ends a scheduled start: its timer, and its callback with `false` if it hasn't landed yet. */
    private fun cancelStart() {
        startGen++
        startTimer?.cancel(false)
        startTimer = null
        startCallback?.let { cb ->
            startCallback = null
            post { cb(false) }
        }
    }

    /** Ends a running seek (`false`), a scheduled start and the prerolls before something replaces them. */
    private fun cancelPending() {
        cancelStart()
        seekGen++
        if (seeking || seekCallback != null) {
            seeking = false
            seekCallback?.let { cb -> post { cb(false) } }
            seekCallback = null
        }
        resolvePrerolls(false)
    }

    private fun resolvePrerolls(result: Boolean) {
        if (prerollCallbacks.isEmpty()) return
        val cbs = prerollCallbacks
        prerollCallbacks = mutableListOf()
        for (cb in cbs) post { cb(result) }
    }

    private fun clamp(ms: Double): Double {
        var v = maxOf(0.0, ms.finiteOr(0.0))
        val d = durationMs
        if (d.isFinite() && d > 0) v = minOf(v, d)
        return v
    }

    private fun emit(event: PlayerEvent) {
        post { if (!released) listener?.onEvent(this, event) }
    }

    private fun post(action: () -> Unit) {
        try {
            thread.execute(action)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The factory's thread has stopped (released): nothing to tell anyone.
        }
    }

    internal companion object {
        /** mpv's `volume-max` (1000) as a linear gain: (1000 / 100)³. */
        val MAX_GAIN = 10.0.pow(3)

        /** How far from the target a landed seek may report its position (a video frame's pts may lie after it). */
        const val SEEK_TOLERANCE_BEFORE_MS = 100.0
        const val SEEK_TOLERANCE_AFTER_MS = 300.0

        /**
         * The unpause lead before anything was learnt, and its ceiling. Measured on the dev Mac: ~55 ms through
         * CoreAudio (built-in speakers), ~8 ms without an output (`ao=null`).
         */
        const val INITIAL_UNPAUSE_LEAD_MS = 40.0
        const val MAX_UNPAUSE_LEAD_MS = 250.0
        const val MAX_START_RETRIES = 3
        const val LATE_START_AHEAD_MS = 80.0
        const val UNPAUSE_CHECK_MS = 400L

        /** One timer thread for every player's scheduled starts; the actions are handed to the player's thread. */
        val TIMERS: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "mpv-start-timer").apply { isDaemon = true }
        }

        fun nowMs(): Double = System.nanoTime() / 1e6
    }
}

/** How the factory sets up its mpv instances. */
data class MpvPlayerOptions(
    /**
     * mpv's `ao` (null: the OS's real outputs ending in `null`, [defaultAudioOutputs]; `"null"` for tests without
     * sound).
     */
    val audioOutput: String? = null,
    /** mpv's `hwdec`: hardware decoding with copy-back where it's known to work, else software. */
    val hwdec: String = "auto-copy-safe",
    /** The scheduled starts' unpause lead until one was measured ([MpvPlatformPlayer.INITIAL_UNPAUSE_LEAD_MS]). */
    val initialUnpauseLeadMs: Double = MpvPlatformPlayer.INITIAL_UNPAUSE_LEAD_MS,
    /** Further mpv options (e.g. `ao-null-buffer` for tests). */
    val extra: Map<String, String> = emptyMap(),
)

/**
 * The [PlayerError] for mpv's error [code] of a file that ended with [reason]: [httpStatus] is the status of a refused
 * request since the load (from the log), [local] whether the file is a local one. An output that couldn't start
 * (`MPV_ERROR_AO_INIT_FAILED`) is [PlayerError.Kind.AUDIO_OUTPUT], whatever the file.
 */
internal fun mpvPlayerError(code: Int, reason: Int, httpStatus: Int?, local: Boolean): PlayerError {
    val message = "mpv: ${mpvErrorName(code)} (reason $reason)" // not-ui (log text, no URL)
    return when {
        code == LibMpv.ERROR_AO_INIT_FAILED -> PlayerError(PlayerError.Kind.AUDIO_OUTPUT, message = message)
        httpStatus != null && httpStatus >= 400 -> PlayerError(PlayerError.Kind.HTTP, httpStatus, message)
        code == LibMpv.ERROR_UNKNOWN_FORMAT || code == LibMpv.ERROR_NOTHING_TO_PLAY ->
            PlayerError(PlayerError.Kind.DECODE, message = message)
        local -> PlayerError(PlayerError.Kind.FILE, message = message)
        code == LibMpv.ERROR_LOADING_FAILED -> PlayerError(PlayerError.Kind.NETWORK, message = message)
        else -> PlayerError(PlayerError.Kind.OTHER, message = message)
    }
}

/**
 * mpv's `ao` for the OS named [osName] (`os.name`) when none was chosen: its real outputs, ending in `null`, so mpv
 * still plays (and keeps time) when no audio device works; null (mpv's own default) on any other OS.
 */
internal fun defaultAudioOutputs(osName: String): String? {
    val os = osName.lowercase(Locale.ROOT)
    return when {
        os.startsWith("windows") -> "wasapi,null"
        os.startsWith("linux") -> "pipewire,pulse,alsa,null"
        os.startsWith("mac") || os.startsWith("darwin") -> "coreaudio,null"
        else -> null
    }
}

/**
 * Whether a file playing to mpv's `null` output should go through the `ao` list again (`ao-reload`) after the device
 * list changed to [deviceList]: only while [currentAo] is `null`, a file is loaded, the `ao` list has a real output,
 * and not again for the list the last reload was sent for ([lastReloadList]: a device that can't be opened isn't
 * retried on every notification).
 */
internal fun shouldReloadAudioOutput(
    currentAo: String?,
    deviceList: String?,
    lastReloadList: String?,
    hasRealOutput: Boolean,
    fileLoaded: Boolean,
): Boolean = hasRealOutput && fileLoaded && currentAo == "null" && deviceList != null && deviceList != lastReloadList

/** The device names in mpv's `audio-device-list` JSON (for the log; descriptions aren't secret). */
internal fun audioDeviceNames(json: String): List<String> =
    AUDIO_DEVICE_DESCRIPTION.findAll(json).map { it.groupValues[1] }.toList()

private val AUDIO_DEVICE_DESCRIPTION = Regex(""""description"\s*:\s*"((?:[^"\\]|\\.)*)"""")

/** mpv's `volume` (cubic) for a linear [gain]: `100 · ∛gain`. */
internal fun mpvVolumeFor(gain: Double): Double = 100 * cbrt(gain.coerceAtLeast(0.0))

/** The status code in ffmpeg's `HTTP error 403 Forbidden` log line, or null. */
internal fun httpStatusIn(logText: String): Int? =
    HTTP_ERROR.find(logText)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 100..599 }

private val HTTP_ERROR = Regex("""HTTP error (\d{3})""")

/** A header mpv can send as `Name: value` (no line breaks, which would let a value add headers of its own). */
internal fun validHeader(name: String, value: String): Boolean =
    name.isNotEmpty() && name.none { it == ':' || it.isWhitespace() || it.code < 0x21 } &&
        value.none { it == '\r' || it == '\n' }

/** Seconds as mpv reads them, always with a dot (never the locale's comma). */
internal fun seconds(ms: Double): String = String.format(Locale.ROOT, "%.6f", ms / 1000)

internal fun number(v: Double): String = String.format(Locale.ROOT, "%.6f", v)

private fun mpvErrorName(code: Int): String = when (code) {
    LibMpv.ERROR_LOADING_FAILED -> "loading failed"
    LibMpv.ERROR_AO_INIT_FAILED -> "audio output initialization failed"
    LibMpv.ERROR_NOTHING_TO_PLAY -> "nothing to play"
    LibMpv.ERROR_UNKNOWN_FORMAT -> "unknown format"
    else -> "error $code"
}

private fun Double.finiteOr(fallback: Double): Double = if (isFinite()) this else fallback
