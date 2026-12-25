package com.markfoundry.gallery

import com.markfoundry.gallery.backup.BackupNotices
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
 * Two foreground notices with one id replace each other: People's scan, Smart search and a backup can run together, so
 * each needs its own id and its own channel. A new `NOTIFICATION_ID` anywhere in the app has to be added here.
 */
class NotificationIdsTest {
    private val known = mapOf(
        "ScanNotifications" to ScanNotifications.NOTIFICATION_ID,
        "SmartNotices" to SmartNotices.NOTIFICATION_ID,
        "BackupNotices" to BackupNotices.NOTIFICATION_ID,
        "DriveCopyNotices" to DriveCopyNotices.NOTIFICATION_ID,
        "ModelDownloadWorker" to ModelDownloadWorker.NOTIFICATION_ID,
        "TextNotices" to TextNotices.NOTIFICATION_ID,
    )

    @Test
    fun everyNoticeHasItsOwnId() {
        val byId = known.entries.groupBy({ it.value }, { it.key }).filterValues { it.size > 1 }
        assertTrue("these share a notification id: $byId", byId.isEmpty())
    }

    @Test
    fun everyNoticeHasItsOwnChannel() {
        val channels = listOf(ScanNotifications.CHANNEL_ID, SmartNotices.CHANNEL_ID, BackupNotices.CHANNEL_ID, DriveCopyNotices.CHANNEL_ID, ModelDownloadWorker.CHANNEL_ID, TextNotices.CHANNEL_ID)
        assertEquals(channels.toSet().size, channels.size)
    }

    @Test
    fun noNotificationIdInTheSourceIsMissingFromTheList() {
        val src = File("src/main/kotlin/com/markfoundry/gallery")
        assertTrue("run from the app module: ${src.absolutePath}", src.isDirectory)
        val declared = src.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
            Regex("""const val NOTIFICATION_ID\s*=\s*(\d+)""").findAll(f.readText()).map { f.name to it.groupValues[1].toInt() }
        }.toList()
        assertEquals("one NOTIFICATION_ID per notice in $known, found $declared", known.size, declared.size)
        assertEquals(known.values.toSet(), declared.map { it.second }.toSet())
    }
}
