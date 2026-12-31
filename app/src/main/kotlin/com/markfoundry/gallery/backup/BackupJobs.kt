package com.markfoundry.gallery.backup

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import androidx.work.WorkInfo
import com.markfoundry.gallery.log.Log
import com.markfoundry.sealedbucket.backup.BackupProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * "Back up now" to a bucket as a **user-initiated data transfer job** (Android 14 and newer; docs/BACKUP_UNATTENDED.md section 2). Such a job is
 * not a foreground service: it does not spend the six hours a day Android 15 gives the `dataSync` type, it is not ended after ten minutes like
 * plain work, and it shows in Android's list of running apps with a Stop of its own. Android accepts it only while the app is in front, which a
 * press is; anything it refuses goes to WorkManager as before ([route]).
 *
 * The run is the same one ([BackupRun]); this file is only its second host. Pure parts first, so they are unit tests ([BackupJobsTest]).
 */
internal object BackupJobs {
    private const val TAG = "PhotoBackup"

    /** The job's id, in a namespace of its own: WorkManager's job ids never meet it. */
    private const val JOB_ID = 1
    private const val NAMESPACE = "photo-backup"
    const val KEY_FOR_TARGET = "forTarget"

    /** Only a press, only for a bucket (a job of this kind must name a network, and a drive needs none), only where the job exists. */
    fun usesJob(sdk: Int, cloud: Boolean, auto: Boolean): Boolean = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && cloud && !auto

    /**
     * How a start is routed: the job when it is used and Android accepts it, else WorkManager. A press while a job waits or runs does nothing
     * (scheduling the id again would stop the one that is going), as a press while work runs does nothing.
     */
    fun route(uses: Boolean, jobActive: () -> Boolean, schedule: () -> Boolean, enqueue: () -> Unit) {
        if (uses) {
            if (jobActive()) return
            if (schedule()) return
        }
        enqueue()
    }

    /** What the job shows of itself, for the page. */
    data class JobState(val running: Boolean = false, val queued: Boolean = false, val done: Int = 0, val total: Int = 0, val bytesDone: Long = 0, val bytesTotal: Long = 0)

    /** The page's state from the work's and the job's: a run that is going is what is shown, and a job that waits reads as queued work. */
    fun merge(work: BackupWorkState, job: JobState): BackupWorkState = when {
        work.running -> work
        job.running -> BackupWorkState(running = true, done = job.done, total = job.total, bytesDone = job.bytesDone, bytesTotal = job.bytesTotal)
        // A press's job waits for Wi-Fi: the line of the mobile run alone is not the one to show.
        job.queued -> work.copy(queued = true, queuedMobile = false)
        else -> work
    }

    /** A stop that is a cancel: the app's own (Stop, a change of destination) or the user's in Android's list of running apps. */
    fun cancelled(stopCode: Int?): Boolean = stopCode == WorkInfo.STOP_REASON_CANCELLED_BY_APP || stopCode == WorkInfo.STOP_REASON_USER

    /**
     * Whether Android is asked to run a stopped job again. Not after a cancel, and not after its time limit: that run goes on as WorkManager
     * work ([SliceEnd.Next.CONTINUE_FRESH]) and must not have the job beside it.
     */
    fun reschedulesAfterStop(stopCode: Int): Boolean = !cancelled(stopCode) && !BackupWhy.isTimeLimit(stopCode)

    private val live = MutableStateFlow(JobState())

    /** The job's state: what the process knows, and at the first look whether a job from before this process still waits. */
    fun state(context: Context): Flow<JobState> {
        val app = context.applicationContext
        return live.onStart { if (!live.value.running && pending(app)) live.value = JobState(queued = true) }
    }

    fun running(): Boolean = live.value.running

    /** A job waits or runs. Blocking (a call to the system). */
    fun active(context: Context): Boolean = running() || pending(context.applicationContext)

    private fun pending(app: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && try {
            scheduler(app)?.getPendingJob(JOB_ID) != null
        } catch (e: RuntimeException) {
            false
        }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun scheduler(app: Context): JobScheduler? = app.getSystemService(JobScheduler::class.java)?.forNamespace(NAMESPACE)

    /**
     * Asks Android for the job. False when it says no (the app is not in front, a rule of the phone's, a build without the job): the caller
     * queues WorkManager work instead. [chargingOnly] is the user's "Only while charging"; the network is always an unmetered one.
     */
    fun schedule(context: Context, forTarget: String, chargingOnly: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val app = context.applicationContext
        return try {
            val info = JobInfo.Builder(JOB_ID, ComponentName(app, BackupJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setRequiresCharging(chargingOnly)
                .setExtras(PersistableBundle().apply { putString(KEY_FOR_TARGET, forTarget) })
                .build()
            val accepted = scheduler(app)?.schedule(info) == JobScheduler.RESULT_SUCCESS
            if (accepted) live.value = JobState(queued = true)
            Log.i(TAG, "start: a transfer job was asked for, accepted=$accepted")
            accepted
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "start: the transfer job was refused, ${e.javaClass.simpleName}")
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "start: the transfer job was refused, ${e.javaClass.simpleName}")
            false
        } catch (e: IllegalStateException) {
            Log.w(TAG, "start: the transfer job was refused, ${e.javaClass.simpleName}")
            false
        }
    }

    /** Stop, or a change that must not happen under a run: the job is cancelled, waiting or running (a running one is told to stop and ends at its next file). */
    fun cancel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        try {
            scheduler(context.applicationContext)?.cancel(JOB_ID)
        } catch (e: RuntimeException) {
            Log.w(TAG, "cancel: the transfer job could not be cancelled, ${e.javaClass.simpleName}")
        }
        if (!live.value.running) live.value = JobState()
    }

    internal fun started() {
        live.value = JobState(running = true)
    }

    internal fun progress(p: BackupProgress) {
        live.value = JobState(running = true, done = p.done, total = p.total, bytesDone = p.bytesDone, bytesTotal = p.bytesTotal)
    }

    /** The run has left the job. [waits]: Android runs it again later (a pause, a constraint). */
    internal fun ended(waits: Boolean) {
        live.value = JobState(queued = waits)
    }
}

/** The job itself: Android binds it, [onStartJob] shows the notification at once (a job of this kind must) and runs the backup off the main thread. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class BackupJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var host: JobHost? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val notifier = BackupNotifier(applicationContext)
        setNotification(params, BackupNotices.NOTIFICATION_ID, notifier.notification(BackupNotices.of(null)), JOB_END_NOTIFICATION_POLICY_REMOVE)
        val carried = JobHost(this, params, notifier)
        host = carried
        BackupJobs.started()
        scope.launch {
            val next = BackupRun(applicationContext, carried).guarded()
            // After a stop Android has its answer already (onStopJob); otherwise a run that paused is run again by it.
            val again = next == RunNext.AGAIN && !carried.stopped
            BackupJobs.ended(waits = again || (carried.stopCode?.let(BackupJobs::reschedulesAfterStop) ?: false))
            jobFinished(params, again)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val code = params.stopReason
        host?.stop(code)
        // Stopped in Android's list of running apps while it waited or ran: the user's Stop, remembered like the page's.
        if (BackupStops.isUsers(code)) BackupStops.user(BackupWatch.store(applicationContext), System.currentTimeMillis())
        return BackupJobs.reschedulesAfterStop(code)
    }

    private class JobHost(private val service: BackupJobService, private val params: JobParameters, private val notifier: BackupNotifier) : BackupHost {
        @Volatile private var code: Int? = null

        fun stop(reason: Int) {
            code = reason
        }

        override val auto: Boolean get() = false
        override val forTarget: String? get() = params.extras.getString(BackupJobs.KEY_FOR_TARGET)
        override val stopped: Boolean get() = code != null
        override val keepsAsking: Boolean get() = true

        /** JobParameters' stop reasons are the numbers WorkManager's are ([BackupJobsTest]). */
        override val stopCode: Int? get() = code

        override fun cancelledByUser(): Boolean = BackupJobs.cancelled(code)

        /** Shown since the job began ([onStartJob]). */
        override suspend fun show(notice: BackupNotice): Boolean = true

        override fun progress(p: BackupProgress, shown: Boolean) {
            BackupJobs.progress(p)
            if (!stopped) service.setNotification(params, BackupNotices.NOTIFICATION_ID, notifier.notification(BackupNotices.of(p)), JOB_END_NOTIFICATION_POLICY_REMOVE)
        }

        /** Nothing to take out: Android was told not to run the job again after its time limit ([BackupJobs.reschedulesAfterStop]). */
        override fun retire() = Unit
    }
}
