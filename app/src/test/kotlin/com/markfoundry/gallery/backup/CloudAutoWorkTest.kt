package com.markfoundry.gallery.backup

import androidx.work.NetworkType
import com.markfoundry.gallery.SourceScan
import com.markfoundry.gallery.domain.BackupConfig
import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.ui.backup.CloudText
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The work behind "Back up automatically while charging on Wi-Fi": when it exists, what it waits for, and that the run it starts keeps the charger rule. */
class CloudAutoWorkTest {
    private val bucket = BackupConfig(cloudTarget = "cloud:h/b/", destName = "b on h")

    @Test
    fun theSwitchIsOnByDefaultAlsoForABucketSetUpBeforeItExisted() {
        assertTrue(CloudConfig().autoBackup)
        val old = JSONObject("""{"version":1,"host":"h","region":"r","bucket":"b","chargingOnly":true}""")
        assertTrue("a saved file without the key reads as on", CloudConfig.fromJsonObject(old).autoBackup)
        val off = CloudConfig(host = "h", region = "r", bucket = "b", autoBackup = false)
        assertFalse("and off stays off across a save", CloudConfig.fromJsonObject(JSONObject(off.toJson())).autoBackup)
    }

    @Test
    fun theWorkExistsOnlyForABucketWithTheSwitchOn() {
        assertTrue(CloudAuto.wanted(bucket, CloudConfig()))
        assertFalse(CloudAuto.wanted(bucket, CloudConfig(autoBackup = false)))
        assertFalse("a drive has its own rule", CloudAuto.wanted(BackupConfig(treeUri = "content://tree/1"), CloudConfig()))
        assertFalse(CloudAuto.wanted(BackupConfig(), CloudConfig()))
    }

    @Test
    fun bothLooksWaitForTheChargerAnUnmeteredNetworkAndABatteryThatIsNotLow() {
        val c = CloudAuto.constraints().build()
        assertTrue(c.requiresCharging())
        assertTrue(c.requiresBatteryNotLow())
        assertEquals(NetworkType.UNMETERED, c.requiredNetworkType)
        assertEquals(6L, CloudAuto.EVERY_HOURS)
    }

    @Test
    fun theRunAnAutomaticStartQueuesAlwaysWaitsForTheChargerWhateverThePressRuleSays() {
        assertTrue(BackupScheduler.needsCharger(auto = true, chargingOnly = false))
        assertTrue(BackupScheduler.needsCharger(auto = true, chargingOnly = true))
        assertFalse("a press on battery stays possible", BackupScheduler.needsCharger(auto = false, chargingOnly = false))
        assertTrue(BackupScheduler.needsCharger(auto = false, chargingOnly = true))
        val c = BackupScheduler.constraints(auto = true, cloud = true, chargingOnly = BackupScheduler.needsCharger(true, false))
        assertTrue(c.requiresCharging() && c.requiresBatteryNotLow())
        assertEquals(NetworkType.UNMETERED, c.requiredNetworkType)
    }

    @Test
    fun anAutomaticStartThatWaitedEndsWhenItsOwnSwitchWasTurnedOff() {
        assertTrue(BackupScheduler.autoStillOn(cloud = true, driveSwitch = false) { true })
        assertFalse("the bucket's switch decides for a bucket", BackupScheduler.autoStillOn(cloud = true, driveSwitch = true) { false })
        assertTrue(BackupScheduler.autoStillOn(cloud = false, driveSwitch = true) { error("not asked for a drive") })
        assertFalse(BackupScheduler.autoStillOn(cloud = false, driveSwitch = false) { true })
    }

    @Test
    fun theLookForAStaleBackupExistsForEveryBucketAndWaitsForNothing() {
        assertTrue(CloudAuto.watched(bucket))
        assertFalse(CloudAuto.watched(BackupConfig(treeUri = "content://tree/1")))
        val auto = src("backup/CloudAuto.kt")
        assertTrue("no constraints: it must run on battery and off Wi-Fi", auto.contains("PeriodicWorkRequestBuilder<CloudAutoWorker>(WATCH_HOURS, TimeUnit.HOURS).setInputData(workDataOf(CloudAutoWorker.KEY_WATCH to true)).build()"))
        assertTrue("also with the automatic backup switched off", auto.indexOf("UNIQUE_WATCH, ExistingPeriodicWorkPolicy.KEEP") in 0 until auto.indexOf("if (!wanted("))
    }

    private fun src(rel: String) = SourceScan.code(SourceScan.files().first { it.first == rel }.second)

    @Test
    fun theWorkIsPutInPlaceAtEveryStartOfTheAppAndKeptAcrossThem() {
        assertTrue("every start of the app", File("src/main/kotlin/com/markfoundry/gallery/GalleryApp.kt").readText().contains("CloudAuto.ensure(this)"))
        val auto = src("backup/CloudAuto.kt")
        assertTrue("periodic work WorkManager keeps in its database, never replaced by a start of the app", auto.contains("enqueueUniquePeriodicWork(\n            UNIQUE_EVERY, ExistingPeriodicWorkPolicy.KEEP,"))
        assertTrue(auto.contains("PeriodicWorkRequestBuilder<CloudAutoWorker>(EVERY_HOURS, TimeUnit.HOURS).setConstraints(constraints().build()).build()"))
        assertTrue("with the switch off or no bucket both pieces go", auto.contains("wm.cancelUniqueWork(UNIQUE_EVERY)") && auto.contains("wm.cancelUniqueWork(UNIQUE_NEW)"))
        // Soon after new photos: MediaStore's own trigger, for photos and for videos, and a burst is one look.
        assertTrue(auto.contains(".addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)") && auto.contains(".addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)"))
        assertTrue(auto.contains(".setTriggerContentUpdateDelay(NEW_QUIET_SECONDS, TimeUnit.SECONDS)"))
        assertTrue("the look that waited for new photos waits again", auto.contains("if (inputData.getBoolean(KEY_NEW, false)) CloudAuto.armNew(app, ExistingWorkPolicy.REPLACE)"))
        assertTrue("a set-up bucket gets its work", src("backup/cloud/CloudStores.kt").contains("CloudAuto.ensure(app)"))
        // The looks are not backup work to the page: only the run they start is.
        assertFalse(auto.contains("addTag(BackupScheduler.TAG)"))
        assertTrue("the run is ordinary backup work with auto set, bound to the bucket", auto.contains("BackupScheduler.start(app, auto = true, forTarget = forTarget)"))
    }

    @Test
    fun thePageHasOneSwitchForItAndTurningItOffTakesAWaitingAutomaticRunAway() {
        assertEquals("Back up automatically while charging on Wi-Fi", CloudText.AUTO_TITLE)
        assertTrue(CloudText.autoSummary(true).startsWith("Starts by itself when the phone is charging on an unmetered network"))
        assertEquals("Off. A backup starts only when you tap Back up now.", CloudText.autoSummary(false))
        for (w in listOf(CloudText.AUTO_TITLE, CloudText.autoSummary(true), CloudText.autoSummary(false))) assertFalse(w, '\u2014' in w || '\u2013' in w)
        val page = File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        assertEquals(1, Regex("""item\(key = "cloud-auto"\)""").findAll(page).count())
        val row = page.substringAfter("item(key = \"cloud-auto\")").substringBefore("item(key = \"cloud-duplicates\")")
        assertTrue(row.contains("cloudState?.update { it.copy(autoBackup = on) }"))
        assertTrue(row.indexOf("CloudAuto.ensure(context)") in 0 until row.indexOf("if (!on) BackupScheduler.cancelWaitingAutomatic(context)"))
        assertTrue(row.contains("RowContent(title = CloudText.AUTO_TITLE, supporting = CloudText.autoSummary(cloud.autoBackup))"))
    }
}
