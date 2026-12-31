package com.markfoundry.gallery.freeup

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.ForegroundTypes
import com.markfoundry.gallery.R
import com.markfoundry.gallery.backup.BackupPass
import com.markfoundry.gallery.backup.BackupStores
import com.markfoundry.gallery.backup.BackupThrottle
import com.markfoundry.gallery.backup.VaultImportHold
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.ForegroundStart
import com.markfoundry.gallery.perf.JobPriority
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.perf.ScanJob
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The check as WorkManager work (design 2.2, 4.3): a `dataSync` foreground worker with a counts-only notification and Stop, paced
 * like the backup (heat, battery saver and a low battery end it at an item boundary, and it runs again after WorkManager's back-off),
 * and stopped cleanly by Android's limits (Android 15's six hours a day of `dataSync`, Android 16's job quota): whatever was checked
 * stays checked, and the next run goes on from the store. A foreground start Android refuses runs as plain background work.
 *
 * The backup wins: the check does not start while a backup runs, and stops at its next item when one starts. Only the check runs
 * here; moving to Trash needs the screen.
 */
class FreeUpWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val service = FreeUp.service(app)
        val asked = FreeUpScheduler.optionsOf(inputData)
        // A Quick check that read a copy back and found it wrong dropped to the full read-back and kept the choices so: this work
        // going on after a pause stays full, and its end says so.
        val kept = service.store.options()
        val stopped = service.store.quickStopped()
        val options = FreeUpRules.checkOptions(kept, asked, stopped)
        var quickDropped = FreeUpRules.dropped(kept, asked, stopped)
        when (val refusal = service.refusalNow()) {
            null -> Unit
            // The check starts after the backup.
            FreeUpRefusal.BACKUP_RUNNING -> return@withContext Result.retry()
            else -> {
                Log.i(TAG, "doWork: refused, $refusal")
                return@withContext Result.success(FreeUpScheduler.ended(CheckEnd.REFUSED, refusal))
            }
        }
        // A check should write records under the choices the move uses again: when the store does not keep this check's choices
        // (a save that did not finish, or a later check's), it does not start. This is read once, here; a later start with other
        // choices replaces a running check (FreeUpScheduler.start), and the move offers only what the kept choices offer, so a
        // record written under the old choices is never moved under the new ones.
        FreeUpRules.choicesEnd(service.store.options(), options)?.let { end ->
            Log.i(TAG, "doWork: the kept choices are not this check's, ended $end")
            return@withContext Result.success(FreeUpScheduler.ended(end, null))
        }
        val dest = service.destination().first ?: return@withContext Result.success(FreeUpScheduler.ended(CheckEnd.REFUSED, FreeUpRefusal.NO_DESTINATION))
        val stop = { isStopped || service.destination().first?.target != dest.target }
        val job = ScanJob(JOB, JobPriority.MANUAL, unattended = true)
        if (BackupPass.deferred(Perf.runner, job, stop, TAG)) return@withContext if (stop()) Result.success() else Result.retry()
        val choice = service.choice(options) ?: return@withContext Result.retry()
        val notifier = FreeUpNotifier(app, id)
        val foreground = goForeground(notifier)
        val vaultOpen = VaultImportHold.watcher(VaultImportHold.dir(app))
        val backupLook = BackupThrottle(BACKUP_LOOK_MS)
        var backupSeen = false
        val hold = {
            when {
                service.destination().first?.let { it.target == dest.target && it.stamp == dest.stamp } != true -> CheckEnd.DESTINATION_CHANGED
                vaultOpen() -> CheckEnd.VAULT_IMPORT_OPEN
                else -> {
                    if (backupLook.due()) backupSeen = service.backupRunning()
                    if (backupSeen) CheckEnd.BACKUP_RUNNING else null
                }
            }
        }
        val updates = BackupThrottle(UPDATE_EVERY_MS)
        // A bucket's session reads its marker, its key object and its whole list now (sealed-bucket/spec/CLOUD_DELETE.md 12.1, guard 4): damage pauses the check.
        val copies: CopyReader = if (!dest.isBucket) {
            DriveCopies.reader(app, dest)
        } else {
            // Its photos in Trash with no look after their move are looked at by this session too (AfterMoveLook): their copies are wanted.
            val inTrash = AfterMoveLook.pending(service.store.of(dest.target)).map { it.destPath }
            when (val opened = BucketCopies.open(app, dest, (choice.candidates.map { it.record.destPath } + inTrash).toSet(), inFull = options.checkVideosInFull)) {
                is BucketCopies.Opened.Refused -> {
                    Log.i(TAG, "doWork: the bucket cannot be checked, ${opened.refusal}")
                    return@withContext Result.success(FreeUpScheduler.ended(CheckEnd.REFUSED, opened.refusal))
                }
                is BucketCopies.Opened.Ready -> BucketCopyReader(dest, opened.session) { BucketCopies.leaving(app, dest) }
            }
        }
        // A video read in full from the bucket can take longer than plain background work may run: only in the foreground, after the
        // others, and not again once the work was restarted FreeUpLimits.LONG_READ_TRIES times (each restart reads it from its first byte).
        val longOver = if (dest.isBucket && options.checkVideosInFull) BucketCopies.readBack(inFull = false).wholeUpTo else Long.MAX_VALUE
        val longReads = FreeUpRules.longReadsNow(foreground, runAttemptCount)
        // The Quick check, only when the choices ask for it and the reader can ask the cloud about an object without reading it (a
        // bucket's). When it stops, the kept choices go back to the full read-back before anything else is checked, so no summary
        // and no move takes a Quick-checked record after it; choices that cannot be kept then move nothing at all.
        val quick = if (options.method == CheckMethod.QUICK && copies is HashedLook) {
            QuickCheck(copies, dropped = { refused ->
                quickDropped = true
                if (!FreeUpRules.keepFull(service.store, refused)) Log.w(TAG, "doWork: the choices could not be kept after the Quick check stopped, so none are believed")
            })
        } else {
            null
        }
        val checker = FreeUpChecker(service.store, service.local, copies, FreeUpRunning.global, inFull = options.checkVideosInFull, longOver = longOver, quick = quick)
        val result = try {
            check(checker, choice, job, stop, hold, updates, notifier, foreground, longReads).also { lookAfterMoves(service.store, copies) }
        } finally {
            (copies as? AutoCloseable)?.close()
        }
        // Another Free up job held the engine (a move, a recovery): nothing was checked, so the check runs again later.
        if (result.busy) return@withContext Result.retry()
        service.store.compact()
        val reason = if (isStopped && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else -1
        Log.i(TAG, "doWork: ended ${result.end}, verified ${result.verified}, no match ${result.noMatch}, looked ${result.looked} of ${result.total}, quick ${result.quick}, quick dropped $quickDropped, stop reason $reason")
        val systemStop = isStopped && !cancelledByUser()
        when {
            // Long reads left for the foreground: tried again (Android may allow it next time), a few times only, then said.
            result.end == CheckEnd.DONE && FreeUpRules.retryForLongReads(result.waitingLong, foreground, runAttemptCount) -> Result.retry()
            result.end == CheckEnd.DONE && result.waitingLong > 0 -> Result.success(FreeUpScheduler.ended(CheckEnd.DONE, null, result.waitingLong, quickDropped))
            result.end == CheckEnd.DONE -> {
                val summary = FreeUpCounts.summary(
                    service.store.all(), dest, System.currentTimeMillis(), inFull = options.checkVideosInFull,
                    quick = options.method == CheckMethod.QUICK && !quickDropped, leaving = BucketCopies.leaving(app, dest),
                )
                if (FreeUpNotices.doneWanted(summary.verified, Perf.appVisible)) notifier.done(FreeUpNotices.done(summary.verifiedBytes))
                Result.success(FreeUpScheduler.ended(CheckEnd.DONE, null, quickDropped = quickDropped))
            }
            // Paused by the phone, stopped by Android's limits or held by a backup: it goes on by itself.
            result.end == CheckEnd.PAUSED || result.end == CheckEnd.BACKUP_RUNNING || (result.end == CheckEnd.STOPPED && systemStop) -> Result.retry()
            else -> Result.success(FreeUpScheduler.ended(result.end, null, quickDropped = quickDropped))
        }
    }

    /**
     * A bucket's photos in Trash whose copy has not been looked at since their move (no network then, a late Allow, a kill): looked at with
     * this check's session, under the engine's hold so no move writes them meanwhile. Busy, or the list full: next time.
     */
    private fun lookAfterMoves(store: FreeUpStore, copies: CopyReader) {
        if (!copies.destination.isBucket || !FreeUpRunning.global.tryEnter()) return
        try {
            val count = AfterMoveLook.run(store, copies)
            if (count.gone + count.there + count.pending > 0) Log.i(TAG, "lookAfterMoves: gone ${count.gone}, there ${count.there}, still not looked at ${count.pending}")
        } catch (e: FreeUpStoreFull) {
            Log.w(TAG, "lookAfterMoves: the free-up list could not be written")
        } finally {
            FreeUpRunning.global.exit()
        }
    }

    private suspend fun check(
        checker: FreeUpChecker,
        choice: FreeUpChoice,
        job: ScanJob,
        stop: () -> Boolean,
        hold: () -> CheckEnd?,
        updates: BackupThrottle,
        notifier: FreeUpNotifier,
        foreground: Boolean,
        longReads: Boolean,
    ): CheckResult = BackupPass.run(Perf.runner, job, { stop() || hold() != null }) { pacing ->
        checker.check(
            choice.candidates,
            CheckControl(
                stop = stop,
                hold = hold,
                between = { pacing.between() },
                progress = { p ->
                    if (updates.due() || p.done == p.total) {
                        setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total, KEY_BYTES to p.bytesDone, KEY_BYTES_TOTAL to p.bytesTotal))
                        if (foreground) setForegroundAsync(notifier.info(FreeUpNotices.progress(p)))
                    }
                },
                longReads = { longReads },
            ),
        )
    }

    private fun cancelledByUser(): Boolean = try {
        WorkManager.getInstance(applicationContext).getWorkInfoById(id).get()?.state == WorkInfo.State.CANCELLED
    } catch (e: Exception) {
        Log.w(TAG, "cancelledByUser: could not read the work's state, ${e.javaClass.simpleName}")
        false
    }

    /** Asked for by WorkManager when it runs this work in the foreground itself (Android 11). */
    override suspend fun getForegroundInfo(): ForegroundInfo = FreeUpNotifier(applicationContext, id).info(FreeUpNotices.progress(null))

    /** Android may refuse (started from the background, or the day's dataSync time is used up): the check then runs as plain work. */
    private suspend fun goForeground(notifier: FreeUpNotifier): Boolean =
        ForegroundStart.shared.attempt(TAG, "checking in the background") { setForeground(notifier.info(FreeUpNotices.progress(null))) }

    companion object {
        /** The scan's name for the status line and its saved pause. Unique among the scans. */
        const val JOB = "Free up space"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_BYTES = "bytes"
        const val KEY_BYTES_TOTAL = "bytesTotal"
        private const val TAG = "FreeUpCheck"
        private const val UPDATE_EVERY_MS = 1_000L
        private const val BACKUP_LOOK_MS = 3_000L
    }
}

/** The check's notifications: its own quiet channel, counts only, Stop, and a tap opens the app. */
internal class FreeUpNotifier(private val context: Context, workId: UUID) {
    private val open: PendingIntent = PendingIntent.getActivity(context, 4, AppLaunch.intent(context, AppLaunch.ROUTE_FREEUP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private val stop: PendingIntent = WorkManager.getInstance(context).createCancelPendingIntent(workId)

    init {
        val channel = NotificationChannelCompat.Builder(FreeUpNotices.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(FreeUpNotices.CHANNEL_NAME)
            .setDescription(FreeUpNotices.CHANNEL_DESCRIPTION)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun info(n: FreeUpNotice): ForegroundInfo {
        val notification = NotificationCompat.Builder(context, FreeUpNotices.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setProgress(n.total, n.done, n.indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, FreeUpNotices.STOP, stop)
            .build()
        return ForegroundInfo(FreeUpNotices.NOTIFICATION_ID, notification, ForegroundTypes.TRANSFER)
    }

    /** The line a check that ended leaves; nothing when notifications are off. */
    fun done(n: FreeUpNotice) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = NotificationCompat.Builder(context, FreeUpNotices.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(n.title)
            .setContentText(n.text)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        NotificationManagerCompat.from(context).notify(FreeUpNotices.DONE_ID, notification)
    }
}

/**
 * Starts, stops and follows the check: one piece of unique work. A start with the choices already kept uses KEEP (a second start
 * while one runs or waits does nothing); one with other choices uses REPLACE, so a check waiting to retry under the old choices does
 * not hold the new one back.
 */
object FreeUpScheduler {
    const val UNIQUE = "free-up-check"
    private const val KEY_AGE = "age"
    private const val KEY_KINDS = "kinds"
    private const val KEY_FOLDERS = "folders"
    private const val KEY_FAVOURITES = "favourites"
    private const val KEY_PRIVATE = "private"
    private const val KEY_VIDEOS_IN_FULL = "videos_in_full"
    private const val KEY_END = "end"
    private const val KEY_REFUSAL = "refusal"
    private const val KEY_WAITING_LONG = "waitingLong"
    private const val KEY_METHOD = "method"
    private const val KEY_QUICK_DROPPED = "quickDropped"

    /** A paused or held check runs again after this, then 2x, 3x (linear), as the backup's retries do. */
    private const val RETRY_MINUTES = 2L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun dataOf(o: FreeUpOptions): Data = Data.Builder()
        .putInt(KEY_AGE, o.ageDays)
        .putString(KEY_KINDS, o.kinds.name)
        .putBoolean(KEY_FAVOURITES, o.includeFavourites)
        .putBoolean(KEY_PRIVATE, o.includePrivate)
        .putBoolean(KEY_VIDEOS_IN_FULL, o.checkVideosInFull)
        .putString(KEY_METHOD, o.method.name)
        .apply { o.folders?.let { putStringArray(KEY_FOLDERS, it.toTypedArray()) } }
        .build()

    /**
     * The options a start was given; anything missing is the default (which may check more than was chosen: every folder, a younger
     * age). That only checks: the move takes the choices `startCheck` saved, and moves nothing without them.
     */
    fun optionsOf(d: Data): FreeUpOptions = FreeUpOptions(
        ageDays = d.getInt(KEY_AGE, FreeUpLimits.DEFAULT_AGE_DAYS),
        kinds = runCatching { FreeUpKinds.valueOf(d.getString(KEY_KINDS) ?: "") }.getOrDefault(FreeUpKinds.PHOTOS_AND_VIDEOS),
        folders = d.getStringArray(KEY_FOLDERS)?.toSet(),
        includeFavourites = d.getBoolean(KEY_FAVOURITES, false),
        includePrivate = d.getBoolean(KEY_PRIVATE, false),
        checkVideosInFull = d.getBoolean(KEY_VIDEOS_IN_FULL, false),
        // Missing or not known: the full read-back.
        method = CheckMethod.entries.firstOrNull { it.name == d.getString(KEY_METHOD) } ?: CheckMethod.FULL,
    )

    internal fun ended(end: CheckEnd, refusal: FreeUpRefusal?, waitingLong: Int = 0, quickDropped: Boolean = false): Data =
        workDataOf(KEY_END to end.name, KEY_REFUSAL to (refusal?.name ?: ""), KEY_WAITING_LONG to waitingLong, KEY_QUICK_DROPPED to quickDropped)

    fun start(context: Context, options: FreeUpOptions, replace: Boolean = false) {
        val app = context.applicationContext
        val request = OneTimeWorkRequestBuilder<FreeUpWorker>()
            .setInputData(dataOf(options))
            .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_MINUTES, TimeUnit.MINUTES)
            .addTag(UNIQUE)
            .build()
        // Off the main thread: WorkManager's own database.
        scope.launch { WorkManager.getInstance(app).enqueueUniqueWork(UNIQUE, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request) }
    }

    /** Stop: what was checked stays checked. */
    fun stop(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE)
        Perf.status.clear(FreeUpWorker.JOB)
    }

    fun state(context: Context): Flow<FreeUpCheckState> =
        WorkManager.getInstance(context.applicationContext).getWorkInfosForUniqueWorkFlow(UNIQUE).map { infos ->
            val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
            val queued = infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
            val finished = infos.lastOrNull { it.state == WorkInfo.State.SUCCEEDED }?.outputData
            val p = running?.progress
            FreeUpCheckState(
                running = running != null,
                queued = queued && running == null,
                done = p?.getInt(FreeUpWorker.KEY_DONE, 0) ?: 0,
                total = p?.getInt(FreeUpWorker.KEY_TOTAL, 0) ?: 0,
                bytesDone = p?.getLong(FreeUpWorker.KEY_BYTES, 0) ?: 0,
                bytesTotal = p?.getLong(FreeUpWorker.KEY_BYTES_TOTAL, 0) ?: 0,
                lastEnd = finished?.getString(KEY_END)?.let { runCatching { CheckEnd.valueOf(it) }.getOrNull() },
                refusal = finished?.getString(KEY_REFUSAL)?.takeIf { it.isNotEmpty() }?.let { runCatching { FreeUpRefusal.valueOf(it) }.getOrNull() },
                waitingLong = finished?.getInt(KEY_WAITING_LONG, 0) ?: 0,
                quickDropped = finished?.getBoolean(KEY_QUICK_DROPPED, false) ?: false,
            )
        }

    /** True while a backup's work runs (not one that only waits): the check gives way to it. Blocking. */
    internal fun backupWorkRunning(context: Context): Boolean = try {
        com.markfoundry.gallery.backup.BackupScheduler.runningNow(context.applicationContext)
    } catch (e: Exception) {
        // Not known: the backup wins.
        true
    }

    /** The backup's settings file, read once per process (for [FreeUp]). */
    internal fun config(context: Context) = BackupStores.config(context).flow.value
}
