package com.markfoundry.sealedbucket.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupPlanTest {
    // ---- what is still to do

    private fun src(key: String, size: Long = 1_000, modified: Long = 100_000) =
        BackupSource(key, key.substringAfterLast('/'), key.substringBeforeLast('/', "") + "/", size, modified, modified, 1, "image/jpeg")

    private fun record(key: String, size: Long = 1_000, modified: Long = 100_000) = BackupRecord(key, size, modified, "2026/12/" + key.substringAfterLast('/'), 5)

    @Test
    fun everythingIsPendingWithAnEmptyLedger() {
        val plan = BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg", size = 500)), emptyMap())
        assertEquals(2, plan.pending.size)
        assertEquals(1_500L, plan.pendingBytes)
        assertEquals(0, plan.done)
    }

    @Test
    fun aFileInTheLedgerWithTheSameSizeAndTimeIsDone() {
        val ledger = mapOf("a/1.jpg" to record("a/1.jpg"))
        val plan = BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg")), ledger)
        assertEquals(listOf("a/2.jpg"), plan.pending.map { it.key })
        assertEquals(1, plan.done)
    }

    private fun gone(key: String, size: Long = 1_000, modified: Long = 100_000, again: Boolean = false) = BackupRemoved(key, size, modified, "o/aa", 7, again)

    @Test
    fun aFileWhoseCopyWasDeletedOnPurposeIsLeftOutAndCountedWhileItIsAsItWas() {
        val removed = mapOf("a/1.jpg" to gone("a/1.jpg"), "a/2.jpg" to gone("a/2.jpg"), "a/3.jpg" to gone("a/3.jpg"))
        // 1 is as it was; 2 was edited (another size) and 3 was touched (another time): both are new files and are backed up.
        val plan = BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg", size = 2_000), src("a/3.jpg", modified = 200_000), src("a/4.jpg")), emptyMap(), removed = removed)
        assertEquals(setOf("a/2.jpg", "a/3.jpg", "a/4.jpg"), plan.pending.map { it.key }.toSet())
        assertEquals(1, plan.removed)
        assertEquals("neither done nor missing", 0, plan.done + plan.missing)
    }

    @Test
    fun aRemovedFileIsNeverQueuedAsALossAndBackUpAgainLetsThatOneFilePast() {
        // A row left in the copied files beside the removed one (a settle cut short) whose copy is gone: not "missing", not pending.
        val ledger = mapOf("a/1.jpg" to record("a/1.jpg"))
        val lost = BackupPlanner.plan(listOf(src("a/1.jpg")), ledger, isOnDrive = { false }, removed = mapOf("a/1.jpg" to gone("a/1.jpg")))
        assertEquals(emptyList<String>(), lost.pending.map { it.key })
        assertEquals(listOf(1, 0), listOf(lost.removed, lost.missing))
        val again = BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg")), emptyMap(), removed = mapOf("a/1.jpg" to gone("a/1.jpg", again = true), "a/2.jpg" to gone("a/2.jpg")))
        assertEquals(listOf("a/1.jpg"), again.pending.map { it.key })
        assertEquals(1, again.removed)
    }

    @Test
    fun aFileChangedSinceItWasBackedUpIsPendingAgain() {
        val ledger = mapOf("a/1.jpg" to record("a/1.jpg"), "a/2.jpg" to record("a/2.jpg"))
        val plan = BackupPlanner.plan(listOf(src("a/1.jpg", size = 2_000), src("a/2.jpg", modified = 200_000)), ledger)
        // a/2.jpg carries the later date, so it comes first.
        assertEquals(listOf("a/2.jpg", "a/1.jpg"), plan.pending.map { it.key })
    }

    @Test
    fun pendingFilesComeNewestFirst() {
        val a = src("a/old.jpg").copy(dateMs = 1_000)
        val b = src("a/new.jpg").copy(dateMs = 9_000)
        val c = src("a/mid.jpg").copy(dateMs = 5_000)
        assertEquals(listOf("a/new.jpg", "a/mid.jpg", "a/old.jpg"), BackupPlanner.plan(listOf(a, b, c), emptyMap()).pending.map { it.key })
    }

    // ---- the free space check

    @Test
    fun enoughSpaceIsAllowed() {
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = 1_000, free = 10_000_000_000))
    }

    @Test
    fun notEnoughSpaceIsRefusedWithBothNumbers() {
        val r = BackupSpace.check(needed = 5_000_000_000, free = 1_000_000_000) as BackupSpace.Refused
        assertEquals(5_000_000_000, r.needed)
        assertEquals(1_000_000_000, r.free)
    }

    @Test
    fun theReserveCountsAgainstTheFreeSpace() {
        // Exactly the free space is not enough: the drive keeps a little for itself.
        assertTrue(BackupSpace.check(needed = 1_000_000, free = 1_000_000) is BackupSpace.Refused)
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = 1_000_000, free = 1_000_000 + BackupSpace.RESERVE_BYTES))
    }

    @Test
    fun anUnknownFreeSpaceDoesNotStopTheRun() {
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = Long.MAX_VALUE / 2, free = null))
    }

    @Test
    fun nothingToCopyNeedsNoSpace() {
        assertEquals(BackupSpace.Ok, BackupSpace.check(needed = 0, free = 0))
    }

    @Test
    fun aRunStoppedPartWayIsNotCalledComplete() {
        assertFalse(BackupRun(finishedMs = 1, copied = 3, bytes = 9, failed = 0, complete = false).complete)
    }

    // ---- what the drive and the ledger remember

    @Test
    fun aRecordedCopyThatIsNotOnTheDriveAnymoreIsPendingAgain() {
        val a = src("a/1.jpg")
        val b = src("a/2.jpg")
        val ledger = mapOf(a.key to record(a.key), b.key to record(b.key))
        val plan = BackupPlanner.plan(listOf(a, b), ledger, isOnDrive = { it.key != b.key })
        assertEquals(listOf(b.key), plan.pending.map { it.key })
        assertEquals(1, plan.done)
        assertEquals(1, plan.missing)
    }

    @Test
    fun theDriveIsOnlyAskedAboutFilesTheLedgerCallsDone() {
        val asked = mutableListOf<String>()
        BackupPlanner.plan(listOf(src("a/1.jpg"), src("a/2.jpg", size = 5)), mapOf("a/2.jpg" to record("a/2.jpg", size = 4)), isOnDrive = { asked += it.key; true })
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aFileTheDriveRefusedIsLeftOutUntilItChanges() {
        val big = src("a/big.mp4", size = 5_000_000_000)
        val skip = BackupSkip(big.key, big.sizeBytes, big.modifiedMs, BackupSkip.TOO_BIG, 9)
        val plan = BackupPlanner.plan(listOf(big), emptyMap(), skipped = mapOf(big.key to skip))
        assertTrue(plan.pending.isEmpty())
        assertEquals(1, plan.skipped)
        val edited = big.copy(modifiedMs = big.modifiedMs + 5_000)
        assertEquals(1, BackupPlanner.plan(listOf(edited), emptyMap(), skipped = mapOf(big.key to skip)).pending.size)
        val grown = big.copy(sizeBytes = big.sizeBytes + 1)
        assertEquals(1, BackupPlanner.plan(listOf(grown), emptyMap(), skipped = mapOf(big.key to skip)).pending.size)
    }

    @Test
    fun theLedgersWholeWordIsReadTogetherAndAPlanMadeFromItLeavesADeletedFileOut() {
        val ledger = com.markfoundry.sealedbucket.backup.MemoryLedger()
        ledger.record("t", BackupRecord("a/1.jpg", 1_000, 100_000, "o/1", 1))
        ledger.recordRemoved("t", gone("a/2.jpg"))
        ledger.recordRemoved("other", gone("a/3.jpg"))
        val facts = com.markfoundry.sealedbucket.backup.LedgerFacts.of(ledger, "t")
        assertEquals(listOf(setOf("a/1.jpg"), setOf("a/2.jpg")), listOf(facts.records.keys, facts.removed.keys))
        val plan = facts.plan(listOf(src("a/1.jpg"), src("a/2.jpg"), src("a/3.jpg")))
        assertEquals(listOf("a/3.jpg"), plan.pending.map { it.key })
        assertEquals(1, plan.removed)
    }
}
