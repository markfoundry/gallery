package com.markfoundry.gallery.vault

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** The decision behind `MediaStoreTrasher` (its MediaStore calls need a device). */
class TrashConfirmTest {
    private fun candidate(id: Long) = ImportCandidate(id, "IMG_$id.jpg", "image/jpeg", false, 10, takenMs = 0, album = "Camera", modifiedSec = 1)

    @Test
    fun trashAsksOnlyForWhatIsNotInTrashYetAndBelievesMediaStoreOnly() = runBlocking {
        val items = listOf(candidate(1), candidate(2), candidate(3))
        val trash = mutableSetOf(1L) // already in Trash from an earlier, interrupted run
        val asked = ArrayList<List<Long>>()
        val confirmed = confirmTrash(items, trashedNow = { list -> list.map { it.sourceId }.filterTo(HashSet()) { it in trash } }) { rest ->
            asked += rest.map { it.sourceId }
            trash += 2L // the user allowed it, but 3 was refused by the system
        }
        assertEquals(listOf(listOf(2L, 3L)), asked)
        assertEquals(setOf(1L, 2L), confirmed)
    }

    @Test
    fun aCancelledDialogTrashesNothingMore() = runBlocking {
        val confirmed = confirmTrash(listOf(candidate(1), candidate(2)), trashedNow = { emptySet() }) { /* the user tapped Cancel */ }
        assertEquals(emptySet<Long>(), confirmed)
    }

    @Test
    fun withoutAWayToAskOnlyWhatIsAlreadyInTrashCounts() = runBlocking {
        val confirmed = confirmTrash(listOf(candidate(1), candidate(2)), trashedNow = { setOf(2L) }, request = null)
        assertEquals(setOf(2L), confirmed)
    }

    @Test
    fun whenEverythingIsInTrashAlreadyNothingIsAsked() = runBlocking {
        var asked = false
        val confirmed = confirmTrash(listOf(candidate(4)), trashedNow = { setOf(4L) }) { asked = true }
        assertEquals(setOf(4L), confirmed)
        assertEquals(false, asked)
    }
}
