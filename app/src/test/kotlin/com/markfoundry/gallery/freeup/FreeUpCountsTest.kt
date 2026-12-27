package com.markfoundry.gallery.freeup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The counts of the Ready, Result and Freed up screens and the Trash confirm, from the records alone. */
class FreeUpCountsTest {
    private val dest = FakeCopies.DEST
    private val now = FakeClock.NOW

    private fun rec(id: Long, state: FreeUpState, why: FreeUpWhy? = null, group: String = "", expires: Long = 0, freedAt: Long = 0, target: String = dest.target) = FreeUpRecord(
        target, dest.stamp, id, "k$id", "n$id", "DCIM/Camera/", "image/jpeg", false, false, 1000 * id, 0, 0, "sha", "p$id", false, id, group, state,
        why = why, verifiedAt = now - 3_600_000, expiresSec = expires, freedAt = freedAt,
    )

    @Test
    fun onlyWhatCanReallyMoveCountsAsCheckedAndTrashEndsAtTheEarliest() {
        val records = listOf(
            rec(1, FreeUpState.VERIFIED),
            rec(2, FreeUpState.VERIFIED, group = "pair"),
            rec(3, FreeUpState.NO_MATCH, FreeUpWhy.COPY_DIFFERENT, group = "pair"),
            rec(4, FreeUpState.NO_MATCH, FreeUpWhy.COPY_NOT_CHECKED),
            rec(5, FreeUpState.IN_TRASH, expires = 2_000),
            rec(6, FreeUpState.IN_TRASH, expires = 1_000),
            rec(7, FreeUpState.FREED, freedAt = 5),
            rec(8, FreeUpState.LEFT, FreeUpWhy.ALREADY_IN_TRASH),
            rec(9, FreeUpState.MOVING),
            rec(10, FreeUpState.VERIFIED, target = "saf:other"),
        )
        val s = FreeUpCounts.summary(records, dest, now)
        assertEquals(1, s.verified)
        assertEquals(1000, s.verifiedBytes)
        assertEquals(now - 3_600_000 + FreeUpLimits.VALID_MS, s.verifiedUntilMs)
        assertEquals(mapOf(FreeUpWhy.COPY_DIFFERENT to 1, FreeUpWhy.COPY_NOT_CHECKED to 1), s.noMatch)
        assertEquals(1, s.backUpAgain)
        assertEquals(2, s.inTrash)
        assertEquals(11_000, s.inTrashBytes)
        assertEquals(1_000, s.trashEndsSec)
        assertEquals(1, s.freed)
        assertEquals(1, s.left)
        assertEquals(1, s.moving)
        assertEquals(FreeUpSummary(destination = null), FreeUpCounts.summary(records, null, now))
    }

    @Test
    fun theTrashNoteCountsOnlyWhatFreeUpSpaceMovedThere() {
        val records = listOf(rec(1, FreeUpState.IN_TRASH), rec(2, FreeUpState.LEFT, FreeUpWhy.ALREADY_IN_TRASH), rec(3, FreeUpState.IN_TRASH, target = "saf:old"))
        assertEquals(FreeUpTrashNote(1, "Stick"), FreeUpCounts.trashNote(records, listOf(1L, 2L), dest))
        assertEquals(FreeUpTrashNote(2, ""), FreeUpCounts.trashNote(records, listOf(1L, 3L), dest))
        assertNull(FreeUpCounts.trashNote(records, listOf(2L), dest))
        assertEquals("1 of these was freed up. Its only copy is on Stick.", FreeUpTrashText.confirmLine(FreeUpTrashNote(1, "Stick")))
        assertEquals("9,790 of these were freed up. Their only copy is on your backup drive.", FreeUpTrashText.confirmLine(FreeUpTrashNote(9790, ""), java.util.Locale.UK))
    }

    @Test
    fun theFreedListIsNewestFirstAndShowThemIsThisDestinationsOnly() {
        val records = listOf(rec(1, FreeUpState.FREED, freedAt = 5), rec(2, FreeUpState.FREED, freedAt = 9), rec(3, FreeUpState.NO_MATCH, FreeUpWhy.COPY_MISSING), rec(4, FreeUpState.NO_MATCH, FreeUpWhy.COPY_MISSING, target = "saf:old"), rec(5, FreeUpState.NO_MATCH, FreeUpWhy.COPY_MISSING).copy(stamp = "vol:formatted"))
        assertEquals(listOf(2L, 1L), FreeUpCounts.freed(records).map { it.mediaId })
        assertEquals(listOf(3L), FreeUpCounts.noMatches(records, dest).map { it.mediaId })
    }
}
