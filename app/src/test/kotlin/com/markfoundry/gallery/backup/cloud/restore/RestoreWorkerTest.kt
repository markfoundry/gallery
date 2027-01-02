package com.markfoundry.gallery.backup.cloud.restore

import androidx.work.NetworkType
import androidx.work.WorkInfo
import com.markfoundry.gallery.AppLaunch
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.backup.cloud.CloudSession
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.vault.FakeDeviceKey
import com.markfoundry.sealedbucket.backup.BackupRunning
import com.markfoundry.sealedbucket.backup.cloud.CloudEntry
import com.markfoundry.sealedbucket.backup.cloud.library.LibraryRow
import com.markfoundry.sealedbucket.backup.cloud.library.Link
import com.markfoundry.sealedbucket.backup.cloud.library.ListRows
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreNetwork
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreRefusal
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreState
import com.markfoundry.sealedbucket.backup.cloud.library.RestoreStatus
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreEngine
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreFacts
import com.markfoundry.sealedbucket.backup.cloud.restore.chosenFor
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreQueueFile
import com.markfoundry.sealedbucket.backup.cloud.restore.RestoreStop
import com.markfoundry.sealedbucket.backup.cloud.restore.Step
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The restore's work (design 4, owner decisions 2 and 3): WorkManager's own rerun transfers nothing, a stop is the user's only when counted, Wi-Fi
 * unless mobile data was allowed and never the charger, and nothing ever starts or retries by itself. The worker cannot run on the JVM, so its
 * order is read from the source, as BackupSchedulerTest reads the backup's.
 */
class RestoreWorkerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val worker by lazy { SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/RestoreWorker.kt" }.second) }

    /** The restore's files, in the app and in the package: the absence rules below read each, so one the scan stops seeing fails here, not silently. */
    private val restoreFiles = listOf(
        "AndroidRestorePhone", "Chosen", "PhoneRestoreQueue", "PhoneSide", "RestoreJob",
        "RestoreNotices", "RestoreStop", "RestoreStopReceiver", "RestoreWorker",
    ).map { "backup/cloud/restore/$it.kt" }

    private val restoreSources by lazy {
        SourceScan.files().filter { it.first.startsWith("backup/cloud/restore/") }.map { it.first to SourceScan.code(it.second) }.also { seen ->
            assertEquals("the restore scan sees at least these files", emptyList<String>(), restoreFiles - seen.map { it.first }.toSet())
        }
    }

    /** The body of `fun [name](` in the worker's source, to its closing brace. */
    private fun body(name: String): String {
        val at = worker.indexOf("fun $name(")
        assertTrue("fun $name is in the worker", at >= 0)
        val open = worker.indexOf('{', worker.indexOf(')', at))
        return worker.substring(at, SourceScan.close(worker, open) + 1)
    }

    // ------------------------------------------------------------------------------------------------------------- the gate

    @Test
    fun workWorkManagerRunsAgainByItselfTransfersNothingAndPauses() {
        assertNull("the tap's own start (attempt 0) runs", RestoreGate.begin(0))
        for (attempt in listOf(1, 2, 7, Int.MAX_VALUE)) assertEquals("attempt $attempt", RestoreStatus.PAUSED_SYSTEM, RestoreGate.begin(attempt))
    }

    @Test
    fun theGateComesBeforeTheForegroundTheKeyAndTheEngine() {
        val work = body("doWork")
        val gate = work.indexOf("RestoreGate.begin(runAttemptCount)")
        assertTrue("the gate reads the attempt count", gate >= 0)
        assertTrue("then the foreground", gate < work.indexOf("goForeground("))
        assertTrue("then the session (the key)", work.indexOf("goForeground(") < work.indexOf("restore(app"))
        assertTrue("the gate's own end pauses the queue and does nothing else", work.contains("return ended { RestoreScheduler.pauseIfCurrent(app, generation, status) }"))
        // The count of Stops is read first of all: a Stop counted after it is the user's.
        assertTrue(work.indexOf("RestoreScheduler.stopsCount()") < gate)
        val restore = body("restore")
        // The engine is the job's (RestoreJob.run): the session, then its queue, then the gates, then the run.
        val steps = listOf("RestoreWiring.open(", "job.queueOf(session)", "RestoreScheduler.inside.awaitIdle(", "RestoreScheduler.enter(generation)", "job.runIn(")
        assertEquals("each step once", steps.map { 1 }, steps.map { restore.split(it).size - 1 })
        assertTrue("the engine runs only after the session, its queue and the gates", steps.map { restore.indexOf(it) }.zipWithNext().all { (a, b) -> a < b })
        // Never while a backup runs: the job's own flag (BackupRunning.global), never one of the worker's; the run gets its session, stop and progress.
        assertEquals(0, restore.split("running").size - 1)
        assertEquals(listOf("session", "stop", "onState"), SourceScan.args(restore, restore.indexOf("job.runIn(") + "job.runIn".length).map { it.substringBefore(" =").trim() })
    }

    @Test
    fun aRerunLetsGoOfTheNoticeAKilledRunLeftAndTransfersNothing() {
        assertTrue(RestoreGate.staleNotice(listOf(RestoreNotices.DONE_ID, RestoreNotices.NOTIFICATION_ID)))
        assertFalse(RestoreGate.staleNotice(listOf(RestoreNotices.DONE_ID, 1)))
        assertFalse(RestoreGate.staleNotice(emptyList()))
        val work = body("doWork")
        val gated = work.substring(work.indexOf("RestoreGate.begin(runAttemptCount)"), work.indexOf("return ended { RestoreScheduler.pauseIfCurrent(app, generation, status) }"))
        assertTrue("only when that notice shows", gated.contains("if (RestoreGate.staleNotice(RestoreNotifier.shownIds(app))) releaseStale(RestoreNotifier(app))"))
        for (never in listOf("restore(", "RestoreWiring", "RestoreEngine", "job", "goForeground(")) assertFalse(never, gated.contains(never))
        val release = body("releaseStale")
        assertTrue("the same id, a paused notice", release.contains("setForeground(notifier.info(RestoreNotices.paused()))"))
        assertTrue("a refusal leaves it as it was, and a stop is not logged as one", release.contains("ForegroundStart.shared.attempt(TAG, \"the notice a killed run left stays\")"))
        assertEquals("Restore paused", RestoreNotices.paused().title)
    }

    @Test
    fun aForegroundAndroidRefusesPausesItNeverRunsAsPlainWork() {
        val work = body("doWork")
        assertTrue(work.contains("val shown = RestoreGate.foreground({ goForeground(notifier) }) {"))
        assertTrue(work.contains("if (!shown) return ended { RestoreScheduler.pauseIfCurrent(app, generation, RestoreStatus.PAUSED_SYSTEM) }"))
        val fg = worker.substring(worker.indexOf("fun goForeground("), worker.indexOf("private companion object"))
        assertTrue("both refusals are a refusal, through the workers' one step", fg.contains("ForegroundStart.shared.attempt(TAG, \"paused\")"))
        assertTrue(fg.contains("setForeground(notifier.info("))
        assertTrue(runBlocking { RestoreGate.foreground({ true }) { throw AssertionError("no stop came") } })
        assertFalse("a refusal is the caller's to pause", runBlocking { RestoreGate.foreground({ false }) { throw AssertionError("no stop came") } })
    }

    @Test
    fun aStopWhileAndroidIsAskedForTheForegroundIsSavedAndThrownOnNotTakenAsARefusal() {
        // CancellationException is an IllegalStateException: caught as a refusal, a stopped work logged "not allowed" and went on to its ending.
        val stop = kotlinx.coroutines.CancellationException("stopped")
        var saved = 0
        try {
            runBlocking { RestoreGate.foreground({ throw stop }) { saved++ } }
            org.junit.Assert.fail("the stop was swallowed")
        } catch (e: kotlinx.coroutines.CancellationException) {
            org.junit.Assert.assertSame(stop, e)
        }
        assertEquals("the run's end is saved once before the stop goes on", 1, saved)
        // The save is the pause every other end of a run that did not go on writes, made where a cancelled work can still write it.
        val onStop = body("doWork").substringAfter("RestoreGate.foreground({ goForeground(notifier) }) {").substringBefore("if (!shown)")
        assertTrue(onStop.contains("withContext(NonCancellable) { ended { RestoreScheduler.pauseIfCurrent(app, generation, RestoreStatus.PAUSED_SYSTEM) } }"))
    }

    @Test
    fun nothingRetriesOrStartsByItself() {
        for ((path, code) in restoreSources) {
            assertFalse("$path: never Result.retry()", code.contains("Result.retry("))
            assertFalse("$path: never a periodic or a delayed start", code.contains("PeriodicWorkRequest") || code.contains("setInitialDelay(") || code.contains("setBackoffCriteria("))
            assertFalse("$path: the work is never kept or appended (a tap is fresh work)", code.contains("ExistingWorkPolicy.KEEP") || code.contains("ExistingWorkPolicy.APPEND"))
        }
        // The one enqueue is the taps' restart, with REPLACE (attempt count 0).
        assertEquals(1, Regex("""\.enqueue\w*\(""").findAll(worker).count())
        assertTrue(body("restart").contains("wm.enqueueUniqueWork(UNIQUE, ExistingWorkPolicy.REPLACE, request(q.allowMetered, System.currentTimeMillis()))"))
        assertFalse("the worker itself queues nothing", body("doWork").contains("enqueue") || body("restore").contains("enqueue") || body("ended").contains("enqueue"))
        // Every end of a run that was stopped (or run again) cancels its own work, so WorkManager does not run it again.
        assertTrue(body("ended").contains("if (isStopped || runAttemptCount > 0) RestoreScheduler.cancelOwn(applicationContext, id)"))
        assertTrue(body("ended").contains("return Result.success()"))
        assertTrue("its own work only, never a newer one", body("cancelOwn").contains("cancelWorkById(id)"))
    }

    @Test
    fun theRunIsSavedEvenWhenTheWorkIsCancelledUnderIt() {
        val work = body("doWork")
        assertTrue(work.contains("withContext(NonCancellable) { withContext(Dispatchers.IO) { restore("))
        // A stop of the work closes the session at once (a read in flight ends), whatever the engine is doing.
        assertTrue(work.contains("awaitCancellation()") && work.contains("session.cancel()"))
    }

    @Test
    fun onlyATapMakesAQueueGoAgain() {
        // continueNow, retryFailed and begin are the taps' own; the card's look and every end of a run only ever pause or stop.
        for (call in listOf(".continueNow()", ".retryFailed()", ".beginIn(opened.session, items, allowMetered, phone)")) assertEquals(call, 1, worker.split(call).size - 1)
        assertEquals(1, body("continueNow").split("tap(app) { job(app).continueNow() }").size - 1)
        assertEquals(1, body("retryFailed").split("tap(app) { job(app).retryFailed() }").size - 1)
        assertTrue(worker.substring(worker.indexOf("fun begin(context"), worker.indexOf("fun continueNow(")).contains("restart(app) {"))
        val refresh = body("refresh")
        assertTrue("a queue nothing will run waits, paused by Android", refresh.contains("queue.pause(RestoreStatus.PAUSED_SYSTEM)"))
        assertFalse(refresh.contains("restart(") || refresh.contains("enqueue"))
        for (end in listOf("pauseIfCurrent", "ended")) assertFalse(end, body(end).contains("continueNow") || body(end).contains("restart("))
    }

    @Test
    fun aStopIsTheUsersOnlyWhenCountedAndOtherwiseTheNetworksOrAndroids() {
        var looked = 0
        val link = { l: Link -> { looked++; l } }
        assertEquals(RestoreStop.USER, RestoreGate.stopOf(userStopped = true, workStopped = true, link = link(Link.UNMETERED), allowMetered = false))
        assertEquals(RestoreStop.USER, RestoreGate.stopOf(userStopped = true, workStopped = false, link = link(Link.NONE), allowMetered = false))
        assertNull(RestoreGate.stopOf(userStopped = false, workStopped = false, link = link(Link.NONE), allowMetered = false))
        assertEquals("the network is not read while nothing stops", 0, looked)
        assertEquals(RestoreStop.NETWORK, RestoreGate.stopOf(false, true, link(Link.NONE), allowMetered = true))
        assertEquals("mobile data not allowed: the Wi-Fi went away", RestoreStop.NETWORK, RestoreGate.stopOf(false, true, link(Link.METERED), allowMetered = false))
        assertEquals(RestoreStop.SYSTEM, RestoreGate.stopOf(false, true, link(Link.METERED), allowMetered = true))
        assertEquals("on Wi-Fi it was Android (the time limit, the app closed)", RestoreStop.SYSTEM, RestoreGate.stopOf(false, true, link(Link.UNMETERED), allowMetered = false))
        // The worker asks the counted Stop, then whether its work was stopped.
        assertTrue(body("restore").contains("stop = { RestoreGate.stopOf(RestoreScheduler.stoppedSince(stopsAtStart), isStopped, { DeviceLink.now(app) }, allowMetered) }"))
    }

    @Test
    fun aTapQueuesWorkOnlyOnANetworkThisRestoreMayUseNowAndNothingWaitsForOne() {
        for (allowed in listOf(false, true)) {
            assertNull(RestoreGate.networkRefusal(Link.UNMETERED, allowed))
            assertEquals(RestoreNetwork.OFFLINE, RestoreGate.networkRefusal(Link.NONE, allowed))
        }
        assertEquals(RestoreNetwork.NEEDS_UNMETERED, RestoreGate.networkRefusal(Link.METERED, allowMetered = false))
        assertNull(RestoreGate.networkRefusal(Link.METERED, allowMetered = true))
        // Continue and Try again (and a Restore whose network went since the sheet): the queue is paused for the network, no work is queued.
        val restart = body("restart")
        val rule = restart.indexOf("if (RestoreGate.networkRefusal(DeviceLink.now(app), q.allowMetered) != null) {")
        assertTrue("the network is read at the tap, before any work is queued", rule in 0 until restart.indexOf("enqueueUniqueWork"))
        val refused = restart.substring(rule, restart.indexOf("return false", rule))
        assertTrue(refused.contains(".pause(RestoreStatus.PAUSED_NETWORK)"))
        assertFalse(refused.contains("enqueue"))
        // The sheet's Restore: refused, no queue.
        val queue = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/PhoneRestoreQueue.kt" }.second)
        assertTrue(queue.contains("override fun networkNow(allowMetered: Boolean): RestoreNetwork? = RestoreGate.networkRefusal(DeviceLink.now(app), allowMetered)"))
        val start = queue.substring(queue.indexOf("override fun start("), queue.indexOf("override fun stop()"))
        assertTrue(start.indexOf("if (networkNow(allowMetered) != null) return false") in 0 until start.indexOf("RestoreScheduler.begin("))
    }

    @Test
    fun workThatStartsLongAfterItsTapWithNoScreenShowingTransfersNothing() {
        val tap = 1_800_000_000_000L
        val notAsked = { throw AssertionError("the network is asked only for a late start") }
        assertNull("at once", RestoreGate.lateStart(tap, tap + 2_000, appVisible = false, notAsked))
        assertNull(RestoreGate.lateStart(tap, tap + RestoreGate.LATE_START_MS, appVisible = false, notAsked))
        assertNull("the user is there: it goes", RestoreGate.lateStart(tap, tap + 3 * 3_600_000, appVisible = true, notAsked))
        for ((fine, status) in listOf(false to RestoreStatus.PAUSED_NETWORK, true to RestoreStatus.PAUSED_SYSTEM)) {
            // The network this restore may use is not there: the network's pause; it is there: Android held the work back, and says so.
            assertEquals(status, RestoreGate.lateStart(tap, tap + RestoreGate.LATE_START_MS + 1, appVisible = false) { fine })
            assertEquals("hours later", status, RestoreGate.lateStart(tap, tap + 3 * 3_600_000, appVisible = false) { fine })
            assertEquals("a clock that went back", status, RestoreGate.lateStart(tap, tap - 1, appVisible = false) { fine })
            assertEquals("no tap time", status, RestoreGate.lateStart(0, tap, appVisible = false) { fine })
        }
        // After WorkManager's own gate, before the foreground and the key; it pauses and does nothing else.
        val work = body("doWork")
        assertTrue(work.contains("val allowMetered = inputData.getBoolean(RestoreScheduler.METERED, false)"))
        val late = work.indexOf("RestoreGate.lateStart(inputData.getLong(RestoreScheduler.TAP_MS, 0), System.currentTimeMillis(), Perf.appVisible) { RestoreGate.networkRefusal(DeviceLink.now(app), allowMetered) == null }")
        assertTrue(late > work.indexOf("RestoreGate.begin(runAttemptCount)") && late < work.indexOf("goForeground("))
        val gated = work.substring(late, work.indexOf("val notifier = RestoreNotifier(app)"))
        assertTrue(gated.contains("return ended { RestoreScheduler.pauseIfCurrent(app, generation, status) }"))
        for (never in listOf("restore(", "RestoreWiring", "RestoreEngine", "job", "setForeground")) assertFalse(never, gated.contains(never))
        // The tap's time goes with every queued work, and nothing else.
        assertTrue(worker.contains(".setInputData(workDataOf(TAP_MS to tapMs, METERED to allowMetered))"))
    }

    @Test
    fun aRunThatDidNotStopIsNotWaitedForTwice() {
        val inside = BackupRunning()
        val wait = StopWait(inside, 400)
        assertTrue("nothing inside", wait.await())
        inside.enter()
        fun msOf(block: () -> Unit): Long = System.nanoTime().let { t -> block(); (System.nanoTime() - t) / 1_000_000 }
        assertTrue("the first ask waits", msOf { assertFalse(wait.await()) } >= 350)
        assertTrue("the next ask answers at once", msOf { assertFalse(wait.await()) } < 150)
        inside.exit()
        assertTrue("it left", wait.await())
        inside.enter()
        assertTrue("another run that sticks is waited for again", msOf { assertFalse(wait.await()) } >= 350)
        // The stuck run leaves and a new one enters with no ask between: the new one gets the whole wait too.
        inside.exit()
        inside.enter()
        wait.entered(2)
        assertTrue("a new run is not taken for the stuck one", msOf { assertFalse(wait.await()) } >= 350)
        inside.exit()
        // A new run enters DURING a wait (the old one left, a Continue started another): the mark is not the new run's.
        val racing = StopWait(inside, 400)
        racing.entered(5)
        inside.enter()
        // The new run is in before the old one is out (no moment with nothing inside, so the wait cannot end early).
        val swap = Thread {
            Thread.sleep(100)
            inside.enter()
            racing.entered(6)
            inside.exit()
        }.apply { start() }
        assertFalse("a run is inside at the end of the wait", racing.await())
        swap.join()
        assertTrue("the run that entered meanwhile gets a whole wait", msOf { assertFalse(racing.await()) } >= 350)
        assertTrue("and once it is the stuck one, the next ask answers at once", msOf { assertFalse(racing.await()) } < 150)
        inside.exit()
        val enter = body("enter")
        assertTrue("every run that enters says so", enter.indexOf("stopWait.entered(gen)") > enter.indexOf("inside.enter()"))
        // Stop using stops once and refuses when the run did not stop; the run's last state is told only while it is current.
        assertTrue(body("stopAndWait").contains("stopRun(context.applicationContext).second"))
        assertTrue(body("stopRun").contains("stopWait.await()"))
        val restore = body("restore")
        assertTrue(restore.contains("if (RestoreScheduler.publishIfCurrent(generation, s) && !isStopped && updates.due()) setForegroundAsync("))
        assertTrue(restore.contains("val current = RestoreScheduler.publishIfCurrent(generation, end)"))
        // An end that was not told (a newer tap, a Continue refused while it ended): the card reads the queue again, so it does not stay "going".
        assertTrue(restore.indexOf("if (!current) RestoreScheduler.refresh(app)") > restore.indexOf("val current = RestoreScheduler.publishIfCurrent(generation, end)"))
        assertTrue(restore.contains("if (current && RestoreNotices.endWanted(end.status, Perf.appVisible))"))
        assertFalse("nothing else tells the card", restore.contains("RestoreScheduler.publish("))
        assertTrue(RestoreScheduler.publishIfCurrent(RestoreScheduler.generation(), RestoreScheduler.state.value))
        assertFalse(RestoreScheduler.publishIfCurrent(RestoreScheduler.generation() - 1, RestoreState(status = RestoreStatus.DONE)))
    }

    @Test
    fun clearRefusesWhenTheRunDidNotStopAndKeepsAQueueATapMadeMeanwhile() {
        val clear = body("clearNow")
        assertEquals(1, clear.split("job(app).clear(phone())").size - 1)
        val forget = clear.indexOf("job(app).clear(phone())")
        assertTrue(clear.indexOf("if (!stopped) return false") in 0 until forget)
        val again = clear.indexOf("if (gen != generation) {")
        assertTrue("the generation is asked again under the lock, after the wait", again in clear.indexOf("synchronized(lock) {") until forget)
        assertTrue(clear.substring(again, forget).contains("return true"))
        assertTrue("the card reads the queue whatever happened", clear.contains("} finally {") && clear.substringAfter("} finally {").contains("refresh(app)"))
        assertTrue(body("clear").contains("scope.launch { clearNow(app, phone) }"))
        val phoneQueue = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/PhoneRestoreQueue.kt" }.second)
        assertTrue("the card's Clear has the answer", phoneQueue.contains("override suspend fun clearNow(): Boolean = withContext(Dispatchers.IO) { RestoreScheduler.clearNow(app, phone) }"))
    }

    @Test
    fun aContinueWhileTheRunBeforeIsStillEndingStartsNothingAndSaysSo() {
        // restart(): the run before still inside after the wait means no new work, and the queue saved as what it is (a run being stopped: paused).
        val restart = body("restart")
        val gaveUp = restart.indexOf("if (!inside.awaitIdle(STOP_WAIT_MS)) {")
        assertTrue(gaveUp >= 0)
        val open = restart.indexOf('{', gaveUp)
        val branch = restart.substring(gaveUp, SourceScan.close(restart, open) + 1)
        assertEquals(1, branch.split("if (gen == generation) job(app).pause(RestoreStatus.PAUSED_SYSTEM)?.let { publish(it) }").size - 1)
        assertTrue("and it ends there", branch.trimEnd().removeSuffix("}").trimEnd().endsWith("return false"))
        assertTrue("nothing is changed or queued before", gaveUp < restart.indexOf("val q = change()") && gaveUp < restart.indexOf("enqueueUniqueWork"))
        // The worker: the same wait, then a pause, never an entry that would say a backup is going.
        val restore = body("restore")
        val wait = restore.indexOf("if (!RestoreScheduler.inside.awaitIdle(RestoreScheduler.STOP_WAIT_MS)) {")
        assertTrue(wait >= 0 && wait < restore.indexOf("if (!RestoreScheduler.enter(generation))"))
        assertTrue(restore.substring(wait, restore.indexOf("if (!RestoreScheduler.enter(generation))")).contains("return ended { RestoreScheduler.pauseIfCurrent(app, generation, RestoreStatus.PAUSED_SYSTEM) }"))
        // A new run clears the "Restore done" line of the one before, once its foreground is granted.
        val work = body("doWork")
        assertTrue(work.indexOf("notifier.clearEnd()") > work.indexOf("if (!shown) return ended"))
        assertTrue(worker.contains("NotificationManagerCompat.from(context).cancel(RestoreNotices.DONE_ID)"))
    }

    @Test
    fun aTapOnTheRestoresNotificationOpensTheCloudLibrary() {
        // Immutable, explicit (AppLaunch.intent names the main screen), and with the route the shell opens.
        assertEquals(1, Regex("""PendingIntent\.getActivity\(context, 5, AppLaunch\.intent\(context, AppLaunch\.ROUTE_CLOUD_LIBRARY\), PendingIntent\.FLAG_IMMUTABLE or PendingIntent\.FLAG_UPDATE_CURRENT\)""").findAll(worker).count())
        assertFalse("no tap that opens the app as it was", worker.contains("AppLaunch.intent(context)"))
        assertTrue(AppLaunch.ROUTE_CLOUD_LIBRARY in AppLaunch.ROUTES)
        val launch = SourceScan.code(SourceScan.files().first { it.first == "AppLaunch.kt" }.second)
        assertTrue(launch.contains(".setComponent(ComponentName(context, MainActivity::class.java))"))
        // Its request code is its own among the app's notifications.
        val codes = SourceScan.files().sumOf { (_, code) -> Regex("""PendingIntent\.getActivity\(context, 5,""").findAll(SourceScan.code(code)).count() }
        assertEquals(1, codes)
    }

    @Test
    fun theStopIsCountedBeforeItsCancelAndGoesThroughTheReceiver() {
        val before = RestoreScheduler.stopsCount()
        var seenInCancel = false
        RestoreScheduler.stopCounted { seenInCancel = RestoreScheduler.stoppedSince(before) }
        assertTrue("a run whose work is cancelled sees the count already", seenInCancel)
        assertTrue(body("stop").contains("stopCounted { WorkManager.getInstance(app).cancelUniqueWork(UNIQUE) }"))
        assertTrue(body("stopRun").contains("stopCounted {"))
        // The notification's Stop is the receiver's intent, never WorkManager's own cancel (which is not counted).
        assertTrue(worker.contains("private val stop: PendingIntent = RestoreStopReceiver.pending(context)"))
        for ((path, code) in restoreSources) assertFalse(path, code.contains("createCancelPendingIntent"))
    }

    @Test
    fun wiFiUnlessMobileDataWasAllowedAndNeverTheCharger() {
        val wifi = RestoreGate.constraints(allowMetered = false)
        assertEquals(NetworkType.UNMETERED, wifi.requiredNetworkType)
        val any = RestoreGate.constraints(allowMetered = true)
        assertEquals(NetworkType.CONNECTED, any.requiredNetworkType)
        for (c in listOf(wifi, any)) {
            assertFalse("not tied to the charger", c.requiresCharging())
            assertFalse(c.requiresBatteryNotLow())
            assertFalse(c.requiresDeviceIdle())
            assertFalse(c.requiresStorageNotLow())
        }
        for ((path, code) in restoreSources) assertFalse(path, code.contains("setRequiresCharging"))
        assertTrue(worker.contains("OneTimeWorkRequestBuilder<RestoreWorker>().setConstraints(RestoreGate.constraints(allowMetered)).setInputData(workDataOf(TAP_MS to tapMs, METERED to allowMetered)).addTag(TAG).build()"))
    }

    @Test
    fun aNewerTapOwnsTheQueueAndTheRunBeforeItIsWaitedFor() {
        val restart = body("restart")
        val bump = restart.indexOf("++generation")
        val cancel = restart.indexOf("cancelUniqueWork(UNIQUE)")
        val wait = restart.indexOf("inside.awaitIdle(")
        val change = restart.indexOf("change()")
        assertTrue("bump, cancel, wait for the run before, then change and queue", bump in 0 until cancel && cancel < wait && wait < change && change < restart.indexOf("enqueueUniqueWork"))
        assertTrue("a run of an older start neither enters nor saves", body("enter").contains("if (gen != generation) return false") && body("pauseIfCurrent").contains("if (gen != generation) return"))
        assertTrue(body("restore").contains("if (!RestoreScheduler.enter(generation))"))
        assertTrue("the card's look and a start share the lock", body("refresh").contains("synchronized(lock)") && restart.contains("synchronized(lock)"))
        assertTrue(RestoreScheduler.anyActive(listOf(WorkInfo.State.ENQUEUED)))
        assertTrue(RestoreScheduler.anyActive(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.RUNNING)))
        assertFalse(RestoreScheduler.anyActive(listOf(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED, WorkInfo.State.FAILED)))
    }

    @Test
    fun everyQueueEditAndRunGoesThroughTheJobOfThePhonesDestination() {
        // The job of the destination the phone saves, over the phone's media library and the backup ledger; the session the run reads, its own.
        val job = worker.substring(worker.indexOf("fun job(context: Context"), worker.indexOf("fun openBucket("))
        // The ledger is the backup's, written through the step that ends the move record of a restored photo (docs/CLOUD_GRID.md).
        for (needle in listOf("LibraryHost(link, { AndroidRestorePhone(app) }, ledger(app),", "RestoreLedger(BackupStores.ledgerOnUse(app), { FreeUp.service(app).store })", "CloudSession.phoneRepository(app).restore(parts)")) {
            assertEquals(needle, 1, job.split(needle).size - 1)
        }
        assertTrue(body("openBucket").contains("job(context, link).open(scope)"))
        // The sheet asks the job with the backup's work and the restore's own, each where it is asked.
        val sheet = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/PhoneRestoreQueue.kt" }.second)
        for (needle in listOf(
            "backupActive = { BackupScheduler.activeNow(app) }",
            "restoreWorkActive = { RestoreScheduler.active(app) }",
        )) assertEquals(needle, 1, sheet.split(needle).size - 1)
        // The scheduler's queue edits and the worker's run name the queue only through it: never the file or its class.
        val scheduler = worker.substring(worker.indexOf("object RestoreScheduler"), worker.indexOf("internal class StopWait"))
        assertEquals("the scheduler's nine queue edits", 9, Regex("""(?<![.\w])job\(app\)""").findAll(scheduler).count())
        assertEquals("one of its own, made where the worker's is", 1, scheduler.split("private fun job(app: Context): RestoreJob = RestoreWiring.job(app)").size - 1)
        assertFalse(scheduler.contains("RestoreQueueFile(queueFile") || body("restore").contains("RestoreQueueFile"))
    }

    @Test
    fun theScreensQueueReadsTheSavedQueueWhenItIsMade() {
        val queue = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/PhoneRestoreQueue.kt" }.second)
        assertTrue("after a restart of the app the card shows the saved queue", queue.contains("init {") && queue.contains("RestoreScheduler.refreshSoon(app)"))
        assertTrue(body("refreshSoon").contains("scope.launch { refresh(app) }"))
    }

    // ------------------------------------------------------------------------------------------------------------- the sheet

    private fun entry(n: Int, size: Long, mime: String = "image/jpeg") =
        CloudEntry("%064x".format(n), "IMG_$n.jpg", "DCIM/Camera/", mime, size, 1_700_000_000_000, 1_690_000_000_000, 0, 0, false, null, true, 1_700_000_000_000)

    private val ok = RestoreFacts(seesEverything = true, readsOriginals = true, freeBytes = 64L shl 30, backupActive = false, restoreQueued = false)

    private fun chosen(vararg e: CloudEntry) = runBlocking { chosenFor(e.map { it.id }, null) { id -> e.firstOrNull { it.id == id } } }

    @Test
    fun theSheetCountsAndRefusesMostUrgentFirst() {
        val entries = chosen(entry(1, 1000), entry(2, 2000, "video/mp4"), entry(3, 3000))
        val c = RestoreFacts.check(entries, ok)
        assertEquals(2, c.photos)
        assertEquals(1, c.videos)
        assertEquals(6000L, c.bytes)
        assertTrue(c.allowed)
        val all = RestoreFacts.check(entries, RestoreFacts(seesEverything = false, readsOriginals = false, freeBytes = 0, backupActive = true, restoreQueued = true))
        assertEquals(listOf(RestoreRefusal.PARTIAL_ACCESS, RestoreRefusal.NO_LOCATION_ACCESS, RestoreRefusal.NO_ROOM, RestoreRefusal.BACKUP_RUNNING, RestoreRefusal.RESTORE_RUNNING), all.refusals)
        assertFalse(all.allowed)
        // Room: the files plus the reserve the run leaves free.
        val edge = 6000L + RestoreEngine.RESERVE_BYTES
        assertTrue(RestoreFacts.check(entries, ok.copy(freeBytes = edge)).allowed)
        assertEquals(listOf(RestoreRefusal.NO_ROOM), RestoreFacts.check(entries, ok.copy(freeBytes = edge - 1)).refusals)
        assertFalse("nothing chosen is nothing to restore", RestoreFacts.check(emptyList(), ok).allowed)
    }

    @Test
    fun selectAllOfALibraryMostlyOnThePhoneCountsFromTheRowsAndNeedsRoomOnlyForTheRest() {
        // 18,000 items of 5.4 MB (96 GB), 17,000 of them marked on this phone by the cheap checks; 21 GB free.
        val rows = ListRows(List(18_000) { n -> LibraryRow("%064x".format(n + 1), 1_700_000_000_000 - n, 5_400_000, if (n % 10 == 0) "video/mp4" else "image/jpeg", onPhone = n >= 1_000) })
        val older = entry(99_999, 7_000)
        var asked = 0
        val ids = (0 until 18_000).map { rows.id(it) } + older.id
        val picked = runBlocking { chosenFor(ids, rows) { id -> asked++; older.takeIf { it.id == id } } }
        assertEquals("only the id the rows do not hold (an older copy) is looked up", 1, asked)
        val c = RestoreFacts.check(picked, ok.copy(freeBytes = 21L shl 30))
        assertEquals(18_001, c.count)
        assertEquals(1_800, c.videos)
        assertEquals(17_000, c.alreadyHere)
        assertEquals("the files not on the phone, and the older copy", 1_000 * 5_400_000L + 7_000, c.bytes)
        assertTrue("room for those: Restore is on", c.allowed)
        // Everything chosen is on the phone: the sheet's "all here" case.
        val here = runBlocking { chosenFor((1_000 until 18_000).map { rows.id(it) }, rows) { null } }
        val all = RestoreFacts.check(here, ok.copy(freeBytes = 0))
        assertEquals(all.count, all.alreadyHere)
        assertEquals(0L, all.bytes)
        // The screens hand the rows they show to the queue.
        val queue = SourceScan.code(SourceScan.files().first { it.first == "backup/cloud/restore/PhoneRestoreQueue.kt" }.second)
        assertTrue(queue.contains("val chosen = chosenFor(ids, rows(), details)"))
    }

    // ------------------------------------------------------------------------------------------------------------- forgetting

    @Test
    fun forgettingAQueueDeletesOnlyItsHiddenRowsOfThisAppThenTheFile() {
        val store = FakeRestoreStore()
        val phone = AndroidRestorePhone(store)
        val hidden = phone.create(entry(1, 10))
        val published = phone.create(entry(2, 10)).also { uri ->
            phone.open(uri)!!.use { it.write(0, ByteArray(10) { 1 }, 0, 10); it.sync() }
            phone.publish(uri)
        }
        val others = store.uriOf(store.add("theirs.jpg", ByteArray(0), owner = "com.other.app", pending = true))
        val file = File(tmp.newFolder(), RestoreQueueFile.FILE_NAME)
        val q = RestoreQueueFile(file, "s".repeat(32))
        val data = q.begin(listOf("%064x".format(1) to 10L, "%064x".format(2) to 10L), allowMetered = false)!!
        q.save(data.copy(items = listOf(data.items[0].copy(step = Step.WRITING, uri = hidden), data.items[1].copy(step = Step.PUBLISHED, uri = published)), orphans = listOf(others)))
        val before = store.rows.size
        CloudSession.repository({ CloudConfig() }, file.parentFile!!, tmp.newFolder(), FakeDeviceKey()).forgetLocal(phone)
        assertFalse(file.exists())
        assertNull("the hidden row of this app went", store.rows[AndroidRestorePhone.idOf(hidden)])
        assertEquals("the published file and another app's row stay", before - 1, store.rows.size)
        assertTrue(store.rows.containsKey(AndroidRestorePhone.idOf(published)))
        assertTrue(store.rows.containsKey(AndroidRestorePhone.idOf(others)))
    }
}
