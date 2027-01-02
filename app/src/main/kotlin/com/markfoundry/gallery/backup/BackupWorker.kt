package com.markfoundry.gallery.backup

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.markfoundry.gallery.ForegroundTypes
import com.markfoundry.gallery.log.AppLog
import com.markfoundry.gallery.log.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.R
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteScheduler
import com.markfoundry.gallery.data.JsonFileState
import com.markfoundry.gallery.backup.selected.SelectedBackups
import com.markfoundry.gallery.backup.selected.SelectedWork
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.ml.ScanPolicy
import com.markfoundry.gallery.perf.ForegroundStart
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupProgress
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.BackupTargetIds
import com.markfoundry.sealedbucket.backup.LedgerFull
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.Uri
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.data.drive.SafGrants
import com.markfoundry.gallery.ui.models.DeviceConditions
import com.markfoundry.sealedbucket.backup.BackupControl
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupEndings
import com.markfoundry.sealedbucket.backup.UploadSlots
import com.markfoundry.sealedbucket.backup.cloud.CloudBackup
import com.markfoundry.sealedbucket.backup.cloud.engine.DriveBackup
import com.markfoundry.sealedbucket.backup.cloud.engine.DriveLook
import com.markfoundry.sealedbucket.backup.cloud.engine.EngineEndings
import java.util.Locale

/**
 * One backup run ([BackupEngine]) as WorkManager work, in the foreground with a progress notification: a run can take
 * hours, and the system stops plain background work long before that. The manifest already declares the dataSync
 * foreground service type, and the run does not need the notification to be allowed: without that permission the
 * service still runs, only its notice is hidden. It stops when the work is cancelled ("Stop", the notification's
 * action) and goes on from the ledger the next time.
 *
 * Every way a run can end is written down ([BackupOutcomes]) so the page shows it after the app was closed and the
 * automatic start does not repeat a run that can only end the same way.
 *
 * The run is paced, never gated ([BackupPass], docs/EFFICIENCY.md): the battery, heat and memory rules apply, to "Back up now" too,
 * and a stop for them ends the run at a file boundary as Stopped (not as a failed file) and is run again soon, from the ledger.
 * A run that must pause ends at once, before it reads anything or shows its notification; nothing waits in the process. A retry
 * starts from the background, where Android refuses a foreground service: it then runs as plain background work, which the
 * system ends after about ten minutes. That end is a Stopped run too (retried, never shown, never a failure): the ledger is per
 * file, so a long backup goes on in slices.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params), BackupHost {
    private val notifier by lazy { BackupNotifier(applicationContext) }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        when (BackupRun(applicationContext, this@BackupWorker).guarded()) {
            RunNext.DONE -> Result.success()
            RunNext.AGAIN -> Result.retry()
        }
    }

    override val auto: Boolean get() = inputData.getBoolean(KEY_AUTO, false)
    override val forTarget: String? get() = inputData.getString(KEY_FOR_TARGET)
    override val selected: String? get() = inputData.getString(SelectedWork.KEY)
    override val mobile: Boolean get() = inputData.getBoolean(KEY_MOBILE, false)
    override val stopped: Boolean get() = isStopped
    override val keepsAsking: Boolean get() = false
    override val stopCode: Int? get() = if (isStopped && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) stopReason else null

    override fun cancelledByUser(): Boolean = try {
        WorkManager.getInstance(applicationContext).getWorkInfoById(id).get()?.state == WorkInfo.State.CANCELLED
    } catch (e: Exception) {
        Log.w(TAG, "cancelledByUser: could not read the work's state, ${e.javaClass.simpleName}")
        false
    }

    /** Asked for by WorkManager when it runs this work in the foreground itself (Android 11). */
    override suspend fun getForegroundInfo(): ForegroundInfo = notifier.info(BackupNotices.of(null))

    /** Android may refuse (the work began in the background, or today's dataSync time is used up): it then runs as plain work. */
    override suspend fun show(notice: BackupNotice): Boolean =
        ForegroundStart.shared.attempt(TAG, "backing up in the background") { setForeground(notifier.info(notice)) }

    override fun retire() {
        WorkManager.getInstance(applicationContext).cancelWorkById(id).result.get()
    }

    override fun progress(p: BackupProgress, shown: Boolean) {
        setProgressAsync(workDataOf(KEY_DONE to p.done, KEY_TOTAL to p.total, KEY_BYTES to p.bytesDone, KEY_BYTES_TOTAL to p.bytesTotal))
        if (shown) setForegroundAsync(notifier.info(BackupNotices.of(p)))
    }

    companion object {
        const val KEY_AUTO = "auto"

        /** A run that may use mobile data, for new items only ([MobileData]): it decides from the link it finds when it starts. */
        const val KEY_MOBILE = "mobile"

        /** The destination a start was asked for (the ledger id), or absent for a start that takes whatever is chosen: a start for a destination that is no longer the chosen one does nothing. */
        const val KEY_FOR_TARGET = "forTarget"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_BYTES = "bytes"
        const val KEY_BYTES_TOTAL = "bytesTotal"
        private const val TAG = "PhotoBackup"
    }
}

/**
 * What carries one backup run and tells it when to stop: WorkManager work ([BackupWorker]), or another host with the same
 * duties. The run itself ([BackupRun]) asks nothing else of where it lives.
 */
internal interface BackupHost {
    /** Started by the app itself, not by a press of "Back up now". */
    val auto: Boolean

    /** The destination the start was asked for (the ledger id), or null for a start that takes whatever is chosen. */
    val forTarget: String?

    /** The kind of a run over the set of selected files ([SelectedWork.WIFI], [SelectedWork.MOBILE]), or null for a run over everything the backup covers. */
    val selected: String? get() = null

    /** A run of the backup that may use mobile data ([MobileData]): new items only, within today's limit, and nothing at all on Wi-Fi. */
    val mobile: Boolean get() = false

    /** Stopped: by the user, by a change, or by the system. */
    val stopped: Boolean

    /** The system's reason while it has stopped the host, in WorkManager's numbers ([androidx.work.WorkInfo]); else null. */
    val stopCode: Int?

    /**
     * Work that finds another run going asks to be run again instead of ending: a transfer job, which Android may start again while the run
     * it stopped is still leaving (its last flush can take a minute offline), and which is gone for good once it ends.
     */
    val keepsAsking: Boolean

    /** The stop was a cancel (Stop, a change of destination) and not the system's. Blocking. */
    fun cancelledByUser(): Boolean

    /** Shows the run to the user (in the foreground, with its notification). False: Android refused and it runs unseen. */
    suspend fun show(notice: BackupNotice): Boolean

    /** How far the run is, for the page and (when [shown]) the notification. Called once a second at most. */
    fun progress(p: BackupProgress, shown: Boolean)

    /**
     * The run goes on in a fresh request ([BackupScheduler.continueSoon]): this piece of work, which the system stopped and would run again after
     * a wait that grows with every start, is taken out of the queue. Blocking.
     */
    fun retire()
}

/** What the host does when the run has left: nothing more, or the same run again soon. */
internal enum class RunNext { DONE, AGAIN }

/** One backup run for [host], from the checks before it to the ending it writes down ([BackupOutcomes]). */
internal class BackupRun(private val app: Context, private val host: BackupHost) {
    /** The run to a bucket, which holds keys: released (zeroed) however the run ends. */
    private var keyed: CloudBackup? = null

    /** The choices this run was started under; a change since is its [stop][runBackup]. */
    private val config: BackupConfig = BackupStores.config(app).flow.value

    /**
     * Into the one flag of every run. The engine's run, to a bucket or a drive, takes the engine's own flag itself, so this leaves that one free and keeps
     * only the app's other runs out, from the first check to the last write: what must not happen under a run (Stop using, a folder merge) waits for all of it.
     */
    private fun entered(): Boolean = BackupRunning.global.tryEnterHost()

    suspend fun guarded(): RunNext {
        // One run at a time. "Back up now" and an automatic start are two pieces of work, and neither replaces the other: one
        // that finds a run going ends at once, so a press can never cancel a run that has just begun.
        if (!entered()) {
            // A restore holds the same flag. Work that ended here would end the backup's whole chain with no message: it is run again instead.
            Log.i(TAG, "doWork: a run is going already, " + if (host.selected != null) "the selection waits behind it" else "this one waits for a restore or has nothing to do")
            if (RunGuard.behindMobile(host.mobile) { BackupScheduler.mobileRunning(app) }) {
                Log.i(TAG, "doWork: the mobile run is going, this one is run again after it")
                return RunNext.AGAIN
            }
            // A selection waits its turn behind the run that is going (docs/BACKUP_SELECTED.md): its work is tried again after the back-off, never dropped.
            return RunGuard.whenBusy(restoreActive = RestoreScheduler.active(app), ownFiles = host.keepsAsking || host.selected != null, behindSelection = host.selected == null && BackupScheduler.selectionRunning(app))
        }
        try {
            return runBackup()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Whatever gets out of a run (a provider that fails oddly, a bug) must not end the work as failed with no ending saved and no retry.
            return crashed(e.javaClass.simpleName)
        } catch (e: OutOfMemoryError) {
            return crashed(e.javaClass.simpleName)
        } finally {
            try {
                keyed?.release()
            } finally {
                BackupRunning.global.exit()
            }
            // A selection that waited behind this run over the library goes next, now, and not when its growing back-off is over.
            if (host.selected == null) BackupScheduler.nudgeSelection(app)
            // The Wi-Fi backup's look that came while this mobile run was going counted it as a run and started nothing: it is asked for once more.
            if (host.mobile) BackupScheduler.lookAfterMobile(app)
        }
    }

    /** An error ended the run: logged by its kind alone, told once a day when no screen shows, and run again unless it is the third in a row. */
    private fun crashed(kind: String): RunNext {
        val now = System.currentTimeMillis()
        var step: RunGuard.Step? = null
        BackupWatch.store(app).update { s -> RunGuard.failed(s, now).also { step = it }.state }
        val done = step ?: return RunNext.AGAIN
        val errors = if (done.gaveUp) RunGuard.MAX_ERRORS else done.state.errors
        Log.w(TAG, "doWork: stopped by an error, why=${BackupWhy.ERROR} kind=$kind errors=$errors")
        BackupTell.tell(app, BackupAlerts.error(done.gaveUp), now)
        return done.next
    }

    private suspend fun runBackup(): RunNext {
        // Files this run does not take (too big for a run in the background): set once the run knows whether it has the foreground.
        var leftOut = 0
        val cloud = config.cloudTarget
        val tree = config.treeUri
        if (tree == null && cloud == null) return RunNext.DONE
        // A start that was asked for one destination (a charger rule re-applied to the bucket) and finds another chosen now does nothing: nobody asked for it.
        if (!BackupScheduler.isAskedFor(host.forTarget, BackupScheduler.destinationOf(config))) {
            Log.i(TAG, "doWork: the destination changed since this start was asked for, nothing to do")
            return RunNext.DONE
        }
        // Work for a selection ("Back up" on chosen items) runs over its set and not over the chosen folders; with nothing waiting it leaves no trace.
        val picked = SelectedWork.runFor(app, host.selected, cloud ?: BackupTargetIds.saf(tree!!), bucket = cloud != null)
        if (picked != null && (picked.isEmpty() || picked.stopped())) {
            // Nothing waits (the set finished, or was taken off the list), or the user stopped it: a mark that it needs the app says nothing now.
            if (picked.isEmpty()) SelectedPark.clearOnPhone(app, host.selected, picked::waitsFor)
            return RunNext.DONE
        }
        // Whether this run is for everything the backup covers. A run for a few chosen files tells the watch and the status notice nothing of
        // the library, learns nothing of large files and leaves none out, and never holds the automatic backup
        // (docs/BACKUP_UNATTENDED.md section 11): every such place below reads this one value.
        val mobile = host.mobile
        // A mobile run takes a few new files and says as little of the library as a selection's does.
        val wholePlan = picked == null && !mobile
        val auto = host.auto
        // How many times all work was cancelled (Stop, forgetting, a new destination) before this run began: a retry this run asks for is refused if one happened since.
        val cancelsAtStart = BackupScheduler.cancelsSeen()
        val mobileCancelsAtStart = BackupScheduler.mobileCancelsSeen()
        // An automatic start that waited (for a retry, the battery, the charger) after the user turned its switch off: a drive's "When I open the app",
        // a bucket's "Back up automatically".
        if (auto && !BackupScheduler.autoStillOn(config.isCloud, config.autoOnOpen) { CloudStores.config(app).flow.value.autoBackup }) {
            Log.i(TAG, "doWork: automatic backup is off now, nothing to do")
            return RunNext.DONE
        }
        // A mobile run is its own start, decided from the link it finds now: on Wi-Fi, roaming, under Data Saver or with its switch off it does nothing.
        if (mobile && !MobileRun.mayStart(app, config)) return RunNext.DONE
        // Stopped by the user or the system (Android's time limit for this kind of service ends it the same way), or the destination was
        // changed or forgotten under the run.
        val stop = { host.stopped || BackupStores.config(app).flow.value.let { it.treeUri != tree || it.cloudTarget != cloud } }
        val job = BackupPass.job(auto)
        // A phone that is to be left alone (hot, short of memory, battery saver, a low battery) defers a run, "Back up now" too, before
        // the library is read, the drive listed or a notification shown: WorkManager runs it again after its linear back-off.
        // Nothing sleeps in this job to wait it out.
        val deferral = BackupPass.deferral(Perf.runner, job, stop)
        if (deferral.deferred) {
            // Battery saver, a low battery, short memory: said once a day when no screen shows, so a backup that waits all night is not a silent one.
            // A mobile run that cannot go now ends: its work must not wait in the queue, where the Wi-Fi backup's look would count it as a run. The next look starts another.
            if (mobile) return RunNext.DONE
            if (!stop()) BackupTell.paused(app, deferral.reason, null)
            return if (stop()) RunNext.DONE else RunNext.AGAIN
        }
        val targetId = cloud ?: BackupTargetIds.saf(tree!!)
        fun ended(result: BackupResult, freeAtEnd: Long? = null) {
            BackupOutcomes.finished(app, targetId, result, freeAtEnd)
            // An ending the page will show is also told when no screen shows: files not copied, or a reason that needs the user.
            BackupTell.ended(app, result, cloud != null, wholePlan, leftOut)
            // A retry still waiting out its delay was for a run that has ended for good now: it would say "could not reach the bucket" over this ending.
            // Not at the end of a selection's run: the retry that waits is the folders' run's, and this ending says nothing of it.
            if (wholePlan) BackupScheduler.dropWaitingRetry(app)
        }
        fun nothing(end: BackupEnd) = ended(BackupResult(end, 0, 0, 0, 0, 0))

        if (tree != null && !SafGrants.canWrite(app, tree)) {
            Log.w(TAG, "doWork: the grant for the destination is gone")
            nothing(BackupEnd.NoAccess)
            return RunNext.DONE
        }
        if (MediaAccess.current(app) == Access.NONE) {
            Log.w(TAG, "doWork: no permission to read photos, not trying again")
            nothing(BackupEnd.NoLibraryAccess)
            return RunNext.DONE
        }
        val items = (MediaSource.read(app) as? MediaRead.Items)?.items
        val watch = BackupWatch.store(app)
        if (items == null) {
            // Counted in a row by the run itself: a long backup in its fortieth slice gets the same tries as a new one.
            var step: RunGuard.Step? = null
            watch.update { s -> RunGuard.libraryFailed(s).also { step = it }.state }
            if (step?.gaveUp != true) {
                Log.w(TAG, "doWork: the library could not be read, retrying later")
                return RunNext.AGAIN
            }
            Log.w(TAG, "doWork: the library could not be read ${RunGuard.MAX_LIBRARY_FAILS + 1} times in a row, giving up")
            nothing(BackupEnd.NoLibraryAccess)
            return RunNext.DONE
        }
        if (watch.flow.value.libraryFails != 0) watch.update { RunGuard.libraryRead(it) }
        // What the run cannot see or keep is said in the log; the page says it to the user (BackupPageText.PARTIAL_ACCESS, placesHidden).
        if (MediaAccess.current(app) == Access.PARTIAL) Log.i(TAG, "doWork: only some photos and videos can be seen, those are backed up")
        if (cloud != null && ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "doWork: the Photo locations permission is missing, copies are stored without their place")
        }
        val vaultDir = VaultImportHold.dir(app)
        val covered = (if (picked != null) SelectedWork.sources(picked, config, items, vaultDir, BackupStores.ledger(app)) else BackupPreflight.sources(config, items, vaultDir)) ?: run {
            Log.i(TAG, "doWork: an import into the Vault is not finished, nothing is copied")
            nothing(BackupEnd.Held)
            return RunNext.DONE
        }
        // A mobile run: only the new items that fit what is left of today's limit, each whole. With none it ends here, before the bucket is asked anything.
        val sources = if (mobile) MobileRun.taken(app, covered, items, targetId) ?: return RunNext.DONE else covered
        // Every file of the selection was settled without a copy (in the ledger already, or gone from the library): the set says so, no run is shown.
        if (picked != null && sources.isEmpty()) {
            SelectedPark.clearOnPhone(app, host.selected, picked::waitsFor)
            return RunNext.DONE
        }
        // A selection: a file the user chose by hand is never dropped in silence. What a run in the background leaves out stays waiting in the
        // set, and when nothing of it may be taken the work ends and says so ([SelectedPark]); with the foreground every file is taken.
        fun park(files: Int): RunNext {
            val now = System.currentTimeMillis()
            host.selected?.let { kind -> watch.update { SelectedPark.parked(it, kind, now) } }
            Log.i(TAG, "doWork: $files selected files could not finish in the background, the selection waits for the app to be open")
            BackupTell.tell(app, BackupAlerts.selectedWaiting(files), now)
            return RunNext.DONE
        }
        // A set that a run in the background could only leave waiting again is decided here, before the bucket is asked anything: whether this
        // run has the foreground is found out now, and one without it ends with no request made.
        val shownEarly = if (picked != null && SelectedPark.before(BigFiles.forRun(sources, watch.flow.value, true, System.currentTimeMillis()).size, sources.size)) host.show(BackupNotices.of(null)) else null
        if (shownEarly == false) return park(sources.size)
        // Both runs are the package's: [CloudBackup] to a bucket, [DriveBackup] to a folder or drive.
        val onDrive: DriveBackup? = if (cloud != null) {
            when (val made = CloudSession.target(app, stop)) {
                is CloudSession.Made.Ready -> {
                    keyed = made.run
                    null
                }
                is CloudSession.Made.Cannot -> {
                    Log.w(TAG, "doWork: the cloud destination cannot be used, why=${made.why}")
                    nothing(BackupEnd.Cloud(made.why))
                    return RunNext.DONE
                }
            }
        } else {
            try {
                val uri = Uri.parse(tree!!)
                // Made once here so that a bad tree is caught, and anew for the run and for the look after it: what one keeps of the drive is old by then.
                SafBackupTarget(app, uri)
                DriveBackup({ SafBackupTarget(app, uri) }, AppLog)
            } catch (e: RuntimeException) {
                Log.w(TAG, "doWork: the destination is not a folder tree, ${e.javaClass.simpleName}")
                nothing(BackupEnd.NoAccess)
                return RunNext.DONE
            }
        }

        val shown = shownEarly ?: host.show(BackupNotices.of(null))
        // Without the foreground Android ends the work every ten minutes: files that cannot finish in that time are left to a run that has it.
        val background = !shown
        val taken = BigFiles.forRun(sources, watch.flow.value, background, System.currentTimeMillis())
        leftOut = sources.size - taken.size
        if (leftOut > 0) Log.i(TAG, "doWork: $leftOut large files are left to a run in the foreground")
        if (picked != null) {
            if (leftOut > 0) picked.notGiven(sources - taken.toSet())
            // With the foreground this kind of the selection's work needs nothing more of the user.
            if (!background) SelectedPark.clearOnPhone(app, host.selected, picked::waitsFor)
            if (SelectedPark.before(taken.size, leftOut)) return park(leftOut)
        }
        // The same run and ledger for a selection: its ledger only tells the set of each row as it is written.
        val ledger = picked?.ledger(BackupStores.ledger(app)) ?: BackupStores.ledger(app)
        val reader = MediaStoreReader(app)
        val vaultOpen = VaultImportHold.watcher(vaultDir)
        val updates = BackupThrottle(UPDATE_EVERY_MS)
        // Asked once a run, at the first bytes it sends: a "Backup paused" notice from before says nothing true beside a backup that copies.
        // (Bytes taken for sending, not yet a part the cloud answered for: a run cut right here pauses again, and that pause is said again.)
        val saidCopying = java.util.concurrent.atomic.AtomicBoolean()
        // What a mobile run sends is counted against the day's limit as it goes.
        val meter = if (mobile) MobileRun.meter(app) else null
        // What the run says in the log (docs/CLOUD_BACKUP.md 13.15): the plan with the network and the charger, a line a minute, the pauses.
        val runLog = BackupRunLog(
            log = { Log.i(TAG, it) },
            memory = Perf::memoryNumbers,
            network = DeviceConditions.connection(app).name.lowercase(Locale.ROOT),
            charging = if (Perf.isReady) Perf.deviceState().charging else null,
            auto = auto,
            systemStop = { host.stopCode },
        )
        // The pacer's stop test is the run's own and the Vault hold: photos moved into the Vault while it sleeps are not copied.
        val made = BackupPass.run(Perf.runner, job, { stop() || vaultOpen() }) { pacing ->
            val control = BackupControl(
                stop = stop,
                progress = { p ->
                    meter?.seen(p)
                    val sent = p.bytesDone - p.bytesSkipped
                    if (sent > 0 && saidCopying.compareAndSet(false, true)) BackupTell.copying(app, sent, wholePlan)
                    // The notification and the page follow the run at the same pace, once a second at most.
                    if (updates.due()) {
                        host.progress(p, shown)
                    }
                },
                hold = vaultOpen,
                // After every file but the last: sleeps to the CPU budget; false (a pause, a stop, a Vault import) ends the run at this file boundary.
                between = { pacing.between() },
                // Why it said false, if the phone said pause: for uploads at once, only the battery's reasons let the files in flight finish.
                pausedFor = { pacing.deferredFor?.let(PacerPause::kind) },
                // The log says the pacer's own reason for a pause.
                notes = runLog.notes { pacing.deferredFor },
                // Swap nearly full with nothing short: one upload at a time, the full count again when it ends (a real shortage is a pause, above).
                uploadsAllowed = { if (Perf.isReady) PacerPause.uploadsAllowed(Perf.deviceState()) else UploadSlots.MAX },
                // Memory that runs short ends the uploads at the next look (about a second), not when a long file happens to end: the pacer is asked and gives the reason.
                // In the background Android ends the slice after ten minutes: every small file goes first, then one big file at a time with
                // the line to itself. That is its best chance to get through, and a cut then measures the file, not the files it shared
                // the line with ([BigFiles]).
                bigUploadsAllowed = { if (background) BIG_ALONE else UploadSlots.MAX },
                // The cloud's list, read before the first file: on mobile data it comes out of the day's limit like what is sent.
                listRead = { meter?.read(it) },
                urgentPause = { if (Perf.isReady && PacerPause.memoryShort(Perf.deviceState(), job) && !pacing.mayStart()) pacing.deferredFor?.let(PacerPause::kind) else null },
            )
            if (onDrive != null) onDrive.run(taken, control, ledger, reader, config.arrangement) else keyed!!.run(taken, control, ledger, reader)
        }
        meter?.close()
        // A restore, or the work that applies deletes, took the engine's flag since this run began: nothing was sent and nothing ended. Run again after it.
        val result = made ?: run {
            Log.i(TAG, "doWork: a restore or a delete took its turn first, this run is run again after it")
            return RunNext.AGAIN
        }
        // The set is told how its files ended, by the destination's own word on a copy the ledger had (a bucket's check, a drive's folders) and on
        // whether the bucket's index lists what was sent: a file that is not listed is not done.
        // The look at the drive is made inside the question: one that cannot be made is an answer not known, and the ending is still saved and shown.
        var look: DriveLook? = null
        try {
            picked?.ended(result, keyed?.let { it::isThere } ?: { row -> (look ?: onDrive!!.look().also { look = it }).isThere(row) }, listed = { keyed?.listed() ?: true })
        } finally {
            look?.close()
        }
        val changed = BackupStores.config(app).flow.value.let { it.treeUri != tree || it.cloudTarget != cloud }
        // Why it ended, in the log's words (BackupWhy): the pacer's pause, else what WorkManager says stopped it, else a Stop or a change of destination.
        val stoppedBy = host.stopCode
        val why = BackupWhy.ending(result.end, runLog.lastPause, stoppedBy, byUser = changed || (result.end == BackupEnd.Stopped && host.cancelledByUser()))
        val systemStop = stoppedBy?.let { " systemStop=${BackupWhy.stopReasonName(it)}" }.orEmpty()
        Log.i(TAG, "doWork: ended ${result.end}, copied ${result.copied}, already there ${result.alreadyThere}, duplicates ${result.duplicates}, failed ${result.failed}, too big ${result.skipped}, lost ${result.lost}, damaged ${result.damaged}, remaining ${result.remaining}, why=$why$systemStop, ${runLog.closing(result.bytes)}")
        // A cloud run ended, however it ended: the deletes that waited for it are asked for now, as work of their own (it waits for Wi-Fi).
        if (cloud != null) CloudDeleteScheduler.ask(app)
        // What the page's "waited more than a day" reads: when a file was last copied, and that nothing waits once a run ended with nothing left.
        val nothingLeft = result.end == BackupEnd.Complete && result.failed == 0 && result.remaining == 0 && leftOut == 0
        if (result.copied > 0 || nothingLeft) watch.update { BackupTruth.afterRun(it, result.copied, nothingLeft, System.currentTimeMillis(), wholePlan) }
        // The run ended its own way: an earlier error is old news. Not for a run of a few chosen files: it says nothing of the library's run.
        if (wholePlan && watch.flow.value.let { it.errors != 0 || it.errorAtMs != 0L }) watch.update { RunGuard.ended(it) }
        // Which files Android's time limit cut in the background, and which got through: a file cut twice is left to a run with the foreground.
        // For a selection's run too ([BigFiles.remember]).
        // Not from a mobile run: a cut on mobile data says nothing of the line the Wi-Fi backup uses.
        val cutCounted = BigFiles.remember(watch, runLog.cut, runLog.copiedIds, background && !mobile, BackupWhy.isTimeLimit(stoppedBy), System.currentTimeMillis())
        // A mobile run has a memory of its own: a file it was cut in is left to Wi-Fi, so the day's limit is not spent on sending it again ([MobileCuts]).
        val mobileCut = mobile && MobileCuts.remember(watch, runLog.cut, runLog.copiedIds, background, BackupWhy.isTimeLimit(stoppedBy), MobileData.dayOf(System.currentTimeMillis()))
        // Stopped in Android's own list of running apps: the user's Stop, remembered like the page's.
        if (BackupStops.isUsers(stoppedBy)) {
            // A selection's set is marked stopped, as by the page's Stop: only "Back up" on its card starts it again. The library's automatic
            // backup is not held by it: that was not what the user stopped.
            if (picked != null) SelectedBackups.stopped(app) else BackupStops.user(watch, System.currentTimeMillis())
        }
        val free = when (val end = result.end) {
            is BackupEnd.Refused -> end.free
            BackupEnd.DriveFull -> tree?.let { SafBackupTarget.freeBytesOf(app, it) }
            else -> null
        }
        // A bucket keeps its own count of runs that could not reach it (reset by one that copied a file): WorkManager's attempt count grows
        // with every start of the work, whatever ended it, and says nothing of that.
        // The run counted itself already; one that was stopped while it ended without the bucket says nothing of the bucket and is not counted.
        val unreachable = keyed?.unreachable() ?: 0
        val retryIn = EngineEndings.cloudRetryMinutes(result, unreachable)
        val after = EngineEndings.afterRun(result, retryIn, changed, host.stopped) { minutes ->
            Log.i(TAG, "doWork: the bucket could not be reached, trying again in $minutes minutes, runs in a row=$unreachable")
            // Bound to this destination, and refused when a Stop or a change of destination came while the run was ending (its journal flush can wait a minute offline).
            val kind = host.selected
            // A mobile run's retry is a mobile run again, never a run over the library that waits for other things.
            if (mobile) BackupScheduler.retryMobileIn(app, minutes, targetId, cancelsAtStart, mobileCancelsAtStart) else
            if (kind != null) BackupScheduler.retrySelectedIn(app, kind, minutes, targetId, cancelsAtStart) else
                BackupScheduler.retryIn(app, auto, minutes, forTarget = targetId, cancelsSeen = cancelsAtStart)
        }
        return when (after) {
            BackupEndings.RunAfter.STOPPED -> {
                // A cancelled job has the state CANCELLED already; one the system stopped is still running, and WorkManager runs it again.
                val byUser = changed || host.cancelledByUser()
                EngineEndings.toShow(result.copy(end = BackupEnd.Stopped), byUser)?.let { ended(it) }
                when (val next = SliceEnd.afterStop(byUser, stoppedBy, background, result.copied, cutCounted || mobileCut)) {
                    SliceEnd.Next.DONE -> {
                        // Stopped in Android's list of running apps: the system only stopped the work and would run it again. It is taken out.
                        if (BackupStops.isUsers(stoppedBy)) host.retire()
                        RunNext.DONE
                    }
                    SliceEnd.Next.HOLD -> {
                        // Ten minutes in the background and nothing copied: going on would send the same bytes again, slice after slice.
                        // The library's run holds the automatic backup for some hours; a selection's ends its work and says that it needs the app
                        // open (it never holds the automatic backup: that is the library's).
                        // A mobile run holds only the next mobile run ([MobileCuts.held]): the Wi-Fi backup is not kept back by a slow evening on mobile data.
                        if (mobile) watch.update { MobileCuts.held(it, System.currentTimeMillis()) } else
                        if (picked != null && SelectedPark.afterStop(next)) park(result.remaining) else watch.update { it.copy(noProgressAtMs = System.currentTimeMillis()) }
                        Log.i(TAG, "doWork: a slice in the background copied nothing, the run does not go on by itself, remaining ${result.remaining}")
                        // WorkManager would run the stopped work again: it is taken out.
                        host.retire()
                        RunNext.DONE
                    }
                    SliceEnd.Next.RUN_AGAIN -> {
                        // The phone said pause, or the network went: told once a day while files are left.
                        // Not for a mobile run: "no Wi-Fi" is not what it waits for.
                        if (result.remaining > 0 && !mobile) BackupTell.paused(app, runLog.lastPause, stoppedBy)
                        RunNext.AGAIN
                    }
                    SliceEnd.Next.CONTINUE_FRESH -> {
                        // The day's six hours in the foreground are used up: said once, and the run goes on as plain work.
                        if (wholePlan && BackupWhy.isForegroundLimit(stoppedBy)) BackupLimits.reached(app, result.remaining)
                        // Android ended this slice for its time. WorkManager would run the same work again after a wait that grows with every start: a fresh
                        // request with a short fixed wait takes its place, unless a Stop or a change of destination came first.
                        // A selection's own work is run again by WorkManager: a fresh request would be a run over the folders that nobody asked for.
                        if (wholePlan && BackupScheduler.continueSoon(app, auto, forTarget = targetId, cancelsSeen = cancelsAtStart)) {
                            host.retire()
                            RunNext.DONE
                        } else {
                            RunNext.AGAIN
                        }
                    }
                }
            }
            BackupEndings.RunAfter.RETRY_QUEUED -> RunNext.DONE
            BackupEndings.RunAfter.RETRY_REFUSED -> {
                Log.i(TAG, "doWork: a Stop or a change came first, no retry is scheduled")
                EngineEndings.toShow(result.copy(end = BackupEnd.Stopped), cancelledByUser = true)?.let { ended(it) }
                RunNext.DONE
            }
            BackupEndings.RunAfter.SHOW -> {
                ended(result, free)
                // A selection that went through what it took and left large files out: those wait for the app to be open.
                if (picked != null && result.end == BackupEnd.Complete) {
                    if (SelectedPark.afterEnd(leftOut)) park(leftOut) else SelectedPark.clearOnPhone(app, host.selected, picked::waitsFor)
                }
                RunNext.DONE
            }
        }
    }

    private companion object {
        const val TAG = "PhotoBackup"
        const val UPDATE_EVERY_MS = 1_000L

        /** What the engine is told for a run that Android cuts short: big files alone, after every small one (`UploadSlots.take`). */
        const val BIG_ALONE = 0
    }
}

/**
 * What a run that ended as Stopped does next. Pure, so the table is a unit test ([SliceEndTest]).
 */
internal object SliceEnd {
    enum class Next {
        /** The user stopped it, or changed the destination: nothing more. */
        DONE,

        /** Android ended the slice for its time limit: the run goes on in a fresh request with a short fixed wait. */
        CONTINUE_FRESH,

        /** The phone said pause, or a constraint no longer holds: WorkManager runs the same work again when it may. */
        RUN_AGAIN,

        /**
         * Android ended a slice in the background that copied nothing and counted no cut: the next one would send the same bytes again. Nothing
         * goes on by itself; the automatic backup looks again after [BackupAutoRule.NO_PROGRESS_HOLD_MS], and a press starts at once.
         */
        HOLD,
    }

    /**
     * [byUser]: a Stop or a change of destination. [stopCode]: the system's stop reason, null when it did not stop the work. [background]: the
     * run had no foreground (ten-minute slices). [copied]: files this slice copied. [counted]: a cut was counted ([BigFiles.afterSlice]), so the
     * next slice is not this one again.
     */
    fun afterStop(byUser: Boolean, stopCode: Int?, background: Boolean = false, copied: Int = 1, counted: Boolean = false): Next = when {
        byUser -> Next.DONE
        // Stopped in Android's own list of running apps: a Stop like the page's. The work is not asked for again ([BackupRun] takes it out).
        BackupStops.isUsers(stopCode) -> Next.DONE
        BackupWhy.isTimeLimit(stopCode) && background && copied <= 0 && !counted -> Next.HOLD
        BackupWhy.isTimeLimit(stopCode) -> Next.CONTINUE_FRESH
        else -> Next.RUN_AGAIN
    }
}

/** Android's daily limit for a foreground transfer was reached: remembered for the page, and said once a day. */
internal object BackupLimits {
    /** [remaining]: the files the run had left. With none left there is nothing to tell. Blocking. */
    fun reached(context: Context, remaining: Int, nowMs: Long = System.currentTimeMillis()) {
        if (remaining <= 0) return
        BackupWatch.store(context).update { it.copy(foregroundLimitAtMs = nowMs) }
        BackupTell.tell(context, BackupAlerts.timeLimit(), nowMs)
    }
}

/**
 * A backup's progress notification: its own quiet channel, counts only, a Stop action, and a tap opens the app. The
 * channel and both intents are made once for a run; each update only builds the text and the bar.
 */
internal class BackupNotifier(private val context: Context) {
    private val open: PendingIntent = openApp(context)
    private val stop: PendingIntent = BackupStopReceiver.pending(context)

    init {
        val channel = NotificationChannelCompat.Builder(BackupNotices.CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
            .setName(BackupNotices.CHANNEL_NAME)
            .setDescription(BackupNotices.CHANNEL_DESCRIPTION)
            .setShowBadge(false)
            .build()
        NotificationManagerCompat.from(context).createNotificationChannel(channel)
    }

    fun info(n: BackupNotice): ForegroundInfo = ForegroundInfo(BackupNotices.NOTIFICATION_ID, notification(n), ForegroundTypes.TRANSFER)

    /** The notice alone: a transfer job shows the same one ([BackupJobService]). */
    fun notification(n: BackupNotice): Notification =
        NotificationCompat.Builder(context, BackupNotices.CHANNEL_ID)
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
            .addAction(0, BackupNotices.STOP, stop)
            .build()

    private fun openApp(context: Context): PendingIntent =
        PendingIntent.getActivity(context, 0, AppLaunch.intent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}

/**
 * How the last run of the destination in view ended, for the page. Kept in the ledger too, so it is still there after
 * the app was closed; [last] is what the screen shows until it is dismissed or a new run starts.
 */
object BackupOutcomes {
    private val state = MutableStateFlow<BackupFinish?>(null)
    val last: StateFlow<BackupFinish?> = state.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Saves how a run ended and shows it. Blocking (a ledger write): off the main thread. */
    fun finished(context: Context, target: String, result: BackupResult, freeAtEnd: Long? = null, atMs: Long = System.currentTimeMillis()) {
        val finish = BackupFinish(result, atMs, freeAtEnd, seen = false, target = target)
        try {
            BackupStores.ledger(context).setFinish(target, finish)
        } catch (e: LedgerFull) {
            Log.w("PhotoBackup", "finished: the phone has no room to save how the run ended")
        }
        state.value = finish
    }

    /** Brings back an ending the page has not shown yet (the app was closed since). Blocking. */
    fun restore(context: Context, target: String) {
        if (state.value?.target == target) return
        val saved = try {
            BackupStores.ledger(context).lastFinish(target)
        } catch (e: LedgerFull) {
            null
        }
        state.value = saved?.takeIf { !it.seen }
    }

    /** The page showed it, or a new run starts: it is not shown again, here or after a restart. */
    fun consumed(context: Context) {
        val finish = state.value ?: return
        // A run that ended just now has put its own ending here: that one has not been shown, and stays.
        if (!state.compareAndSet(finish, null)) return
        val app = context.applicationContext
        scope.launch {
            try {
                // Written only for the ending that was shown: the write must not turn a newer one into a shown one.
                BackupStores.ledger(app).markFinishShown(finish.target, finish.atMs)
            } catch (e: LedgerFull) {
                Log.w("PhotoBackup", "consumed: the phone has no room to save that it was shown")
            }
        }
    }
}

/** Whether a run is going, and how far: from the work's own progress values. */
data class BackupWorkState(
    val running: Boolean = false,
    val queued: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val bytesDone: Long = 0,
    val bytesTotal: Long = 0,
    /**
     * When a cloud run that could not reach the bucket is run again (epoch ms), or 0 when no such retry is waiting out its delay. A retry whose
     * time has come and waits for the network or the charger is only queued ([queued]).
     */
    val retryAtMs: Long = 0,
    /**
     * When work that is queued is next due to start (epoch ms), or 0 when none waits for a time (it only waits for the network or the charger): after a slice the system ended, a
     * pause for heat or memory, or any retry WorkManager itself queued with a wait. A time in the past is no wait.
     */
    val startsAtMs: Long = 0,
    /** Work the app queued by itself waits (it always waits for the charger, whatever "Only while charging" says). */
    val queuedAuto: Boolean = false,
    /** The run that is going is over the set of selected files ("Back up" on a selection), not over the chosen folders. */
    val selectedRunning: Boolean = false,
    /** Every piece of work that waits is the mobile run ([BackupScheduler.TAG_MOBILE]): it waits for a network that is not roaming, not for Wi-Fi and the charger. */
    val queuedMobile: Boolean = false,
) {
    val active: Boolean get() = running || queued
}

object BackupScheduler {
    /** On every piece of backup work, whatever its name: Stop, the page and the open-time look all follow the tag. */
    const val TAG = "photo-backup-now"

    /** Only on a retry that waits out its own delay ([retryIn]): the page tells it apart from work that waits for the network or the charger. */
    const val TAG_RETRY = "photo-backup-retry"

    /** On every piece of work the app started by itself, its retries and continuations too: the switch that turns the automatic backup off cancels by it. */
    const val TAG_AUTO = "photo-backup-automatic"
    private const val UNIQUE_RETRY = "photo-backup-retry"

    /** Also on work for a selection ([startSelected] and its retry): the page tells a run over the set from a run over the folders. */
    const val TAG_SELECTED = "photo-backup-selected"
    private const val UNIQUE_NOW = "photo-backup-now"
    private const val UNIQUE_AUTO = "photo-backup-auto"
    private const val UNIQUE_CONTINUE = "photo-backup-continue"
    private const val UNIQUE_SELECTED = "photo-backup-selected"

    /** Also on the run that may use mobile data ([startMobile]) and its retry: its switch cancels by it, and the page says what it waits for. */
    const val TAG_MOBILE = "photo-backup-mobile"
    private const val UNIQUE_MOBILE = "photo-backup-mobile"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * "Back up now" and an automatic start (not on a low battery: it may wait for the charger) are two pieces of work under
     * two names, both started with KEEP, so neither ever cancels the other: a press while the automatic run waits for the
     * battery runs at once, and one while a run goes does nothing, with no step in between to go wrong. The worker lets only
     * one run be inside its work ([BackupRunning.tryEnterHost]); an automatic run that comes after has nothing new to do.
     */
    fun uniqueFor(auto: Boolean): String = if (auto) UNIQUE_AUTO else UNIQUE_NOW

    /**
     * "Back up now", or a run started by opening the app with the drive in ([auto]: not on a low battery). A run to the cloud also
     * waits for an unmetered network, and for the charger unless the user turned that off ([constraints]).
     */
    fun start(context: Context, auto: Boolean = false, forTarget: String? = null) {
        val app = context.applicationContext
        // Only a press takes down the last ending: one the user has not seen stays for them when the app starts a run by itself.
        if (!auto) BackupOutcomes.consumed(app)
        // Off the main thread: the stores are read and WorkManager has its own database.
        scope.launch {
            noteStart(BackupWatch.store(app), auto)
            // Every start is bound to a destination: the one it was asked for, else the one chosen now. A start that waits (for the battery, the network, the charger) and finds another
            // destination chosen when it comes to run does nothing: nobody asked for it.
            val config = BackupStores.config(app).flow.value
            val target = forTarget ?: destinationOf(config)
            // A press for a bucket goes as a user-initiated transfer job where Android has one (no six-hour day, no ten-minute slices); whatever
            // Android refuses is queued as work, as every other start is.
            BackupJobs.route(
                uses = target != null && BackupJobs.usesJob(Build.VERSION.SDK_INT, config.isCloud, auto),
                jobActive = { BackupJobs.active(app) },
                schedule = { BackupJobs.schedule(app, target!!, CloudStores.config(app).flow.value.chargingOnly) },
                enqueue = { WorkManager.getInstance(app).enqueueUniqueWork(uniqueFor(auto), ExistingWorkPolicy.KEEP, request(app, auto, forTarget = target)) },
            )
        }
    }

    /** A press ends what held the automatic backup (an earlier Stop, a slice that copied nothing); a start of the app's own ends nothing. */
    internal fun noteStart(store: JsonFileState<BackupWatchState>, auto: Boolean) {
        if (!auto) BackupStops.pressed(store)
    }

    /**
     * "Back up automatically" was turned on by the user: that is asking for backups again, so a Stop's hold ends, and the one-time notice
     * that it is on is not for this phone any more. Off the main thread.
     */
    fun automaticTurnedOn(context: Context) {
        val app = context.applicationContext
        scope.launch { turnedOn(BackupWatch.store(app), System.currentTimeMillis()) }
    }

    /** OK on the banner that says the automatic backup is on: it was read. Nothing else: reading a notice asks for no backup and ends no hold. Off the main thread. */
    fun automaticSeen(context: Context) {
        val app = context.applicationContext
        scope.launch { seen(BackupWatch.store(app), System.currentTimeMillis()) }
    }

    internal fun seen(store: JsonFileState<BackupWatchState>, nowMs: Long) {
        if (store.flow.value.autoToldAtMs == 0L) store.update { it.copy(autoToldAtMs = nowMs) }
    }

    internal fun turnedOn(store: JsonFileState<BackupWatchState>, nowMs: Long) {
        BackupStops.pressed(store)
        if (store.flow.value.autoToldAtMs == 0L) store.update { it.copy(autoToldAtMs = nowMs) }
    }
    /**
     * "Back up" on a selection (docs/BACKUP_SELECTED.md): work that runs over the set of selected files, under the rules of "Back up now". Appended
     * under a name of its own, so it never replaces a run and a second selection goes after the first; the worker lets only one run be inside its
     * work, and a selection that finds one going is tried again after the back-off. [mobileData]: for the requests that were allowed mobile data,
     * under a second name and with any network; the others wait for an unmetered one.
     */
    fun startSelected(context: Context, forTarget: String, mobileData: Boolean) {
        val app = context.applicationContext
        BackupOutcomes.consumed(app)
        scope.launch {
            val kind = SelectedWork.kindOf(mobileData)
            WorkManager.getInstance(app).enqueueUniqueWork(uniqueSelected(kind), ExistingWorkPolicy.APPEND_OR_REPLACE, request(app, auto = false, forTarget = forTarget, selected = kind))
        }
    }

    internal fun uniqueSelected(kind: String): String = "$UNIQUE_SELECTED-$kind"

    /** The ledger id of the destination [config] has (the bucket's, else the drive's), or null when it has none. */
    internal fun destinationOf(config: BackupConfig): String? = config.cloudTarget ?: config.treeUri?.let(BackupTargetIds::saf)

    /** Whether a start that was asked for [asked] (null: for no destination in particular) may run with [current] chosen. */
    internal fun isAskedFor(asked: String?, current: String?): Boolean = asked == null || asked == current

    private fun request(app: Context, auto: Boolean, delayMinutes: Long = 0, retry: Boolean = false, forTarget: String? = null, delaySeconds: Long = 0, selected: String? = null, mobile: Boolean = false): OneTimeWorkRequest {
        val cloud = BackupStores.config(app).flow.value.isCloud
        return OneTimeWorkRequestBuilder<BackupWorker>()
            // The mobile run has constraints of its own; every other request waits for what it always did.
            .setConstraints(if (mobile) MobileData.constraints().build() else constraints(auto, cloud = cloud, chargingOnly = needsCharger(auto, CloudStores.config(app).flow.value.chargingOnly), anyNetwork = selected == SelectedWork.MOBILE))
            .setInputData(workDataOf(BackupWorker.KEY_AUTO to auto, BackupWorker.KEY_FOR_TARGET to forTarget, SelectedWork.KEY to selected, BackupWorker.KEY_MOBILE to mobile))
            // A run that stopped early (the phone said pause, the library did not answer, the system ended a slice) is tried again after this
            // long, then 2x, 3x (linear), not after WorkManager's default of 30 s doubling toward hours. Fine here: the request does not need an idle phone.
            .setBackoffCriteria(BackoffPolicy.LINEAR, backoffSeconds(cloud), TimeUnit.SECONDS)
            .addTag(TAG)
            .also {
                if (selected != null) it.addTag(TAG_SELECTED)
                if (retry) it.addTag(TAG_RETRY)
                if (auto) it.addTag(TAG_AUTO)
                if (mobile) it.addTag(TAG_MOBILE)
                if (delayMinutes > 0) it.setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                if (delaySeconds > 0) it.setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            }
            .build()
    }

    /**
     * The base of WorkManager's linear back-off (wait = base x the work's start count, which grows with **every** start, whatever ended it). A drive's
     * run keeps the scan policy's two minutes. A cloud backup of many gigabytes runs in many slices (the system ends one after ten minutes, or at
     * Android 15's dataSync limit), so its base is short: the twentieth restart waits ten minutes and not forty.
     */
    internal fun backoffSeconds(cloud: Boolean): Long = if (cloud) CLOUD_BACKOFF_SECONDS else ScanPolicy.RETRY_MINUTES * 60
    private const val CLOUD_BACKOFF_SECONDS = 30L

    /**
     * A cloud run that could not reach the bucket is run again in [minutes]: a **fresh request with its own initial delay**, under a name of its
     * own, so the wait is the one the app chose (WorkManager's back-off counts every start of one piece of work and grows with it) and
     * "Back up now", which uses another name, runs at once during it. A retry still waiting is replaced: the newest wait stands. Blocking
     * (called by the worker, which then ends; a worker that replaces itself ends the same way).
     */
    internal fun retryIn(context: Context, auto: Boolean, minutes: Long, forTarget: String, cancelsSeen: Long): Boolean {
        val app = context.applicationContext
        return retryGate.enqueue(cancelsSeen, forTarget, { destinationOf(BackupStores.config(app).flow.value) }) {
            WorkManager.getInstance(app).enqueueUniqueWork(UNIQUE_RETRY, ExistingWorkPolicy.REPLACE, request(app, auto, minutes, retry = true, forTarget = forTarget))
        }
    }

    /**
     * A slice Android ended for its time limit (ten minutes of plain work, the day's six hours in the foreground) goes on in a **fresh request with a
     * short fixed wait** under a name of its own: WorkManager's own re-run of the stopped work waits base x its start count, so the thirtieth slice of
     * a long first backup would wait a quarter of an hour. Through the same gate as a retry: a Stop or a change of destination that came first wins.
     * A continuation still waiting is replaced. Blocking.
     */
    internal fun continueSoon(context: Context, auto: Boolean, forTarget: String, cancelsSeen: Long): Boolean {
        val app = context.applicationContext
        return retryGate.enqueue(cancelsSeen, forTarget, { destinationOf(BackupStores.config(app).flow.value) }) {
            WorkManager.getInstance(app).enqueueUniqueWork(UNIQUE_CONTINUE, ExistingWorkPolicy.REPLACE, request(app, auto, delaySeconds = CONTINUE_SECONDS, forTarget = forTarget))
        }
    }

    /** The wait before a slice that Android ended for its time goes on. */
    internal const val CONTINUE_SECONDS = 30L

    /**
     * [retryIn] for work over a selection ([kind] is that work's): the retry is work for the selection again, never a run over the folders that nobody
     * asked for, through the same gate, and under a name of its own so it does not replace the wait of a run over the folders, nor that one its own.
     */
    internal fun retrySelectedIn(context: Context, kind: String, minutes: Long, forTarget: String, cancelsSeen: Long): Boolean {
        val app = context.applicationContext
        return retryGate.enqueue(cancelsSeen, forTarget, { destinationOf(BackupStores.config(app).flow.value) }) {
            WorkManager.getInstance(app).enqueueUniqueWork(selectedRetry(kind), ExistingWorkPolicy.REPLACE, request(app, auto = false, minutes, retry = true, forTarget = forTarget, selected = kind))
        }
    }

    /** The name a selection's retry waits under, one for each kind of its work. */
    internal fun selectedRetry(kind: String): String = "$UNIQUE_RETRY-selected-$kind"

    /**
     * The run for new items that may use mobile data ([MobileData], started by [CloudMobileLook]): work of its own under its own name, so it
     * neither replaces nor is replaced by the Wi-Fi backup's, with its own constraints ([MobileData.constraints]) and the automatic work's tag.
     * One run at a time is the worker's rule ([BackupRunning.tryEnterHost]), as for every other start.
     */
    internal fun startMobile(context: Context, forTarget: String) {
        val app = context.applicationContext
        WorkManager.getInstance(app).enqueueUniqueWork(UNIQUE_MOBILE, ExistingWorkPolicy.KEEP, request(app, auto = true, forTarget = forTarget, mobile = true))
    }

    /** [retryIn] for a mobile run: under a name of its own, and a mobile run again. */
    internal fun retryMobileIn(context: Context, minutes: Long, forTarget: String, cancelsSeen: Long, mobileCancelsSeen: Long): Boolean {
        val app = context.applicationContext
        // Through both gates: a Stop or a change of destination refuses it as it does every retry, and so does its own switch turned off.
        return retryGate.enqueueWith(cancelsSeen, mobileGate, mobileCancelsSeen, forTarget, { destinationOf(BackupStores.config(app).flow.value) }) {
            WorkManager.getInstance(app).enqueueUniqueWork("$UNIQUE_RETRY-mobile", ExistingWorkPolicy.REPLACE, request(app, auto = true, minutes, retry = true, forTarget = forTarget, mobile = true))
        }
    }

    /**
     * "Back up new items on mobile data" was turned off: its run is cancelled, the one that is going too (it stops at its next file; the ledger
     * has every file so far), under a gate of its own ([mobileGate]) so that a retry it was about to queue is refused. The Wi-Fi backup's work is
     * left alone, and so is the retry of a Wi-Fi run that is going: that one asks the other gate, which this cancel does not count in. Off the main thread.
     */
    fun cancelMobile(context: Context) {
        val app = context.applicationContext
        scope.launch { mobileGate.cancelling { WorkManager.getInstance(app).cancelAllWorkByTag(TAG_MOBILE) }.result.get() }
    }

    /** The gate of the mobile run alone ([cancelMobile], [retryMobileIn]): its switch turned off is no Stop of the backup. */
    internal val mobileGate = RetryGate()

    /** How many times the mobile run was cancelled by its own switch: a mobile run notes it when it begins. */
    internal fun mobileCancelsSeen(): Long = mobileGate.cancels()

    /**
     * What makes a retry unable to beat a Stop: every cancel of the work goes through this gate and is counted, and a retry is queued through it only if no
     * cancel happened since the run that asks for it began and the destination is still the one it was asked for. Both are decided under one lock, so a Stop
     * (or a change of destination) that comes at any moment of a run's ending either cancels the retry or finds it refused.
     */
    internal val retryGate = RetryGate()

    /** How many cancels of all the work there have been ([RetryGate.cancels]): a run notes it when it begins. */
    internal fun cancelsSeen(): Long = retryGate.cancels()

    /**
     * The destination was changed or forgotten (a drive chosen, "Stop using", a bucket set up): a retry that waits for the old one is cancelled **after the change**,
     * and one that the old run is still about to ask for is refused. Blocking: off the main thread.
     */
    fun cancelRetries(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        retryGate.cancelling { wm.cancelUniqueWork(UNIQUE_RETRY) }.result.get()
        for (kind in listOf(SelectedWork.WIFI, SelectedWork.MOBILE)) wm.cancelUniqueWork(selectedRetry(kind)).result.get()
        // The selections of a destination that is no longer chosen go with it, now: their list names files and that place.
        SelectedBackups.destinationChanged(context)
    }

    /** A cloud run the app started by itself always waits for the charger; a press only when "Only while charging" is on. */
    internal fun needsCharger(auto: Boolean, chargingOnly: Boolean): Boolean = auto || chargingOnly

    /** Whether an automatic start may still run: its own switch is on (a drive's "When I open the app", a bucket's "Back up automatically"). */
    internal fun autoStillOn(cloud: Boolean, driveSwitch: Boolean, cloudSwitch: () -> Boolean): Boolean = if (cloud) cloudSwitch() else driveSwitch

    /** What a run waits for before it starts: a drive's run only a battery that is not low (automatic); the cloud's also an unmetered network, and the charger when asked. */
    internal fun constraints(auto: Boolean, cloud: Boolean, chargingOnly: Boolean, anyNetwork: Boolean = false): Constraints = Constraints.Builder()
        .setRequiresBatteryNotLow(auto)
        .also {
            if (cloud) {
                // [anyNetwork]: only for a selection the user allowed mobile data for, asked once with its size (docs/BACKUP_SELECTED.md).
                it.setRequiredNetworkType(if (anyNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)
                it.setRequiresCharging(chargingOnly)
            }
        }
        .build()

    /** A retry that has not started ([retryIn]) is cancelled: what it waited for is over. One that is running (the caller, or a run that began) is left alone. Blocking. */
    internal fun dropWaitingRetry(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        if (wm.getWorkInfosForUniqueWork(UNIQUE_RETRY).get().any { it.state == WorkInfo.State.ENQUEUED }) wm.cancelUniqueWork(UNIQUE_RETRY)
    }

    /**
     * "When I open the app" was turned off: an automatic start that is only waiting (its retry, or the battery) is cancelled. One
     * that is running is left to finish its work (its own retry ends at the worker's check of the setting); the one exception is a
     * start that begins in the instant between the look and the cancel, which then stops at its next chunk like any cancelled run:
     * data safe, the ledger holds every file so far. The "Paused" line is Backup's alone, for both pieces of work: it goes with the
     * cancelled start only when no "Back up now" is queued or running under it. Off the main thread.
     */
    fun cancelWaitingAutomatic(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val wm = WorkManager.getInstance(app)
            if (!waiting(wm.getWorkInfosForUniqueWork(UNIQUE_AUTO).get().map { it.state })) return@launch
            wm.cancelUniqueWork(UNIQUE_AUTO)
            if (clearsLine(wm.getWorkInfosForUniqueWork(UNIQUE_NOW).get().map { it.state })) Perf.status.clear(BackupPass.JOB)
        }
    }

    /**
     * "Back up automatically" was turned off: every piece of work the app started by itself is cancelled, the one that is running too (it stops
     * at its next file; the ledger has every file so far). Under the gate like every cancel of the work, so a retry or a continuation that
     * run was about to queue is refused, and automatic work that still comes due ends at its own check of the switch. A press ("Back up now") is another piece of work and is left alone. Off the main thread.
     */
    fun cancelAutomatic(context: Context) {
        val app = context.applicationContext
        scope.launch {
            val wm = WorkManager.getInstance(app)
            retryGate.cancelling { wm.cancelAllWorkByTag(TAG_AUTO) }.result.get()
            if (clearsLine(wm.getWorkInfosForUniqueWork(UNIQUE_NOW).get().map { it.state })) Perf.status.clear(BackupPass.JOB)
        }
    }

    /** Whether the work that is put back after a change of the rules is the app's own: every piece that was active was, and no press's job. */
    internal fun restartsAsAuto(activeAreAuto: List<Boolean>, job: Boolean): Boolean = !job && activeAreAuto.isNotEmpty() && activeAreAuto.all { it }

    /**
     * The cloud's rules (the charger) were changed: work that was started under the old ones is started again under the new ones. **A rule that is
     * stricter ([stricter]: "only while charging" was turned on) stops what is running too** (it began on the battery), and one that is looser does not:
     * a running upload goes on, and only work that is still waiting (for a charger it no longer needs) is cancelled and queued again. Nothing is started
     * when nothing was active, and **nothing is started that nobody asked for**: the new start is bound to the destination this was asked for
     * ([KEY_FOR_TARGET]; a worker that finds another one does nothing), and a Stop pressed meanwhile ends it ([stops]). Off the main thread.
     */
    fun reapplyRules(context: Context, stricter: Boolean) {
        val app = context.applicationContext
        val stopsSeen = stops.get()
        scope.launch {
            val wm = WorkManager.getInstance(app)
            // The mobile run does not wait for the charger: the rule that changed is not its own.
            val infos = wm.getWorkInfosByTag(TAG).get().filterNot { TAG_MOBILE in it.tags }
            val target = BackupStores.config(app).flow.value.cloudTarget ?: return@launch
            // A transfer job counts as work does: running, or waiting for what the old rule asked.
            val job = jobStateOf(BackupJobs.running(), BackupJobs.active(app))
            val plan = reapplyPlan(infos.map { it.state } + listOfNotNull(job), stricter)
            // What is about to be cancelled, by kind: only a kind that was active is started again, so a selection's work never becomes a run over the folders.
            // A transfer job is a run over the folders.
            val again = reapplyStarts(plan, infos.filterNot { TAG_SELECTED in it.tags }.map { it.state } + listOfNotNull(job), infos.filter { TAG_SELECTED in it.tags }.map { it.state })
            when (plan) {
                ReapplyPlan.NOTHING -> return@launch
                ReapplyPlan.STOP_ALL -> stopAndWait(app)
                ReapplyPlan.CANCEL_WAITING -> {
                    infos.filter { waiting(listOf(it.state)) }.forEach { wm.cancelWorkById(it.id).result.get() }
                    if (job == WorkInfo.State.ENQUEUED) BackupJobs.cancel(app)
                }
            }
            if (!startsAfterReapply(stopsSeen, stops.get(), target, BackupStores.config(app).flow.value.cloudTarget)) return@launch
            if (again.folders) {
                // What the app started by itself is put back as its own (it waits for the charger and obeys its switch), not as a press.
                val auto = restartsAsAuto(infos.filter { anyActive(listOf(it.state)) && TAG_SELECTED !in it.tags }.map { TAG_AUTO in it.tags }, job != null)
                start(app, auto = auto, forTarget = target)
            }
            SelectedBackups.afterRulesChanged(app, target, again.selection)
        }
    }

    /** Which kinds of work are started again after the rules were re-applied: each only if its own work was cancelled by [plan]. */
    internal class ReapplyStarts(val folders: Boolean, val selection: Boolean)

    internal fun reapplyStarts(plan: ReapplyPlan, folders: List<WorkInfo.State>, selection: List<WorkInfo.State>): ReapplyStarts = when (plan) {
        ReapplyPlan.NOTHING -> ReapplyStarts(folders = false, selection = false)
        ReapplyPlan.STOP_ALL -> ReapplyStarts(anyActive(folders), anyActive(selection))
        ReapplyPlan.CANCEL_WAITING -> ReapplyStarts(waiting(folders), waiting(selection))
    }

    /** A transfer job as a state of work, for the rules that read states: running, waiting, or none (null). */
    internal fun jobStateOf(running: Boolean, active: Boolean): WorkInfo.State? = when {
        running -> WorkInfo.State.RUNNING
        active -> WorkInfo.State.ENQUEUED
        else -> null
    }

    /** What re-applying the rules does to the work in [states]. */
    internal enum class ReapplyPlan { NOTHING, STOP_ALL, CANCEL_WAITING }

    internal fun reapplyPlan(states: List<WorkInfo.State>, stricter: Boolean): ReapplyPlan = when {
        !anyActive(states) -> ReapplyPlan.NOTHING
        stricter -> ReapplyPlan.STOP_ALL
        // A looser rule leaves a run that is going alone; work that waits for what it no longer needs is queued again.
        waiting(states) -> ReapplyPlan.CANCEL_WAITING
        else -> ReapplyPlan.NOTHING
    }

    /** The new start happens only if no Stop was pressed since the rules changed and the destination is still the one they were changed for. */
    internal fun startsAfterReapply(stopsBefore: Long, stopsNow: Long, targetBefore: String?, targetNow: String?): Boolean = stopsBefore == stopsNow && targetBefore != null && targetBefore == targetNow

    /** How many times the user stopped the backup ([stop]): a re-application that began before one does not start anything after it. */
    private val stops = java.util.concurrent.atomic.AtomicLong()

    /** Whether any piece of work with these [states] is queued, blocked or running. */
    internal fun anyActive(states: List<WorkInfo.State>): Boolean = waiting(states) || states.any { it == WorkInfo.State.RUNNING }

    /** Whether any piece of work with these [states] is only waiting to start (queued, or blocked behind another). */
    internal fun waiting(states: List<WorkInfo.State>): Boolean = states.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED }

    /** Whether the "Paused" line may go with a cancelled automatic start: not while a "Back up now" with these [states] is queued or running. */
    internal fun clearsLine(nowStates: List<WorkInfo.State>): Boolean = !waiting(nowStates) && nowStates.none { it == WorkInfo.State.RUNNING }

    /** [stop] from the main thread (the page's button, the notification's): it reads WorkManager and writes two small files. [done] is called when it has. */
    fun stopOffMain(context: Context, done: () -> Unit = {}) {
        val app = context.applicationContext
        scope.launch {
            try {
                stop(app)
            } finally {
                done()
            }
        }
    }

    /** "Stop": what was copied stays, and the next run goes on from there. Blocking: off the main thread ([stopOffMain]). */
    fun stop(context: Context) {
        // What the Stop meets, read before anything is cancelled: one that only meets a selection's work is the selection's own.
        val activeSelected = try {
            activeSelected(pieces(WorkManager.getInstance(context).getWorkInfosByTag(TAG).get()))
        } catch (e: Exception) {
            emptyList()
        }
        stopWith(
            BackupWatch.store(context.applicationContext),
            System.currentTimeMillis(),
            holdsAutomatic = BackupStops.holdsAutomatic(activeSelected, BackupJobs.active(context)),
            cancelWork = { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) },
            cancelJob = { BackupJobs.cancel(context) },
            // A "Paused: ..." line left by a deferred start says nothing once nothing will run.
            clearLine = { Perf.status.clear(BackupPass.JOB) },
        )
        // A selection that was waiting or running stays in its set, stopped: only "Back up" on its card starts it again (docs/BACKUP_SELECTED.md).
        // Written down before this returns (one short line): a process that dies right after Stop must not find the set free to start at the next open.
        try {
            SelectedBackups.stopped(context.applicationContext)
        } catch (e: RuntimeException) {
            Log.w("PhotoBackup", "stop: the selection could not be marked stopped, ${e.javaClass.simpleName}")
        }
    }

    /**
     * [stop] with the phone handed in. The Stop is remembered at once and whatever was going: work that only waited (for the charger, between
     * two slices, a job that had not begun) saves no ending, and the automatic backup must still know of it ([BackupStops.user]).
     */
    internal fun stopWith(store: JsonFileState<BackupWatchState>, nowMs: Long, holdsAutomatic: Boolean = true, cancelWork: () -> Unit, cancelJob: () -> Unit, clearLine: () -> Unit) {
        stopCounted(cancelWork)
        cancelJob()
        if (holdsAutomatic) BackupStops.user(store, nowMs)
        clearLine()
    }

    /** What makes a Stop a Stop: it is counted ([stops], for a re-application that is about to start work) and its cancel is issued under the gate (for a retry about to be queued). */
    internal fun stopCounted(cancelAll: () -> Unit) {
        stops.incrementAndGet()
        retryGate.cancelling(cancelAll)
    }

    internal fun stopsCount(): Long = stops.get()

    /**
     * Stops the run and returns once it has left its work, for a change that must not happen under a run (a new
     * destination, forgetting this one). Blocking: off the main thread. The run itself ends at its next chunk, and it
     * also stops by itself when the destination in the settings is not the one it started with.
     */
    fun stopAndWait(context: Context) {
        retryGate.cancelling { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }.result.get()
        BackupJobs.cancel(context)
        Perf.status.clear(BackupPass.JOB)
        // WorkManager calls the job cancelled at once; the run is out of its last chunk only when it has left.
        if (!BackupRunning.global.awaitIdle(STOP_WAIT_MS)) Log.w("PhotoBackup", "stopAndWait: the run is still going after ${STOP_WAIT_MS / 1000} s")
    }

    /** A chunk of a slow card can take a few seconds; a run that has not left after this is not waited for any more. */
    private const val STOP_WAIT_MS = 30_000L

    /** Whether a run is going or waiting, as work or as a transfer job ([BackupJobs]): what the page shows. */
    fun state(context: Context): Flow<BackupWorkState> = combine(workState(context), BackupJobs.state(context), BackupJobs::merge)

    /** A backup is queued, blocked or running, as work or as a job. Blocking: off the main thread. */
    fun activeNow(context: Context): Boolean {
        val app = context.applicationContext
        return anyActive(WorkManager.getInstance(app).getWorkInfosByTag(TAG).get().map { it.state }) || BackupJobs.active(app)
    }

    /** One piece of backup work, as the rules below read it: its state, whether it is a selection's, and how often it was started. */
    internal class Piece(val state: WorkInfo.State, val selected: Boolean, val starts: Int = 0)

    internal fun pieces(infos: List<WorkInfo>): List<Piece> = infos.map { Piece(it.state, TAG_SELECTED in it.tags, it.runAttemptCount) }

    /**
     * For a Stop: of the work that is queued, blocked or going, whether each piece is a selection's. Work that has ended is not counted:
     * WorkManager keeps it for about a day, and a finished run of the library would make every Stop of a selection hold the library again.
     */
    internal fun activeSelected(work: List<Piece>): List<Boolean> = work.filter { anyActive(listOf(it.state)) }.map { it.selected }

    /** A selection's work is running now. */
    internal fun selectionRuns(work: List<Piece>): Boolean = work.any { it.selected && it.state == WorkInfo.State.RUNNING }

    /** A selection's work is running now. Blocking: off the main thread. */
    fun selectionRunning(context: Context): Boolean = try {
        selectionRuns(pieces(WorkManager.getInstance(context.applicationContext).getWorkInfosByTag(TAG).get()))
    } catch (e: Exception) {
        false
    }

    /** The run that may use mobile data is going now ([TAG_MOBILE]). [work]: each piece's state and whether it carries that tag. */
    internal fun mobileRuns(work: List<Pair<WorkInfo.State, Boolean>>): Boolean = work.any { (state, mobile) -> mobile && state == WorkInfo.State.RUNNING }

    /** [mobileRuns] on this phone. Unreadable work is no mobile run: the caller then does what it always did. Blocking: off the main thread. */
    fun mobileRunning(context: Context): Boolean = try {
        mobileRuns(WorkManager.getInstance(context.applicationContext).getWorkInfosByTag(TAG).get().map { it.state to (TAG_MOBILE in it.tags) })
    } catch (e: Exception) {
        false
    }

    /**
     * A mobile run has left its work: the Wi-Fi backup's look is queued ([CloudAuto.lookOnWifi]), as work that waits for the charger, an
     * unmetered network and a battery that is not low like every look of it. It starts nothing itself. Blocking.
     */
    internal fun lookAfterMobile(context: Context) {
        try {
            CloudAuto.lookOnWifi(context.applicationContext)
        } catch (e: Exception) {
            Log.w("PhotoBackup", "lookAfterMobile: the look could not be queued, ${e.javaClass.simpleName}")
        }
    }

    /**
     * Whether a selection's work of one name ([work]) is started afresh once a run over the library has left: it was started before, found
     * the run going and now waits out WorkManager's back-off, which grows with every such wait (30 s times the start count, up to five hours).
     * Not while a piece of it runs.
     */
    internal fun waitsOutBackOff(work: List<Piece>): Boolean =
        work.none { it.state == WorkInfo.State.RUNNING } && work.any { it.state == WorkInfo.State.ENQUEUED && it.starts > 0 }

    /**
     * A run over the library has left its work: a selection that waited behind it is queued afresh, so it goes next and at once (its
     * constraints allowing) instead of at the end of a back-off. One fresh piece of work takes the place of that name's chain: it runs over
     * whatever of the set waits. Through the gate of every retry, so a Stop or a change of destination that came first wins. Blocking.
     */
    internal fun nudgeSelection(context: Context) {
        val app = context.applicationContext
        try {
            val seen = cancelsSeen()
            val target = destinationOf(BackupStores.config(app).flow.value) ?: return
            val wm = WorkManager.getInstance(app)
            for (kind in listOf(SelectedWork.WIFI, SelectedWork.MOBILE)) {
                if (!waitsOutBackOff(pieces(wm.getWorkInfosForUniqueWork(uniqueSelected(kind)).get()))) continue
                retryGate.enqueue(seen, target, { destinationOf(BackupStores.config(app).flow.value) }) {
                    wm.enqueueUniqueWork(uniqueSelected(kind), ExistingWorkPolicy.REPLACE, request(app, auto = false, forTarget = target, selected = kind))
                }
            }
        } catch (e: Exception) {
            Log.w("PhotoBackup", "nudgeSelection: the selection's work could not be read, ${e.javaClass.simpleName}")
        }
    }

    /** A backup run is going now (not one that only waits), as work or as a job. Blocking: off the main thread. */
    fun runningNow(context: Context): Boolean {
        val app = context.applicationContext
        return WorkManager.getInstance(app).getWorkInfosByTag(TAG).get().any { it.state == WorkInfo.State.RUNNING } || BackupJobs.running()
    }

    private fun workState(context: Context): Flow<BackupWorkState> = WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG).map { infos ->
        val running = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
        val queued = infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
        val p = running?.progress
        val work = infos.map { RetryWork(it.state, it.tags, it.runAttemptCount, it.nextScheduleTimeMillis) }
        val retryAt = if (running != null) 0L else retryAtOf(work)
        val startsAt = if (running != null) 0L else startsAtOf(work)
        BackupWorkState(
            running = running != null,
            queued = queued && running == null,
            done = p?.getInt(BackupWorker.KEY_DONE, 0) ?: 0,
            total = p?.getInt(BackupWorker.KEY_TOTAL, 0) ?: 0,
            bytesDone = p?.getLong(BackupWorker.KEY_BYTES, 0) ?: 0,
            bytesTotal = p?.getLong(BackupWorker.KEY_BYTES_TOTAL, 0) ?: 0,
            retryAtMs = retryAt,
            startsAtMs = startsAt,
            queuedAuto = running == null && infos.any { (it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED) && TAG_AUTO in it.tags },
            selectedRunning = running != null && TAG_SELECTED in running.tags,
            queuedMobile = running == null && onlyMobileWaits(infos.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }.map { TAG_MOBILE in it.tags }),
        )
    }

    /** [waitingAreMobile]: for each piece of work that waits, whether it is the mobile run. True when some wait and all are. */
    internal fun onlyMobileWaits(waitingAreMobile: List<Boolean>): Boolean = waitingAreMobile.isNotEmpty() && waitingAreMobile.all { it }

    /** What the page needs of a piece of work to tell a retry that is waiting out its delay from work that only waits for the network or the charger. */
    internal class RetryWork(val state: WorkInfo.State, val tags: Set<String>, val runAttemptCount: Int, val nextScheduleMs: Long)

    /** When the next queued piece of work is due to start (epoch ms), or 0: the earliest time of work that waits ([WorkInfo.State.ENQUEUED]); one with no time of its own has none. */
    internal fun startsAtOf(work: List<RetryWork>): Long =
        work.filter { it.state == WorkInfo.State.ENQUEUED }.minOfOrNull { it.nextScheduleMs }?.takeIf { it != Long.MAX_VALUE } ?: 0L

    /**
     * When the app's own retry that is still inside its delay is run (epoch ms), or 0. **Only work that has not started yet counts** (`runAttemptCount == 0`):
     * the retry's tag stays on it for its whole life, so after it reached the bucket and WorkManager's own back-off queued it again (heat, memory, battery, a
     * pacing stop) it is no longer a retry for a bucket that could not be reached, and the card must not say so.
     */
    internal fun retryAtOf(work: List<RetryWork>): Long =
        work.filter { it.state == WorkInfo.State.ENQUEUED && TAG_RETRY in it.tags && it.runAttemptCount == 0 }.minOfOrNull { it.nextScheduleMs }?.takeIf { it != Long.MAX_VALUE } ?: 0L
}

/**
 * The order that lets a Stop win against a retry ([BackupScheduler.retryGate]): [cancelling] counts a cancel and issues it under the lock; [enqueue] queues a
 * retry under the same lock only when no cancel was counted since [seen] and the destination is still [forTarget].
 */
internal class RetryGate {
    private val lock = Any()
    private var cancels = 0L

    fun cancels(): Long = synchronized(lock) { cancels }

    /** Counts a cancel and issues it ([cancel] must only start it: what it returns is waited for outside the lock). */
    fun <T> cancelling(cancel: () -> T): T = synchronized(lock) {
        cancels++
        cancel()
    }

    /** Runs [queue] unless a cancel happened since [seen] or the destination ([current]) is no longer [forTarget]. True when it ran. */
    fun enqueue(seen: Long, forTarget: String, current: () -> String?, queue: () -> Unit): Boolean = synchronized(lock) {
        if (cancels != seen || current() != forTarget) return false
        queue()
        true
    }

    /**
     * [enqueue] through this gate and [other] at once: [queue] runs only when neither counted a cancel since ([seen], [otherSeen]). This
     * gate's lock is always the outer one, and a cancel takes one lock only, so the two cannot wait for each other.
     */
    fun enqueueWith(seen: Long, other: RetryGate, otherSeen: Long, forTarget: String, current: () -> String?, queue: () -> Unit): Boolean = synchronized(lock) {
        if (cancels != seen) return false
        other.enqueue(otherSeen, forTarget, current, queue)
    }
}
