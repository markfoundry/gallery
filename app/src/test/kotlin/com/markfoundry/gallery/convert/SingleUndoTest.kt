package com.markfoundry.gallery.convert

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleUndoTest {
    private val jpg = FileId("IMG_1.jpg", "DCIM/Camera/", 3_000_000)
    private val heic = FileId("IMG_1.heic", "DCIM/Camera/", 1_400_000)
    private val change = IdChange(oldId = 1, newId = 9, old = jpg, new = heic)

    private fun converted(fate: JpgFate, storesOnHeic: Boolean) = SingleDone.Converted(change, fate, storesOnHeic)

    private fun del(id: Long, jpg: Long? = null) = SingleUndo.Step.DeleteNew(id, jpg)

    @Test
    fun undoingAKeptConversionDeletesTheHeicAndTouchesNothingElse() {
        assertEquals(listOf<SingleUndo.Step>(del(9, jpg = 1)), SingleUndo.plan(converted(JpgFate.KEEP, storesOnHeic = false)))
    }

    @Test
    fun aDeclinedTrashIsPlannedLikeAKeptOneBecauseTheStoresWentBackToTheJpg() {
        assertEquals(listOf<SingleUndo.Step>(del(9, jpg = 1)), SingleUndo.plan(converted(JpgFate.TRASH, storesOnHeic = false)))
    }

    @Test
    fun aTrashRunIsPlannedFromWhereTheStoresAreNotFromWhetherTheJpgIsInTrashYet() {
        // Trashed, or the system dialog was never answered: either way the stores are on the HEIC, and Undo reads the JPG's state when it runs.
        val expected = listOf(SingleUndo.Step.RestoreJpg(1), SingleUndo.Step.ReverseRemap(change.reversed()), del(9, jpg = 1))
        assertEquals(expected, SingleUndo.plan(converted(JpgFate.TRASH, storesOnHeic = true)))
    }

    @Test
    fun aCopyIsDeletedAndAReplacedOriginalIsPutBack() {
        assertEquals(listOf<SingleUndo.Step>(del(5)), SingleUndo.plan(SingleDone.CompressedCopy(5)))
        assertEquals(listOf<SingleUndo.Step>(SingleUndo.Step.PutOriginalBack(3)), SingleUndo.plan(SingleDone.CompressedReplace(3)))
    }

    /** [trash]: IS_TRASHED of each row now (absent: no such row). A restore request brings back what [restoreBrings]. */
    private class Port(
        val trash: MutableMap<Long, Boolean?> = mutableMapOf(1L to false, 9L to false),
        val restoreBrings: Boolean = true,
        val deleteWorks: Boolean = true,
        val putBackWorks: Boolean = true,
        val remapWorks: Boolean = true,
    ) : SingleUndo.Port {
        val calls = ArrayList<String>()

        override fun inTrash(id: Long) = trash[id]

        override suspend fun restoreAll(ids: List<Long>) {
            calls += "restore ${ids.joinToString(",")}"
            if (restoreBrings) for (id in ids) trash[id] = false
        }

        override fun reverseRemap(change: IdChange): Boolean {
            calls += "reverse ${change.oldId}->${change.newId}"
            return remapWorks
        }

        override fun delete(id: Long): Boolean {
            calls += "delete $id"
            return deleteWorks
        }

        var withLater = false
        var savedAsCopy = false

        override suspend fun putOriginalBack(id: Long): SingleUndo.PutBack {
            calls += "putback $id"
            if (savedAsCopy) return SingleUndo.PutBack.SAVED_AS_COPY
            return if (!putBackWorks) SingleUndo.PutBack.FAILED else if (withLater) SingleUndo.PutBack.DONE_WITH_LATER else SingleUndo.PutBack.DONE
        }
    }

    private val trashRun = converted(JpgFate.TRASH, storesOnHeic = true)

    @Test
    fun theStepsRunInOrderAndTheHeicGoesLast() = runBlocking {
        val port = Port(trash = mutableMapOf(1L to true, 9L to false))
        val r = SingleUndo.run(SingleUndo.plan(trashRun), port)
        assertTrue(r.done)
        assertEquals(listOf("restore 1", "reverse 9->1", "delete 9"), port.calls)
        assertEquals(SingleUndo.UNDONE_TRASHED, r.text)
    }

    @Test
    fun aJpgThatNeverWentToTrashIsNotAskedForAndTheStoresStillGoBack() = runBlocking {
        // The run gave up waiting for the dialog and the owner never allowed it: no Restore dialog, the stores come back, the HEIC goes.
        val port = Port(trash = mutableMapOf(1L to false, 9L to false))
        val r = SingleUndo.run(SingleUndo.plan(trashRun), port)
        assertTrue(r.done)
        assertEquals(listOf("reverse 9->1", "delete 9"), port.calls)
        assertEquals(SingleUndo.UNDONE_DELETED, r.text)
    }

    @Test
    fun theHeicIsNeverDeletedWhileItsJpgIsStillInTrash() = runBlocking {
        // Undo after a late Allow: the plan was made before, but the JPG is in Trash now and the restore was not given.
        val port = Port(trash = mutableMapOf(1L to true, 9L to false), restoreBrings = false)
        val r = SingleUndo.run(SingleUndo.plan(trashRun), port)
        assertFalse(r.done)
        assertEquals(SingleUndo.NOT_BACK, r.text)
        assertEquals(listOf("restore 1"), port.calls)
    }

    @Test
    fun aKeptRunsHeicStaysWhenItsJpgIsInTrashOrGone() = runBlocking {
        val plan = SingleUndo.plan(converted(JpgFate.KEEP, storesOnHeic = false))
        val inTrash = Port(trash = mutableMapOf(1L to true, 9L to false))
        assertEquals(SingleUndo.NOT_BACK, SingleUndo.run(plan, inTrash).text)
        assertTrue(inTrash.calls.isEmpty())
        // The JPG was deleted by the owner meanwhile: the HEIC is the only copy.
        val gone = Port(trash = mutableMapOf(9L to false))
        assertEquals(SingleUndo.JPG_NOT_THERE, SingleUndo.run(plan, gone).text)
        assertTrue(gone.calls.isEmpty())
    }

    @Test
    fun aJpgThatIsGoneCannotBeBroughtBack() = runBlocking {
        val port = Port(trash = mutableMapOf(9L to false))
        val r = SingleUndo.run(SingleUndo.plan(trashRun), port)
        assertFalse(r.done)
        assertEquals(SingleUndo.NOT_BACK, r.text)
        assertTrue(port.calls.isEmpty())
    }

    @Test
    fun theHeicStaysWhenAStoreDoesNotTakeItsDataBackToTheJpg() = runBlocking {
        val port = Port(trash = mutableMapOf(1L to true, 9L to false), remapWorks = false)
        val r = SingleUndo.run(SingleUndo.plan(trashRun), port)
        assertFalse(r.done)
        // The HEIC is not deleted: a store still keyed to it would lose its tags with it.
        assertEquals(listOf("restore 1", "reverse 9->1"), port.calls)
        assertEquals(SingleUndo.NOT_MOVED_BACK, r.text)
    }

    @Test
    fun aCopyThatCannotBeDeletedSaysSo() = runBlocking {
        val r = SingleUndo.run(SingleUndo.plan(SingleDone.CompressedCopy(5)), Port(deleteWorks = false))
        assertFalse(r.done)
        assertEquals(SingleUndo.NOT_DELETED, r.text)
    }

    @Test
    fun theWordsOfADoneUndo() = runBlocking {
        assertEquals(SingleUndo.UNDONE_DELETED, SingleUndo.run(SingleUndo.plan(converted(JpgFate.KEEP, false)), Port()).text)
        assertEquals(SingleUndo.UNDONE_DELETED, SingleUndo.run(SingleUndo.plan(SingleDone.CompressedCopy(5)), Port()).text)
        assertEquals(SingleUndo.UNDONE_REPLACE, SingleUndo.run(SingleUndo.plan(SingleDone.CompressedReplace(3)), Port()).text)
        // The kept original also covered a later change of the same photo (a removed location): the words say it went too.
        assertEquals(SingleUndo.UNDONE_REPLACE_ALL, SingleUndo.run(SingleUndo.plan(SingleDone.CompressedReplace(3)), Port().apply { withLater = true }).text)
        assertEquals(SingleUndo.NOT_PUT_BACK, SingleUndo.run(SingleUndo.plan(SingleDone.CompressedReplace(3)), Port(putBackWorks = false)).text)
        val savedAsCopy = SingleUndo.run(SingleUndo.plan(SingleDone.CompressedReplace(3)), Port().apply { savedAsCopy = true })
        assertEquals(SingleUndo.SAVED_AS_COPY, savedAsCopy.text)
        assertFalse("the photo itself was not put back", savedAsCopy.done)
    }

    @Test
    fun severalPhotosUndoOneAfterTheOther() = runBlocking {
        val port = Port()
        val plan = SingleUndo.plan(listOf(SingleDone.CompressedCopy(5), SingleDone.CompressedCopy(6)))
        val r = SingleUndo.run(plan, port)
        assertTrue(r.done)
        assertEquals(listOf("delete 5", "delete 6"), port.calls)
        // A failure on the first photo does not stop the second: each photo is its own safe unit.
        val port2 = Port(deleteWorks = false)
        assertFalse(SingleUndo.run(plan, port2).done)
        assertEquals(listOf("delete 5", "delete 6"), port2.calls)
    }

    private fun photo(n: Long) = SingleDone.Converted(IdChange(n, n + 100, jpg, heic), JpgFate.TRASH, storesOnHeic = true)

    @Test
    fun manyTrashedJpgsComeBackWithOneRequest() = runBlocking {
        val port = Port(trash = mutableMapOf(1L to true, 2L to true, 3L to true, 101L to false, 102L to false, 103L to false))
        val r = SingleUndo.run(SingleUndo.plan(listOf(photo(1), photo(2), photo(3))), port)
        assertTrue(r.done)
        // One dialog and one wait for all three, then each photo is settled on what the library says.
        assertEquals(1, port.calls.count { it.startsWith("restore") })
        assertEquals("restore 1,2,3", port.calls.first())
        assertEquals(listOf("delete 101", "delete 102", "delete 103"), port.calls.filter { it.startsWith("delete") })
        assertEquals("Undone for 3 photos.", r.text)
    }

    @Test
    fun aRefusedRestoreIsNotAskedAgainForEachPhoto() = runBlocking {
        val port = Port(trash = mutableMapOf(1L to true, 2L to true, 101L to false, 102L to false), restoreBrings = false)
        val r = SingleUndo.run(SingleUndo.plan(listOf(photo(1), photo(2))), port)
        assertFalse(r.done)
        assertEquals(listOf("restore 1,2"), port.calls)
        assertEquals(SingleUndo.NOT_BACK, r.text)
    }

    @Test
    fun theJpgsToBringBackAreOnlyThoseInTrashNow() {
        val port = Port(trash = mutableMapOf(1L to true, 2L to false, 3L to true))
        val plan = SingleUndo.plan(listOf(photo(1), photo(2), photo(3), SingleDone.CompressedCopy(7)))
        assertEquals(listOf(1L, 3L), SingleUndo.toRestore(plan, port))
    }
}
