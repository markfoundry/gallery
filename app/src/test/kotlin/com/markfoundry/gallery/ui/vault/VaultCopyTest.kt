package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.vault.ExportOutcome
import com.markfoundry.gallery.vault.ImportResult
import com.markfoundry.gallery.vault.SpaceShortfall
import com.markfoundry.gallery.vault.UnlockResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultCopyTest {
    @Test
    fun waitsReadInSecondsThenWholeMinutes() {
        assertEquals("Try again in 30 seconds", VaultCopy.waitText(30_000))
        assertEquals("Try again in 1 second", VaultCopy.waitText(200))
        assertEquals("Try again in 1 minute", VaultCopy.waitText(60_000))
        assertEquals("Try again in 2 minutes", VaultCopy.waitText(61_000))
        assertEquals("Try again in 15 minutes", VaultCopy.waitText(900_000))
    }

    @Test
    fun aFinishedImportStatesWhereTheOriginalsAre() {
        assertEquals(listOf("24 items are in the Vault", VaultCopy.TRASH_NOTE), VaultCopy.importSummary(ImportResult(moved = 24)))
    }

    @Test
    fun aStoppedImportSaysWhatWasLeft() {
        assertEquals("15 items moved. 9 were left in your library.", VaultCopy.importSummary(ImportResult(moved = 15, left = 9)).first())
    }

    @Test
    fun failuresAndSpaceUseTheDesignWording() {
        val r = VaultCopy.importSummary(ImportResult(moved = 2, failed = listOf("a.jpg")))
        assertTrue(r.contains("1 item could not be verified and was left in your library"))
        assertEquals(
            listOf("Not enough free space. Needs 1.2 GB, 400 MB free."),
            VaultCopy.importSummary(ImportResult(notEnoughSpace = SpaceShortfall(1_200_000_000, 400_000_000))),
        )
    }

    @Test
    fun noClaimWordsAppear() {
        val all = listOf(
            VaultCopy.uninstallWarning("Photos"), VaultCopy.exportWarning("Photos"), VaultCopy.RECOVERY_INTRO,
            VaultCopy.exportMessage(ExportOutcome.Saved(1, 1)), VaultCopy.unlockMessage(UnlockResult.WrongCode)!!,
        ).joinToString(" ").lowercase()
        for (word in listOf("secure", "safe", "military", "unbreakable")) assertFalse(word, all.contains(word))
    }

    @Test
    fun sizesAreShort() {
        assertEquals("1.2 GB", VaultCopy.size(1_234_000_000))
        assertEquals("86 items, 12 MB", VaultCopy.countAndSize(86, 12_400_000))
        assertEquals("1 item, 999 B", VaultCopy.countAndSize(1, 999))
    }

    @Test
    fun tilesAndLockChoicesReadNaturally() {
        val noon24Dec2026 = 1_798_113_600_000L
        assertEquals("Vault item, photo, 24 December 2026", VaultCopy.tileLabel(false, noon24Dec2026, java.time.ZoneId.of("UTC"), java.util.Locale.UK))
        assertEquals("Vault item, video", VaultCopy.tileLabel(true, 0))
        assertEquals(listOf("Right away", "After 30 seconds", "After 1 minute", "After 5 minutes"), listOf(0, 30, 60, 300).map(VaultCopy::lockLabel))
    }

    @Test
    fun wrongPinMentionsTheWaitOnlyWhenThereIsOne() {
        assertEquals("Wrong PIN", VaultCopy.unlockMessage(UnlockResult.WrongPin(3, 0)))
        assertEquals("Wrong PIN. Try again in 30 seconds.", VaultCopy.unlockMessage(UnlockResult.WrongPin(0, 30_000)))
    }
}
