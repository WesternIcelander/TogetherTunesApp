package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * A room as the REST API shows it (`GET /api/rooms`, `GET /api/rooms/{idOrSlug}`, `POST`/`PATCH`):
 * `{id, slug, name, owner, visibility, controlMode, settings, createdAt, you, alone?, listeners?}`.
 */
@Serializable
data class Room(
    val id: String,
    val slug: String,
    val name: String,
    val owner: Actor,
    /** `public`, `unlisted` or `private`. */
    val visibility: String,
    /** `owner`, `request`, `vote` or `open`. */
    val controlMode: String,
    val settings: RoomSettings = RoomSettings(),
    val createdAt: Long = 0,
    val you: RoomYou = RoomYou(),
    /** The user's own alone room. */
    val alone: Boolean = false,
    /** `GET /api/rooms` only: everyone in it right now. */
    val listeners: Int? = null,
    /** `PATCH` only: settings the server changed on top of the patch (e.g. `libraryRequests`). */
    val adjusted: List<String> = emptyList(),
)

/** The caller in a room (REST form). */
@Serializable
data class RoomYou(
    /** The effective room role: `owner`, `moderator`, `member`, `banned`; absent for none. */
    val role: String? = null,
    val canEdit: Boolean = false,
    val canDelete: Boolean = false,
    val canModerate: Boolean = false,
    val restriction: RoomRestriction? = null,
)

/** A ban or timeout of the caller in a room: read-only there. */
@Serializable
data class RoomRestriction(
    /** `ban` or `timeout`. */
    val kind: String,
    /** When a timeout ends (epoch ms). */
    val until: Long? = null,
)

object RoomRole {
    const val OWNER = "owner"
    const val MODERATOR = "moderator"
    const val MEMBER = "member"
    const val BANNED = "banned"
}

object ControlMode {
    const val OWNER = "owner"
    const val REQUEST = "request"
    const val VOTE = "vote"
    const val OPEN = "open"
}

/**
 * The room settings (`rooms.md#room-settings-settings_json`). The server always sends every
 * setting; the defaults here are the server's, used only when one is missing.
 */
@Serializable
data class RoomSettings(
    val libraryRequests: Boolean = true,
    val uploadRequests: Boolean = true,
    val requestsPerActor: Int = 3,
    val allowDownvotes: Boolean = false,
    val voteSkipThreshold: VoteSkipThreshold = VoteSkipThreshold(0.5),
    val noRepeatWindow: Int = 10,
    val transitionCard: Boolean = false,
    val gapMs: Long = 0,
    val audioOnly: Boolean = false,
    val requestsOnly: Boolean = false,
    val guests: GuestSettings = GuestSettings(),
    val overlay: OverlaySettings = OverlaySettings(),
    val outputs: OutputSettings = OutputSettings(),
    val autoplay: AutoplaySettings = AutoplaySettings(),
    val estimatedDelayMs: EstimatedDelays = EstimatedDelays(),
)

@Serializable
data class GuestSettings(
    val canVote: Boolean = true,
    val canRequestLibrary: Boolean = true,
    val canUpload: Boolean = false,
    val canYoutube: Boolean = false,
)

@Serializable
data class OverlaySettings(
    /** `off`, `always` or `idleOnly`. */
    val mode: String = "off",
    /** `br`, `bl`, `tr` or `tl`. */
    val corner: String = "br",
    val heightPct: Int = 22,
    val margin: Int = 3,
)

@Serializable
data class OutputSettings(
    val rtmp: RtmpOutputSettings = RtmpOutputSettings(),
    val autoOff: Boolean = true,
    val autoOffMinutes: Int = 10,
    val ts: TsOutputSettings = TsOutputSettings(),
)

@Serializable
data class RtmpOutputSettings(
    /** `""`: none. */
    val playbackUrl: String = "",
)

@Serializable
data class TsOutputSettings(
    /** `next` or `latest`. */
    val join: String = "next",
)

@Serializable
data class AutoplaySettings(
    /** `owner`, `moderators` or `members`. */
    val selectors: String = "owner",
    val upcoming: Int = 5,
    /** `random` or `turns`. */
    val mix: String = "random",
    val recentPct: Int = 50,
    /** `first` or `alternate`. */
    val requestsFirst: String = "first",
    val stopAfterMinutes: Int = 120,
    val pullListenersCount: Boolean = false,
)

@Serializable
data class EstimatedDelays(
    val rtmp: Long = 5000,
    val ts: Long = 2000,
    val hls: Long = 8000,
    val mp3: Long = 3000,
)

/**
 * `voteSkipThreshold`: a fraction in (0, 1], or `"off"` on the wire ([fraction] `null`).
 */
@Serializable(with = VoteSkipThresholdSerializer::class)
data class VoteSkipThreshold(val fraction: Double?) {
    val isOff: Boolean get() = fraction == null

    companion object {
        val OFF = VoteSkipThreshold(null)
    }
}

internal object VoteSkipThresholdSerializer : KSerializer<VoteSkipThreshold> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("io.siggi.togethertunes.VoteSkipThreshold", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): VoteSkipThreshold {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            val primitive = element as? JsonPrimitive ?: return VoteSkipThreshold.OFF
            if (primitive.isString) return primitive.content.toDoubleOrNull()?.let(::VoteSkipThreshold) ?: VoteSkipThreshold.OFF
            return VoteSkipThreshold(primitive.doubleOrNull)
        }
        val text = decoder.decodeString()
        return VoteSkipThreshold(text.toDoubleOrNull())
    }

    override fun serialize(encoder: Encoder, value: VoteSkipThreshold) {
        val fraction = value.fraction
        if (encoder is JsonEncoder) {
            encoder.encodeJsonElement(if (fraction == null) JsonPrimitive("off") else JsonPrimitive(fraction))
        } else {
            encoder.encodeString(fraction?.toString() ?: "off")
        }
    }
}
