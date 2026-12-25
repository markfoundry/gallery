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

    private fun converted(fate: JpgFate, trashed: Boolean) = SingleDone.Converted(change, fate, trashed)

    @Test
    fun undoingAKeptConversionDeletesTheHeicAndTouchesNothingElse() {
        assertEquals(listOf<SingleUndo.Step>(SingleUndo.Step.DeleteNew(9)), SingleUndo.plan(converted(JpgFate.KEEP, trashed = false)))
    }

    @Test
    fun aJpgThatNeverWentToTrashIsPlannedLikeAKeptOne() {
        // The owner asked for Trash but the system dialog was declined: both files stayed and nothing was remapped.
        assertEquals(listOf<SingleUndo.Step>(SingleUndo.Step.DeleteNew(9)), SingleUndo.plan(converted(JpgFate.TRASH, trashed = false)))
    }

    @Test
    fun undoingATrashedConversionBringsTheJpgBackBeforeAnythingElse() {
        assertEquals(
            listOf(SingleUndo.Step.RestoreJpg(1), SingleUndo.Step.ReverseRemap(change.reversed()), SingleUndo.Step.DeleteNew(9)),
            SingleUndo.plan(converted(JpgFate.TRASH, trashed = true)),
        )
    }

    @Test
    fun aCopyIsDeletedAndAReplacedOriginalIsPutBack() {
        assertEquals(listOf<SingleUndo.Step>(SingleUndo.Step.DeleteNew(5)), SingleUndo.plan(SingleDone.CompressedCopy(5)))
        assertEquals(listOf<SingleUndo.Step>(SingleUndo.Step.PutOriginalBack(3)), SingleUndo.plan(SingleDone.CompressedReplace(3)))
    }

    private class Port(
        val restoreWorks: Boolean = true,
        val deleteWorks: Boolean = true,
        val putBackWorks: Boolean = true,
        val remapWorks: Boolean = true,
    ) : SingleUndo.Port {
        val calls = ArrayList<String>()

        override suspend fun restoreJpg(id: Long): Boolean {
            calls += "restore $id"
            return restoreWorks
        }

        override fun reverseRemap(change: IdChange): Boolean {
            calls += "reverse ${change.oldId}->${change.newId}"
            return remapWorks
        }

        override fun delete(id: Long): Boolean {
            calls += "delete $id"
            return deleteWorks
        }

        override suspend fun putOriginalBack(id: Long): Boolean {
            calls += "putback $id"
            return putBackWorks
        }
    }

    @Test
    fun theStepsRunInOrderAndTheHeicGoesLast() = runBlocking {
        val port = Port()
        val r = SingleUndo.run(SingleUndo.plan(converted(JpgFate.TRASH, true)), port)
        assertTrue(r.done)
        assertEquals(listOf("restore 1", "reverse 9->1", "delete 9"), port.calls)
    }

    @Test
    fun theHeicStaysWhenTheJpgIsNotConfirmedBack() = runBlocking {
        val port = Port(restoreWorks = false)
        val r = SingleUndo.run(SingleUndo.plan(converted(JpgFate.TRASH, true)), port)
        assertFalse(r.done)
        // Nothing after the failed step ran: the HEIC is the only picture that is out of Trash.
        assertEquals(listOf("restore 1"), port.calls)
        assertEquals(SingleUndo.NOT_BACK, r.text)
    }

    @Test
    fun theHeicStaysWhenAStoreDoesNotTakeItsDataBackToTheJpg() = runBlocking {
        val port = Port(remapWorks = false)
        val r = SingleUndo.run(SingleUndo.plan(converted(JpgFate.TRASH, true)), port)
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
        assertEquals(SingleUndo.UNDONE_TRASHED, SingleUndo.run(SingleUndo.plan(converted(JpgFate.TRASH, true)), Port()).text)
        assertEquals(SingleUndo.UNDONE_REPLACE, SingleUndo.run(SingleUndo.plan(SingleDone.CompressedReplace(3)), Port()).text)
        assertEquals(SingleUndo.NOT_PUT_BACK, SingleUndo.run(SingleUndo.plan(SingleDone.CompressedReplace(3)), Port(putBackWorks = false)).text)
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
}
