package dev.noteschat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.noteschat.core.Log

/** Runs while a message is answered. Without it, Android pauses the app as soon as the user leaves it, and the reply with it. */
class ReplyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        running = this
        last = startId
        try {
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Android does not let the app go on in the background", e)
            stopSelf()
        }
        if (!wanted) stopSelfResult(startId) // The answer came first.
        return START_NOT_STICKY
    }

    /** Android allows about three minutes. */
    override fun onTimeout(startId: Int) {
        Log.w(TAG, "The time in the background is over")
        stopSelf()
    }

    override fun onDestroy() {
        running = null
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Replies in progress", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Notes Chat is working on your message").setContentIntent(open).setOngoing(true).build()
    }

    @Volatile private var last = 0

    companion object {
        private const val TAG = "ReplyService"
        private const val CHANNEL = "replies"
        @Volatile private var wanted = false
        @Volatile private var running: ReplyService? = null

        fun start(context: Context) {
            wanted = true
            try {
                context.startForegroundService(Intent(context, ReplyService::class.java))
            } catch (e: RuntimeException) { // Not allowed if the app is in the background already.
                Log.w(TAG, "Not started", e)
            }
        }

        /** Never stops it before it has shown its notification, because Android would end the app for that. */
        fun stop() {
            wanted = false
            // Not if another start is on its way, because Android would end the app for that, too.
            running?.let { it.stopSelfResult(it.last) }
        }
    }
}
