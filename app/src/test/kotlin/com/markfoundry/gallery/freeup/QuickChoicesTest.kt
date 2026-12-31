package com.markfoundry.gallery.freeup

import com.markfoundry.sealedbucket.domain.BackupRecord
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Quick check's choice as it is kept (docs/FREE_UP_SPACE.md section 16): a file without it is the full read-back, a value this
 * version does not know makes the choices unreadable (nothing moves), a Quick-checked record keeps its level across a restart, and a
 * Quick check that dropped to full stays full for the work that goes on.
 */
class QuickChoicesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val quick = FreeUpOptions(ageDays = 90, includeFavourites = true, method = CheckMethod.QUICK)

    @Test
    fun theMethodComesBackAfterARestart() {
        assertTrue(storeIn(tmp.root).saveOptions(quick))
        assertEquals(quick, storeIn(tmp.root).options())
        assertEquals(CheckMethod.FULL, FreeUpOptions().method)
    }

    @Test
    fun choicesKeptBeforeTheMethodWasAreTheFullReadBack() {
        val before = FreeUpStore.encodeOptions(quick).apply { remove("method") }
        assertFalse(before.has("method"))
        assertEquals(quick.copy(method = CheckMethod.FULL), FreeUpStore.decodeOptions(before))
        // As a file on disk too.
        val dir = File(tmp.root, FreeUpStore.DIR).apply { mkdirs() }
        File(dir, FreeUpStore.OPTIONS).writeText(before.toString())
        assertEquals(CheckMethod.FULL, storeIn(tmp.root).options()!!.method)
    }

    @Test
    fun aMethodThisVersionDoesNotKnowMakesTheChoicesUnreadableNeverAGuess() {
        for (value in listOf("faster", "QUICK", "", "Full")) {
            assertNull(value, FreeUpStore.decodeOptions(FreeUpStore.encodeOptions(quick).put("method", value)))
        }
        assertNull(FreeUpStore.decodeOptions(FreeUpStore.encodeOptions(quick).put("method", 1)))
        val dir = File(tmp.root, FreeUpStore.DIR).apply { mkdirs() }
        File(dir, FreeUpStore.OPTIONS).writeText(FreeUpStore.encodeOptions(quick).put("method", "faster").toString())
        // No choices: the move moves nothing, and the summary counts no Quick-checked record.
        assertNull(storeIn(tmp.root).options())
    }

    private fun record(level: ReadLevel) = FreeUpRecord(
        FakeBucketSession.DEST.target, FakeBucketSession.DEST.stamp, 7, "DCIM/Camera/IMG_7.jpg", "IMG_7.jpg", "DCIM/Camera/", "image/jpeg", false, false,
        64, 1000, 3, "ab".repeat(32), FakeBucketSession.pathOf(7), false, 5, "", FreeUpState.VERIFIED, verifiedAt = FakeClock.NOW - 1000, copyTag = "tag7", readLevel = level,
    )

    @Test
    fun aQuickCheckedRecordKeepsItsLevelAcrossARestartAndAnUnknownLevelIsNotACheck() {
        val store = storeIn(tmp.root)
        store.put(record(ReadLevel.QUICK))
        store.compact()
        assertEquals(record(ReadLevel.QUICK), storeIn(tmp.root).get(FakeBucketSession.DEST.target, 7))
        // A level written by a later version reads as none: never valid, under either method.
        val later = FreeUpStore.decode(JSONObject(FreeUpStore.encode(record(ReadLevel.QUICK)).toString()).put("readLevel", "QUICKER"))!!
        assertEquals(ReadLevel.NONE, later.readLevel)
        assertFalse(FreeUpRules.isValid(later, FakeBucketSession.DEST, FakeClock.NOW, inFull = false, quick = true))
    }

    @Test
    fun theStoresSummaryCountsAQuickCheckedRecordOnlyWhileTheKeptChoicesAskForTheQuickCheck() {
        val store = storeIn(tmp.root)
        store.put(record(ReadLevel.QUICK))
        // No choices kept: nothing.
        assertEquals(0, FreeUpCounts.summaryOf(store, FakeBucketSession.DEST, FakeClock.NOW, null).verified)
        assertTrue(store.saveOptions(quick.copy(method = CheckMethod.FULL)))
        assertEquals(0, FreeUpCounts.summaryOf(store, FakeBucketSession.DEST, FakeClock.NOW, null).verified)
        assertTrue(store.saveOptions(quick))
        val s = FreeUpCounts.summaryOf(store, FakeBucketSession.DEST, FakeClock.NOW, null)
        assertEquals(1, s.verified)
        assertEquals(1, s.verifiedQuick)
        assertEquals(setOf(7L), s.verifiedIds)
    }

    @Test
    fun aQuickCheckThatDroppedToFullStaysFullForTheWorkThatGoesOn() {
        val full = quick.copy(method = CheckMethod.FULL)
        // The kept choices are the work's own with the full read-back, marked as a stop: it dropped, and goes on full.
        assertTrue(FreeUpRules.dropped(full, quick, stopped = true))
        assertEquals(full, FreeUpRules.checkOptions(full, quick, stopped = true))
        assertNull(FreeUpRules.choicesEnd(full, FreeUpRules.checkOptions(full, quick, stopped = true)))
        // The same pair with no mark is a save of the Quick choices that failed: not a stop, never said as one, and the check ends at its start.
        assertFalse(FreeUpRules.dropped(full, quick, stopped = false))
        assertEquals(CheckEnd.STOPPED, FreeUpRules.choicesEnd(full, FreeUpRules.checkOptions(full, quick, stopped = false)))
        // Its own choices kept: as asked. Other choices, or none: not a drop (the check then ends at its start, as before).
        assertFalse(FreeUpRules.dropped(quick, quick, stopped = true))
        assertEquals(quick, FreeUpRules.checkOptions(quick, quick, stopped = true))
        assertFalse(FreeUpRules.dropped(full.copy(ageDays = 30), quick, stopped = true))
        assertEquals(CheckEnd.STOPPED, FreeUpRules.choicesEnd(full.copy(ageDays = 30), FreeUpRules.checkOptions(full.copy(ageDays = 30), quick, stopped = true)))
        assertFalse(FreeUpRules.dropped(null, quick, stopped = true))
        assertEquals(CheckEnd.NO_ROOM, FreeUpRules.choicesEnd(null, FreeUpRules.checkOptions(null, quick, stopped = true)))
        // A full check never turns into a Quick one.
        assertFalse(FreeUpRules.dropped(quick, full, stopped = true))
        assertEquals(full, FreeUpRules.checkOptions(quick, full, stopped = true))
    }

    @Test
    fun aStopKeepsTheFullChoicesWithItsMarkAndTheNextStartsSaveTakesTheMarkAway() {
        val store = storeIn(tmp.root)
        assertFalse(store.quickStopped())
        assertTrue(store.saveOptions(quick))
        assertFalse(store.quickStopped())
        assertTrue(FreeUpRules.keepFull(store))
        // After a restart too: Full, marked, and every other choice as it was.
        val again = storeIn(tmp.root)
        assertEquals(quick.copy(method = CheckMethod.FULL), again.options())
        assertTrue(again.quickStopped())
        assertTrue(again.saveOptions(quick))
        assertFalse(storeIn(tmp.root).quickStopped())
        // A later start's choices are made Full too, whatever they are; none kept stays none.
        assertTrue(again.saveOptions(quick.copy(ageDays = 7)))
        assertTrue(FreeUpRules.keepFull(again))
        assertEquals(quick.copy(ageDays = 7, method = CheckMethod.FULL), again.options())
        assertTrue(FreeUpRules.keepFull(storeIn(tmp.newFolder())))
    }

    @Test
    fun choicesThatCannotBeKeptAtAStopAreNotBelievedAtAll() {
        val store = storeIn(tmp.root)
        assertTrue(store.saveOptions(quick))
        // The folder can no longer be written: the save fails, and from then on this process believes no choices (nothing moves).
        assertTrue(store.dir.setWritable(false))
        try {
            assertFalse(FreeUpRules.keepFull(store))
            assertNull(store.options())
            assertFalse(store.quickStopped())
        } finally {
            store.dir.setWritable(true)
        }
    }

    @Test
    fun theWorkersDataCarriesTheMethodAndAnythingElseIsTheFullReadBack() {
        assertEquals(CheckMethod.QUICK, FreeUpScheduler.optionsOf(FreeUpScheduler.dataOf(quick)).method)
        assertEquals(CheckMethod.FULL, FreeUpScheduler.optionsOf(FreeUpScheduler.dataOf(FreeUpOptions())).method)
        assertEquals(CheckMethod.FULL, FreeUpScheduler.optionsOf(androidx.work.Data.EMPTY).method)
        assertEquals(CheckMethod.FULL, FreeUpScheduler.optionsOf(androidx.work.workDataOf("method" to "faster")).method)
    }

    @Test
    fun anUploadRecordIsOnlyAWholeOne() {
        val row = BackupRecord("k", 64, 1000, "o/aa", 5)
        assertNull(FreeUpRules.uploadProof(row))
        assertNull(FreeUpRules.uploadProof(row.copy(sha256 = "ab".repeat(32))))
        assertNull(FreeUpRules.uploadProof(row.copy(copyTag = "tag")))
        assertNull(FreeUpRules.uploadProof(row.copy(sha256 = "AB".repeat(32), copyTag = "tag")))
        assertNull(FreeUpRules.uploadProof(row.copy(sha256 = "ab".repeat(31), copyTag = "tag")))
        assertNull(FreeUpRules.uploadProof(row.copy(sha256 = "ab".repeat(32), copyTag = "")))
        assertEquals(UploadProof("ab".repeat(32), "tag"), FreeUpRules.uploadProof(row.copy(sha256 = "ab".repeat(32), copyTag = "tag")))
    }
}
