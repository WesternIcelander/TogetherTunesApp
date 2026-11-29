package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.Serializable

/**
 * A room's full state, as the room socket's `state` message carries it (`api.md`, "As implemented":
 * `state` shape). The deltas ([ServerMessage.Timeline], [ServerMessage.Queue], [ServerMessage.Presence],
 * [ServerMessage.OutputStatus]) change parts of it.
 */
@Serializable
data class RoomState(
    /** Consecutive per change; a delta with `version + 1` applies to this state. */
    val version: Long,
    val room: RoomInfo,
    val timeline: Timeline,
    /** Absent while idle. */
    val current: CurrentEntry? = null,
    /** In play order. */
    val queue: List<WaitingEntry> = emptyList(),
    /** Oldest first. */
    val suggestions: List<WaitingEntry> = emptyList(),
    /** The last 20, latest first. */
    val history: List<RoomHistoryEntry> = emptyList(),
    /** Vote mode with vote-skip on. */
    val skipVotes: SkipVotes? = null,
    val presence: Presence = Presence(),
    /** The room's active outputs, in the order rtmp, ts, hls, mp3. */
    val outputs: List<OutputView> = emptyList(),
)

/** `state.room`: the room as the socket shows it. */
@Serializable
data class RoomInfo(
    val id: String,
    val slug: String = "",
    val name: String,
    val visibility: String = "",
    val controlMode: String,
    val ownerId: String = "",
    val settings: RoomSettings = RoomSettings(),
    /** The user's alone room. */
    val alone: Boolean = false,
    /** Alone room only: the room the user is in while the alone state is saved. */
    val awayInRoomId: String? = null,
    /** Autoplay stopped topping up because nobody was in the room. */
    val autoplayStopped: AutoplayStopped? = null,
    val you: RoomStateYou = RoomStateYou(),
)

/** `state.room.you`: what this socket may do in the room. */
@Serializable
data class RoomStateYou(
    val role: String? = null,
    val identified: Boolean = false,
    val canVote: Boolean = false,
    val canRequest: Boolean = false,
    /** May request items by id (library search, the history's Add to Queue). */
    val canRequestLibrary: Boolean = false,
    val canUpload: Boolean = false,
    val canYoutube: Boolean = false,
    val canSkip: Boolean = false,
    val canModerate: Boolean = false,
    /** Only while autoplay is stopped. */
    val canResumeAutoplay: Boolean = false,
    val restriction: RoomRestriction? = null,
)

@Serializable
data class AutoplayStopped(
    val at: Long,
    /** `nobody`. */
    val reason: String = "",
    val minutes: Int = 0,
)

/** The room timeline: where the current entry is at [anchorServerMs] (server clock). */
@Serializable
data class Timeline(
    /** [TimelineState]; unknown states are treated like `paused`. */
    val state: String,
    val entryId: String? = null,
    val anchorServerMs: Long = 0,
    val anchorPositionMs: Long = 0,
)

object TimelineState {
    const val IDLE = "idle"
    const val PLAYING = "playing"
    const val PAUSED = "paused"
}

/**
 * An item as room messages carry it: the media URLs (relative, versioned) only once it is ready;
 * `originalUrl`/`originalGainDb`/`originalType` for audio uploads with a playable original.
 */
@Serializable
data class RoomItem(
    val id: String,
    val kind: String? = null,
    val presentAsAudio: Boolean = false,
    val mediaType: String? = null,
    val show: ShowInfo? = null,
    val title: String = "",
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long? = null,
    val status: String? = null,
    val source: String? = null,
    val coverUrl: String? = null,
    val audioUrl: String? = null,
    val videoUrl: String? = null,
    val originalUrl: String? = null,
    val originalGainDb: Double? = null,
    /** The original's MIME type. */
    val originalType: String? = null,
)

/** The entry that is playing (or paused). */
@Serializable
data class CurrentEntry(
    val entryId: String,
    /** [EntryStatus]. */
    val status: String = EntryStatus.READY,
    val item: RoomItem,
    val addedBy: Actor? = null,
    val addedAt: Long = 0,
    /** `manual` or `autoplay`. */
    val section: String? = null,
    /** Plays audio-only: [item] then has no `videoUrl`. */
    val audioOnly: Boolean = false,
    /** The QR overlay decision: `off`, `cards` or `video`. */
    val overlay: String? = null,
)

/** A queued entry or suggestion. */
@Serializable
data class WaitingEntry(
    val entryId: String,
    val status: String = EntryStatus.READY,
    val item: RoomItem,
    val addedBy: Actor? = null,
    val addedAt: Long = 0,
    /** [QueueSection]. */
    val section: String = QueueSection.MANUAL,
    val votes: Int = 0,
    val pinned: Boolean = false,
    val yourVote: Int = 0,
    val audioOnly: Boolean = false,
)

object EntryStatus {
    const val READY = "ready"
    const val PROCESSING = "processing"
    const val FAILED = "failed"
    const val PURGED = "purged"
}

object QueueSection {
    /** Requests. */
    const val MANUAL = "manual"
    /** From Playlist. */
    const val AUTOPLAY = "autoplay"
}

/** An entry of the room state's short history. */
@Serializable
data class RoomHistoryEntry(
    val entryId: String,
    /** `played` or `skipped`. */
    val state: String,
    val item: RoomItem,
    val addedBy: Actor? = null,
    val via: String? = null,
    val playedAt: Long = 0,
)

@Serializable
data class SkipVotes(
    val entryId: String,
    val votes: Int = 0,
    val needed: Int = 0,
)

@Serializable
data class Presence(
    val listening: Int = 0,
    val remote: Int = 0,
    val anonymous: Int = 0,
    /** The identified people present, in the order they came. */
    val people: List<PresentPerson> = emptyList(),
)

@Serializable
data class PresentPerson(
    val actor: Actor,
    /** `listen` or `remote`. */
    val mode: String = "listen",
)

/** An active program output. */
@Serializable
data class OutputView(
    /** `rtmp`, `ts`, `hls` or `mp3`. */
    val kind: String,
    /** RTMP `connecting`/`connected`/`retrying`/`error`; others `ready` (MP3 may be `error`). */
    val status: String? = null,
    val estimatedDelayMs: Long? = null,
    /** Owner and moderators only. */
    val detail: String? = null,
)

/** What an item's ingest is doing (`ingest` message). */
@Serializable
data class IngestStatus(
    /** `queued`, `running` or `failed` (empty when a newer server left it out). */
    val state: String = "",
    val kind: String? = null,
    /** 1-based place in the whole ingest queue (queued). */
    val position: Int? = null,
    /** `download`, `encode` or `finish` (running). */
    val step: String? = null,
    /** The step's own progress, 0..1. */
    val progress: Double? = null,
    /** Failed: a short reason. */
    val error: String? = null,
)

/** A request owners and moderators are told about (`request.new`). */
@Serializable
data class NewRequest(
    val entryId: String,
    val item: RoomItem,
    val by: Actor? = null,
    val via: String = "",
)
