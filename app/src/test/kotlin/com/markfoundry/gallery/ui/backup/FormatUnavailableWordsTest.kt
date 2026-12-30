package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.BackupMessages
import com.markfoundry.gallery.ui.cloudlib.CloudLibraryText
import com.markfoundry.sealedbucket.backup.BackupEnd
import com.markfoundry.sealedbucket.backup.BackupResult
import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The words of a format layer that cannot be used never advise installing anything: on Android an older or another build goes on only after
 * an uninstall, and an uninstall (or clearing the app's storage) removes the phone's only copy of the key and the recovery code.
 */
class FormatUnavailableWordsTest {
    private val status = BackupMessages.cloud(CloudWhy.FORMAT_UNAVAILABLE, BackupResult(BackupEnd.Cloud(CloudWhy.FORMAT_UNAVAILABLE), 0, 0, 0, 0, 0))

    private val everyLine = listOf(
        CloudText.FORMAT_UNAVAILABLE_TITLE, CloudText.FORMAT_UNAVAILABLE_BODY, CloudText.FORMAT_UNAVAILABLE_SETUP_BODY, CloudText.FORGET_UNAVAILABLE,
        status.title, status.body, CloudLibraryText.refusedTitle(CloudWhy.FORMAT_UNAVAILABLE), CloudLibraryText.refusedBody(CloudWhy.FORMAT_UNAVAILABLE),
    )

    @Test
    fun noLineAdvisesInstallingAndEveryOneThatKeepsTheKeyWarnsAgainstUninstalling() {
        for (line in everyLine) {
            val advice = line.lowercase().replace("do not uninstall the app", "")
            assertFalse("install advice: $line", "install" in advice)
            assertFalse("an em dash: $line", '\u2014' in line)
        }
        for (line in listOf(CloudText.FORMAT_UNAVAILABLE_BODY, CloudText.FORGET_UNAVAILABLE, status.body)) {
            assertTrue(line, "Do not uninstall the app or clear its storage" in line)
        }
        assertTrue("Stop using and a drive are refused, and the words say so", "Stop using and a switch to a drive are refused" in CloudText.FORMAT_UNAVAILABLE_BODY)
        // A setup keeps nothing, so its words claim nothing is kept.
        assertFalse("kept" in CloudText.FORMAT_UNAVAILABLE_SETUP_BODY)
    }

    @Test
    fun theCheckSeesInstallAdvice() {
        val bad = "Restart the app. If this stays, install the previous version."
        assertTrue("install" in bad.lowercase().replace("do not uninstall the app", ""))
    }
}
