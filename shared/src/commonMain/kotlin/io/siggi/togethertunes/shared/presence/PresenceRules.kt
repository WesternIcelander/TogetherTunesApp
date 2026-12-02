package io.siggi.togethertunes.shared.presence

import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.alone.LOCAL_ALONE_ROOM_ID
import io.siggi.togethertunes.shared.api.model.Presence
import io.siggi.togethertunes.shared.upload.platformSha256
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// What the Discord status shows (PLAN.md A9, Siggi, 2026-11-29): what the listener hears, as media ("Listening to" /
// "Watching"), never as a game. Title, artist (or the show and episode), a progress bar and the artwork; never the
// room's name, links, buttons or the server's name. In a room with others, how many people are in it (Discord's
// party size, "(3)"; Siggi, 2026-12-02), under an opaque party id, never the room's name, slug or id.

/**
 * Discord's `party`: [size] people are in the room (sent as `[size, 0]`, no maximum shown), and [id] groups the
 * people in the same room on the same server (an opaque hash, [PresenceRules.partyId]).
 */
data class PresenceParty(val id: String, val size: Int)

/** One status as Discord's `SET_ACTIVITY` takes it (already trimmed to Discord's limits). */
data class PresenceActivity(
    /** [PresenceRules.LISTENING] or [PresenceRules.WATCHING]. */
    val type: Int,
    /** The title. */
    val details: String,
    /** The artist, or the show and episode; null: none. */
    val state: String? = null,
    /** When position 0 was (wall clock, epoch ms). */
    val startMs: Long,
    /** When the item ends (wall clock, epoch ms); null when the duration isn't known. */
    val endMs: Long? = null,
    /** The public cover URL, or the application's `icon` asset. */
    val largeImage: String = PresenceRules.ICON_ASSET,
    /** The album; null: none. */
    val largeText: String? = null,
    /** How many are in the room (2 or more); null: alone, or only this user. */
    val party: PresenceParty? = null,
) {
    /**
     * The same status as [other], apart from the progress bar moving by up to [PresenceRules.SEEK_MS] (clock sync
     * jitter): only a jump over that is a seek that needs an update.
     */
    fun sameAs(other: PresenceActivity?): Boolean {
        if (other == null) return false
        if (copy(startMs = 0, endMs = null) != other.copy(startMs = 0, endMs = null)) return false
        if ((endMs == null) != (other.endMs == null)) return false
        return abs(startMs - other.startMs) <= PresenceRules.SEEK_MS && abs((endMs ?: 0) - (other.endMs ?: 0)) <= PresenceRules.SEEK_MS
    }

    /** The `activity` object of `SET_ACTIVITY`. */
    fun toJson(): JsonObject = buildJsonObject {
        put("type", type)
        // 2 = details: the member list shows the title rather than the application's name.
        put("status_display_type", 2)
        put("details", details)
        state?.let { put("state", it) }
        put("timestamps", buildJsonObject {
            put("start", startMs)
            endMs?.let { put("end", it) }
        })
        put("assets", buildJsonObject {
            put("large_image", largeImage)
            largeText?.let { put("large_text", it) }
        })
        party?.let { p ->
            put("party", buildJsonObject {
                put("id", p.id)
                put("size", buildJsonArray {
                    add(p.size)
                    // 0: Discord shows no maximum.
                    add(0)
                })
            })
        }
    }
}

/** What [PresenceRules.activity] needs, from the frame. */
data class PresenceInput(
    /** The room the frame follows (null: none). */
    val state: RoomState?,
    /** This device's player is heard (listen mode, holds the person's sound, the room running). */
    val heard: Boolean,
    /** The listener's own mute (the media controls' pause). */
    val muted: Boolean,
    /** The current item's video is shown (a video item, not audio-only, in listen mode). */
    val videoShown: Boolean,
    /** The server's clock now (ms), for the position. */
    val serverNow: Double,
    /** The wall clock now (epoch ms), which Discord draws the progress bar against. */
    val wallNow: Double,
    /** Makes a server path absolute (the server's base URL). */
    val absoluteUrl: (String) -> String,
)

object PresenceRules {
    /** Activity type 2: "Listening to". */
    const val LISTENING = 2

    /** Activity type 3: "Watching". */
    const val WATCHING = 3

    /** The application's art asset shown when there's no public cover. */
    const val ICON_ASSET = "icon" // not-ui

    /** A position change over this is a seek (ms). */
    const val SEEK_MS = 2_000L

    /** Discord's text limits (characters). */
    const val MIN_TEXT = 2
    const val MAX_TEXT = 128

    /** Discord's limit for an image URL. */
    const val MAX_IMAGE_URL = 256

    /** The status for [input], or null when it should be cleared (nothing heard, paused, idle or muted). */
    fun activity(input: PresenceInput): PresenceActivity? {
        val s = input.state ?: return null
        if (!input.heard || input.muted) return null
        val c = s.current ?: return null
        val t = s.timeline
        if (t.entryId != c.entryId || t.state != TimelineState.PLAYING) return null
        val item = c.item
        val title = text(item.title) ?: return null
        val type = if (input.videoShown && item.mediaType != MediaType.MUSIC_VIDEO && item.mediaType != MediaType.AUDIO) WATCHING else LISTENING
        val show = item.show
        val subtitle = when {
            !item.artist.isNullOrBlank() -> item.artist
            show != null -> showText(show.name, show.season, show.episode)
            else -> null
        }
        val duration = item.durationMs?.takeIf { it > 0 }
        var position = max(0.0, t.anchorPositionMs + (input.serverNow - t.anchorServerMs))
        if (duration != null) position = min(position, duration.toDouble())
        val start = (input.wallNow - position).roundToLong()
        val cover = coverUrl(item.coverUrl, input.absoluteUrl)
        return PresenceActivity(
            type = type,
            details = title,
            state = subtitle?.let(::text),
            startMs = start,
            endMs = duration?.let { start + it },
            largeImage = cover ?: ICON_ASSET,
            largeText = item.album?.let(::text),
            party = party(s, input.absoluteUrl),
        )
    }

    /**
     * The party for [s]: the room's listener count when it is 2 or more (in a room with others), else null (alone
     * mode, or only this user in the room).
     */
    fun party(s: RoomState, absoluteUrl: (String) -> String): PresenceParty? {
        val room = s.room
        if (room.alone || room.id.isEmpty() || room.id == LOCAL_ALONE_ROOM_ID) return null
        val n = listeners(s.presence)
        if (n < 2) return null
        return PresenceParty(partyId(absoluteUrl(""), room.id), n)
    }

    /**
     * Everyone in the room, as the room list counts them (`GET /api/rooms`' `listeners`, which the sidebar shows):
     * people listening, people in remote mode and anonymous connections, this user included.
     */
    fun listeners(p: Presence): Int = p.listening + p.remote + p.anonymous

    /**
     * The party id for room [roomId] on the server at [serverUrl]: a SHA-256 of both in hex (64 characters, within
     * Discord's 2–128), stable, so the same room on the same server groups together, and opaque: the room's id,
     * slug or name can't be read from it.
     */
    fun partyId(serverUrl: String, roomId: String): String {
        val digest = platformSha256(("togethertunes-party\n" + serverUrl.trimEnd('/') + "\n" + roomId).encodeToByteArray()) // not-ui
        val hex = "0123456789abcdef" // not-ui
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            out.append(hex[v ushr 4]).append(hex[v and 0xf])
        }
        return out.toString()
    }

    /** "Show · S2 E5" ("Show · E5" without a season). */
    fun showText(name: String, season: Int?, episode: Int): String =
        name + " · " + (if (season != null) "S$season " else "") + "E$episode"

    /**
     * [raw] within Discord's limits: trimmed of spaces, cut to [MAX_TEXT] characters with "…" (never inside a
     * surrogate pair), and a single character padded (Discord wants at least [MIN_TEXT]); null when empty.
     */
    fun text(raw: String?): String? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return null
        if (s.length > MAX_TEXT) {
            var cut = MAX_TEXT - 1
            if (s[cut - 1].isHighSurrogate()) cut--
            return s.substring(0, cut).trimEnd() + "…"
        }
        // A blank Braille pattern: Discord trims ordinary spaces before it counts.
        if (s.length < MIN_TEXT) return s + "⠀"
        return s
    }

    /**
     * The cover as a public absolute URL Discord can fetch, or null: only for an `https://` server that isn't a
     * loopback or private address, and never with a query (no `sig=`; `cover.jpg` needs no credentials).
     */
    fun coverUrl(coverPath: String?, absoluteUrl: (String) -> String): String? {
        val path = coverPath?.substringBefore('?')?.substringBefore('#')?.takeIf { it.isNotEmpty() } ?: return null
        val url = absoluteUrl(path).substringBefore('?').substringBefore('#')
        if (!url.startsWith("https://", ignoreCase = true)) return null
        if (url.length > MAX_IMAGE_URL) return null
        val authority = url.substring("https://".length).substringBefore('/')
        if (authority.contains('@')) return null
        return if (publicHost(hostOf(authority))) url else null
    }

    /** The host of an authority (`host:port`, `[v6]:port`), lower case. */
    private fun hostOf(authority: String): String =
        if (authority.startsWith("[")) authority.substring(1).substringBefore(']').lowercase()
        else authority.substringBefore(':').lowercase()

    /** Whether [host] may be public: not localhost, `.local`, or a loopback, private or link-local address. */
    fun publicHost(host: String): Boolean {
        val h = host.trimEnd('.').lowercase()
        if (h.isEmpty()) return false
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".lan") || h.endsWith(".home.arpa")) return false
        ipv4(h)?.let { return publicIpv4(it) }
        if (h.contains(':')) return publicIpv6(h)
        // A single label (no dot) is a local name.
        return h.contains('.')
    }

    private fun ipv4(h: String): IntArray? {
        val parts = h.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for ((i, p) in parts.withIndex()) {
            if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return null
            out[i] = p.toInt().takeIf { it in 0..255 } ?: return null
        }
        return out
    }

    private fun publicIpv4(a: IntArray): Boolean = when {
        a[0] == 0 || a[0] == 10 || a[0] == 127 -> false
        a[0] == 169 && a[1] == 254 -> false
        a[0] == 172 && a[1] in 16..31 -> false
        a[0] == 192 && a[1] == 168 -> false
        a[0] == 100 && a[1] in 64..127 -> false // carrier-grade NAT
        else -> true
    }

    private fun publicIpv6(h: String): Boolean {
        val addr = h.substringBefore('%')
        if (addr == "::1" || addr == "::") return false
        // An IPv4-mapped address: by its IPv4 part.
        if (addr.startsWith("::ffff:")) ipv4(addr.removePrefix("::ffff:"))?.let { return publicIpv4(it) }
        val first = addr.substringBefore(':').ifEmpty { "0" }.toIntOrNull(16) ?: return false
        return when {
            first and 0xfe00 == 0xfc00 -> false // unique local fc00::/7
            first and 0xffc0 == 0xfe80 -> false // link-local fe80::/10
            else -> true
        }
    }
}
