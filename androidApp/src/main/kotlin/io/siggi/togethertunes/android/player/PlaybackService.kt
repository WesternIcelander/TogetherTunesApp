package io.siggi.togethertunes.android.player

import android.app.PendingIntent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Background playback: a [MediaSessionService] with one media session on [AndroidPlayback]'s session player.
 * Media3 makes it a foreground service (type `mediaPlayback`) with the media notification while something
 * plays, and lets it go back to the background a while after playback stops. The notification, the lock
 * screen, headphone buttons and other controllers (Bluetooth, a car) see the session; their commands go to
 * the app's [PlaybackControls], never straight to the players.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = AndroidPlayback.sessionPlayer(this)
        val builder = MediaSession.Builder(this, player)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            builder.setSessionActivity(
                PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }
        val s = builder.build()
        session = s
        addSession(s)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        // The session player belongs to AndroidPlayback (it outlives the service), so only the session goes.
        session?.release()
        session = null
        super.onDestroy()
    }
}
