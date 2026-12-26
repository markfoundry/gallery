package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.edit.ReplaceBlock
import com.markfoundry.gallery.settings.SaveEditMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the editor's Save does for Settings, "When saving an edit" (owner request 12-25). */
class SaveFlowTest {
    @Test
    fun saveAsksByDefaultAndAlwaysSkipsTheChoice() {
        assertEquals(SaveFlow.ASK, SaveFlow.start(SaveEditMode.ASK, replaceBlocked = false))
        assertEquals(SaveFlow.COPY, SaveFlow.start(SaveEditMode.COPY, replaceBlocked = false))
        assertEquals(SaveFlow.COPY, SaveFlow.start(SaveEditMode.COPY, replaceBlocked = true))
        assertEquals(SaveFlow.REPLACE, SaveFlow.start(SaveEditMode.REPLACE, replaceBlocked = false))
        // A photo that cannot be replaced shows the choice, with its reason, rather than failing silently.
        assertEquals(SaveFlow.ASK, SaveFlow.start(SaveEditMode.REPLACE, replaceBlocked = true))
    }

    @Test
    fun alwaysDoThisIsNotOfferedWhenTheOnlyReasonForACopyIsTheHourOfUndo() {
        assertTrue(SaveFlow.canRemember(settingsReachable = true, block = null))
        assertTrue(SaveFlow.canRemember(settingsReachable = true, block = ReplaceBlock.HEIC))
        assertFalse(SaveFlow.canRemember(settingsReachable = true, block = ReplaceBlock.UNDO_PENDING))
        assertFalse(SaveFlow.canRemember(settingsReachable = false, block = null))
    }

    @Test
    fun aFailedReplaceSaysWhereTheOriginalIs() {
        assertEquals("Save", EditorCopy.SAVE)
        assertTrue(EditorCopy.replaceFailed(ReplaceProblem.RESTORED).contains("It is as it was"))
        assertTrue(EditorCopy.replaceFailed(ReplaceProblem.SAVED_AS_COPY).contains("saved as a copy next to it"))
        // Restore original is not offered while the write is unfinished (the backup is not undoable yet): the text says what happens instead.
        val kept = EditorCopy.replaceFailed(ReplaceProblem.KEPT_IN_APP)
        assertTrue(kept.contains("old version is kept in"))
        assertTrue(kept.contains("put back, or saved as a copy next to the photo if that is not possible"))
        assertFalse(kept.contains("Restore original"))
        assertTrue(EditorCopy.replaceFailed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY).contains("saved as a copy next to it"))
        assertTrue("it says the copy keeps the location", EditorCopy.replaceFailed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY).contains("keeps where the photo was taken"))
        // A refused Undo says what to do next, and an unfinished write does not blame the disk when it may be a card that is out.
        assertTrue(EditorCopy.replaceFailed(ReplaceProblem.CHANGED_SINCE).contains("then try Undo again within the hour"))
        val unsettled = EditorCopy.replaceFailed(ReplaceProblem.UNSETTLED)
        assertTrue(unsettled.contains("card in, location access on"))
        assertTrue(unsettled.contains("free space"))
        assertTrue(EditorCopy.RESTORE_ORIGINAL_AS_COPY.contains("copy"))
        assertTrue("the editor's label says the location comes with it", EditorCopy.RESTORE_ORIGINAL_AS_COPY.contains("location"))
    }
}
