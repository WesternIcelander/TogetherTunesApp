package io.siggi.togethertunes.android.upload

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
import io.siggi.togethertunes.shared.viewmodel.UploadsState
import io.siggi.togethertunes.shared.viewmodel.UploadsViewModel

/**
 * Keeps uploads going while the app is in the background: a foreground service (type dataSync) runs while any batch
 * is uploading, with a notification showing the files left and the share sent, and Cancel. The uploads themselves run
 * in the app's process (the account's UploadsViewModel); this service only keeps the process in the foreground.
 */
class UploadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            uploads?.cancelAll()
            return START_NOT_STICKY
        }
        // Always in the foreground first (started with startForegroundService), even when the uploads ended meanwhile.
        val st = shown ?: UploadsState()
        val n = notification(this, st)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        if (!st.running) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15's daily limit for dataSync services: stop being a foreground service (the uploads go on while they can). */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "uploads" // not-ui
        private const val CHANNEL_NAME = "Uploads"
        private const val NOTIFICATION_ID = 7301
        private const val ACTION_CANCEL = "io.siggi.togethertunes.UPLOADS_CANCEL" // not-ui

        @Volatile private var shown: UploadsState? = null
        @Volatile private var running = false
        @Volatile private var uploads: UploadsViewModel? = null
        private var lastText: String? = null

        /** The account's uploads changed ([vm] null: signed out): starts, updates or stops the service. */
        fun update(context: Context, vm: UploadsViewModel?, st: UploadsState?) {
            val app = context.applicationContext
            uploads = vm
            shown = st
            if (st == null || !st.running) {
                lastText = null
                if (running) {
                    running = false
                    app.stopService(Intent(app, UploadService::class.java))
                }
                return
            }
            if (!running) {
                running = true
                lastText = st.notificationText
                try {
                    app.startForegroundService(Intent(app, UploadService::class.java))
                } catch (_: Exception) {
                    // Not allowed from the background right now: the uploads go on while the app runs.
                    running = false
                }
                return
            }
            // Only when the line changes (the percentage), not on every chunk report.
            val text = st.notificationText
            if (text == lastText) return
            lastText = text
            app.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(app, st))
        }

        private fun notification(context: Context, st: UploadsState): Notification {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm?.getNotificationChannel(CHANNEL) == null) {
                nm?.createNotificationChannel(NotificationChannel(CHANNEL, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW))
            }
            val cancel = PendingIntent.getService(
                context, 1, Intent(context, UploadService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            val percent = (st.fraction * 100).toInt().coerceIn(0, 100)
            return Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(UploadsViewModel.UPLOADS)
                .setContentText(st.notificationText)
                .setProgress(100, percent, false)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(Notification.Action.Builder(null, UploadsViewModel.CANCEL, cancel).build())
                .build()
        }
    }
}
