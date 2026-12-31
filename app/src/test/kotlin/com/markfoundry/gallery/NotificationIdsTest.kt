package com.markfoundry.gallery

import com.markfoundry.gallery.backup.BackupAlerts
import com.markfoundry.gallery.backup.BackupNotices
import com.markfoundry.gallery.backup.cloud.restore.RestoreNotices
import com.markfoundry.gallery.convert.ConvertNotifications
import com.markfoundry.gallery.convert.SingleNotifications
import com.markfoundry.gallery.freeup.FreeUpNotices
import com.markfoundry.gallery.ml.ModelDownloadWorker
import com.markfoundry.gallery.ml.ScanNotifications
import com.markfoundry.gallery.ml.ocr.TextNotices
import com.markfoundry.gallery.ml.smart.SmartNotices
import com.markfoundry.gallery.ui.drives.DriveCopyNotices
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two foreground notices with one id replace each other: People's scan, Smart search, a backup, a copy from a drive, a
 * model download and the HEIC run can run together, so each needs its own id and its own channel. Every id of the 41xx
 * range declared anywhere in the app (whatever its name ends in) and every number handed to `ForegroundInfo(` or
 * `notify(` is read from the source, so a new notice cannot take an id that is in use without this test failing.
 */
class NotificationIdsTest {
    private val known = mapOf(
        "ScanNotifications" to ScanNotifications.NOTIFICATION_ID,
        "SmartNotices" to SmartNotices.NOTIFICATION_ID,
        "BackupNotices" to BackupNotices.NOTIFICATION_ID,
        "BackupAlerts" to BackupAlerts.NOTIFICATION_ID,
        "BackupAlertsAutoOn" to BackupAlerts.AUTO_NOTIFICATION_ID,
        "BackupAlertsLarge" to BackupAlerts.LARGE_NOTIFICATION_ID,
        "BackupAlertsSelected" to BackupAlerts.SELECTED_NOTIFICATION_ID,
        "BackupAlertsMobile" to BackupAlerts.MOBILE_NOTIFICATION_ID,
        "DriveCopyNotices" to DriveCopyNotices.NOTIFICATION_ID,
        "ModelDownloadWorker" to ModelDownloadWorker.NOTIFICATION_ID,
        "ConvertProgress" to ConvertNotifications.PROGRESS_ID,
        "ConvertDone" to ConvertNotifications.DONE_ID,
        "SingleProgress" to SingleNotifications.PROGRESS_ID,
        "SingleDone" to SingleNotifications.DONE_ID,
        "TextNotices" to TextNotices.NOTIFICATION_ID,
        "FreeUpProgress" to FreeUpNotices.NOTIFICATION_ID,
        "FreeUpDone" to FreeUpNotices.DONE_ID,
        "RestoreProgress" to RestoreNotices.NOTIFICATION_ID,
        "RestoreDone" to RestoreNotices.DONE_ID,
    )

    /** One id as it is written in the source: the file, the name it has (or "a number" when it is a literal), the value. */
    private data class Id(val file: String, val name: String, val value: Int)

    private val declaration = Regex("""const val\s+(\w*_ID|\w*Id)\s*=\s*(\d+)""")

    private val range = 4100..4199

    private fun declared(): List<Id> = SourceScan.files().flatMap { (rel, f) ->
        declaration.findAll(SourceScan.code(f)).map { Id(rel, it.groupValues[1], it.groupValues[2].toInt()) }.filter { it.value in range }.toList()
    }

    /** The first argument of every `ForegroundInfo(` and of every `notify(` that is given an id (not a message). */
    private fun handed(): List<Pair<String, String>> = SourceScan.files().flatMap { (rel, f) ->
        val code = SourceScan.code(f)
        (SourceScan.calls(code, "ForegroundInfo") + SourceScan.calls(code, ".notify"))
            .mapNotNull { (_, args) -> args.firstOrNull() }
            .filter { it.toIntOrNull() != null || it.substringAfterLast('.').let { last -> last.endsWith("ID") || last.endsWith("Id") } }
            .map { rel to it }
    }

    @Test
    fun everyNoticeHasItsOwnId() {
        val byId = known.entries.groupBy({ it.value }, { it.key }).filterValues { it.size > 1 }
        assertTrue("these share a notification id: $byId", byId.isEmpty())
    }

    @Test
    fun everyNoticeHasItsOwnChannel() {
        val channels = listOf(
            ScanNotifications.CHANNEL_ID, SmartNotices.CHANNEL_ID, BackupNotices.CHANNEL_ID, DriveCopyNotices.CHANNEL_ID,
            ModelDownloadWorker.CHANNEL_ID, ConvertNotifications.CHANNEL_ID, SingleNotifications.CHANNEL_ID, TextNotices.CHANNEL_ID,
            FreeUpNotices.CHANNEL_ID, RestoreNotices.CHANNEL_ID, BackupAlerts.CHANNEL_ID,
        )
        assertEquals(channels.toSet().size, channels.size)
    }

    @Test
    fun noIdOfTheRangeIsDeclaredTwiceInTheSource() {
        val declared = declared()
        assertTrue("found ${declared.size} ids: the scan should see every notice", declared.size >= known.size)
        val shared = declared.groupBy { it.value }.filterValues { it.size > 1 }
        assertTrue("one id, two notices (they replace each other): $shared", shared.isEmpty())
    }

    @Test
    fun everyIdInTheSourceIsInTheListAndTheListIsComplete() {
        val declared = declared()
        assertEquals("every id of $range in the source is listed here: $declared", known.values.toSet(), declared.map { it.value }.toSet())
        assertEquals("one declaration per notice in $known, found $declared", known.size, declared.size)
    }

    @Test
    fun aNumberHandedToTheSystemIsAnIdWeKnow() {
        val handed = handed()
        assertTrue("the scan should find the calls: $handed", handed.size >= 6)
        val names = declared().map { it.name }.toSet() + "notificationId"
        val unknown = handed.filter { (_, arg) -> arg.toIntOrNull() != null || arg.substringAfterLast('.') !in names }
        assertTrue("a number or a name that is not a declared id is handed to ForegroundInfo( or notify(: $unknown", unknown.isEmpty())
    }
}
