package com.markfoundry.gallery.ui.vault

import com.markfoundry.gallery.vault.ExportOutcome
import com.markfoundry.gallery.vault.FileImportResult
import com.markfoundry.gallery.vault.ImportProgress
import com.markfoundry.gallery.vault.ImportResult
import com.markfoundry.gallery.vault.VaultController.Task
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultLogicTest {
    @Test
    fun tileIdsAreNegativeStableAndDistinct() {
        val uuids = List(2_000) { UUID.randomUUID().toString() }
        val ids = uuids.map(VaultLogic::tileId)
        assertTrue(ids.all { it < 0 })
        assertEquals(ids, uuids.map(VaultLogic::tileId))
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(VaultLogic.tileId("not a uuid") < 0)
    }

    @Test
    fun keysShrinkToKeepTheTextAboveOnScreenButNeverBelowTheMinimum() {
        // Plenty of room: the design's 76.
        assertEquals(76, VaultLogic.keySize(availablePx = 2000, aboveKeypadPx = 500, rowGapPx = 14, footerPx = 60, minPx = 56, maxPx = 76))
        // A short screen: (780 - 400 - 60 - 3 * 14) / 4 = 69.
        assertEquals(69, VaultLogic.keySize(780, 400, 14, 60, 56, 76))
        // No room at all: the minimum, and the text above scrolls instead.
        assertEquals(56, VaultLogic.keySize(500, 480, 14, 60, 56, 76))
    }

    @Test
    fun theTextAboveFitsOnlyWhileTheSmallestKeysStillHaveRoom() {
        // 780 - 400 - 60 - 3 * 14 = 278 left for four rows: 69 each, more than the minimum of 56.
        assertTrue(VaultLogic.headerFits(availablePx = 780, aboveKeypadPx = 400, rowGapPx = 14, footerPx = 60, minPx = 56))
        // The exact edge: 4 * 56 = 224 left.
        assertTrue(VaultLogic.headerFits(780, 454, 14, 60, 56))
        assertFalse(VaultLogic.headerFits(780, 455, 14, 60, 56))
        // Large text: the explanation alone is taller than the page. Agrees with keySize, which is at its minimum then.
        assertFalse(VaultLogic.headerFits(500, 480, 14, 60, 56))
        assertEquals(56, VaultLogic.keySize(500, 480, 14, 60, 56, 76))
    }

    @Test
    fun aShortHeaderSitsInTheMiddleOfTheRoomAndATallOneAtTheTop() {
        assertEquals(150, VaultLogic.headerTop(roomPx = 500, headerPx = 200))
        assertEquals(0, VaultLogic.headerTop(500, 500))
        // It scrolls inside the room when taller: never above the top.
        assertEquals(0, VaultLogic.headerTop(300, 500))
        assertEquals(0, VaultLogic.headerTop(0, 100))
    }

    @Test
    fun aLockoutThatEndsTakesItsWrongPinWithIt() {
        assertNull(VaultLogic.errorAfterLockoutChange(wasLocked = true, locked = false, error = "Wrong PIN"))
        assertEquals("Wrong PIN", VaultLogic.errorAfterLockoutChange(wasLocked = true, locked = true, error = "Wrong PIN"))
        // A page that opens already showing a message (a PIN that did not match) keeps it.
        assertEquals("PINs did not match", VaultLogic.errorAfterLockoutChange(wasLocked = false, locked = false, error = "PINs did not match"))
        assertEquals("Wrong PIN", VaultLogic.errorAfterLockoutChange(wasLocked = false, locked = true, error = "Wrong PIN"))
    }

    @Test
    fun closingTheFirstSetupStepWithNothingTypedAsksNothing() {
        assertFalse(VaultLogic.asksBeforeLeavingSetup(onFirstStep = true, typedDigits = 0))
        assertTrue(VaultLogic.asksBeforeLeavingSetup(onFirstStep = true, typedDigits = 1))
        assertTrue(VaultLogic.asksBeforeLeavingSetup(onFirstStep = true, typedDigits = 6))
        // From the second step on a PIN was chosen, even if the field there is empty.
        assertTrue(VaultLogic.asksBeforeLeavingSetup(onFirstStep = false, typedDigits = 0))
    }

    @Test
    fun theShakeRunsThreeCyclesAndEndsAtRest() {
        assertEquals(0f, VaultLogic.shake(0f), 0f)
        assertEquals(0f, VaultLogic.shake(1f), 0f)
        // A quarter of the first cycle is the first peak.
        assertEquals(1f, VaultLogic.shake(1f / (4 * VaultLogic.SHAKE_CYCLES)), 1e-4f)
        val crossings = (1 until 300).count { i -> VaultLogic.shake(i / 300f) * VaultLogic.shake((i + 1) / 300f) < 0f }
        assertEquals(VaultLogic.SHAKE_CYCLES * 2 - 1, crossings)
    }

    @Test
    fun theDotShakeAlternatesInSixHardStepsAndEndsAtRest() {
        // DESIGN-DOT 7.D12: the stepped easing lands on k / 6; never sin(pi k), which would be still at every step.
        val steps = (0..VaultLogic.DOT_SHAKE_STEPS).map { VaultLogic.dotShake(it / VaultLogic.DOT_SHAKE_STEPS.toFloat()) }
        assertEquals(listOf(0f, 1f, -1f, 1f, -1f, 1f, 0f), steps)
    }

    @Test
    fun aDotPopsTo125PercentAndSettles() {
        assertEquals(1f, VaultLogic.dotPop(0f), 0f)
        assertEquals(1.25f, VaultLogic.dotPop(0.5f), 1e-6f)
        assertEquals(1f, VaultLogic.dotPop(1f), 0f)
        assertEquals(1f, VaultLogic.dotPop(2f), 0f)
    }

    @Test
    fun progressIsSpokenInTenPercentSteps() {
        assertEquals(listOf(0, 0, 1, 6, 9, 10, 10), listOf(-1f, 0.09f, 0.1f, 0.62f, 0.999f, 1f, 2f).map(VaultLogic::tenth))
        assertEquals("Moving, 60 percent", VaultCopy.progressSpoken("Moving", VaultLogic.tenth(0.62f)))
    }

    @Test
    fun theLockoutIsSpokenAtTheStartAndAt30And10And0Seconds() {
        val start = 120_000L
        val spoken = (start downTo 0 step 1_000).map { VaultLogic.lockoutSpeech(it, start) }.distinct()
        assertEquals(listOf("Try again in 2 minutes", "Try again in 30 seconds", "Try again in 10 seconds", "You can enter your PIN again"), spoken)
    }

    @Test
    fun aPinEntryTakesSixDigitsAndNothingElse() {
        val pin = PinEntry()
        assertFalse(pin.type('x'))
        repeat(5) { assertFalse(pin.type('1' + it)) }
        assertTrue(pin.type('9'))
        assertFalse(pin.type('0'))
        assertEquals("123459", pin.digits)
        pin.backspace()
        assertEquals(5, pin.count)
        pin.clear()
        assertEquals(0, pin.count)
        pin.backspace()
        assertEquals(0, pin.count)
    }

    @Test
    fun thePageStackNeverPopsItsRootOrRepeatsTheTop() {
        val pages = PageStack("grid")
        assertFalse(pages.pop())
        pages.push("viewer")
        pages.push("viewer")
        assertEquals(2, pages.depth)
        pages.push("settings")
        assertTrue(pages.pop())
        assertEquals("viewer", pages.top)
        pages.reset()
        assertEquals("grid", pages.top)
        assertEquals(1, pages.depth)
    }

    @Test
    fun aTaskReportsItsProgressOnlyWhileRunning() {
        val p = ImportProgress(total = 4, processed = 1, currentName = "a.jpg", copied = 1, verified = 1, trashed = 0, bytesDone = 50, bytesTotal = 200, phase = ImportProgress.Phase.COPYING)
        assertEquals(0.25f, VaultLogic.fraction(Task.Importing(p))!!, 1e-6f)
        assertEquals(0f, VaultLogic.fraction(Task.Importing(null))!!, 0f)
        assertEquals(0.5f, VaultLogic.fraction(Task.Exporting(5, 10))!!, 1e-6f)
        assertEquals(0f, VaultLogic.fraction(Task.ReadingFile(5, 0))!!, 0f)
        assertNull(VaultLogic.fraction(Task.Exported(ExportOutcome.Stopped)))
        assertTrue(VaultLogic.isRunning(Task.Exporting(0, 1)))
        assertFalse(VaultLogic.isRunning(Task.Idle))
    }

    @Test
    fun theScreenStaysOnOnlyWhileATaskWithItsOwnPageRuns() {
        val onPage = listOf(Task.Importing(null), Task.Exporting(1, 2), Task.ReadingFile(0, 9))
        // Moving out leaves the grid or viewer up: the screen must still time out over vault photos.
        val others = listOf(Task.MovingOut(1, 3), Task.Idle, Task.Imported(ImportResult(moved = 1)), Task.Exported(ExportOutcome.Stopped), Task.FileImported(FileImportResult.Stopped(0)))
        assertTrue(onPage.all(VaultLogic::keepsScreenOn))
        assertTrue(others.none(VaultLogic::keepsScreenOn))
    }

    @Test
    fun onlyACompleteTaskCountsAsSucceeded() {
        assertTrue(VaultLogic.succeeded(Task.Imported(ImportResult(moved = 3))))
        assertFalse(VaultLogic.succeeded(Task.Imported(ImportResult(moved = 3, left = 1))))
        assertFalse(VaultLogic.succeeded(Task.Imported(ImportResult(moved = 3, failed = listOf("x")))))
        assertFalse(VaultLogic.succeeded(Task.Imported(ImportResult(interrupted = true))))
        assertTrue(VaultLogic.succeeded(Task.Exported(ExportOutcome.Saved(1, 1))))
        assertFalse(VaultLogic.succeeded(Task.Exported(ExportOutcome.Failed("disk"))))
        assertFalse(VaultLogic.succeeded(Task.FileImported(FileImportResult.WrongSecret)))
        assertTrue(VaultLogic.succeeded(Task.FileImported(FileImportResult.Imported(2, 0))))
    }

    @Test
    fun theDoneSummaryLeadsWithTheCountAndKeepsTheTrashLine() {
        val (title, lines) = VaultLogic.summary(Task.Imported(ImportResult(moved = 24)))
        assertEquals("24 items are in the Vault", title)
        assertEquals(listOf(VaultCopy.TRASH_NOTE), lines)
        assertEquals("Export saved" to listOf("86 items, 12 MB. Keep this file somewhere other than this phone."), VaultLogic.summary(Task.Exported(ExportOutcome.Saved(86, 12_400_000))))
    }
}
