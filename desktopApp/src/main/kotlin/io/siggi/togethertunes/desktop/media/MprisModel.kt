package io.siggi.togethertunes.desktop.media

import io.siggi.togethertunes.shared.viewmodel.SessionAction
import io.siggi.togethertunes.shared.viewmodel.SessionMetadata
import io.siggi.togethertunes.shared.viewmodel.SessionPlaybackState
import io.siggi.togethertunes.shared.viewmodel.SessionPosition
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.Variant
import kotlin.math.max
import kotlin.math.min

/**
 * What the MPRIS service (`org.mpris.MediaPlayer2` and `.Player`) reports, made from the plans of
 * `MediaSessionRules` (the `mediasession.ts` rules): no D-Bus here, so it is tested on its own.
 *
 * - `PlaybackStatus`: Playing / Paused, Stopped while nothing shows.
 * - `CanPlay` / `CanPause` / `CanGoNext` by the plan's actions (Play / Pause are the listener's mute, Next only with
 *   `canSkip`); `CanGoPrevious` and `CanSeek` never; `CanControl` always (MPRIS clients hide the player otherwise).
 * - `Metadata`: `mpris:trackid` (a new path whenever the shown entry changes), `xesam:title`, `xesam:artist`,
 *   `xesam:album`, `mpris:artUrl` and `mpris:length` (µs, when the duration is known).
 * - `Position` (µs) moves on by the clock while playing, from the plan's position.
 *
 * Thread-safe: the plans arrive on the UI thread, D-Bus reads come from the connection's threads.
 */
internal class MprisModel(private val nanoClock: () -> Long = System::nanoTime) {
    private var metadata: SessionMetadata? = null
    private var playbackState = SessionPlaybackState.NONE
    private var actions: List<SessionAction> = emptyList()
    private var position: SessionPosition? = null
    private var positionAtNanos = 0L
    private var track = 0
    private var positionTrack = -1

    /** Sets the shown entry; returns the changed `Player` property names. */
    @Synchronized
    fun setMetadata(m: SessionMetadata?): Set<String> {
        if (m == metadata) return emptySet()
        metadata = m
        if (m != null) track++
        return setOf(METADATA)
    }

    @Synchronized
    fun setPlaybackState(state: SessionPlaybackState): Set<String> {
        if (state == playbackState) return emptySet()
        playbackState = state
        return setOf(PLAYBACK_STATUS)
    }

    @Synchronized
    fun setActions(a: List<SessionAction>): Set<String> {
        val before = canFlags()
        actions = a
        val after = canFlags()
        return after.keys.filter { before[it] != after[it] }.toSet()
    }

    /**
     * Sets the position. Returns the changed property names (`Metadata` when the length changed) and whether MPRIS
     * clients should be told by a `Seeked` signal: a new position for the same entry (a seek, a pause, a mute);
     * a new entry starts at its own position without one.
     */
    @Synchronized
    fun setPosition(p: SessionPosition?): PositionChange {
        val lengthBefore = lengthUs()
        position = p
        positionAtNanos = nanoClock()
        val changed = if (lengthUs() != lengthBefore) setOf(METADATA) else emptySet()
        val seeked = p != null && metadata != null && positionTrack == track
        if (p != null) positionTrack = track
        return PositionChange(changed, seeked)
    }

    data class PositionChange(val changed: Set<String>, val seeked: Boolean)

    /** `PlaybackStatus`. */
    @Synchronized
    fun playbackStatus(): String = when {
        metadata == null || playbackState == SessionPlaybackState.NONE -> "Stopped"
        playbackState == SessionPlaybackState.PLAYING -> "Playing"
        else -> "Paused"
    }

    /** The current track's object path (`NoTrack` while nothing shows). */
    @Synchronized
    fun trackId(): DBusPath = if (metadata == null) DBusPath(NO_TRACK) else DBusPath("$TRACK_PREFIX$track")

    /** `mpris:length` in µs, null while unknown. */
    @Synchronized
    fun lengthUs(): Long? = position?.durationMs?.takeIf { it > 0 }?.let { (it * 1000).toLong() }

    /** `Position` in µs now (moves on while playing, clamped to the length). */
    @Synchronized
    fun positionUs(): Long {
        val p = position ?: return 0L
        var ms = p.positionMs
        if (playbackStatus() == "Playing") ms += (nanoClock() - positionAtNanos) / 1_000_000.0 * p.playbackRate
        ms = max(0.0, ms)
        if (p.durationMs > 0) ms = min(ms, p.durationMs)
        return (ms * 1000).toLong()
    }

    /** `Metadata` (`a{sv}`). */
    @Synchronized
    fun metadataMap(): Map<String, Variant<*>> {
        val m = metadata ?: return linkedMapOf("mpris:trackid" to Variant(trackId()))
        val out = linkedMapOf<String, Variant<*>>(
            "mpris:trackid" to Variant(trackId()),
            "xesam:title" to Variant(m.title),
        )
        if (m.artist.isNotEmpty()) out["xesam:artist"] = Variant(listOf(m.artist), "as")
        if (m.album.isNotEmpty()) out["xesam:album"] = Variant(m.album)
        m.artworkUrl?.let { out["mpris:artUrl"] = Variant(it) }
        lengthUs()?.let { out["mpris:length"] = Variant(it) }
        return out
    }

    /** Whether [action] is offered now (the handlers check again before acting). */
    @Synchronized
    fun offers(action: SessionAction): Boolean = metadata != null && action in actions

    private fun canFlags(): Map<String, Boolean> = mapOf(
        CAN_PLAY to (SessionAction.PLAY in actions),
        CAN_PAUSE to (SessionAction.PAUSE in actions),
        CAN_GO_NEXT to (SessionAction.NEXT in actions),
    )

    /** One `Player` property, as a variant of its MPRIS type; null: no such property. */
    @Synchronized
    fun playerProperty(name: String): Variant<*>? = when (name) {
        PLAYBACK_STATUS -> Variant(playbackStatus())
        RATE, MINIMUM_RATE, MAXIMUM_RATE -> Variant(1.0)
        METADATA -> Variant(metadataMap(), "a{sv}")
        VOLUME -> Variant(1.0)
        POSITION -> Variant(positionUs())
        CAN_GO_NEXT -> Variant(SessionAction.NEXT in actions)
        CAN_GO_PREVIOUS -> Variant(false)
        CAN_PLAY -> Variant(SessionAction.PLAY in actions)
        CAN_PAUSE -> Variant(SessionAction.PAUSE in actions)
        CAN_SEEK -> Variant(false)
        CAN_CONTROL -> Variant(true)
        else -> null
    }

    /** Every `Player` property. */
    @Synchronized
    fun playerProperties(): Map<String, Variant<*>> = PLAYER_PROPERTIES.associateWith { playerProperty(it)!! }

    /** The changed properties for `PropertiesChanged` (`Position` is never sent there; `Seeked` tells it). */
    @Synchronized
    fun changedProperties(names: Set<String>): Map<String, Variant<*>> =
        names.filter { it != POSITION }.associateWith { playerProperty(it)!! }

    companion object {
        const val PLAYBACK_STATUS = "PlaybackStatus"
        const val RATE = "Rate"
        const val MINIMUM_RATE = "MinimumRate"
        const val MAXIMUM_RATE = "MaximumRate"
        const val METADATA = "Metadata"
        const val VOLUME = "Volume"
        const val POSITION = "Position"
        const val CAN_GO_NEXT = "CanGoNext"
        const val CAN_GO_PREVIOUS = "CanGoPrevious"
        const val CAN_PLAY = "CanPlay"
        const val CAN_PAUSE = "CanPause"
        const val CAN_SEEK = "CanSeek"
        const val CAN_CONTROL = "CanControl"

        val PLAYER_PROPERTIES = listOf(
            PLAYBACK_STATUS, RATE, MINIMUM_RATE, MAXIMUM_RATE, METADATA, VOLUME, POSITION,
            CAN_GO_NEXT, CAN_GO_PREVIOUS, CAN_PLAY, CAN_PAUSE, CAN_SEEK, CAN_CONTROL,
        )

        const val NO_TRACK = "/org/mpris/MediaPlayer2/TrackList/NoTrack"
        const val TRACK_PREFIX = "/io/siggi/togethertunes/track/"

        /**
         * The installed menu entry's name without `.desktop` (`packaging/linux/TogetherTunes.desktop`, installed by
         * jpackage as `<package>-<launcher>.desktop`): MPRIS clients (GNOME's media widget) take the app's icon from it.
         */
        const val DESKTOP_ENTRY = "togethertunes-TogetherTunes"

        /** The `org.mpris.MediaPlayer2` (root) properties. */
        fun rootProperties(): Map<String, Variant<*>> = linkedMapOf(
            "CanQuit" to Variant(false),
            "CanRaise" to Variant(false),
            "HasTrackList" to Variant(false),
            "Identity" to Variant("TogetherTunes"),
            "DesktopEntry" to Variant(DESKTOP_ENTRY),
            "SupportedUriSchemes" to Variant(emptyList<String>(), "as"),
            "SupportedMimeTypes" to Variant(emptyList<String>(), "as"),
        )
    }
}
