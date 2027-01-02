package com.markfoundry.gallery.backup

import android.content.Context
import android.database.sqlite.SQLiteException
import android.provider.MediaStore
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.markfoundry.gallery.backup.BackupAutoRule.CloudNo
import com.markfoundry.gallery.backup.BackupAutoRule.CloudPhone
import com.markfoundry.gallery.backup.cloud.CloudStores
import com.markfoundry.gallery.backup.cloud.restore.RestoreScheduler
import com.markfoundry.gallery.data.Access
import com.markfoundry.gallery.data.MediaAccess
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.data.MediaRead
import com.markfoundry.gallery.data.MediaSource
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.log.Log
import com.markfoundry.gallery.perf.Perf
import com.markfoundry.gallery.ui.backup.KeepGoingPhone
import com.markfoundry.gallery.ui.models.Connection
import com.markfoundry.gallery.ui.models.DeviceConditions
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.LedgerFacts
import com.markfoundry.sealedbucket.backup.LedgerFull
import com.markfoundry.sealedbucket.backup.cloud.engine.planOnEngine
import com.markfoundry.sealedbucket.domain.BackupSource
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the automatic cloud backup's look reads from the phone, one to one: the seam where tests stand in for the phone ([CloudAutoLookTest]). */
internal interface CloudAutoEnv {
    fun config(): BackupConfig
    fun cloud(): CloudConfig

    /** The app may read photos at all (any access but none). */
    fun canRead(): Boolean
    fun phone(): CloudPhone

    /** The library as MediaStore has it now, or null when it could not be read. */
    fun items(): List<MediaItem>?

    /** The files a run would take now, or null while a Vault import holds the backup ([BackupPreflight.sources]). */
    fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>?
    fun ledger(): BackupLedger

    /** Any backup work or transfer job is queued or running, a press included. */
    fun active(): Boolean

    /** A restore from the bucket is queued or going. */
    fun restoring(): Boolean

    /** What the backup remembers ([BackupWatchState]): the last automatic start, a Stop of the user's, a slice that copied nothing, the files a background run leaves out. */
    fun watch(): BackupWatchState

    /** An automatic run would get the foreground on this phone (battery use is Unrestricted), so no file is too big for it. */
    fun foreground(): Boolean

    /** Starts the automatic run for the bucket [forTarget] and remembers [nowMs] as the last start. */
    fun start(forTarget: String, nowMs: Long)

    /** Remembers since when [pending] files wait, and [big] of them for a run with the foreground ([BackupTruth.saw]); answers with what is remembered now. */
    fun sawPending(pending: Int, big: Int, nowMs: Long): BackupWatchState

    /** A backup run is going now. */
    fun running(): Boolean

    /** Tells the user [alert] (a notice, when it is due): files that waited more than a day, or large files that did. */
    fun tell(alert: BackupAlert, nowMs: Long)
}

/**
 * "Back up automatically while charging on Wi-Fi" ([BackupAutoRule.cloudStart]): the look that decides, taken about every six hours and soon
 * after new photos, by work that runs only while the phone charges on an unmetered network ([CloudAuto]). The phone's state is asked before
 * the library is read, and nothing the ledger or the system says can end the work: a look that fails is no start.
 */
internal class CloudAutoLook(private val env: CloudAutoEnv) {
    /** Null when it started a run, else why it did not. */
    fun look(nowMs: Long): CloudNo? {
        val config = env.config()
        val cloud = env.cloud()
        val target = config.cloudTarget
        val canRead = env.canRead()
        val phone = env.phone()
        val active = env.active()
        val restoring = env.restoring()
        val watch = env.watch()
        fun rule(pending: Int, held: Boolean, last: BackupFinish?) =
            BackupAutoRule.cloudStart(cloud.autoBackup, target != null, cloud.allowed, canRead, phone, pending, active, restoring, held, last, watch.lastAutoStartMs, nowMs, watch.userStopAtMs, watch.noProgressAtMs)
        // First with what costs nothing: a phone on battery or on mobile data reads no library and no ledger.
        rule(pending = 1, held = false, last = null)?.let { return it }
        target!!
        try {
            val items = env.items() ?: return CloudNo.NO_PHOTO_ACCESS
            val sources = env.sources(config, items)
            val ledger = env.ledger()
            val waiting = if (sources == null) emptyList() else LedgerFacts.of(ledger, target).planOnEngine(sources)?.pending ?: run {
                // Not known, which is not "nothing waits": nothing is remembered of it.
                Log.w(TAG, "auto: the backup engine cannot be used, no look this time")
                return CloudNo.NOTHING_NEW
            }
            // Files that only a run with the foreground can finish do not start a run in the background: it would have nothing it could do.
            val big = if (env.foreground()) 0 else BigFiles.count(waiting, watch, nowMs)
            env.sawPending(waiting.size, big, nowMs)
            val pending = waiting.size - big
            rule(pending, held = sources == null, last = ledger.lastFinish(target))?.let { return it }
            Log.i(TAG, "auto: charging on an unmetered network and $pending files are new, starting a backup")
            env.start(target, nowMs)
            return null
        } catch (e: LedgerFull) {
            Log.w(TAG, "auto: the backup's list could not be read, no look this time")
        } catch (e: SQLiteException) {
            Log.w(TAG, "auto: the backup's list could not be read, ${e.javaClass.simpleName}")
        }
        return CloudNo.NOTHING_NEW
    }

    private companion object {
        const val TAG = "PhotoBackup"
    }
}

/**
 * The look that notices a backup gone stale ([BackupTruth.stale]): files waiting for more than a day with nothing copied in that day. Taken twice a
 * day by work that waits for nothing, since a phone that is never on the charger at home is exactly the one whose backup goes stale. It reads the
 * library and the ledger, starts nothing and sends nothing.
 */
internal class CloudWatchLook(private val env: CloudAutoEnv) {
    /** True when it told the user. */
    fun look(nowMs: Long): Boolean {
        val config = env.config()
        val target = config.cloudTarget ?: return false
        if (!env.canRead()) return false
        try {
            val items = env.items() ?: return false
            val sources = env.sources(config, items) ?: return false
            val ledger = env.ledger()
            val waiting = LedgerFacts.of(ledger, target).planOnEngine(sources)?.pending ?: return false
            val pending = waiting.size
            // Large files wait for a press only while the app starts runs by itself and those get no foreground.
            val big = if (!env.cloud().autoBackup || env.foreground()) 0 else BigFiles.count(waiting, env.watch(), nowMs)
            val state = env.sawPending(pending, big, nowMs)
            if (env.running()) return false
            if (BackupTruth.stale(state, pending, nowMs)) {
                env.tell(BackupAlerts.stale(pending), nowMs)
                return true
            }
            // New photos copied every night keep the backup from being stale, and the large files still do not go: told on their own count.
            if (BackupTruth.bigStale(state, big, nowMs)) {
                env.tell(BackupAlerts.largeWaiting(big), nowMs)
                return true
            }
            return false
        } catch (e: LedgerFull) {
            return false
        } catch (e: SQLiteException) {
            return false
        }
    }
}

/**
 * The work behind the automatic cloud backup. Two pieces (and two more of the same shape, with other constraints, while new items may go on mobile
 * data: [ensureMobile]), both waiting for the charger, an unmetered network and a battery that is not low, and
 * neither tagged as backup work (the page shows a run, not a look):
 *
 * - **every six hours** ([EVERY_HOURS]), periodic work that WorkManager keeps in its own database across a restart of the app and of the phone;
 * - **soon after new photos**, one piece of work that waits for a change of the library (MediaStore's content trigger) and is queued again by each
 *   look, since such work runs once.
 *
 * Each runs [CloudAutoLook]; the run it starts is ordinary backup work with `auto` set ([BackupScheduler.start]).
 */
object CloudAuto {
    private const val TAG = "PhotoBackup"
    internal const val UNIQUE_EVERY = "photo-backup-auto-every"
    internal const val UNIQUE_NEW = "photo-backup-auto-new"
    internal const val UNIQUE_WATCH = "photo-backup-watch"

    /** The looks of the backup that may use mobile data ([CloudMobileLook]), and the look a mobile run asks for when it finds Wi-Fi ([lookOnWifi]). */
    internal const val UNIQUE_MOBILE_EVERY = "photo-backup-mobile-every"
    internal const val UNIQUE_MOBILE_NEW = "photo-backup-mobile-new"
    internal const val UNIQUE_AFTER_MOBILE = "photo-backup-auto-after-mobile"

    /** How often the look for a stale backup is taken ([CloudWatchLook]). It waits for nothing: no charger, no network. */
    const val WATCH_HOURS = 12L

    /** How often the periodic look is due. Android's own floor for periodic work is fifteen minutes. */
    const val EVERY_HOURS = 6L

    /** A change of the library is waited on this long for more changes (a burst of photos is one look), and at most [NEW_MAX_SECONDS]. */
    internal const val NEW_QUIET_SECONDS = 60L
    internal const val NEW_MAX_SECONDS = 10 * 60L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Whether the automatic backup's work should exist for these settings: a bucket is the destination and the switch is on. */
    internal fun wanted(config: BackupConfig, cloud: CloudConfig): Boolean = config.isCloud && cloud.autoBackup

    /** The look for a stale backup exists for every bucket, whatever the switch says: a backup that only starts on a press goes stale soonest. */
    internal fun watched(config: BackupConfig): Boolean = config.isCloud

    /** What both pieces of work wait for. */
    internal fun constraints(): Constraints.Builder = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.UNMETERED)
        .setRequiresCharging(true)
        .setRequiresBatteryNotLow(true)

    /**
     * Puts the work in place, or takes it away, to fit the settings as they are now. Called when the app starts, when a bucket is set up or
     * forgotten and when the switch changes. Work that is already queued is kept as it is, so calling this often costs nothing. Off the main thread.
     */
    fun ensure(context: Context) {
        val app = context.applicationContext
        scope.launch { ensureNow(app) }
    }

    /** [ensure], done before it returns. Blocking. */
    internal fun ensureNow(app: Context) {
        val wm = WorkManager.getInstance(app)
        if (watched(BackupStores.config(app).flow.value)) {
            wm.enqueueUniquePeriodicWork(
                UNIQUE_WATCH, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CloudAutoWorker>(WATCH_HOURS, TimeUnit.HOURS).setInputData(workDataOf(CloudAutoWorker.KEY_WATCH to true)).build(),
            )
        } else {
            wm.cancelUniqueWork(UNIQUE_WATCH)
        }
        ensureMobile(app, wm)
        if (!wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value)) {
            wm.cancelUniqueWork(UNIQUE_EVERY)
            wm.cancelUniqueWork(UNIQUE_NEW)
            wm.cancelUniqueWork(UNIQUE_AFTER_MOBILE)
            return
        }
        wm.enqueueUniquePeriodicWork(
            UNIQUE_EVERY, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CloudAutoWorker>(EVERY_HOURS, TimeUnit.HOURS).setConstraints(constraints().build()).build(),
        )
        armNew(app, ExistingWorkPolicy.KEEP)
    }

    /**
     * The mobile backup's two looks, in place only while "Back up new items on mobile data" is allowed and the automatic backup is on
     * ([MobileData.wanted]). Pieces of their own with constraints of their own ([MobileData.constraints]): the Wi-Fi backup's two pieces above
     * wait for what they always did.
     */
    private fun ensureMobile(app: Context, wm: WorkManager) {
        if (!MobileData.wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value)) {
            wm.cancelUniqueWork(UNIQUE_MOBILE_EVERY)
            wm.cancelUniqueWork(UNIQUE_MOBILE_NEW)
            return
        }
        wm.enqueueUniquePeriodicWork(
            UNIQUE_MOBILE_EVERY, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CloudAutoWorker>(EVERY_HOURS, TimeUnit.HOURS).setConstraints(MobileData.constraints().build()).setInputData(workDataOf(CloudAutoWorker.KEY_MOBILE to true)).build(),
        )
        armMobileNew(app, ExistingWorkPolicy.KEEP)
    }

    /** [armNew] for the mobile backup: the same triggers and the same quiet time, its own constraints. */
    internal fun armMobileNew(app: Context, policy: ExistingWorkPolicy) {
        val waitsForNew = MobileData.constraints()
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(NEW_QUIET_SECONDS, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(NEW_MAX_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            UNIQUE_MOBILE_NEW, policy,
            OneTimeWorkRequestBuilder<CloudAutoWorker>().setConstraints(waitsForNew).setInputData(workDataOf(CloudAutoWorker.KEY_MOBILE to true, CloudAutoWorker.KEY_NEW to true)).build(),
        )
    }

    /**
     * A mobile run came to start and found Wi-Fi: it does nothing, and the Wi-Fi backup's look is asked for once more, as work that waits for
     * the charger, an unmetered network and a battery that is not low like every look of it ([constraints]). Without this the look that came
     * while the mobile run still waited (and counted it as a run) would be the last for hours.
     */
    internal fun lookOnWifi(app: Context) {
        WorkManager.getInstance(app).enqueueUniqueWork(
            UNIQUE_AFTER_MOBILE, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<CloudAutoWorker>().setConstraints(constraints().build()).setInitialDelay(NEW_QUIET_SECONDS, TimeUnit.SECONDS).build(),
        )
    }

    @Volatile private var lastMobileLookMs = 0L

    /** One look of the mobile backup, on this phone, unless [forNew] and one was taken a moment ago ([looks]). Blocking. */
    internal fun mobileLookNow(app: Context, nowMs: Long = System.currentTimeMillis(), forNew: Boolean = false): MobileData.No? {
        if (!looks(forNew, lastMobileLookMs, nowMs)) return MobileData.No.HELD
        lastMobileLookMs = nowMs
        MobileRun.settleDay(app, nowMs)
        val no = CloudMobileLook(DeviceCloudAutoEnv(app)).look(nowMs)
        if (no != null) {
            val why = no.name.lowercase(Locale.ROOT)
            Log.i(TAG, "mobile: no start, why=$why")
        }
        return no
    }

    /** Queues the look that waits for new photos. [policy]: KEEP from outside, REPLACE from the look itself (it has just run and must wait again). */
    internal fun armNew(app: Context, policy: ExistingWorkPolicy) {
        val waitsForNew = constraints()
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(NEW_QUIET_SECONDS, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(NEW_MAX_SECONDS, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            UNIQUE_NEW, policy,
            OneTimeWorkRequestBuilder<CloudAutoWorker>().setConstraints(waitsForNew).setInputData(workDataOf(CloudAutoWorker.KEY_NEW to true)).build(),
        )
    }

    /** A look that new photos asked for reads the whole library: at most one in this long. The six-hourly look is always taken. */
    internal const val NEW_LOOK_GAP_MS = 15 * 60_000L

    @Volatile private var lastLookMs = 0L

    /** Whether a look is taken now. [forNew]: new photos asked for it. [lastMs]: the last look in this process, 0 for none. */
    internal fun looks(forNew: Boolean, lastMs: Long, nowMs: Long): Boolean = !forNew || !BackupStops.holds(lastMs, NEW_LOOK_GAP_MS, nowMs)

    /** One look, on this phone, unless [forNew] and one was taken a moment ago. Blocking. */
    internal fun lookNow(app: Context, nowMs: Long = System.currentTimeMillis(), forNew: Boolean = false): CloudNo? {
        if (!looks(forNew, lastLookMs, nowMs)) {
            Log.i(TAG, "auto: no look, one was taken less than ${NEW_LOOK_GAP_MS / 60_000} minutes ago")
            return CloudNo.TOO_SOON
        }
        lastLookMs = nowMs
        val no = CloudAutoLook(DeviceCloudAutoEnv(app)).look(nowMs)
        if (no != null) {
            val why = no.name.lowercase(Locale.ROOT)
            Log.i(TAG, "auto: no start, why=$why")
        }
        return no
    }
}

/** The look as WorkManager work: light, never in the foreground, and it never fails (a look that cannot be taken is taken at the next one). */
class CloudAutoWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        if (inputData.getBoolean(KEY_WATCH, false)) {
            try {
                if (CloudAuto.watched(BackupStores.config(app).flow.value)) CloudWatchLook(DeviceCloudAutoEnv(app)).look(System.currentTimeMillis()) else CloudAuto.ensureNow(app)
            } catch (e: RuntimeException) {
                Log.w("PhotoBackup", "watch: the look could not be taken, ${e.javaClass.simpleName}")
            }
            return@withContext Result.success()
        }
        if (inputData.getBoolean(KEY_MOBILE, false)) return@withContext mobileLook(app)
        // A look left over from a bucket that is gone, or from before the switch was turned off, takes its own work away and does nothing else.
        if (!CloudAuto.wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value)) {
            CloudAuto.ensureNow(app)
            return@withContext Result.success()
        }
        try {
            CloudAuto.lookNow(app, forNew = inputData.getBoolean(KEY_NEW, false))
        } catch (e: RuntimeException) {
            Log.w("PhotoBackup", "auto: the look could not be taken, ${e.javaClass.simpleName}")
        }
        // Work that waited for new photos has run and is over: the next change needs a new one. Last, since replacing it ends this work.
        if (inputData.getBoolean(KEY_NEW, false)) CloudAuto.armNew(app, ExistingWorkPolicy.REPLACE)
        Result.success()
    }

    /** The mobile backup's look ([CloudMobileLook]): never a look of the Wi-Fi backup, whatever network it wakes on. */
    private fun mobileLook(app: Context): Result {
        // Left over from before its switch was turned off: it takes its own work away and does nothing else.
        if (!MobileData.wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value)) {
            CloudAuto.ensureNow(app)
            return Result.success()
        }
        try {
            CloudAuto.mobileLookNow(app, forNew = inputData.getBoolean(KEY_NEW, false))
        } catch (e: RuntimeException) {
            Log.w("PhotoBackup", "mobile: the look could not be taken, ${e.javaClass.simpleName}")
        }
        if (inputData.getBoolean(KEY_NEW, false)) CloudAuto.armMobileNew(app, ExistingWorkPolicy.REPLACE)
        return Result.success()
    }

    internal companion object {
        const val KEY_NEW = "new"
        const val KEY_WATCH = "watch"
        const val KEY_MOBILE = "mobile"
    }
}

/** [CloudAutoEnv] on this phone. */
internal class DeviceCloudAutoEnv(private val app: Context) : MobileEnv {
    override fun link(): MobileData.Link = MobileRun.link(app)

    override fun startMobile(forTarget: String, nowMs: Long) {
        BackupWatch.store(app).update { it.copy(lastMobileStartMs = nowMs) }
        BackupScheduler.startMobile(app, forTarget)
    }

    override fun config(): BackupConfig = BackupStores.config(app).flow.value
    override fun cloud(): CloudConfig = CloudStores.config(app).flow.value
    override fun canRead(): Boolean = MediaAccess.current(app) != Access.NONE

    override fun phone(): CloudPhone {
        val job = BackupPass.job(auto = true)
        val state = if (Perf.isReady) Perf.deviceState() else null
        return CloudPhone(
            charging = state?.charging ?: true,
            unmetered = DeviceConditions.connection(app) == Connection.WIFI,
            batterySaver = state?.batterySaver ?: false,
            memoryShort = state != null && PacerPause.memoryShort(state, job),
        )
    }

    override fun items(): List<MediaItem>? = (MediaSource.read(app) as? MediaRead.Items)?.items
    override fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>? = BackupPreflight.sources(config, items, VaultImportHold.dir(app))
    override fun ledger(): BackupLedger = BackupStores.ledger(app)
    override fun active(): Boolean = BackupScheduler.activeNow(app)
    override fun restoring(): Boolean = RestoreScheduler.active(app)
    override fun watch(): BackupWatchState = BackupWatch.store(app).flow.value
    override fun foreground(): Boolean = KeepGoingPhone.read(app).unrestricted

    override fun start(forTarget: String, nowMs: Long) {
        val store = BackupWatch.store(app)
        // A phone that had its bucket before the app started backups by itself is told once that it does now.
        // Told only when it can be shown: with notifications off the Back up page says it instead, until it is dismissed.
        val tells = BackupAlerts.tellsAutoOn(store.flow.value, Perf.appVisible) && BackupAlertPoster.canShow(app)
        if (tells) BackupAlertPoster.post(app, BackupAlerts.autoOn(), nowMs)
        store.update { it.copy(lastAutoStartMs = nowMs, autoToldAtMs = if (tells) nowMs else it.autoToldAtMs) }
        BackupScheduler.start(app, auto = true, forTarget = forTarget)
    }

    override fun sawPending(pending: Int, big: Int, nowMs: Long): BackupWatchState {
        val store = BackupWatch.store(app)
        // Written only when it changes: a look twice a day must not write the same file twice a day.
        if (BackupTruth.saw(store.flow.value, pending, big, nowMs) !== store.flow.value) store.update { BackupTruth.saw(it, pending, big, nowMs) }
        return store.flow.value
    }

    override fun running(): Boolean = BackupScheduler.runningNow(app)

    override fun tell(alert: BackupAlert, nowMs: Long) = BackupTell.tell(app, alert, nowMs)
}
