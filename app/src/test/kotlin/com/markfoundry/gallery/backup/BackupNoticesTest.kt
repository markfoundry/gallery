package com.markfoundry.gallery.backup

import com.markfoundry.sealedbucket.backup.BackupProgress
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupNoticesTest {
    @Test
    fun beforeTheCountIsKnownItIsGettingReady() {
        val n = BackupNotices.of(null, Locale.US)
        assertEquals("Getting ready", n.text)
        assertTrue(n.indeterminate)
        assertTrue(BackupNotices.of(BackupProgress(0, 0, 0, 0, ""), Locale.US).indeterminate)
    }

    @Test
    fun itCountsFilesAndBytes() {
        val n = BackupNotices.of(BackupProgress(12, 540, 1_200_000_000, 3_400_000_000, "IMG_1.jpg"), Locale.US)
        assertEquals("Backing up photos", n.title)
        assertEquals("12 of 540 files, 1.2 GB of 3.4 GB", n.text)
        assertEquals(12, n.done)
        assertEquals(540, n.total)
        assertFalse(n.indeterminate)
    }

    @Test
    fun theCountsNeverRunPastTheTotal() {
        val n = BackupNotices.of(BackupProgress(9, 5, 99, 50, ""), Locale.US)
        assertEquals(5, n.done)
        assertEquals("5 of 5 files, 50 B of 50 B", n.text)
    }

    @Test
    fun theNoticeNeverNamesAFile() {
        assertFalse(BackupNotices.of(BackupProgress(1, 2, 3, 4, "secret-name.jpg"), Locale.US).text.contains("secret"))
    }
}
