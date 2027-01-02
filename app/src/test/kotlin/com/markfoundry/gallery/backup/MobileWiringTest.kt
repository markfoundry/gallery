package com.markfoundry.gallery.backup

import androidx.work.NetworkType
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.MobileData.Link
import com.markfoundry.gallery.backup.MobileData.No
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.models.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How "Back up new items on mobile data" is put into the backup's work: as pieces of its own beside the Wi-Fi backup's, which wait for what
 * they always did. The rules are tested where they live ([MobileDataTest], [CloudMobileLookTest]); this reads the code that calls them.
 */
class MobileWiringTest {
    private val bucket = BackupConfig(cloudTarget = "cloud:h/b/", destName = "b on h")
    private val allowed = CloudConfig(mobileData = true, mobileConsentAtMs = 5)
    private val mobile = Link(Connection.MOBILE, roaming = false, dataSaver = false)

    private fun src(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)
    private val worker by lazy { src("backup/BackupWorker.kt") }
    private val auto by lazy { src("backup/CloudAuto.kt") }

    // ---- the Wi-Fi backup is as it was

    @Test
    fun theWifiBackupsLooksAndRunsWaitForWhatTheyAlwaysDid() {
        val look = CloudAuto.constraints().build()
        assertEquals(NetworkType.UNMETERED, look.requiredNetworkType)
        assertTrue(look.requiresCharging() && look.requiresBatteryNotLow())
        val run = BackupScheduler.constraints(auto = true, cloud = true, chargingOnly = BackupScheduler.needsCharger(auto = true, chargingOnly = false))
        assertEquals(NetworkType.UNMETERED, run.requiredNetworkType)
        assertTrue("an automatic run on Wi-Fi still waits for the charger", run.requiresCharging() && run.requiresBatteryNotLow())
        val press = BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = false)
        assertEquals(NetworkType.UNMETERED, press.requiredNetworkType)
        assertEquals(NetworkType.CONNECTED, BackupScheduler.constraints(auto = false, cloud = true, chargingOnly = false, anyNetwork = true).requiredNetworkType)
        // Neither rule takes the mobile switch: nothing the user allows for mobile data can loosen them.
        assertTrue(auto.contains("internal fun constraints(): Constraints.Builder = Constraints.Builder()\n        .setRequiredNetworkType(NetworkType.UNMETERED)\n        .setRequiresCharging(true)\n        .setRequiresBatteryNotLow(true)"))
        assertTrue(worker.contains("internal fun constraints(auto: Boolean, cloud: Boolean, chargingOnly: Boolean, anyNetwork: Boolean = false): Constraints = Constraints.Builder()"))
        assertTrue(worker.contains("it.setRequiredNetworkType(if (anyNetwork) NetworkType.CONNECTED else NetworkType.UNMETERED)"))
        assertTrue("an automatic run always needs the charger", worker.contains("internal fun needsCharger(auto: Boolean, chargingOnly: Boolean): Boolean = auto || chargingOnly"))
    }

    @Test
    fun theWifiBackupsTwoPiecesAreQueuedWithTheirOwnConstraintsStill() {
        assertTrue(auto.contains("PeriodicWorkRequestBuilder<CloudAutoWorker>(EVERY_HOURS, TimeUnit.HOURS).setConstraints(constraints().build()).build()"))
        val arm = auto.substringAfter("internal fun armNew(app: Context, policy: ExistingWorkPolicy) {").substringBefore("internal const val NEW_LOOK_GAP_MS")
        assertTrue(arm.contains("val waitsForNew = constraints()"))
        assertFalse("the Wi-Fi look is never given the mobile constraints", arm.contains("MobileData"))
        // Only the mobile request takes the mobile constraints; every other request is built as before.
        assertTrue(worker.contains(".setConstraints(if (mobile) MobileData.constraints().build() else constraints(auto, cloud = cloud, chargingOnly = needsCharger(auto, CloudStores.config(app).flow.value.chargingOnly), anyNetwork = selected == SelectedWork.MOBILE))"))
        assertEquals("a mobile request is built in two places: the start and its retry", 2, Regex("""mobile = true\)""").findAll(worker).count())
        assertTrue(worker.contains("private fun request(app: Context, auto: Boolean, delayMinutes: Long = 0, retry: Boolean = false, forTarget: String? = null, delaySeconds: Long = 0, selected: String? = null, mobile: Boolean = false): OneTimeWorkRequest {"))
    }

    @Test
    fun theWifiLookStartsTheSameRunAsBeforeAndNeverAMobileOne() {
        val look = auto.substringAfter("internal class CloudAutoLook(").substringBefore("internal class CloudWatchLook(")
        assertFalse(look.contains("Mobile") || look.contains("mobile data allowed"))
        assertTrue(auto.contains("BackupScheduler.start(app, auto = true, forTarget = forTarget)"))
        assertEquals("the mobile run is started in one place", 1, Regex("""BackupScheduler\.startMobile\(""").findAll(SourceScan.appFiles().joinToString("\n") { SourceScan.code(it.second) }).count())
        assertTrue(auto.contains("override fun startMobile(forTarget: String, nowMs: Long) {\n        BackupWatch.store(app).update { it.copy(lastMobileStartMs = nowMs) }\n        BackupScheduler.startMobile(app, forTarget)"))
    }

    // ---- the mobile pieces

    @Test
    fun theMobileLooksExistOnlyWhileItIsWantedAndHaveTheirOwnConstraints() {
        val ensure = auto.substringAfter("private fun ensureMobile(app: Context, wm: WorkManager) {").substringBefore("internal fun armMobileNew(")
        assertTrue(ensure.contains("if (!MobileData.wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value)) {\n            wm.cancelUniqueWork(UNIQUE_MOBILE_EVERY)\n            wm.cancelUniqueWork(UNIQUE_MOBILE_NEW)\n            return"))
        assertTrue(ensure.contains("PeriodicWorkRequestBuilder<CloudAutoWorker>(EVERY_HOURS, TimeUnit.HOURS).setConstraints(MobileData.constraints().build()).setInputData(workDataOf(CloudAutoWorker.KEY_MOBILE to true)).build()"))
        val arm = auto.substringAfter("internal fun armMobileNew(app: Context, policy: ExistingWorkPolicy) {").substringBefore("internal fun lookOnWifi(")
        assertTrue(arm.contains("val waitsForNew = MobileData.constraints()"))
        assertTrue("the same triggers and quiet time as the Wi-Fi look", arm.contains(".addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)") && arm.contains(".addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)") && arm.contains(".setTriggerContentUpdateDelay(NEW_QUIET_SECONDS, TimeUnit.SECONDS)") && arm.contains(".setTriggerContentMaxDelay(NEW_MAX_SECONDS, TimeUnit.SECONDS)"))
        assertTrue(arm.contains("workDataOf(CloudAutoWorker.KEY_MOBILE to true, CloudAutoWorker.KEY_NEW to true)"))
        // Put in place, or taken away, wherever the Wi-Fi backup's are, and before the early return for a backup that is off.
        assertTrue(auto.indexOf("ensureMobile(app, wm)") in 0 until auto.indexOf("if (!wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value)) {\n            wm.cancelUniqueWork(UNIQUE_EVERY)"))
        assertEquals(setOf("photo-backup-auto-every", "photo-backup-auto-new", "photo-backup-watch", "photo-backup-mobile-every", "photo-backup-mobile-new", "photo-backup-auto-after-mobile"), setOf(CloudAuto.UNIQUE_EVERY, CloudAuto.UNIQUE_NEW, CloudAuto.UNIQUE_WATCH, CloudAuto.UNIQUE_MOBILE_EVERY, CloudAuto.UNIQUE_MOBILE_NEW, CloudAuto.UNIQUE_AFTER_MOBILE))
    }

    @Test
    fun aLookQueuedAsMobileIsNeverTakenAsAWifiLook() {
        val work = auto.substringAfter("class CloudAutoWorker(").substringBefore("internal class DeviceCloudAutoEnv(")
        // Decided first, right after the stale look: the mobile look returns before the Wi-Fi look's code.
        assertTrue(work.indexOf("if (inputData.getBoolean(KEY_MOBILE, false)) return@withContext mobileLook(app)") in 0 until work.indexOf("CloudAuto.lookNow(app, forNew = inputData.getBoolean(KEY_NEW, false))"))
        val mobileLook = work.substringAfter("private fun mobileLook(app: Context): Result {").substringBefore("internal companion object")
        assertTrue(mobileLook.contains("CloudAuto.mobileLookNow(app, forNew = inputData.getBoolean(KEY_NEW, false))"))
        assertFalse(mobileLook.contains("CloudAuto.lookNow("))
        assertTrue("a look left over from before the switch was turned off takes its work away", mobileLook.contains("if (!MobileData.wanted(BackupStores.config(app).flow.value, CloudStores.config(app).flow.value)) {\n            CloudAuto.ensureNow(app)\n            return Result.success()"))
        assertTrue(mobileLook.contains("if (inputData.getBoolean(KEY_NEW, false)) CloudAuto.armMobileNew(app, ExistingWorkPolicy.REPLACE)"))
        assertTrue(auto.contains("CloudMobileLook(DeviceCloudAutoEnv(app)).look(nowMs)"))
    }

    @Test
    fun theMobileRunIsItsOwnWorkUnderItsOwnNameAndTags() {
        val start = worker.substringAfter("internal fun startMobile(context: Context, forTarget: String) {").substringBefore("internal fun retryMobileIn(")
        assertTrue("KEEP: a look never replaces a run", start.contains("enqueueUniqueWork(UNIQUE_MOBILE, ExistingWorkPolicy.KEEP, request(app, auto = true, forTarget = forTarget, mobile = true))"))
        assertTrue(worker.contains("private const val UNIQUE_MOBILE = \"photo-backup-mobile\""))
        assertTrue(worker.contains("if (mobile) it.addTag(TAG_MOBILE)"))
        assertTrue("its input says so to the worker", worker.contains("BackupWorker.KEY_MOBILE to mobile"))
        assertTrue(worker.contains("override val mobile: Boolean get() = inputData.getBoolean(KEY_MOBILE, false)"))
        assertTrue("every other host is not a mobile run", worker.contains("val mobile: Boolean get() = false"))
        // Turning the automatic backup off cancels it with the rest (it carries the automatic tag); its own switch cancels it alone.
        val cancel = worker.substringAfter("fun cancelMobile(context: Context) {").substringBefore("internal val retryGate = RetryGate()")
        assertTrue("under its own gate: the switch is no Stop of the backup", cancel.contains("mobileGate.cancelling { WorkManager.getInstance(app).cancelAllWorkByTag(TAG_MOBILE) }.result.get()"))
        assertFalse("a Wi-Fi run's retry asks the other gate, which this must not count in", cancel.substringBefore("internal val mobileGate").contains("retryGate"))
        assertFalse(cancel.contains("TAG_AUTO") || cancel.contains("cancelAllWorkByTag(TAG)"))
        val retry = worker.substringAfter("internal fun retryMobileIn(").substringBefore("fun cancelMobile(")
        assertTrue(retry.contains("retryGate.enqueueWith(cancelsSeen, mobileGate, mobileCancelsSeen, forTarget,") && retry.contains("request(app, auto = true, minutes, retry = true, forTarget = forTarget, mobile = true)"))
    }

    @Test
    fun aMobileRunDecidesFromTheLinkItFindsWhenItStarts() {
        assertNull(MobileData.runNo(bucket, allowed, mobile))
        assertEquals("woken on Wi-Fi it does nothing", No.ON_WIFI, MobileData.runNo(bucket, allowed, mobile.copy(connection = Connection.WIFI)))
        assertEquals(No.ROAMING, MobileData.runNo(bucket, allowed, mobile.copy(roaming = true)))
        assertEquals(No.DATA_SAVER, MobileData.runNo(bucket, allowed, mobile.copy(dataSaver = true)))
        assertEquals(No.NO_NETWORK, MobileData.runNo(bucket, allowed, mobile.copy(connection = Connection.NONE)))
        assertEquals("its switch was turned off while it waited", No.OFF, MobileData.runNo(bucket, CloudConfig(), mobile))
        assertEquals(No.OFF, MobileData.runNo(bucket, allowed.copy(autoBackup = false), mobile))
        val run = worker.substringAfter("private suspend fun runBackup(): RunNext {").substringBefore("private companion object")
        // Before the library is read, a notification shown or the bucket asked anything.
        val gate = run.indexOf("if (mobile && !MobileRun.mayStart(app, config)) return RunNext.DONE")
        assertTrue(gate in 0 until run.indexOf("MediaSource.read(app)"))
        assertTrue(gate < run.indexOf("host.show(") && gate < run.indexOf("CloudSession.target(app, stop)"))
        val glue = src("backup/MobileRun.kt")
        assertTrue(glue.contains("MobileData.runNo(config, CloudStores.config(app).flow.value, link(app)) ?: return true"))
        assertTrue("on Wi-Fi the Wi-Fi backup is asked to look, with its own charger rule", glue.contains("if (no == MobileData.No.ON_WIFI) CloudAuto.lookOnWifi(app)"))
        val onWifi = auto.substringAfter("internal fun lookOnWifi(app: Context) {").substringBefore("private var lastMobileLookMs")
        assertTrue(onWifi.contains("OneTimeWorkRequestBuilder<CloudAutoWorker>().setConstraints(constraints().build())"))
        assertFalse("that look is an ordinary Wi-Fi look", onWifi.contains("KEY_MOBILE") || onWifi.contains("MobileData"))
    }

    @Test
    fun aMobileRunTakesOnlyItsPlanCountsWhatItSendsAndLeavesTheWifiBackupsMemoryAlone() {
        val run = worker.substringAfter("private suspend fun runBackup(): RunNext {").substringBefore("private companion object")
        assertTrue(run.contains("val sources = if (mobile) MobileRun.taken(app, covered, items, targetId) ?: return RunNext.DONE else covered"))
        assertTrue("decided before the bucket is asked anything", run.indexOf("MobileRun.taken(app, covered, items, targetId)") < run.indexOf("CloudSession.target(app, stop)"))
        assertTrue(run.contains("val meter = if (mobile) MobileRun.meter(app) else null"))
        assertTrue("every progress report is counted, not one a second", run.indexOf("meter?.seen(p)") in 0 until run.indexOf("if (updates.due()) {"))
        assertTrue(run.indexOf("keyed!!.run(") in 0 until run.indexOf("meter?.close()"))
        assertTrue("the list the run reads before it sends is counted too", run.contains("listRead = { meter?.read(it) },"))
        assertTrue("it says nothing of the library", run.contains("val wholePlan = picked == null && !mobile"))
        assertTrue(run.contains("BigFiles.remember(watch, runLog.cut, runLog.copiedIds, background && !mobile,"))
        assertTrue("no hold of the automatic backup from a mobile slice, only of the next mobile run", run.contains("if (mobile) watch.update { MobileCuts.held(it, System.currentTimeMillis()) } else\n                        if (picked != null && SelectedPark.afterStop(next)) park(result.remaining) else watch.update { it.copy(noProgressAtMs = System.currentTimeMillis()) }"))
        assertTrue(run.contains("if (mobile) BackupScheduler.retryMobileIn(app, minutes, targetId, cancelsAtStart, mobileCancelsAtStart) else\n            if (kind != null) BackupScheduler.retrySelectedIn(app, kind, minutes, targetId, cancelsAtStart) else"))
        assertTrue("a lost network is not told as 'no Wi-Fi' for it", run.contains("if (result.remaining > 0 && !mobile) BackupTell.paused(app, runLog.lastPause, stoppedBy)"))
        assertTrue("a mobile run that must wait ends, it does not sit in the queue", run.contains("if (mobile) return RunNext.DONE\n            if (!stop()) BackupTell.paused(app, deferral.reason, null)"))
        val glue = src("backup/MobileRun.kt")
        assertTrue(glue.contains("MobileData.plan(covered, LedgerFacts.of(ledger, target), items, CloudStores.config(app).flow.value, BackupWatch.store(app).flow.value, MobileData.dayOf(nowMs))"))
        assertTrue(glue.contains("onWifi = { DeviceConditions.connection(app) == Connection.WIFI }"))
        assertTrue(glue.contains("add = { sent -> store.update { MobileData.add(it, MobileData.dayOf(System.currentTimeMillis()), sent) } }"))
        assertTrue(glue.contains("if (plan.taken.isEmpty() && waiting > 0) BackupTell.tell(app, BackupAlerts.mobileLimit(waiting), nowMs)"))
        assertTrue(glue.contains("MobileData.Link(DeviceConditions.connection(app), DeviceConditions.roaming(app), DeviceConditions.dataSaverBlocks(app))"))
    }

    @Test
    fun oneRunAtATimeIsStillTheWorkersRule() {
        // Both starts go through the same flag; the one that finds a run going ends at once, as before.
        assertEquals(1, Regex("""if \(!entered\(\)\) \{""").findAll(worker).count())
        assertEquals("one way in, for a drive and a bucket", 1, Regex("""BackupRunning\.global\.tryEnter(Host)?\(\)""").findAll(worker).count())
        assertEquals(RunNext.DONE, RunGuard.whenBusy(restoreActive = false, ownFiles = false, behindSelection = false))
        assertTrue(worker.contains("return RunGuard.whenBusy(restoreActive = RestoreScheduler.active(app), ownFiles = host.keepsAsking || host.selected != null, behindSelection = host.selected == null && BackupScheduler.selectionRunning(app))"))
    }

    @Test
    fun thePageKnowsWhenOnlyTheMobileRunWaits() {
        assertTrue(BackupScheduler.onlyMobileWaits(listOf(true)))
        assertTrue(BackupScheduler.onlyMobileWaits(listOf(true, true)))
        assertFalse("a Wi-Fi run waits too: its line is the one shown", BackupScheduler.onlyMobileWaits(listOf(true, false)))
        assertFalse(BackupScheduler.onlyMobileWaits(emptyList()))
        assertFalse(BackupWorkState().queuedMobile)
        assertFalse("a press's job waits for Wi-Fi", BackupJobs.merge(BackupWorkState(queuedMobile = true, queued = true), BackupJobs.JobState(queued = true)).queuedMobile)
        assertTrue(worker.contains("queuedMobile = running == null && onlyMobileWaits(infos.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }.map { TAG_MOBILE in it.tags }),"))
        assertTrue("a change of the charger rule is not the mobile run's", worker.contains("val infos = wm.getWorkInfosByTag(TAG).get().filterNot { TAG_MOBILE in it.tags }"))
    }

    @Test
    fun thePagesCountOfNewItemsIsTakenOnlyWhileItIsWanted() {
        val status = src("backup/BackupStatus.kt")
        assertTrue(status.contains("if (cloud == null || watch == null || !MobileData.wanted(config, cloud)) null"))
        assertTrue(status.contains("MobileData.take(pending, MobileData.addedOf(items), cloud.mobileConsentAtMs, MobileData.left(MobileData.limitOrDefault(cloud.mobileLimitBytes), watch, MobileData.dayOf(System.currentTimeMillis()))).let { it.fresh to it.waiting }"))
        val consent = 1_800_000_000_000L
        val items = listOf(com.markfoundry.gallery.testItem(1, takenMs = consent + 1_000, sizeBytes = 60, addedSec = consent / 1000 + 1), com.markfoundry.gallery.testItem(2, takenMs = consent + 2_000, sizeBytes = 30, addedSec = consent / 1000 + 2), com.markfoundry.gallery.testItem(3, takenMs = consent - 5_000, sizeBytes = 10, addedSec = consent / 1000 - 5))
            .map { it.copy(relativePath = "DCIM/Camera/", bucket = "Camera") }
        val plain = BackupStatus.overview(bucket, items, emptyMap(), null)
        assertEquals(3, plain.pending)
        assertEquals("not counted while it is off", 0, plain.mobileNew + plain.mobileWaiting)
        val counted = BackupStatus.overview(bucket, items, emptyMap(), null, mobile = { pending -> MobileData.take(pending, MobileData.addedOf(items), consent, left = 50).let { it.fresh to it.waiting } })
        assertEquals(2, counted.mobileNew)
        assertEquals("the 60 does not fit 50", 1, counted.mobileWaiting)
        assertEquals("the count of what waits is the same as before", 3, counted.pending)
    }

    // ---- the notice

    @Test
    fun theLimitNoticeHasItsOwnIdItsOwnWordsAndIsSaidOnceADay() {
        val one = BackupAlerts.mobileLimit(1)
        assertEquals(BackupAlert.Kind.MOBILE_LIMIT, one.kind)
        assertEquals("1 new item waits for Wi-Fi", one.title)
        assertEquals("3 new items wait for Wi-Fi", BackupAlerts.mobileLimit(3).title)
        assertEquals("Today's limit for mobile data leaves no room. They go on Wi-Fi, or tomorrow.", one.text)
        assertEquals(4135, BackupAlerts.idOf(BackupAlert.Kind.MOBILE_LIMIT))
        assertTrue("never in the place of a failure", BackupAlerts.idOf(BackupAlert.Kind.MOBILE_LIMIT) != BackupAlerts.idOf(BackupAlert.Kind.FAILED))
        val now = 1_800_000_000_000L
        var s = BackupWatchState()
        assertTrue(BackupAlerts.mayPost(BackupAlert.Kind.MOBILE_LIMIT, s, now))
        s = BackupAlerts.posted(BackupAlert.Kind.MOBILE_LIMIT, s, now)
        assertFalse(BackupAlerts.mayPost(BackupAlert.Kind.MOBILE_LIMIT, s, now + BackupAlerts.SAME_KIND_GAP_MS - 1))
        assertTrue(BackupAlerts.mayPost(BackupAlert.Kind.MOBILE_LIMIT, s, now + BackupAlerts.SAME_KIND_GAP_MS))
        assertTrue("another kind is not held by it", BackupAlerts.mayPost(BackupAlert.Kind.FAILED, s, now + 1))
        assertFalse("only when no screen of the app shows", BackupAlerts.tells(appVisible = true))
        for (w in listOf(one.title, one.text)) assertFalse(w, '—' in w || '–' in w)
        assertTrue("taken down by a run that left nothing", src("backup/BackupAlertPoster.kt").contains("manager.cancel(BackupAlerts.MOBILE_NOTIFICATION_ID)"))
    }

    // ---- privacy

    @Test
    fun nothingNewIsSentAnywhereAndTheLogHoldsCountsOnly() {
        for (rel in listOf("backup/MobileData.kt", "backup/MobileRun.kt", "backup/CloudMobile.kt")) {
            val text = src(rel)
            for (banned in listOf("java.net", "ConnectivityManager", "NetworkCapabilities", "BucketGateway", "JdkTransport", "android.util.Log", "println(", "e.message", "localizedMessage", "printStackTrace")) {
                assertFalse("$rel uses $banned", banned in text)
            }
            // What a log line of these files may hold: counts and reasons, in values made on the line before.
            for (line in text.lines().filter { "Log." in it }) {
                val inserted = Regex("""\$\{?([A-Za-z_.]+)""").findAll(line).map { it.groupValues[1] }.toList()
                assertTrue("$rel logs something else than a count or a reason: $line", inserted.all { it in setOf("files", "waiting", "why", "e.javaClass.simpleName") })
            }
        }
        // The same engine, target and ledger as every run: a mobile run only narrows the list of files it is given.
        assertEquals(1, Regex("""onDrive\.run\(""").findAll(worker).count())
        assertEquals(1, Regex("""keyed!!\.run\(""").findAll(worker).count())
        assertFalse(src("backup/MobileRun.kt").contains("DriveBackup") || src("backup/MobileRun.kt").contains("CloudSession"))
    }

    @Test
    fun noNewPermissionIsAskedFor() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("READ_PHONE_STATE") || manifest.contains("READ_BASIC_PHONE_STATE") || manifest.contains("CHANGE_NETWORK_STATE") || manifest.contains("ACCESS_WIFI_STATE"))
        assertTrue(manifest.contains("android.permission.ACCESS_NETWORK_STATE") && manifest.contains("android.permission.INTERNET"))
        val all = SourceScan.appFiles().joinToString("\n") { SourceScan.code(it.second) }
        for (banned in listOf("TelephonyManager", "getDataNetworkType", "NETWORK_TYPE_LTE", "NETWORK_TYPE_NR")) assertFalse("no 4G/5G detection: $banned", banned in all)
    }

    @Test
    fun everyLookBringsADayFarAheadBackBeforeItReadsWhatIsLeft() {
        val look = auto.substringAfter("internal fun mobileLookNow(").substringBefore("internal fun armNew(")
        assertTrue(look.indexOf("MobileRun.settleDay(app, nowMs)") in 0 until look.indexOf("CloudMobileLook(DeviceCloudAutoEnv(app)).look(nowMs)"))
        val glue = src("backup/MobileRun.kt").substringAfter("fun settleDay(context: Context, nowMs: Long) {").substringBefore("\n    }\n")
        assertTrue("written only when it changes", glue.contains("if (MobileData.settled(store.flow.value, today) !== store.flow.value) store.update { MobileData.settled(it, today) }"))
    }
}
