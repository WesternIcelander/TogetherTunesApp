package io.siggi.togethertunes.android.player

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * What the media session shows: the current song or video ([title] empty: the app's name is shown), and whether it
 * plays for the listener ([playing] false: shown as paused although the players run, e.g. the listener's own mute in a
 * room; null: as the players do).
 */
data class NowPlaying(
    val title: String = "",
    val artist: String? = null,
    val album: String? = null,
    val artworkUri: String? = null,
    val playing: Boolean? = null,
)

/**
 * What the media session's buttons (notification, lock screen, headphones, a car) may do. They never touch the
 * players directly: in a room the timeline decides what plays, so they go to the room or the local alone mode
 * the same way the app's own buttons do (the A4/A5 frame provides this). A `can…` that's false hides the button.
 */
interface PlaybackControls {
    val canPlayPause: Boolean get() = false
    val canNext: Boolean get() = false
    val canPrevious: Boolean get() = false
    val canSeek: Boolean get() = false

    fun play() {}
    fun pause() {}
    fun next() {}
    fun previous() {}
    fun seek(positionMs: Long) {}
}

/**
 * The media session's player: a [SimpleBasePlayer] that reports what the app plays (the factory's
 * [ExoPlatformPlayerFactory.mainPlayer]: playing or paused, buffering, position and duration, with [nowPlaying]'s
 * title) and hands the session's commands to [controls]. It's never one of the ExoPlayers themselves: those are
 * driven by the sync engine, and two or three of them crossfade.
 *
 * Main thread only. [refresh] after a change ([ExoPlatformPlayerFactory.onChange] calls it).
 */
@OptIn(UnstableApi::class)
class PlaybackSessionPlayer(
    private val factory: ExoPlatformPlayerFactory,
    private val appName: String,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    var nowPlaying: NowPlaying = NowPlaying()
        set(value) {
            if (field == value) return
            field = value
            refresh()
        }

    var controls: PlaybackControls? = null
        set(value) {
            field = value
            refresh()
        }

    /** Something the state is built from changed. */
    fun refresh() = invalidateState()

    override fun getState(): State {
        val main = factory.mainPlayer.value
        val c = controls
        val commands = Player.Commands.Builder()
            .addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA)
        if (c?.canPlayPause == true) commands.add(Player.COMMAND_PLAY_PAUSE)
        if (c?.canNext == true) commands.addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        if (c?.canPrevious == true) commands.addAll(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        if (c?.canSeek == true) commands.add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        val builder = State.Builder().setAvailableCommands(commands.build())
        if (main == null) {
            return builder.setPlaybackState(Player.STATE_IDLE).setPlayWhenReady(false, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
        }
        val exo = main.exoPlayer
        val np = nowPlaying
        val metadata = MediaMetadata.Builder()
            .setTitle(np.title.ifEmpty { appName })
            .setArtist(np.artist)
            .setAlbumTitle(np.album?.takeIf { it.isNotEmpty() })
            .setArtworkUri(np.artworkUri?.let(Uri::parse))
            .build()
        val durationMs = main.durationMs
        val item = MediaItemData.Builder(ITEM_UID)
            .setMediaItem(MediaItem.Builder().setMediaId(ITEM_UID).setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .setDurationUs(if (durationMs.isFinite()) (durationMs * 1000).toLong() else C.TIME_UNSET)
            .setIsSeekable(c?.canSeek == true)
            .build()
        val state = when {
            main.error != null -> Player.STATE_IDLE
            main.ended -> Player.STATE_ENDED
            exo.playbackState == Player.STATE_READY -> Player.STATE_READY
            else -> Player.STATE_BUFFERING
        }
        return builder
            .setPlaylist(listOf(item))
            .setCurrentMediaItemIndex(0)
            .setPlaybackState(state)
            .setPlayWhenReady(main.wantsToPlay && np.playing != false, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackParameters(exo.playbackParameters)
            .setContentPositionMs { if (main.released) 0L else exo.currentPosition }
            .setContentBufferedPositionMs { if (main.released) 0L else exo.contentBufferedPosition }
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        val c = controls
        if (c?.canPlayPause == true) {
            if (playWhenReady) {
                factory.resumeAfterInterruption()
                c.play()
            } else {
                c.pause()
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val c = controls
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> if (c?.canNext == true) c.next()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> if (c?.canPrevious == true) c.previous()
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM -> if (c?.canSeek == true && positionMs != C.TIME_UNSET) c.seek(positionMs)
        }
        return Futures.immediateVoidFuture()
    }

    private companion object {
        const val ITEM_UID = "now-playing" // not-ui
    }
}
