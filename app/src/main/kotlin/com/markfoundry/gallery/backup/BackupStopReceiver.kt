package com.markfoundry.gallery.backup

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The "Stop" of the backup's notification. It goes through [BackupScheduler.stop], the same call as the page's Stop: a stop is **counted** there (so a retry or a
 * re-applied rule that was about to start work does not start it after a Stop, [BackupScheduler.retryGate]), and its waiting work is cancelled with it. WorkManager's own
 * cancel intent for one work id was none of that. Not exported: only the notification's own intent reaches it.
 */
class BackupStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        stopFor(intent?.action) {
            // Off the main thread (Stop reads WorkManager and writes two small files); the broadcast is held open until it is done.
            val pending = goAsync()
            BackupScheduler.stopOffMain(app) { pending.finish() }
        }
    }

    companion object {
        const val ACTION_STOP = "com.markfoundry.gallery.backup.STOP"

        /** Calls [stop] for the notification's Stop and for nothing else. True when it did. */
        internal fun stopFor(action: String?, stop: () -> Unit): Boolean {
            if (action != ACTION_STOP) return false
            stop()
            return true
        }

        /** What the notification's Stop button sends. */
        fun pending(context: Context): PendingIntent =
            PendingIntent.getBroadcast(context, 0, Intent(context, BackupStopReceiver::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }
}
