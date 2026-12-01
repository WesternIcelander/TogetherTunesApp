package io.siggi.togethertunes.android.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Keeps offline downloads going while the app is in the background (PLAN.md A10 "Shared download manager"): a
 * foreground service (type dataSync) runs while the account's download manager has offline-playlist downloads to do
 * ([io.siggi.togethertunes.shared.offline.MediaDownloads.backgroundCount]), with a quiet notification of the files
 * left. The downloads themselves run in the app's process; this service only keeps it in the foreground. (WorkManager
 * isn't a pre-approved dependency, as for the uploads; a download the system stops goes on from its block map when
 * the app runs again.)
 */
class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always in the foreground first (started with startForegroundService), even when the downloads ended meanwhile.
        val n = notification(this, shown)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        if (shown == 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15's daily limit for dataSync services: stop being a foreground service (the downloads go on while they can). */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads" // not-ui
        private const val CHANNEL_NAME = "Downloads"
        private const val TITLE = "Downloading for offline use"
        private const val NOTIFICATION_ID = 7302

        @Volatile private var shown = 0
        @Volatile private var running = false

        /** The files left to download for offline use ([count]; 0: none, or signed out): starts, updates or stops the service. */
        fun update(context: Context, count: Int) {
            val app = context.applicationContext
            val before = shown
            shown = count
            if (count == 0) {
                if (running) {
                    running = false
                    app.stopService(Intent(app, DownloadService::class.java))
                }
                return
            }
            if (!running) {
                running = true
                try {
                    app.startForegroundService(Intent(app, DownloadService::class.java))
                } catch (_: Exception) {
                    // Not allowed from the background right now: the downloads go on while the app runs.
                    running = false
                }
                return
            }
            if (count != before) app.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(app, count))
        }

        /** "1 file left" / "n files left". */
        fun text(count: Int): String = if (count == 1) "1 file left" else "$count files left"

        private fun notification(context: Context, count: Int): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(CHANNEL) == null) {
                nm?.createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW))
            }
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(TITLE)
                .setContentText(text(count))
                .setProgress(0, 0, true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build()
        }
    }
}
