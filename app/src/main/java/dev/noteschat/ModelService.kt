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

/**
 * Runs, with a silent notification, while the model is in memory or a message is answered. Without it, Android pauses
 * the app as soon as the user leaves it, and soon closes it to get the memory back. It is no guarantee against that.
 */
class ModelService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == FREE) (application as NotesChatApp).controller.freeMemory()
        synchronized(Companion) {
            running = this
            last = startId
            try {
                startForeground(ID, notification(state), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Android does not let the app go on in the background", e)
                end()
            }
            if (!state.needed) end() // It is over already.
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() = synchronized(Companion) { if (running === this) running = null }

    /** Not if another start is on its way, because Android would end the app for that. */
    private fun end() {
        if (stopSelfResult(last)) running = null
    }

    private fun show(state: State) = getSystemService(NotificationManager::class.java).notify(ID, notification(state))

    private fun notification(state: State): Notification {
        getSystemService(NotificationManager::class.java).run {
            deleteNotificationChannel("replies") // Until version 0.21.
            createNotificationChannel(NotificationChannel(CHANNEL, "Model in memory", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(
                when {
                    state.working -> "Working on your message"
                    state.loading -> "Loading the model"
                    else -> "Ready for your next note"
                },
            )
            .apply { if (state.ready && !state.working) setContentText("The model is kept in memory") }
            .apply {
                if (state.canFree) {
                    val free = PendingIntent.getService(this@ModelService, 1, Intent(this@ModelService, ModelService::class.java).setAction(FREE), PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, "Free the memory", free).build())
                }
            }
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).build()
    }

    @Volatile private var last = 0

    /** What the app is doing. [open] is whether the user sees it. */
    data class State(val loading: Boolean = false, val ready: Boolean = false, val working: Boolean = false, val open: Boolean = false) {
        val needed get() = loading || ready || working

        /** While the app is open, it would only load the model again. */
        val canFree get() = ready && !working && !open
    }

    companion object {
        private const val TAG = "ModelService"
        private const val CHANNEL = "model"
        private const val ID = 1
        const val FREE = "dev.noteschat.FREE"
        private var state = State()
        private var running: ModelService? = null

        /** Starts, changes or ends the notification. */
        fun tell(context: Context, change: (State) -> State) = synchronized(this) {
            val before = state
            state = change(before)
            val service = running
            when {
                state == before -> Unit
                service != null && state.needed -> service.show(state)
                // Never before it has shown its notification, because Android would end the app for that.
                service != null -> service.end()
                // Once started, it shows what is the case by then.
                state.needed && (state.open || !before.needed || state.working && !before.working) -> try {
                    context.startForegroundService(Intent(context, ModelService::class.java))
                    Unit
                } catch (e: RuntimeException) { // Not allowed if the app is in the background already.
                    Log.w(TAG, "Not started", e)
                    Unit
                }
                else -> Unit
            }
        }
    }
}
