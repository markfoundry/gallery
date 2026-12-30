package com.markfoundry.sealedbucket.backup.cloud.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small shapes of the contract between the library's engine and its screens behave as their words say. */
class CloudLibraryApiTest {
    private fun row(n: Int, older: Int = 0, mime: String = "image/jpeg") = LibraryRow("%064x".format(n), takenMs = n.toLong(), sizeBytes = 100L * n, mime = mime, olderCount = older)

    @Test
    fun listRowsFindsARowByIdAndCountsOlderCopiesAsEntries() {
        val rows = ListRows(listOf(row(1), row(2, older = 2), row(3, mime = "video/mp4")))
        assertEquals(1, rows.indexOf("%064x".format(2)))
        assertEquals(-1, rows.indexOf("%064x".format(9)))
        assertEquals("three rows and two older copies", 5, rows.entryCount)
        assertEquals(600L, rows.entryBytes)
        assertTrue(rows.isVideo(2))
        assertFalse(rows.isVideo(0))
        assertEquals(0, LibraryRows.EMPTY.size)
    }

    @Test
    fun aRestoreStateCountsWhatIsLeftAndNeverBelowZero() {
        val going = RestoreState(RestoreStatus.GOING, total = 10, restored = 3, alreadyHere = 2, inTrash = 1, failed = mapOf(RestoreWhy.DAMAGED to 1, RestoreWhy.MISSING to 1))
        assertEquals(2, going.failedCount)
        assertEquals(2, going.left)
        assertEquals(0, going.copy(total = 5).left)
    }

    @Test
    fun theSheetAllowsARestoreOnlyWithItemsAndNoRefusal() {
        assertTrue(RestoreCheck(photos = 2, videos = 1, bytes = 10, freeBytes = 100).allowed)
        assertFalse(RestoreCheck(photos = 0, videos = 0, bytes = 0, freeBytes = 100).allowed)
        assertFalse(RestoreCheck(photos = 2, videos = 0, bytes = 10, freeBytes = 1, refusals = listOf(RestoreRefusal.NO_ROOM)).allowed)
    }

    @Test
    fun aListIsCompleteOnlyOnceTheBucketsObjectsWereAllComparedAndNoneIsLeftOut() {
        val checked = LibraryHealth(objects = ObjectsCheck.CHECKED)
        assertTrue(checked.copy(lost = 3, keyObjectMissing = true, unlisted = 5).complete)
        // Never before the look, while it goes on, or when it could not be finished.
        for (o in listOf(ObjectsCheck.NOT_CHECKED, ObjectsCheck.CHECKING, ObjectsCheck.PARTIAL)) assertFalse("$o", LibraryHealth(objects = o).complete)
        assertFalse("the default is a list nobody compared", LibraryHealth().complete)
        assertFalse("a file that is not shown", checked.copy(hidden = 1).complete)
        // A damaged part is damage, and takes nothing away once every object is named all the same.
        for (h in listOf(checked.copy(unreadable = 1), checked.copy(gaps = 1), checked.copy(badLines = 1))) {
            assertTrue(h.damaged)
            assertTrue(h.complete)
        }
        assertFalse(checked.damaged)
    }
}
