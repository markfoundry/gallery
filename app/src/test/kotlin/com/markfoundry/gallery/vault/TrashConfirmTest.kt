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
    fun moreThanOneRequestTakesIsAskedInPartsAndADeclinedPartEndsIt() = runBlocking {
        val items = (1L..5L).map(::candidate)
        val trash = mutableSetOf<Long>()
        val asked = ArrayList<List<Long>>()
        val now: suspend (List<ImportCandidate>) -> Set<Long> = { list -> list.map { it.sourceId }.filterTo(HashSet()) { it in trash } }
        val confirmed = confirmTrash(items, now, maxPerRequest = 2) { part ->
            asked += part.map { it.sourceId }
            trash += part.map { it.sourceId }
        }
        // Never one request for all five: Android refuses a request over its limit, and nothing would move.
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L), listOf(5L)), asked)
        assertEquals(setOf(1L, 2L, 3L, 4L, 5L), confirmed)

        // The second part is declined: no third dialog, and what the first moved still counts.
        trash.clear()
        asked.clear()
        val partly = confirmTrash(items, now, maxPerRequest = 2) { part ->
            asked += part.map { it.sourceId }
            if (asked.size == 1) trash += part.map { it.sourceId }
        }
        assertEquals(listOf(listOf(1L, 2L), listOf(3L, 4L)), asked)
        assertEquals(setOf(1L, 2L), partly)

        // The next try asks only for what is left, not the same request again.
        asked.clear()
        confirmTrash(items, now, maxPerRequest = 2) { part -> asked += part.map { it.sourceId } }
        assertEquals(listOf(listOf(3L, 4L)), asked)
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
