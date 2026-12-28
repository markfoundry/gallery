package com.markfoundry.gallery.ui.backup

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Back up page with a restore from the bucket (cloud phase 2): its source holds the rules no unit can run, as PrivacyClaimsTest does. A
 * restore is stopped before the backup in Stop using and in a new setup (it holds the flag the backup's stop waits for); both "Back up now"
 * buttons are off while one goes; the Cloud library row and the restore card are there only for a bucket.
 */
class BackupRestoreGuardTest {
    private fun source(name: String) = File("src/main/kotlin/com/markfoundry/gallery/ui/backup/$name").readText()

    @Test
    fun stopUsingStopsTheRestoreBeforeTheBackup() {
        val page = source("BackupEntry.kt")
        assertTrue(
            "Stop using: the restore's stop, then the backup's",
            Regex("""if \(wasCloud\) RestoreScheduler\.stopAndWait\(context\)\s*\n\s*BackupScheduler\.stopAndWait\(context\)""").containsMatchIn(page),
        )
    }

    @Test
    fun aNewSetupStopsTheRestoreBeforeTheBackup() {
        val setup = source("CloudSetupPage.kt")
        assertTrue(
            "setup's stopRun: the restore's stop, then the backup's",
            Regex("""stopRun = \{\s*RestoreScheduler\.stopAndWait\(context\)\s*\n\s*BackupScheduler\.stopAndWait\(context\)\s*\}""").containsMatchIn(setup),
        )
    }

    @Test
    fun bothBackUpNowButtonsAreOffWhileARestoreGoes() {
        val card = source("BackupEntry.kt").substringAfter("private fun StatusCard(").substringBefore("\n}\n")
        val buttons = card.lines().filter { it.contains("Button(onClick = onBackUp") }
        assertEquals("the retry's and the main one", 2, buttons.size)
        for (b in buttons) assertTrue(b.trim(), b.contains("restoring"))
        assertTrue("and the page says why", card.contains("if (restoring) RestoringLine()") && card.contains("if (retryLine != null && restoring) RestoringLine()"))
    }

    @Test
    fun theStartAfterTheNotificationQuestionStillChecksForARestore() {
        val page = source("BackupEntry.kt").substringAfter("internal fun rememberStartBackup(")
        assertTrue(page.contains("if (BackupPageText.restoring(restore.value)) refuse() else BackupScheduler.start(context)"))
        assertTrue("its state is read once, so it is not a never-read idle", page.contains("RestoreScheduler.refreshSoon(context)"))
    }

    @Test
    fun theCloudLibraryRowAndTheRestoreCardAreThereOnlyForABucket() {
        val page = source("BackupEntry.kt")
        assertTrue(page.contains("val libraryRow = CloudLibraryGate.shown(isCloud, keyRead == true)"))
        assertTrue("the row only under it", Regex("""if \(libraryRow\) \{\s*\n\s*item\(key = "cloud-library"\)""").containsMatchIn(page))
        assertTrue("the queue is built only for a bucket", page.contains("if (isCloud) PhoneRestoreQueue(context) { null } else null"))
        assertTrue("the card only with that queue", page.contains("if (restore != null && restoreNow.status != RestoreStatus.IDLE) {"))
    }
}
