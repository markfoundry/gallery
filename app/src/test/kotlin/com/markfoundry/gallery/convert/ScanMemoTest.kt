package com.markfoundry.gallery.convert

import com.markfoundry.gallery.testItem
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ScanMemoTest {
    private val convert = SkipRules.Verdict.Convert(portrait = false)

    @Test
    fun aFileThatHasNotChangedIsReadOnce() {
        val memo = ScanMemo()
        var reads = 0
        val items = (1L..3L).map { testItem(it) }
        // Three checks in a row, as when photos are converted one after the other while the screen is open.
        repeat(3) { items.forEach { item -> assertEquals(convert, memo.verdict(item) { reads++; convert }) } }
        assertEquals(3, reads)
        // A new photo is the only one read.
        memo.verdict(testItem(4)) { reads++; convert }
        assertEquals(4, reads)
    }

    @Test
    fun aChangedFileIsReadAgain() {
        val memo = ScanMemo()
        var reads = 0
        val item = testItem(1)
        memo.verdict(item) { reads++; convert }
        memo.verdict(item.copy(sizeBytes = item.sizeBytes + 1)) { reads++; SkipRules.Verdict.Skip(SkipReason.UNREADABLE) }
        memo.verdict(item.copy(sizeBytes = item.sizeBytes + 1, modifiedSec = item.modifiedSec + 5)) { reads++; convert }
        assertEquals(3, reads)
    }

    @Test
    fun aReadThatFailedIsTriedAgainAndForgottenPhotosAreReadAgain() {
        val memo = ScanMemo()
        var reads = 0
        val item = testItem(1)
        assertThrows(IOException::class.java) { memo.verdict(item) { reads++; throw IOException("busy") } }
        memo.verdict(item) { reads++; convert }
        assertEquals(2, reads)
        memo.keepOnly(setOf(2L))
        memo.verdict(item) { reads++; convert }
        assertEquals(3, reads)
        memo.clear()
        memo.verdict(item) { reads++; convert }
        assertEquals(4, reads)
    }

    @Test
    fun theFileCheckWaitsForARunAndIsNotStartedAgainForTheSameLibrary() {
        // While a run converts, no check starts (it would start over after every photo), forced or not.
        assertEquals(ScanStep.AFTER_RUN, ScanRules.step(running = true, force = false, sameAsShown = false, sameAsChecking = false))
        assertEquals(ScanStep.AFTER_RUN, ScanRules.step(running = true, force = true, sameAsShown = true, sameAsChecking = false))
        assertEquals(ScanStep.NOTHING, ScanRules.step(running = false, force = false, sameAsShown = true, sameAsChecking = false))
        assertEquals(ScanStep.NOTHING, ScanRules.step(running = false, force = false, sameAsShown = false, sameAsChecking = true))
        assertEquals(ScanStep.START, ScanRules.step(running = false, force = false, sameAsShown = false, sameAsChecking = false))
        assertEquals(ScanStep.START, ScanRules.step(running = false, force = true, sameAsShown = true, sameAsChecking = true))
    }
}
