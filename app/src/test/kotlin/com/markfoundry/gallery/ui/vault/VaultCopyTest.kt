package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.AppInfo
import com.markfoundry.gallery.vault.ExportOutcome
import com.markfoundry.gallery.vault.ImportResult
import com.markfoundry.gallery.vault.MoveOutResult
import com.markfoundry.gallery.vault.SpaceShortfall
import com.markfoundry.gallery.vault.UnlockResult
import com.markfoundry.gallery.vault.Vault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

class VaultCopyTest {
    @Test
    fun eachNoteAfterUnlockSaysWhichRecoveryCodeWorks() {
        assertEquals("The new recovery code was not saved. Your old one still works.", VaultCopy.codeNote(Vault.CodeNote.Unsaved))
        assertEquals("New recovery code is ready. The old one no longer works.", VaultCopy.codeNote(Vault.CodeNote.Saved))
    }

    @Test
    fun theUnlockPageShowsTheLockoutReasonUnderTheDotCounter() {
        // The reason has no digit only to sit under the counter, so the page has to use exactly it there (and the seconds line elsewhere).
        val page = java.io.File("src/main/kotlin/com/markfoundry/gallery/ui/vault/VaultUnlock.kt").readText()
        assertTrue(page.contains(Regex("""isDot\)\s*VaultCopy\.LOCKOUT_REASON\s*else\s*VaultCopy\.waitText""")))
    }

    @Test
    fun waitsReadInSecondsThenWholeMinutes() {
        // Under the Dot counter the sentence gives the reason and has no number to count a second time.
        assertTrue(VaultCopy.LOCKOUT_REASON, VaultCopy.LOCKOUT_REASON.none { it.isDigit() })
        assertEquals("Try again in 30 seconds", VaultCopy.waitText(30_000))
        assertEquals("Try again in 1 second", VaultCopy.waitText(200))
        assertEquals("Try again in 1 minute", VaultCopy.waitText(60_000))
        assertEquals("Try again in 2 minutes", VaultCopy.waitText(61_000))
        assertEquals("Try again in 15 minutes", VaultCopy.waitText(900_000))
    }

    @Test
    fun theDotLockoutCounterIsAClockRoundedUpToTheSecond() {
        assertEquals("0:30", VaultCopy.countdown(30_000))
        assertEquals("2:05", VaultCopy.countdown(125_000))
        assertEquals("0:01", VaultCopy.countdown(1))
        assertEquals("10:00", VaultCopy.countdown(600_000))
        assertEquals("0:00", VaultCopy.countdown(0))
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
    fun aPinTryRefusedOnAFullPhoneSaysWhatToDo() {
        assertEquals("Free up space to try your PIN, or use your recovery code", VaultCopy.unlockMessage(UnlockResult.NotRecorded(outOfSpace = true)))
        assertEquals("Could not record this try. Try again.", VaultCopy.unlockMessage(UnlockResult.NotRecorded(outOfSpace = false))) // another cause
    }

    @Test
    fun aNewPinThatCouldNotBeSavedSaysToFreeUpSpaceOnlyWhenThatIsTheCause() {
        assertEquals("Could not save the new PIN. Free up space and try again.", VaultCopy.pinNotSaved(outOfSpace = true))
        assertEquals("Could not save the new PIN. Try again.", VaultCopy.pinNotSaved(outOfSpace = false))
    }

    @Test
    fun noClaimWordsAppear() {
        val all = listOf(
            VaultCopy.uninstallWarning("Photos"), VaultCopy.exportWarning("Photos"), VaultCopy.RECOVERY_INTRO,
            VaultCopy.exportMessage(ExportOutcome.Saved(1, 1)), VaultCopy.unlockMessage(UnlockResult.WrongCode)!!, VaultCopy.unlockMessage(UnlockResult.NotRecorded(true))!!, VaultCopy.unlockMessage(UnlockResult.NotRecorded(false))!!,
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

    @Test
    fun noScreenTextClaimsMoreThanTheEngineDoes() {
        // Every fixed line on the vault screens, plus the built ones.
        val fixed = VaultCopy::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.isAccessible = true; it.get(null) as String }
        val built = listOf(
            VaultCopy.exportFileBody(86, 1_200_000_000), VaultCopy.exportReminder("Photos", 3, true), VaultCopy.exportReminder("Photos", 0, false),
            VaultCopy.lastExport(0, 0), VaultCopy.recoveryFile("ABCD", 0, "Photos"), VaultCopy.copiedOut(MoveOutResult(2, emptyList())),
        )
        assertTrue(fixed.size > 40)
        val all = (fixed + built).joinToString(" ").lowercase()
        for (word in listOf("secure", "safe", "military", "unbreakable", "uncrackable", "hacker")) {
            assertFalse(word, Regex("\\b$word\\b").containsMatchIn(all))
        }
    }

    @Test
    fun theExportSaysWhatOpensItAndNeverMentionsThePin() {
        val body = VaultCopy.exportFileBody(86, 1_200_000_000)
        assertEquals("One encrypted file with all 86 items (1.2 GB). It opens only with your recovery code, or with a passphrase if you add one.", body)
        assertFalse(body.contains("PIN"))
    }

    @Test
    fun theLastExportLineAndTheFileName() {
        assertEquals("Last export: never", VaultCopy.lastExport(0, 0))
        assertEquals("Last export: 24 December 2026, 86 items", VaultCopy.lastExport(1_798_113_600_000L, 86, ZoneId.of("UTC"), Locale.UK))
        assertEquals("photos-vault-2026-12-24.pvault", VaultCopy.exportFileName(LocalDate.of(2026, 12, 24)))
    }

    @Test
    fun theReminderNamesTheAppAndTheCountSinceTheLastExport() {
        assertEquals("Not exported yet. If ${AppInfo.NAME} is uninstalled, these are gone.", VaultCopy.exportReminder("Photos", 86, false))
        assertEquals("50 items added since your last export. If ${AppInfo.NAME} is uninstalled, they are gone.", VaultCopy.exportReminder("Photos", 50, true))
    }

    @Test
    fun theSavedRecoveryFileHoldsTheCodeTheDateAndWhatItIs() {
        val lines = VaultCopy.recoveryFile("ABCD-EFGH", 1_798_113_600_000L, "Photos", ZoneId.of("UTC"), Locale.UK).lines()
        assertEquals(listOf("ABCD-EFGH", "24 December 2026", "Recovery code for the Vault in ${AppInfo.NAME} on this phone.", ""), lines)
    }

    @Test
    fun copiesAndDotsReadNaturally() {
        assertEquals("Saved 1 copy to your library", VaultCopy.copiedOut(MoveOutResult(1, emptyList())))
        assertEquals("Saved 2 copies to your library. 1 could not be saved.", VaultCopy.copiedOut(MoveOutResult(2, listOf("x"))))
        assertEquals("PIN, 3 of 6 digits entered", VaultCopy.pinDotsLabel(3, 6))
    }

    @Test
    fun aMoveOutCutShortByALockSaysTheRestStayed() {
        assertEquals("Moved 1 item back to your library. Stopped: the rest stayed in the Vault.", VaultCopy.moveOutMessage(MoveOutResult(1, emptyList(), stopped = true)))
        assertEquals("Saved 0 copies to your library. Stopped before the rest.", VaultCopy.copiedOut(MoveOutResult(0, emptyList(), stopped = true)))
        assertEquals("Moved 2 items back to your library. 1 stayed in the Vault.", VaultCopy.moveOutMessage(MoveOutResult(2, listOf("x"))))
    }

    @Test
    fun aMoveOutThatMovedNothingSaysThePhotosAreStillInTheVault() {
        assertEquals("Could not move 1 item back to your library. It is still in the Vault.", VaultCopy.moveOutMessage(MoveOutResult(0, listOf("x"))))
        assertEquals("Could not move 2 items back to your library. They are still in the Vault.", VaultCopy.moveOutMessage(MoveOutResult(0, listOf("x", "y"))))
    }
}
