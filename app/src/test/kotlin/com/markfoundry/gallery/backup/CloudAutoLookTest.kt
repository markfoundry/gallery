package com.markfoundry.gallery.backup

import com.markfoundry.gallery.backup.BackupAutoRule.CloudNo
import com.markfoundry.gallery.backup.BackupAutoRule.CloudPhone
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.BackupSelection
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.testItem
import com.markfoundry.sealedbucket.backup.BackupLedger
import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.domain.BackupRecord
import com.markfoundry.sealedbucket.domain.BackupSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.Executor
import com.markfoundry.gallery.SourceScan
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupFinish
import com.markfoundry.sealedbucket.backup.BackupResult

/** The look the automatic cloud backup takes (every six hours, and soon after new photos), run through its real code with the phone replaced by a fake. */
class CloudAutoLookTest {
    @get:Rule val tmp = TemporaryFolder()

    private val target = "cloud:host/bucket/"
    private val now = 1_800_000_000_000L
    private val camera = (1L..3L).map { testItem(it, sizeBytes = 1_000).copy(relativePath = "DCIM/Camera/", bucket = "Camera") }
    private val allowed = CloudConfig(host = "h", region = "r", bucket = "b", consentHost = "h", consentBucket = "b")

    private inner class Env(var cloud: CloudConfig = allowed, val ledger: BackupLedger = MemoryLedger()) : CloudAutoEnv {
        var config = BackupConfig(cloudTarget = target, destName = "b on h")
        var canRead = true
        var phone = CloudPhone(charging = true, unmetered = true, batterySaver = false, memoryShort = false)
        var items: List<MediaItem>? = camera
        var held = false
        var active = false
        var restoring = false
        var foreground = false
        var libraryReads = 0
        val started = ArrayList<String>()

        override fun config() = config
        override fun cloud() = cloud
        override fun canRead() = canRead
        override fun phone() = phone
        override fun items(): List<MediaItem>? {
            libraryReads++
            return items
        }
        override fun sources(config: BackupConfig, items: List<MediaItem>): List<BackupSource>? = if (held) null else BackupSelection.sources(items, config.albums)
        override fun ledger() = ledger
        override fun active() = active
        override fun restoring() = restoring
        override fun watch() = watch
        override fun foreground() = foreground
        override fun start(forTarget: String, nowMs: Long) {
            started += forTarget
            store.update { it.copy(lastAutoStartMs = nowMs) }
            active = true
        }

        /** The real store on a real file: what a Stop writes is what the look reads. */
        val store = BackupWatch.storeAt(tmp.newFile(), Executor { it.run() })
        var watch: BackupWatchState
            get() = store.flow.value
            set(value) = store.update { value }
        var running = false
        val told = ArrayList<Int>()

        override fun sawPending(pending: Int, nowMs: Long): BackupWatchState {
            watch = watch.copy(pendingSinceMs = BackupTruth.pendingSince(watch.pendingSinceMs, pending, nowMs))
            return watch
        }
        override fun running() = running
        override fun tellStale(pending: Int, nowMs: Long) {
            told += pending
        }
    }

    @Test
    fun newPhotosOnTheChargerAndWiFiStartOneAutomaticRunForTheBucket() {
        val env = Env()
        assertNull(CloudAutoLook(env).look(now))
        assertEquals(listOf(target), env.started)
    }

    @Test
    fun thePhonesStateIsAskedBeforeTheLibraryIsRead() {
        val env = Env().apply { phone = phone.copy(charging = false) }
        assertEquals(CloudNo.NOT_CHARGING, CloudAutoLook(env).look(now))
        assertEquals("nothing is read for a look that cannot start", 0, env.libraryReads)
        assertTrue(env.started.isEmpty())
        val off = Env(cloud = allowed.copy(autoBackup = false))
        assertEquals(CloudNo.OFF, CloudAutoLook(off).look(now))
        assertEquals(0, off.libraryReads)
    }

    @Test
    fun nothingNewStartsNothing() {
        val env = Env()
        for (s in BackupSelection.sources(camera, env.config.albums)) env.ledger.record(target, BackupRecord(s.key, s.sizeBytes, s.modifiedMs, "o/x${s.key.hashCode()}", now))
        assertEquals(CloudNo.NOTHING_NEW, CloudAutoLook(env).look(now))
        assertTrue(env.started.isEmpty())
    }

    @Test
    fun aRunThatIsGoingOrWaitingIsNeverDoubled() {
        val env = Env().apply { active = true }
        assertEquals("a manual run, a retry or a job is there", CloudNo.ACTIVE, CloudAutoLook(env).look(now))
        assertTrue(env.started.isEmpty())
    }

    @Test
    fun manyLooksInARowStartOnce() {
        val env = Env()
        val look = CloudAutoLook(env)
        assertNull(look.look(now))
        // The run ended at once (say the bucket could not be reached) and photos keep arriving: every look inside the gap is refused.
        env.active = false
        for (i in 1..50) assertEquals(CloudNo.TOO_SOON, look.look(now + i * 10_000L))
        assertEquals(1, env.started.size)
        assertNull(look.look(now + BackupAutoRule.MIN_GAP_MS))
        assertEquals(2, env.started.size)
    }

    @Test
    fun aLibraryThatCannotBeReadOrAVaultHoldStartsNothing() {
        val unread = Env().apply { items = null }
        assertEquals(CloudNo.NO_PHOTO_ACCESS, CloudAutoLook(unread).look(now))
        val held = Env().apply { held = true }
        assertEquals(CloudNo.VAULT_HOLD, CloudAutoLook(held).look(now))
        val denied = Env().apply { canRead = false }
        assertEquals(CloudNo.NO_PHOTO_ACCESS, CloudAutoLook(denied).look(now))
        assertEquals(0, denied.libraryReads)
        val drive = Env().apply { config = BackupConfig(treeUri = "content://tree/1") }
        assertEquals("a drive is not this rule's", CloudNo.NOT_SET_UP, CloudAutoLook(drive).look(now))
    }

    private val day = 24 * 60 * 60_000L

    @Test
    fun filesThatWaitADayWithNothingCopiedAreToldAndFilesThatJustArrivedAreNot() {
        val env = Env()
        val watch = CloudWatchLook(env)
        assertEquals("first seen: the clock starts", false, watch.look(now))
        assertEquals(now, env.watch.pendingSinceMs)
        assertEquals(false, watch.look(now + day - 1))
        assertTrue(watch.look(now + day))
        assertEquals("with the count", listOf(3), env.told)
    }

    @Test
    fun aBackupThatIsRunningOrCopiedInTheLastDayOrHasNothingLeftIsNotStale() {
        val going = Env().apply { watch = BackupWatchState(pendingSinceMs = now - 3 * day); running = true }
        assertEquals(false, CloudWatchLook(going).look(now))
        val copying = Env().apply { watch = BackupWatchState(pendingSinceMs = now - 3 * day, lastCopiedAtMs = now - 60_000) }
        assertEquals(false, CloudWatchLook(copying).look(now))
        val done = Env().apply { watch = BackupWatchState(pendingSinceMs = now - 3 * day) }
        for (src in BackupSelection.sources(camera, done.config.albums)) done.ledger.record(target, BackupRecord(src.key, src.sizeBytes, src.modifiedMs, "o/x${src.key.hashCode()}", now))
        assertEquals(false, CloudWatchLook(done).look(now))
        assertEquals("and nothing waits any more", 0L, done.watch.pendingSinceMs)
        assertTrue(going.told.isEmpty() && copying.told.isEmpty() && done.told.isEmpty())
    }

    @Test
    fun theStaleLookTakesNoChargerAndStartsNothing() {
        val env = Env().apply { phone = phone.copy(charging = false, unmetered = false); watch = BackupWatchState(pendingSinceMs = now - 2 * day) }
        assertTrue("on battery and mobile data it still notices", CloudWatchLook(env).look(now))
        assertTrue("it starts no run", env.started.isEmpty())
        val drive = Env().apply { config = BackupConfig(treeUri = "content://tree/1") }
        assertEquals("a drive that is not plugged in is not a stale backup", false, CloudWatchLook(drive).look(now))
        // The automatic look keeps the same clock while it counts.
        val auto = Env()
        CloudAutoLook(auto).look(now)
        assertEquals(now, auto.watch.pendingSinceMs)
    }
    // ---- a Stop of the user's, through the code Stop runs

    private fun stop(env: Env, atMs: Long) = BackupScheduler.stopWith(env.store, atMs, cancelWork = { env.active = false }, cancelJob = { env.active = false }, clearLine = {})

    private fun oldGoodEnding(env: Env) = env.ledger.setFinish(target, BackupFinish(BackupResult(BackupEnd.Complete, 5, 0, 0, 0, 0), now - 3 * day, target = target))

    @Test
    fun aStopOnWorkThatOnlyWaitedIsRememberedAndHoldsTheAutomaticBackupForADay() {
        // Four ways a backup waits without being inside a run, where a Stop saves no ending: an automatic run Android stopped when the phone was
        // unplugged, the thirty seconds between two slices, a transfer job that has not begun, and one stopped while the app was not there.
        for (case in listOf("waiting for the charger", "between two slices", "a job that has not begun", "nothing queued at all")) {
            val env = Env().apply { active = case != "nothing queued at all" }
            oldGoodEnding(env)
            stop(env, now)
            assertEquals("$case: the Stop is on the file", now, env.store.flow.value.userStopAtMs)
            // Six hours later the phone charges on Wi-Fi and the look comes: the last saved ending is an old good one, and still nothing starts.
            assertEquals(case, CloudNo.WAITS, CloudAutoLook(env).look(now + 6 * 60 * 60_000L))
            assertEquals(case, CloudNo.WAITS, CloudAutoLook(env).look(now + day - 1))
            assertTrue(case, env.started.isEmpty())
            assertNull("$case: a day later it starts again", CloudAutoLook(env).look(now + day))
        }
    }

    @Test
    fun aPressEndsTheHoldOfAStop() {
        val env = Env()
        stop(env, now)
        assertEquals(CloudNo.WAITS, CloudAutoLook(env).look(now + 60_000))
        BackupStops.pressed(env.store)
        assertEquals(0L, env.store.flow.value.userStopAtMs)
        assertNull("the user asked for a backup again", CloudAutoLook(env).look(now + 120_000))
    }

    @Test
    fun stopStartAndTheSystemsOwnStopAllGoThroughTheSameMemory() {
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val stop = worker.substringAfter("fun stop(context: Context) {").substringBefore("internal fun stopWith(")
        assertTrue(stop.contains("BackupWatch.store(context.applicationContext)"))
        assertTrue(stop.contains("cancelWork = { WorkManager.getInstance(context).cancelAllWorkByTag(TAG) }"))
        val start = worker.substringAfter("fun start(context: Context, auto: Boolean = false, forTarget: String? = null) {").substringBefore("internal fun destinationOf")
        assertTrue("only a press ends the hold", start.contains("if (!auto) BackupStops.pressed(BackupWatch.store(app))"))
        assertTrue("and only a press takes down an ending the user has not seen", start.contains("if (!auto) BackupOutcomes.consumed(app)"))
        // Android's own list of running apps: the stop reason is the user's.
        assertTrue(BackupStops.isUsers(androidx.work.WorkInfo.STOP_REASON_USER))
        assertTrue(!BackupStops.isUsers(androidx.work.WorkInfo.STOP_REASON_TIMEOUT) && !BackupStops.isUsers(null) && !BackupStops.isUsers(androidx.work.WorkInfo.STOP_REASON_CANCELLED_BY_APP))
        assertTrue(worker.contains("if (BackupStops.isUsers(stoppedBy)) BackupStops.user(watch, System.currentTimeMillis())"))
        val jobs = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupJobs.kt" }.second)
        assertTrue(jobs.substringAfter("override fun onStopJob(").contains("if (BackupStops.isUsers(code)) BackupStops.user(BackupWatch.store(applicationContext), System.currentTimeMillis())"))
    }

    // ---- a slice that copied nothing, and files too big for the background

    @Test
    fun aSliceThatCopiedNothingHoldsTheNextLookAndACopyOrAPressEndsThat() {
        val env = Env().apply { watch = BackupWatchState(noProgressAtMs = now) }
        assertEquals(CloudNo.WAITS, CloudAutoLook(env).look(now + 60_000))
        assertNull(CloudAutoLook(env).look(now + BackupAutoRule.NO_PROGRESS_HOLD_MS))
        val pressed = Env().apply { watch = BackupWatchState(noProgressAtMs = now) }
        BackupStops.pressed(pressed.store)
        assertNull(CloudAutoLook(pressed).look(now + 60_000))
    }

    @Test
    fun filesOnlyARunWithTheForegroundCanFinishDoNotStartOneInTheBackground() {
        // All three were cut twice: a run in the background would have nothing it could finish.
        val cut = camera.associate { it.id to BigFiles.MAX_CUTS }
        val env = Env().apply { watch = BackupWatchState(cuts = cut) }
        assertEquals(CloudNo.NOTHING_NEW, CloudAutoLook(env).look(now))
        assertTrue(env.started.isEmpty())
        assertEquals("they still count as waiting for the stale look", now, env.watch.pendingSinceMs)
        // One that is not cut starts a run; so does a phone where the automatic run gets the foreground.
        val one = Env().apply { watch = BackupWatchState(cuts = cut - camera[0].id) }
        assertNull(CloudAutoLook(one).look(now))
        val unrestricted = Env().apply { watch = BackupWatchState(cuts = cut); foreground = true }
        assertNull(CloudAutoLook(unrestricted).look(now))
    }
}
