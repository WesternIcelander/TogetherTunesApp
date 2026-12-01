package io.siggi.togethertunes.android.player

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.MainThread
import io.siggi.togethertunes.android.R

/**
 * The app's playback, once per process, so it outlives the activities (background playback): the player
 * factory every listen controller and the local alone mode use, and the media session's player that
 * [PlaybackService] publishes.
 *
 * When a player is about to play, [PlaybackService] is started (it becomes a foreground service while
 * something plays, with the media notification, and lets the app keep playing in the background). Starting it
 * needs the app in the foreground; a start that the system refuses is logged and tried again on the next play.
 */
object AndroidPlayback {
    private var factory: ExoPlatformPlayerFactory? = null
    private var sessionPlayer: PlaybackSessionPlayer? = null

    /** The process's player factory. */
    @MainThread
    fun factory(context: Context): ExoPlatformPlayerFactory {
        factory?.let { return it }
        val app = context.applicationContext
        val f = ExoPlatformPlayerFactory(app)
        f.onChange = { sessionPlayer?.refresh() }
        f.onPlaybackStarting = { startService(app) }
        factory = f
        return f
    }

    private var previewFactory: ExoPlatformPlayerFactory? = null

    /**
     * The item page's own player factory (the trim preview): apart from the room's, so its picture and the media
     * session stay the room's.
     */
    @MainThread
    fun previewFactory(context: Context): ExoPlatformPlayerFactory {
        previewFactory?.let { return it }
        val f = ExoPlatformPlayerFactory(context.applicationContext)
        previewFactory = f
        return f
    }

    /** The media session's player (made by [PlaybackService] when it starts). */
    @MainThread
    fun sessionPlayer(context: Context): PlaybackSessionPlayer {
        sessionPlayer?.let { return it }
        val p = PlaybackSessionPlayer(factory(context), context.getString(R.string.app_name))
        sessionPlayer = p
        return p
    }

    /** What the media notification shows. */
    @MainThread
    fun setNowPlaying(context: Context, nowPlaying: NowPlaying) {
        val player = sessionPlayer(context)
        val wasRemote = player.nowPlaying.remote
        player.nowPlaying = nowPlaying
        // The sound elsewhere (PLAN.md A9): no player here starts the service, so the session's mirror does. Media3
        // makes it a foreground service (type mediaPlayback, which Android doesn't time-limit) only while the mirror
        // plays, i.e. while the room plays on the other device, and lets it go some time after the room pauses.
        if (nowPlaying.remote && !wasRemote) startService(context.applicationContext)
    }

    /** What the media session's buttons do (null: none are shown). */
    @MainThread
    fun setControls(context: Context, controls: PlaybackControls?) {
        sessionPlayer(context).controls = controls
    }

    private fun startService(context: Context) {
        try {
            context.startService(Intent(context, PlaybackService::class.java))
        } catch (e: IllegalStateException) {
            // In the background (Android 8+): not allowed; the next play in the foreground starts it.
            Log.w(TAG, "playback service not started: ${e.javaClass.simpleName}") // not-ui
        }
    }

    private const val TAG = "TTPlayback" // not-ui
}
