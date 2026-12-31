package com.markfoundry.gallery.backup

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.R
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.Reason
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult

/** What a run tells the user of itself, when no screen of the app shows ([BackupAlerts.tells]). Blocking: off the main thread. */
internal object BackupTell {
    fun tell(context: Context, alert: BackupAlert, nowMs: Long = System.currentTimeMillis()) {
        if (BackupAlerts.tells(Perf.appVisible)) BackupAlertPoster.post(context, alert, nowMs)
    }

    /** A pause for the phone's state ([reason]) or one WorkManager made ([stopCode]), when it is one worth telling. */
    fun paused(context: Context, reason: Reason?, stopCode: Int?) {
        BackupAlerts.pausedKind(reason, stopCode)?.let { tell(context, BackupAlerts.paused(it)) }
    }

    /**
     * A run sends files ([sentBytes] so far): a notice that says the backup is paused is taken down, and forgotten as said, in one step
     * ([BackupAlerts.pauseEndedBy], [BackupAlerts.forgotten]).
     */
    fun copying(context: Context, sentBytes: Long, wholePlan: Boolean) {
        var cleared = false
        BackupWatch.store(context.applicationContext).update { s ->
            BackupAlerts.pauseEndedBy(sentBytes, wholePlan, s)?.let { kind -> BackupAlerts.forgotten(kind, s).also { cleared = true } } ?: s
        }
        if (cleared) BackupAlertPoster.clearStatus(context)
    }

    /** How a run ended: told when it ended badly, and an older notice is taken down when it ended with nothing left to do. */
    fun ended(context: Context, result: BackupResult, cloud: Boolean, wholePlan: Boolean = true, leftOut: Int = 0) {
        val alert = BackupAlerts.ending(result, cloud)
        if (alert != null) tell(context, alert) else if (BackupAlerts.clearsNotice(result, wholePlan, leftOut)) BackupAlertPoster.clear(context)
    }
}

/**
 * Posts a [BackupAlert]: one channel, one id (a new alert replaces the old one), a tap opens Back up photos. The rule that keeps them
 * few is asked first ([BackupAlerts.mayPost]) and what was said is remembered whether or not notifications are allowed, so the page can
 * say it too. Blocking (a small file is read the first time): off the main thread.
 */
internal object BackupAlertPoster {
    private const val TAG = "PhotoBackup"

    /** True when [alert] was due and is remembered as said (shown as a notification when those are allowed). */
    fun post(context: Context, alert: BackupAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        val app = context.applicationContext
        val store = BackupWatch.store(app)
        var due = false
        // Decided and remembered in one step: two runs ending together say it once.
        store.update { s -> if (BackupAlerts.mayPost(alert.kind, s, nowMs)) BackupAlerts.posted(alert.kind, s, nowMs).also { due = true } else s }
        if (!due) return false
        val kind = alert.kind.ordinal
        Log.i(TAG, "alert: kind=$kind")
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (!allowed) return true
        val manager = NotificationManagerCompat.from(app)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(BackupAlerts.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(BackupAlerts.CHANNEL_NAME)
                .setDescription(BackupAlerts.CHANNEL_DESCRIPTION)
                .setShowBadge(true)
                .build(),
        )
        val open = PendingIntent.getActivity(app, 7, AppLaunch.intent(app, AppLaunch.ROUTE_BACKUP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(app, BackupAlerts.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(alert.title)
            .setContentText(alert.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.text))
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(open)
            .build()
        try {
            manager.notify(BackupAlerts.idOf(alert.kind), notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "alert: the notice was refused, ${e.javaClass.simpleName}")
        }
        return true
    }

    /** A notice can be shown at all: the permission is there and notifications are not turned off for the app. Remembering one as said is not showing it. */
    fun canShow(context: Context): Boolean {
        val app = context.applicationContext
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val manager = NotificationManagerCompat.from(app)
        // The channel alone can be turned off ("Backup status"): a notice posted to it is shown to nobody. No channel yet: it is made with the first notice.
        val channelOn = manager.getNotificationChannel(BackupAlerts.CHANNEL_ID)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
        return allowed && manager.areNotificationsEnabled() && channelOn
    }

    /** The alert on screen says nothing any more (a run ended well): it is taken down, with what waited for it. */
    fun clear(context: Context) {
        val manager = NotificationManagerCompat.from(context.applicationContext)
        manager.cancel(BackupAlerts.NOTIFICATION_ID)
        // A run of the whole library that left nothing: no large file waits either.
        manager.cancel(BackupAlerts.LARGE_NOTIFICATION_ID)
        // Nor does a new item wait for the day's mobile data.
        manager.cancel(BackupAlerts.MOBILE_NOTIFICATION_ID)
    }

    /** The one status notice only (a pause): what waits for large files, a selection or mobile data is not a run's to take down as it starts. */
    fun clearStatus(context: Context) = NotificationManagerCompat.from(context.applicationContext).cancel(BackupAlerts.NOTIFICATION_ID)

    /** A selection runs with the foreground: its "needs the app open" notice says nothing any more. */
    fun clearSelected(context: Context) = NotificationManagerCompat.from(context.applicationContext).cancel(BackupAlerts.SELECTED_NOTIFICATION_ID)
}
