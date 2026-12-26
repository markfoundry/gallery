package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.actions.BackupPlan
import com.markfoundry.gallery.actions.DateSaveMode
import com.markfoundry.gallery.actions.LocationOutcome
import com.markfoundry.gallery.actions.NewCopy
import com.markfoundry.gallery.actions.ReplaceOutcome
import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Remove location" (owner request 12-25): two choices, the copy first unless the user always replaces. */
class RemoveLocationTextTest {
    @Test
    fun aCopyComesFirstUnlessTheUserAlwaysReplaces() {
        assertEquals(DateSaveMode.COPY, SaveEditMode.ASK.locationStart())
        assertEquals(DateSaveMode.COPY, SaveEditMode.COPY.locationStart())
        assertEquals(DateSaveMode.WRITE_FILE, SaveEditMode.REPLACE.locationStart())
        // No "In Photos only": Photos would have to hide the place everywhere it reads it.
        assertEquals(listOf(DateSaveMode.WRITE_FILE, DateSaveMode.COPY), RemoveLocationText.options().map { it.value })
    }

    @Test
    fun theDialogSaysUndoTakesBackAnEarlierEditWhenOneIsStillUndoable() {
        val plain = RemoveLocationText.options(BackupPlan.NEW).first()
        val chained = RemoveLocationText.options(BackupPlan.CHAINED).first()
        assertEquals(RemoveLocationText.FROM_FILE_LINE, plain.line)
        assertEquals(RemoveLocationText.FROM_FILE_CHAIN_LINE, chained.line)
        assertTrue(chained.line.contains("earlier edit"))
    }

    @Test
    fun theDialogSaysPlainlyWhenThisStepHasNoUndoAndPromisesNothingWhenItDoesNotKnow() {
        val none = RemoveLocationText.options(BackupPlan.NONE).first().line
        val unsure = RemoveLocationText.options(BackupPlan.UNKNOWN).first().line
        assertEquals(RemoveLocationText.FROM_FILE_NO_UNDO_LINE, none)
        assertTrue(none.contains("Undo for this step is not available"))
        assertFalse("no hour of Undo is promised", none.contains("Undo works for an hour"))
        assertTrue("the earlier original, with its location, is said to stay for its hour", none.contains("with its location, stays kept until its hour ends"))
        assertEquals(RemoveLocationText.FROM_FILE_UNSURE_LINE, unsure)
        assertFalse(unsure.contains("Undo works for an hour"))
        assertFalse(unsure.contains("earlier edit"))
    }

    @Test
    fun everyOutcomeSaysWhatHappened() {
        assertEquals("Location removed from the file", RemoveLocationText.result(LocationOutcome.Removed(undoable = true)))
        assertEquals("Saved a copy without the location", RemoveLocationText.result(LocationOutcome.Copied(NewCopy(9, false, "c.jpg", "DCIM/", 1))))
        assertEquals("No location found in the file. Nothing changed", RemoveLocationText.result(LocationOutcome.NoneFound))
        assertEquals("Could not remove the location. Nothing changed", RemoveLocationText.result(LocationOutcome.Failed(null)))
        assertEquals("Could not remove the location. Nothing changed", RemoveLocationText.result(LocationOutcome.Failed(ReplaceProblem.RESTORED)))
        assertEquals(
            "Not enough free space for a backup of the original. Nothing changed.",
            RemoveLocationText.result(LocationOutcome.Failed(ReplaceProblem.NO_SPACE)),
        )
        assertEquals("Location put back", RemoveLocationText.undone(ReplaceOutcome.Replaced(testItem(1), undoable = false)))
        // Undo of a removal that came after an edit of the same photo puts the camera original back: the edit goes too, and it says so.
        assertEquals(
            "Original from before your edit is back, with its location",
            RemoveLocationText.undone(ReplaceOutcome.Replaced(testItem(1), undoable = false, pastEarlierReplace = true)),
        )
        assertEquals("The original is no longer kept. Nothing changed.", RemoveLocationText.undone(ReplaceOutcome.Failed(ReplaceProblem.GONE)))
    }
}
