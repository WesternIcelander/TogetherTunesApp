package io.siggi.togethertunes.shared.sync

import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.room.RoomView
import kotlin.math.abs
import kotlin.math.log10

// Which file plays for an item, when an original is given up for `audio.m4a`, and when a video ↔
// audio-only switch crossfades: the rest of the web's `listensync.ts` (chooseSource, SeekGuard,
// SwitchGate; rooms.md#listen-mode, rooms.md#audio-only-switching, rooms.md#audio-only-rooms), with
// its constants (ListenSync.kt). SyncEngine uses them; a SourceResolver turns the choice into a
// MediaSource the platform player can open.

/**
 * The file the app plays for an item (the web's `Source`).
 *
 * @property url the item's URL for it, as the room state gives it (relative to the server)
 * @property gainDb the gain to apply (`originalGainDb` for an original; `audio.m4a`, `audio-only.m4a`
 *     and `mezz.mp4` are already loudness-normalised)
 * @property video played with its picture (`mezz.mp4`)
 * @property original the item's original (an audio upload's kept file), which may still be given up
 *     for `audio.m4a`
 * @property originalSkippedGainDb set when the item has a playable original but `audio.m4a` was chosen
 *     because the original's gain is above what the player can apply: the original's `originalGainDb`
 */
data class ChosenSource(
    val url: String,
    val gainDb: Double,
    val video: Boolean,
    val original: Boolean,
    val originalSkippedGainDb: Double? = null,
)

/**
 * The file to play for an item in listen mode, or null if it has none (not ready). The web's
 * `chooseSource`, with the same rules:
 *
 * - Audio items: the original when the server offers one (`originalUrl`: a playable upload without an
 *   audio trim), [canPlay] agrees with its type (no type: trust the server) and it wasn't given up
 *   ([avoidOriginal]); else `audio.m4a`. An original whose gain is above [maxGainDb] (a player that
 *   can't amplify, see [DIRECT_MAX_GAIN_DB]) plays `audio.m4a` too, marked with `originalSkippedGainDb`.
 * - Video items shown as audio (`presentAsAudio`): `audio.m4a`.
 * - Other video items: `mezz.mp4`, or `audio.m4a` in audio-only mode ([audioOnly]; then the video is
 *   never requested).
 * - Entries of an audio-only room (rooms.md#audio-only-rooms): the server sends their item without
 *   `videoUrl` and with `audioUrl` pointing at the audio-only file (`audio-only.m4a` for a video with an
 *   audio trim, else `audio.m4a`), so they play that whatever [audioOnly] says.
 */
fun chooseSource(
    item: RoomItem,
    canPlay: (mimeType: String) -> Boolean,
    avoidOriginal: Boolean,
    audioOnly: Boolean = false,
    maxGainDb: Double = Double.POSITIVE_INFINITY,
): ChosenSource? {
    val video = item.videoUrl
    if (item.kind == "video" && !item.presentAsAudio && video != null && !audioOnly) {
        return ChosenSource(video, 0.0, video = true, original = false)
    }
    var skipped: Double? = null
    val original = item.originalUrl
    if (item.kind == "audio" && !avoidOriginal && original != null && (item.originalType == null || canPlay(item.originalType))) {
        val gainDb = item.originalGainDb ?: 0.0
        if (!(gainDb > maxGainDb) || item.audioUrl == null) return ChosenSource(original, gainDb, video = false, original = true)
        skipped = gainDb
    }
    val audio = item.audioUrl ?: return null
    return ChosenSource(audio, 0.0, video = false, original = false, originalSkippedGainDb = skipped)
}

/** The highest gain in dB a player can apply, from its linear [maxGain] (1 → 0 dB). */
fun maxGainDbOf(maxGain: Double): Double =
    if (maxGain.isFinite() && maxGain > 0) 20 * log10(maxGain) else if (maxGain > 0) Double.POSITIVE_INFINITY else DIRECT_MAX_GAIN_DB

/**
 * Counts the hard seeks an original needed. [hardSeek] answers whether to seek once more (true) or give
 * the original up (false: [max] hard seeks within the last [windowMs] didn't hold it on the timeline,
 * typical for VBR MP3s without a seek table). [reset] on every re-anchor and every (re)load, since
 * those seeks are the timeline's, not the file's fault.
 */
class SeekGuard(private val max: Int = FALLBACK_SEEKS, private val windowMs: Double = FALLBACK_WINDOW_MS) {
    private var seeks = mutableListOf<Double>()

    fun reset() {
        seeks = mutableListOf()
    }

    fun hardSeek(now: Double): Boolean {
        seeks = seeks.filterTo(mutableListOf()) { now - it < windowMs }
        if (seeks.size >= max) return false
        seeks += now
        return true
    }
}

/**
 * Decides when a video ↔ audio-only switch crossfades (rooms.md#audio-only-switching): once the
 * incoming player's drift has stayed within [steadyMs] for [SWITCH_STEADY_TICKS] consecutive ticks
 * (counted at most every [SWITCH_TICK_SPACING_MS]), or, if it is playing at all, [SWITCH_TIMEOUT_MS]
 * after the switch began ([since]). Until then the outgoing player stays audible, so a slow or failing
 * load never leaves a gap.
 *
 * @param steadyMs the band that counts as in sync ([STEADY_MS]; [SEEK_MODE_MS] in seek mode)
 */
class SwitchGate(private val since: Double, private val steadyMs: Double = STEADY_MS) {
    private var steady = 0
    private var lastSteady = Double.NEGATIVE_INFINITY

    /**
     * One tick. [driftMs] is the incoming player's drift, or null while it isn't playing with data
     * (loading, seeking, buffering, paused). True: crossfade now.
     */
    fun sample(now: Double, driftMs: Double?): Boolean {
        if (driftMs == null) {
            steady = 0
            lastSteady = Double.NEGATIVE_INFINITY
            return false
        }
        if (abs(driftMs) <= steadyMs) {
            if (now - lastSteady >= SWITCH_TICK_SPACING_MS) {
                steady++
                lastSteady = now
            }
        } else {
            steady = 0
            lastSteady = Double.NEGATIVE_INFINITY
        }
        return steady >= SWITCH_STEADY_TICKS || now - since >= SWITCH_TIMEOUT_MS
    }
}

/**
 * What the [SyncEngine] knows when it asks for an entry's source: the listener's audio-only mode and
 * whether this item's original was given up this session.
 */
data class SourceChoice(val audioOnly: Boolean = false, val avoidOriginal: Boolean = false)

/**
 * The usual [SourceResolver]: [chooseSource] over the room state's URLs, turned into a [MediaSource] by
 * [media] (which makes the URL absolute and adds the bearer header, or swaps in a signed media URL or a
 * local copy; the listen controller provides it).
 *
 * @param canPlay whether the platform player can play a MIME type (the original's `originalType`)
 * @param maxGainDb the highest gain the player can apply ([maxGainDbOf] its `maxGain`); an original
 *     needing more plays `audio.m4a`
 */
class ChosenSourceResolver(
    private val canPlay: (mimeType: String) -> Boolean = { true },
    private val maxGainDb: Double = DIRECT_MAX_GAIN_DB,
    private val media: (item: RoomItem, source: ChosenSource) -> MediaSource?,
) : SourceResolver {
    /** Told when a player couldn't play a source [media] gave (e.g. a refused signed URL); null: nobody. */
    var onFailed: ((itemId: String, media: MediaSource, error: PlayerError) -> Unit)? = null

    override fun sourceFor(entryId: String, item: RoomItem, choice: SourceChoice): PlaySource? {
        val chosen = chooseSource(item, canPlay, choice.avoidOriginal, choice.audioOnly, maxGainDb) ?: return null
        val m = media(item, chosen) ?: return null
        return PlaySource(m, chosen.gainDb, chosen.original, chosen.originalSkippedGainDb)
    }

    override fun failed(entryId: String, itemId: String, source: PlaySource, error: PlayerError) {
        onFailed?.invoke(itemId, source.media, error)
    }
}

/**
 * The listener's video / audio-only toggle (rooms.md#audio-only-switching; the web's player bar menu
 * "Audio Only"): hidden in an audio-only room (the room's own setting decides, the UI says "Audio-only
 * room" instead), disabled in requests-only mode (nothing plays) and without a room.
 */
data class AudioOnlyToggle(val shown: Boolean, val enabled: Boolean, val checked: Boolean)

/** The [AudioOnlyToggle] for [room] (null: none), the listener's own [audioOnly] choice and [requestsOnly] mode. */
fun audioOnlyToggle(room: RoomView?, audioOnly: Boolean, requestsOnly: Boolean): AudioOnlyToggle =
    AudioOnlyToggle(
        shown = room?.settings?.audioOnly != true,
        enabled = room != null && !requestsOnly,
        checked = audioOnly,
    )
