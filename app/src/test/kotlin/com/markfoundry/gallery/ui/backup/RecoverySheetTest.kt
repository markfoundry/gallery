package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.domain.CloudConfig
import com.markfoundry.gallery.domain.CloudProvider
import com.markfoundry.sealedbucket.backup.cloud.CoreKit
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The recovery sheet: the code and where the backup is, never the bucket's key, with the warnings the owner asked for. */
class RecoverySheetTest {
    /** The em dash and the en dash, by code so that this file has neither. */
    private val dashes = listOf(0x2014.toChar(), 0x2013.toChar())

    private val code = CoreKit.newCode()
    private val config = CloudConfig(CloudProvider.B2, "s3.us-west-004.backblazeb2.com", "us-west-004", "my-bucket", "phone/")
    private val day = LocalDate.of(2026, 12, 31)

    private fun sheet(c: CloudConfig = config) = RecoverySheet.of(code, c, day, Locale.UK).text()

    @Test
    fun theSheetHoldsTheCodeAndEveryDetailANewPhoneNeeds() {
        val text = sheet()
        assertTrue(text.contains(code.text))
        for (line in listOf("Endpoint: s3.us-west-004.backblazeb2.com", "Region: us-west-004", "Bucket name: my-bucket", "Folder: phone")) assertTrue(line, text.lines().contains(line))
        assertTrue(text.contains("Made on 31 December 2026"))
        assertTrue("the code is on a line of its own", text.lines().contains(code.text))
        assertFalse("no folder line for no folder", sheet(config.copy(prefix = "")).lines().any { it.startsWith("Folder:") })
    }

    @Test
    fun theSheetNeverHoldsABucketKeyAndSaysSo() {
        // The sheet is made from the code and the destination's settings: a CloudConfig has no key in it.
        assertEquals(setOf("Endpoint", "Region", "Bucket name", "Folder"), RecoverySheet.of(code, config, day).place.map { it.first }.toSet())
        assertTrue(sheet().contains(RecoveryText.SHEET_NO_KEY))
        assertTrue(RecoveryText.SHEET_NO_KEY.contains("does not hold the key"))
    }

    @Test
    fun theWarningsSayWhoCanOpenTheBackupAndThatACloudDriveIsSomeoneElsesComputer() {
        for (words in listOf(RecoveryText.SHEET_PRIVATE, RecoveryText.SHEET_NOTE)) {
            assertTrue(words, words.contains("Anyone who has"))
            assertTrue(words, words.contains("a key for") && words.contains("can open the backup"))
            assertTrue(words, words.contains("a cloud drive keeps a copy on someone else's computer", ignoreCase = true))
        }
        assertTrue(sheet().contains(RecoveryText.SHEET_PRIVATE))
    }

    @Test
    fun theFileAndThePrintJobAreNamedWithoutTheCodeOrTheWordRecovery() {
        for (name in listOf(RecoveryText.SHEET_FILE_NAME, RecoveryText.PRINT_JOB_NAME)) {
            assertFalse(name, name.contains("recovery", ignoreCase = true))
            assertFalse(name, name.contains(code.lastFour))
        }
        assertTrue(RecoveryText.SHEET_FILE_NAME.endsWith(".txt"))
    }

    @Test
    fun theWordsHaveNoEmDashAndUseUkSpelling() {
        val all = listOf(
            RecoveryText.CARD_BODY, RecoveryText.CARD_ACTION, RecoveryText.CARD_CONFIRMED, RecoveryText.CHECK_PROMPT_TEXT, RecoveryText.CHECK_TITLE, RecoveryText.CHECK_BODY,
            RecoveryText.CHECK_FIELD, RecoveryText.CHECK_ACTION, RecoveryText.CHECK_WRONG, RecoveryText.CHECK_NO_CODE, RecoveryText.SAVE_AS_FILE, RecoveryText.PRINT,
            RecoveryText.SHEET_SAVED, RecoveryText.SHEET_NOT_SAVED, RecoveryText.PRINT_FAILED, RecoveryText.SHEET_NOTE, RecoveryText.PRINT_NOTE, sheet(),
        )
        for (words in all) {
            assertFalse(words, words.contains(dashes[0]) || words.contains(dashes[1]))
            assertFalse(words, Regex("""\b(color|organize|recognize|license|center)\b""", RegexOption.IGNORE_CASE).containsMatchIn(words))
        }
    }
}
