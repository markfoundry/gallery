package com.markfoundry.gallery.backup

import com.markfoundry.gallery.SourceScan
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The notification's Stop is the page's Stop (counted, and it cancels the waiting work too): it goes through [BackupStopReceiver], not through WorkManager's own cancel
 * intent for one work id, which no gate ever saw. What a Stop does once it is called is [BackupSchedulerTest]; WorkManager and a notification cannot run in a unit test,
 * so the wiring of the button is read from the sources and the manifest.
 */
class BackupStopReceiverTest {
    @Test
    fun onlyTheNotificationsStopActionStopsTheBackup() {
        var stopped = 0
        assertTrue(BackupStopReceiver.stopFor(BackupStopReceiver.ACTION_STOP) { stopped++ })
        assertEquals(1, stopped)
        for (other in listOf(null, "", "android.intent.action.BOOT_COMPLETED", BackupStopReceiver.ACTION_STOP.uppercase(), "android.intent.action.MAIN")) {
            assertFalse("[$other]", BackupStopReceiver.stopFor(other) { stopped++ })
        }
        assertEquals("no other action stops anything", 1, stopped)
    }

    @Test
    fun theStopButtonBroadcastsToTheReceiverWhichCallsTheCountedStopAndNothingCancelsByWorkId() {
        val worker = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupWorker.kt" }.second)
        val notifier = worker.substringAfter("internal class BackupNotifier(").substringBefore("fun info(")
        assertTrue("the button is the receiver's intent", notifier.contains("private val stop: PendingIntent = BackupStopReceiver.pending(context)"))
        assertFalse("WorkManager's cancel for one id is not used by the backup", worker.contains("createCancelPendingIntent"))
        val receiver = SourceScan.code(SourceScan.files().first { it.first == "backup/BackupStopReceiver.kt" }.second)
        assertTrue("the receiver calls the same Stop as the page", receiver.contains("stopFor(intent?.action) {") && receiver.contains("BackupScheduler.stopOffMain(app) { pending.finish() }"))
        assertTrue(receiver.contains("PendingIntent.getBroadcast(") && receiver.contains("PendingIntent.FLAG_IMMUTABLE"))
    }

    @Test
    fun theReceiverIsDeclaredNotExportedAndWithNoIntentFilter() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val declared = Regex("""<receiver\b[^>]*?/>|<receiver\b.*?</receiver>""", RegexOption.DOT_MATCHES_ALL).findAll(manifest).map { it.value }.toList()
        // The backup's Stop and the restore's Stop (RestoreStopReceiverTest): the same rule for both.
        for (name in listOf("BackupStopReceiver", "RestoreStopReceiver")) {
            val ours = declared.single { it.contains(name) }
            assertTrue(ours, Regex("""android:exported="false"""").containsMatchIn(ours))
            assertFalse("an intent filter would make it reachable by name from other apps", ours.contains("<intent-filter"))
        }
        assertEquals("the app declares no other receiver", 2, declared.size)
    }
}
