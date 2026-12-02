package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.sync.SyncDebug
import kotlin.math.abs
import kotlin.math.floor

/**
 * What the [ListenController] is doing, for the debug overlay (the web's `togetherTunesPlayer.debug()`
 * plus the clock): never contains a token or a signed URL's `sig` ([source] is only a file name).
 *
 * @property offsetMs the clock sync's offset (server − client), null until the first round
 * @property rttMs the round-trip time of the last accepted round
 * @property driftMs what is heard minus where the timeline is (+: ahead)
 * @property rate the playing player's rate
 * @property seekLeadMs the playing player's learnt seek lead
 * @property outputLatencyMs the playing player's output latency
 * @property source the playing file's name, e.g. `mezz.mp4` or `original (original, +3.0 dB)`
 * @property engine the sync engine's full state
 * @property cache the current entry and the pre-cache window as they are on the device ([PlaybackCache.status]):
 *     "local", "partial n %" or "stream" each; empty without a playback cache
 */
data class ListenDebug(
    val connected: Boolean,
    val mode: RoomMode,
    val soundHolder: SoundHolder,
    val loadsMedia: Boolean,
    val offsetMs: Double?,
    val rttMs: Double?,
    val driftMs: Double?,
    val rate: Double?,
    val seekLeadMs: Double?,
    val outputLatencyMs: Double?,
    val source: String?,
    val lastError: String?,
    val engine: SyncDebug,
    val cache: List<EntryCacheStatus> = emptyList(),
) {
    /** The overlay's lines (debug scaffolding, English only). */
    fun lines(): List<String> {
        val out = mutableListOf<String>()
        out += (if (connected) "Connected" else "Not connected") + " · " +
            (if (mode == RoomMode.REMOTE) "requests-only" else "listen") + " · sound " + soundHolder.wire
        out += if (offsetMs != null) {
            "Clock offset " + formatFixed(offsetMs, 1, signed = true) + " ms · RTT " + formatFixed(rttMs ?: 0.0, 1) + " ms"
        } else {
            "Clock not synced yet"
        }
        if (source == null) {
            out += if (loadsMedia) "Nothing playing" else "No media loaded"
        } else {
            out += "Source " + source + (if (engine.switching != null) " (switching)" else "")
            out += "Drift " + (driftMs?.let { formatFixed(it, 1, signed = true) + " ms" } ?: "–") +
                " · rate " + (rate?.let { formatFixed(it, 3) } ?: "–") +
                " · seek lead " + (seekLeadMs?.let { formatFixed(it, 0) + " ms" } ?: "–")
            out += "Output latency " + formatFixed(outputLatencyMs ?: 0.0, 0) + " ms · " +
                (engine.player?.lastAction ?: "") + " · seeks " + (engine.player?.seeks ?: 0)
        }
        for (c in cache) out += c.line
        if (lastError != null) out += "Error: $lastError"
        return out
    }
}

/** [x] with [decimals] digits after the point (half away from zero), a `+` in front of positives when [signed]. */
internal fun formatFixed(x: Double, decimals: Int, signed: Boolean = false): String {
    if (!x.isFinite()) return x.toString()
    var scale = 1L
    repeat(decimals) { scale *= 10 }
    val r = floor(abs(x) * scale + 0.5).toLong()
    val whole = r / scale
    val frac = (r % scale).toString().padStart(decimals, '0')
    val sign = when {
        r == 0L -> ""
        x < 0 -> "-"
        signed -> "+"
        else -> ""
    }
    return sign + whole + (if (decimals > 0) ".$frac" else "")
}
