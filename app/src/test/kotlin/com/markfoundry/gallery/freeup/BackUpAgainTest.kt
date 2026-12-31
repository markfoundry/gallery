package com.markfoundry.gallery.freeup

import com.markfoundry.sealedbucket.backup.MemoryLedger
import com.markfoundry.sealedbucket.domain.BackupPlanner
import org.junit.Assert.assertEquals
import org.junit.Test

/** "Back up again" drops exactly the ledger rows of copies that are missing or different, and the next backup copies those again. */
class BackUpAgainTest {
    private val dest = FakeCopies.DEST
    private val lib = FakeLibrary()

    @Test
    fun onlyTheRowsOfCopiesThatDoNotMatchAreForgotten() {
        val items = (1L..4L).map { lib.add(it) }
        val ledger = MemoryLedger()
        val pairs = items.map { backedUp(it) }
        pairs.forEach { (_, r) -> ledger.record(dest.target, r) }
        ledger.record("saf:other", pairs[0].second)
        fun rec(i: Int, state: FreeUpState, why: FreeUpWhy?) = FreeUpRecord(
            dest.target, dest.stamp, items[i].id, pairs[i].first.key, items[i].name, items[i].relativePath, "image/jpeg", false, false,
            items[i].sizeBytes, items[i].modifiedSec * 1000, 0, "", pairs[i].second.destPath, false, 0, "", state, why,
            readLevel = ReadLevel.WHOLE,
        )
        val records = listOf(
            rec(0, FreeUpState.NO_MATCH, FreeUpWhy.COPY_DIFFERENT),
            rec(1, FreeUpState.NO_MATCH, FreeUpWhy.COPY_MISSING),
            rec(2, FreeUpState.NO_MATCH, FreeUpWhy.COPY_NOT_CHECKED),
            rec(3, FreeUpState.VERIFIED, null),
        )
        assertEquals(2, BackUpAgain.forget(ledger, records, dest))
        assertEquals(setOf(pairs[2].first.key, pairs[3].first.key), ledger.records(dest.target).keys)
        assertEquals(1, ledger.records("saf:other").size)
        // The next run has those two to copy again.
        val plan = BackupPlanner.plan(pairs.map { it.first }, ledger.records(dest.target))
        assertEquals(setOf(1L, 2L), plan.pending.map { it.mediaId }.toSet())
    }
}
