package io.siggi.togethertunes.shared.player

/**
 * The one player interface the sync engine drives (the app's counterpart of the web's media element in
 * `listen.ts`). Each platform implements it over its own player: `AVPlayer` on iOS and macOS, Media3
 * ExoPlayer on Android, libmpv on Windows and Linux. Everything above it (sync, source choice, the
 * crossfade, alone mode) is shared code and is tested against `FakePlayer` (commonTest).
 *
 * **Model.** Like the web's loop, the sync engine polls: on each tick it reads [positionMs],
 * [readyState], [seeking], [paused] and decides. Events ([PlayerEvent]) only tell it to look again
 * sooner. Times are milliseconds as `Double` (media positions in the file, durations, latencies).
 *
 * **Threading.** A player is used from one thread only, the one its platform player needs (the main
 * thread on Apple and Android; on desktop the implementation hands calls over to libmpv itself). Every
 * method returns at once; nothing blocks on I/O. Listener events and completion callbacks are delivered
 * later on that same thread, never from inside the call that caused them.
 *
 * **Two instances.** [PlatformPlayerFactory.create] makes independent players: one plays while a second
 * one loads the next entry (preloading) or the other source for the audio-only switch, and the two
 * crossfade through [gain]. A player that's no longer needed is [release]d.
 */
interface PlatformPlayer {
    /** Gets [PlayerEvent]s (null: none). Set before [load] so no event is missed. */
    var listener: PlayerListener?

    // ---- Loading ------------------------------------------------------------------------------

    /**
     * Replaces whatever was loaded with [source] and starts preparing it (opening, reading the
     * metadata, buffering), aiming at [startMs] in the file (0: the start). Swapping a URL at the same
     * position (a signed URL refreshed before it expires) is a `load` with the current position.
     *
     * Afterwards the player is paused, [readyState] is [ReadyState.NONE], [ended] is false and [error]
     * is null; [rate], [gain] and [muted] are kept. A pending seek or preroll is completed with `false`.
     * When the metadata are known [readyState] moves on and [PlayerEvent.ReadyStateChanged] follows;
     * a failure sets [error] and sends [PlayerEvent.Error].
     */
    fun load(source: MediaSource, startMs: Double = 0.0)

    /**
     * Empties the player: stops playback and every download (a video that's no longer heard must stop
     * using bandwidth) and drops the source. [readyState] goes back to [ReadyState.NONE].
     */
    fun unload()

    /** What's loaded, or null. */
    val source: MediaSource?

    /**
     * Fills the player's buffers at the current position so that a following [play] starts without
     * delay (`AVPlayer.preroll(atRate:)`; elsewhere it completes once the player is [ReadyState.READY]).
     * [onComplete] gets `true` when prerolled, `false` when it was cancelled (a [load], [unload], [seek]
     * or [release] came first) or nothing is loaded.
     */
    fun preroll(onComplete: (Boolean) -> Unit)

    // ---- Transport ----------------------------------------------------------------------------

    /**
     * Moves to [positionMs], exactly (zero tolerance: never to the nearest keyframe), clamped to the file.
     * While it runs [seeking] is true and [positionMs] may still show the old position. [onComplete]
     * gets `true` once the player has landed (and can report the new position), `false` when the seek was
     * replaced by another seek, a [load], [unload] or [release]. Before the metadata are known it just
     * sets where playback will start.
     */
    fun seek(positionMs: Double, onComplete: ((Boolean) -> Unit)? = null)

    /**
     * Whether [startAt] starts exactly at a given moment (`AVPlayer.setRate(_:time:atHostTime:)` after
     * `preroll(atRate:)`). The sync engine then uses it for starts and resumes instead of a seek with a
     * learnt lead and [play]. False (the default): [startAt] is only a seek and [play].
     */
    val scheduledStart: Boolean get() = false

    /**
     * Plays from [positionMs] (exactly, zero tolerance) so that this position is reached [inMs] from now
     * and playback runs at [rate] from there: the player seeks, prerolls and starts its clock at that
     * moment. If it isn't ready by then it starts as if it had started then (the position jumps ahead
     * accordingly), so what it plays still matches the moment. [paused] is false at once; [seeking] is
     * true until it landed. [onComplete] gets `true` once the position is set (the start may still lie
     * ahead), `false` when a newer seek, [load], [unload], [pause] or [release] replaced it.
     *
     * Players without [scheduledStart] seek to [positionMs] and [play] (not exact; the default).
     */
    fun startAt(positionMs: Double, inMs: Double, onComplete: ((Boolean) -> Unit)? = null) {
        seek(positionMs, onComplete)
        play()
    }

    /** Plays (as soon as there's data). Clears [ended]. */
    fun play()

    /** Pauses. */
    fun pause()

    /** True while not asked to play, or stopped on its own (the end, an error, an interruption by the system). */
    val paused: Boolean

    /**
     * The playback rate (1 = normal), always with the pitch kept (`audioTimePitchAlgorithm`,
     * `PlaybackParameters` with pitch 1, mpv's `audio-pitch-correction`). Positive and finite; the sync
     * engine only uses rates near 1 (±5 %).
     */
    var rate: Double

    // ---- Volume ---------------------------------------------------------------------------------

    /**
     * The player's linear gain: the listener's volume times the entry's `originalGainDb` (as a factor)
     * times the crossfade's step. 0 is silent. Values above [maxGain] are clamped by the player.
     */
    var gain: Double

    /** The highest [gain] this player can apply (1 where the platform can't amplify). */
    val maxGain: Double

    /** Muted: no sound whatever [gain] is (the player keeps playing). */
    var muted: Boolean

    // ---- State ----------------------------------------------------------------------------------

    /** The current position in the file (the web's `currentTime × 1000`); the start position before it's ready. */
    val positionMs: Double

    /** The file's duration, or `NaN` until known. */
    val durationMs: Double

    /** How far the player is with its source. */
    val readyState: ReadyState

    /** True while a [seek] runs. */
    val seeking: Boolean

    /** True after playback reached the end (it's then also [paused]); cleared by [play], [seek] and [load]. */
    val ended: Boolean

    /** Why the source can't be played, or null. Set together with [PlayerEvent.Error]; cleared by [load]. */
    val error: PlayerError?

    /** The parts of the file that are buffered, in order and not overlapping (empty when nothing is). */
    val buffered: List<TimeRange>

    /**
     * How long it takes from the position the player reports until that sound comes out of the speaker
     * or headphones (the audio output's latency: the device buffer, Bluetooth, …), ≥ 0; 0 when unknown.
     * What the listener hears now is [positionMs] − [outputLatencyMs], so the sync engine aims ahead by
     * this much. A change (another output route) sends [PlayerEvent.OutputLatencyChanged].
     */
    val outputLatencyMs: Double

    /** Releases the platform player and its resources. The player can't be used afterwards. */
    fun release()
}

/** Makes players; each call gives an independent one (e.g. the playing one and the preloading one). */
fun interface PlatformPlayerFactory {
    fun create(): PlatformPlayer
}

/** How far a player is with its source (the web's `readyState`, simplified). Compare with `>=`. */
enum class ReadyState {
    /** Nothing loaded, or still opening it: no duration, no position to seek to. */
    NONE,

    /** The metadata are known (duration, seekable) but there's not enough data to play right now (loading, buffering). */
    METADATA,

    /** Can play from the current position now (the web's `HAVE_FUTURE_DATA` and up). */
    READY,
}

/** Something a [PlatformPlayer] tells its listener; the details are read from the player itself. */
sealed class PlayerEvent {
    /** [PlatformPlayer.readyState] changed to [state] (e.g. the source opened, or buffering started or ended). */
    data class ReadyStateChanged(val state: ReadyState) : PlayerEvent()

    /** [PlatformPlayer.paused] changed to [paused]: by a call, at the end, or by the system (an interruption). */
    data class PausedChanged(val paused: Boolean) : PlayerEvent()

    /** Playback reached the end of the file. */
    data object Ended : PlayerEvent()

    /** The source can't be played ([PlatformPlayer.error]). */
    data class Error(val error: PlayerError) : PlayerEvent()

    /** [PlatformPlayer.outputLatencyMs] changed (another output route, e.g. Bluetooth headphones). */
    data class OutputLatencyChanged(val latencyMs: Double) : PlayerEvent()
}

/** Gets a [PlatformPlayer]'s events (on the player's thread). */
fun interface PlayerListener {
    fun onEvent(player: PlatformPlayer, event: PlayerEvent)
}

/**
 * Why a source can't be played. [httpStatus] is the server's answer when the player got one (a `403`
 * on a signed URL means "fetch new URLs"); [message] is for logs and never contains a URL's secrets.
 */
data class PlayerError(
    val kind: Kind,
    val httpStatus: Int? = null,
    val message: String = "",
) {
    enum class Kind {
        /** The connection failed or timed out. */
        NETWORK,

        /** The server answered with an error status ([httpStatus]). */
        HTTP,

        /** The file is missing or unreadable (a local copy). */
        FILE,

        /** The file's format or codec isn't supported, or decoding failed. */
        DECODE,

        /**
         * The audio output couldn't start (no audio device): says nothing about the file, so an original
         * isn't given up for it.
         */
        AUDIO_OUTPUT,

        /** Anything else. */
        OTHER,
    }
}

/** A range of the file, from [startMs] to [endMs]. */
data class TimeRange(val startMs: Double, val endMs: Double)

/**
 * Whether [positionMs] lies inside [ranges] with [aheadMs] (0.5 s, like the web) to spare after it:
 * a seek there measures the player's own latency; one outside also waits for the download.
 */
fun isBuffered(ranges: List<TimeRange>, positionMs: Double, aheadMs: Double = 500.0): Boolean =
    ranges.any { positionMs >= it.startMs && positionMs + aheadMs <= it.endMs }
