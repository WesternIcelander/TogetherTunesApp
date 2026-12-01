package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * One program output of a room as `GET /api/rooms/{id}/outputs` shows it to the owner and moderators
 * (`../plan/docs/api.md`, rooms; the web's `outputs.ts OutputRow`). Stream URLs and the RTMP key are capabilities:
 * never log them.
 */
@Serializable
data class OutputRow(
    val id: String,
    /** `rtmp`, `ts`, `hls` or `mp3`. */
    val kind: String,
    val enabled: Boolean = false,
    val serverEnabled: Boolean = true,
    val active: Boolean = false,
    val createdAt: Long = 0,
    /** `.ts` / HLS / MP3: the stream URL (by the room's slug, or by token in a private room). */
    val url: String? = null,
    /** `slug` or `token` (private rooms: the URL can be rotated). */
    val urlKind: String? = null,
    /** The same stream URL over plain HTTP, when the server has a plain-HTTP address. */
    val insecureUrl: String? = null,
    /** A private room's token URL used over plain HTTP: since when (epoch ms). */
    val tokenCleartextAt: Long? = null,
    /** RTMP, the owner only. */
    val rtmpUrl: String? = null,
    val hasRtmpKey: Boolean? = null,
    val rtmpKey: String? = null,
    val playbackUrl: String? = null,
    val rtmpAvailable: Boolean? = null,
    val status: PushStatus? = null,
    /** The owner only: why the server's auto turn-off turned it off. */
    val stopped: OutputStopped? = null,
)

/** An RTMP push's status (`GET …/outputs`). */
@Serializable
data class PushStatus(
    val state: String,
    val detail: String? = null,
    val failures: Int = 0,
    val since: Long = 0,
    val retryAt: Long? = null,
)

/**
 * Why the auto turn-off turned an output off: `not_playing` (the room hasn't been playing, paused or idle, for
 * [idleMinutes]); `idle` and `no_listeners` only on rows stopped by older servers.
 */
@Serializable
data class OutputStopped(val reason: String, val at: Long = 0, val idleMinutes: Int = 0)

/** `GET …/outputs`. */
@Serializable
data class OutputList(val items: List<OutputRow> = emptyList())

/**
 * The server switches behind a room's settings (`GET /api/rooms/{id}/server-switches`, owner and moderators): what
 * Manage Room greys out, forces or caps. Unknown keys are ignored; a missing switch counts as on.
 */
@Serializable
data class ServerSwitches(
    val outputs: OutputSwitches = OutputSwitches(),
    val guests: GuestSwitches = GuestSwitches(),
    val overlay: OverlaySwitches = OverlaySwitches(),
    val autoplay: AutoplayCaps = AutoplayCaps(),
)

/** The guests' capabilities on this server (`guests.enabled` off turns them all off). */
@Serializable
data class GuestSwitches(
    val enabled: Boolean = true,
    val canVote: Boolean = true,
    val canRequestLibrary: Boolean = true,
    val canUpload: Boolean = true,
    val canYoutube: Boolean = true,
)

/** The QR overlay on this server; [videoOverlay]: the room owner may re-encode videos with it (null: an older server). */
@Serializable
data class OverlaySwitches(val enabled: Boolean = true, val videoOverlay: Boolean? = null)

/** The server's caps on `autoplay.stopAfterMinutes` (normally, and while stream listeners count). */
@Serializable
data class AutoplayCaps(val maxStopAfterMinutes: Int? = null, val maxStopAfterMinutesWithListeners: Int? = null)

@Serializable
data class OutputSwitches(
    val forceAutoOff: Boolean = false,
    val maxAutoOffMinutes: Int? = null,
    val rtmp: Switch = Switch(),
    val ts: Switch = Switch(),
    val hls: Switch = Switch(),
    val mp3: Switch = Switch(),
) {
    /** Whether the server allows outputs of [kind] (unknown kinds: yes, as the web). */
    fun enabled(kind: String): Boolean = when (kind) {
        "rtmp" -> rtmp.enabled
        "ts" -> ts.enabled
        "hls" -> hls.enabled
        "mp3" -> mp3.enabled
        else -> true
    }
}

@Serializable
data class Switch(val enabled: Boolean = true)
