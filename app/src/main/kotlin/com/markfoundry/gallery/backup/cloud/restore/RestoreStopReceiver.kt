package com.markfoundry.gallery.backup.cloud.restore

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The "Stop" of the restore's notification. It goes through [RestoreScheduler.stop], the same call as the card's Stop: the stop is **counted** there (so the
 * run ends as the user's Stop, never as a pause by Android), then the work is cancelled. WorkManager's own cancel intent for one work id was neither. Not
 * exported: only the notification's own intent reaches it.
 */
class RestoreStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        stopFor(intent?.action) { RestoreScheduler.stop(context.applicationContext) }
    }

    companion object {
        const val ACTION_STOP = "com.markfoundry.gallery.restore.STOP"

        /** Calls [stop] for the notification's Stop and for nothing else. True when it did. */
        internal fun stopFor(action: String?, stop: () -> Unit): Boolean {
            if (action != ACTION_STOP) return false
            stop()
            return true
        }

        /** What the notification's Stop button sends. */
        fun pending(context: Context): PendingIntent =
            PendingIntent.getBroadcast(context, 1, Intent(context, RestoreStopReceiver::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
