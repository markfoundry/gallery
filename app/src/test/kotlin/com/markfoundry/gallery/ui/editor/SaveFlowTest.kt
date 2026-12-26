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
        assertTrue(EditorCopy.replaceFailed(ReplaceProblem.KEPT_IN_APP).contains("Restore original"))
    }
}
