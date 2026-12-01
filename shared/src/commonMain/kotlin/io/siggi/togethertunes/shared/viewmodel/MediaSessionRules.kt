package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.TimelineState
import kotlin.math.max
import kotlin.math.min

// System media controls (`mediasession.ts`, ui.md "System media controls"): what the app puts into the operating
// system's now-playing info and remote commands (Apple's MPNowPlayingInfoCenter / MPRemoteCommandCenter, Android's
// Media3 session, the desktop's MPRIS / SMTC), so the lock screen, the notification, Control Center, headphones and
// cars show the current song and their Play / Pause / Next act on the app.
//
// - Play / Pause: the listener's own mute (unmute / mute); the room never pauses from here.
// - Next: a skip through the normal room path, only for people who may skip (`canSkip`, never a vote-skip, not while
//   restricted); the server still enforces it.
// - Previous and seeking: never offered.
// - Only the player that is heard fills them (listen mode, this device holds the person's sound, the room running);
//   otherwise they are empty.
//
// Deviations from the web module: the artwork is one absolute URL (the platforms load it themselves; no `sizes`,
// which only the browser needs), positions are in ms, and [MediaSessionSync] calls a [MediaSessionTarget] instead of
// `navigator.mediaSession`.

/** What the system controls show for the current entry. */
data class SessionMetadata(
    val title: String,
    val artist: String,
    /** The item's album, else the room's name; empty in an alone room. */
    val album: String,
    /** The cover's absolute URL (`cover.jpg` needs no credentials); null: no artwork. */
    val artworkUrl: String? = null,
)

/** The position for the system's progress bar. */
data class SessionPosition(
    val durationMs: Double,
    /** 0..[durationMs], at the moment the plan was made. */
    val positionMs: Double,
    val playbackRate: Double = 1.0,
)

enum class SessionAction { PLAY, PAUSE, NEXT }

enum class SessionPlaybackState { NONE, PLAYING, PAUSED }

/** What the system controls should hold. */
data class SessionPlan(
    val metadata: SessionMetadata? = null,
    val playbackState: SessionPlaybackState = SessionPlaybackState.NONE,
    /** The actions to offer (every other one is off). */
    val actions: List<SessionAction> = emptyList(),
    /** Null: no position (nothing plays, or the duration isn't known). */
    val position: SessionPosition? = null,
    /** Changes when the position must be sent again (track change, pause, mute, resync), not every tick. */
    val positionKey: String = "",
) {
    /** Something shows (the controls are filled). */
    val active: Boolean get() = metadata != null

    /** Whether [action] is offered. */
    fun offers(action: SessionAction): Boolean = action in actions

    /** The plan without its position: equal while only the clock moved on. */
    fun withoutPosition(): SessionPlan = if (position == null) this else copy(position = null)

    companion object {
        val EMPTY = SessionPlan()
    }
}

/** What [MediaSessionRules.sessionPlan] needs. */
data class SessionInput(
    /** The room the frame follows (null: none). */
    val state: RoomState?,
    /** This player is heard (listen mode, holds the person's sound, the room running). */
    val heard: Boolean,
    /** The listener's own mute. */
    val muted: Boolean,
    /** The server's clock now (ms), for the position. */
    val serverNow: Double,
    /** Makes the cover's URL absolute (the server's base URL). */
    val absoluteUrl: (String) -> String = { it },
)

object MediaSessionRules {
    /** [url] as an absolute URL against [origin] (already absolute URLs stay as they are). */
    fun absoluteUrl(url: String, origin: String): String {
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(url)) return url
        if (url.startsWith("//")) return origin.replace(Regex("//.*$"), "") + url
        return origin.trimEnd('/') + (if (url.startsWith("/")) "" else "/") + url
    }

    /** The metadata for the current entry: title, artist (a show's name for episodes), album (else the room's name; none alone). */
    fun metadataFor(state: RoomState, absoluteUrl: (String) -> String = { it }): SessionMetadata? {
        val c = state.current ?: return null
        val item = c.item
        var artist = item.artist.orEmpty()
        if (artist.isEmpty()) item.show?.let { artist = it.name }
        val album = when {
            !item.album.isNullOrEmpty() -> item.album
            state.room.alone -> ""
            else -> state.room.name
        }
        val cover = item.coverUrl?.takeIf { it.isNotEmpty() }?.let(absoluteUrl)
        return SessionMetadata(title = item.title, artist = artist, album = album, artworkUrl = cover)
    }

    /** Whether the current entry is on the timeline (playing or paused), i.e. something plays here. */
    fun somethingPlays(state: RoomState?): Boolean {
        if (state == null) return false
        val c = state.current ?: return false
        val t = state.timeline
        return t.entryId == c.entryId && t.state != TimelineState.IDLE
    }

    /** Whether Next may be offered: people who may skip (never as a vote-skip), not while restricted. */
    fun offersNext(state: RoomState): Boolean {
        val you = state.room.you
        return you.canSkip && you.restriction == null
    }

    /** The timeline position (ms) at [now], clamped to the duration when known. */
    private fun positionMs(state: RoomState, now: Double): Double {
        val t = state.timeline
        var p = if (t.state == TimelineState.PLAYING) t.anchorPositionMs + (now - t.anchorServerMs) else t.anchorPositionMs.toDouble()
        p = max(0.0, p)
        val d = state.current?.item?.durationMs
        if (d != null && d > 0) p = min(p, d.toDouble())
        return p
    }

    /** What the system controls should hold now. */
    fun sessionPlan(input: SessionInput): SessionPlan {
        val s = input.state
        if (!input.heard || s == null || !somethingPlays(s)) return SessionPlan.EMPTY
        val metadata = metadataFor(s, input.absoluteUrl) ?: return SessionPlan.EMPTY
        val playing = s.timeline.state == TimelineState.PLAYING && !input.muted
        val actions = buildList {
            add(SessionAction.PLAY)
            add(SessionAction.PAUSE)
            if (offersNext(s)) add(SessionAction.NEXT)
        }
        val d = s.current?.item?.durationMs
        var position: SessionPosition? = null
        var positionKey = ""
        if (d != null && d > 0) {
            val t = s.timeline
            position = SessionPosition(durationMs = d.toDouble(), positionMs = positionMs(s, input.serverNow))
            positionKey = listOf(t.entryId, t.state, t.anchorServerMs, t.anchorPositionMs, d, if (playing) "p" else "s").joinToString("|")
        }
        return SessionPlan(
            metadata = metadata,
            playbackState = if (playing) SessionPlaybackState.PLAYING else SessionPlaybackState.PAUSED,
            actions = actions,
            position = position,
            positionKey = positionKey,
        )
    }
}

/** A platform's system media controls, as [MediaSessionSync] drives them. */
interface MediaSessionTarget {
    /** Null: cleared (nothing shows). */
    fun showMetadata(metadata: SessionMetadata?)

    fun showPlaybackState(state: SessionPlaybackState)

    /** The offered actions; every other command is off (previous and seeking always). */
    fun showActions(actions: List<SessionAction>)

    /** Null: no position. */
    fun showPosition(position: SessionPosition?)
}

/**
 * Keeps a [MediaSessionTarget] in line with the plans it is given (`MediaSessionSync` of `mediasession.ts`): the
 * metadata, the playback state, the actions and the position, each only when it changed.
 */
class MediaSessionSync(private val target: MediaSessionTarget) {
    private var metadata: SessionMetadata? = null
    private var metadataSet = false
    private var playbackState: SessionPlaybackState? = null
    private var actions: List<SessionAction>? = null
    private var positionKey: String? = null

    /** Applies [plan] (cheap when nothing changed). */
    fun apply(plan: SessionPlan) {
        if (!metadataSet || plan.metadata != metadata) {
            metadataSet = true
            metadata = plan.metadata
            target.showMetadata(plan.metadata)
        }
        if (plan.actions != actions) {
            actions = plan.actions
            target.showActions(plan.actions)
        }
        if (plan.playbackState != playbackState) {
            playbackState = plan.playbackState
            target.showPlaybackState(plan.playbackState)
        }
        if (plan.positionKey != positionKey) {
            positionKey = plan.positionKey
            target.showPosition(plan.position)
        }
    }
}
