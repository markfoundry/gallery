package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.actions.ReplaceProblem
import com.markfoundry.gallery.actions.UndoPlan
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.edit.ReplaceBlock
import com.markfoundry.gallery.settings.SaveEditMode
import com.markfoundry.gallery.testItem
import java.io.IOException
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
    fun aDateThatCannotBeKeptAfterAReplaceIsNotACrashAndStillEndsAsReplaced() {
        // Dated only by the file's last change: the replace keeps that date, through a store that can fail (a full disk).
        val item = testItem(7).copy(dateSource = DateSource.MODIFIED)
        var kept = 0L
        val fine = replacedResult(item, undoable = true) { kept = it } as SaveResult.Replaced
        assertEquals(item.takenMs, kept)
        assertTrue(fine.undoable)
        val failing = replacedResult(item, undoable = false) { throw IOException("disk full") }
        assertTrue(failing is SaveResult.Replaced)
        assertFalse((failing as SaveResult.Replaced).undoable)
        // A photo with its own date has nothing to keep.
        var asked = false
        replacedResult(testItem(8), undoable = true) { asked = true }
        assertFalse(asked)
    }

    @Test
    fun anUnexpectedErrorInASaveReplaceOrRestoreIsCaughtInTheSessionsOwnScope() {
        // These run in viewModelScope, which has no handler: every one must end in a result, with cancellation passed on.
        val text = com.markfoundry.gallery.SourceScan.code(java.io.File(com.markfoundry.gallery.SourceScan.main, "ui/editor/EditorSession.kt"))
        val session = text.substring(text.indexOf("class EditorSession("))
        for (name in listOf("fun save(", "fun replace(", "fun restore(")) {
            val body = session.substring(session.indexOf(name)).substringBefore("\n    fun ")
            assertTrue(name, body.contains("catch (e: CancellationException) {"))
            assertTrue(name, body.contains("catch (e: Exception) {"))
        }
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
        val stale = EditorCopy.replaceFailed(ReplaceProblem.STALE)
        assertTrue("a refused stale write says nothing was written and to try again", stale.contains("Nothing was written") && stale.contains("Try again"))
        val saved = EditorCopy.replaceFailed(ReplaceProblem.ORIGINAL_SAVED_AS_COPY)
        assertTrue("it says the copy is the original as it was", saved.contains("The copy is the original as it was"))
        assertFalse("it does not promise a location an original may not have", saved.contains("where the photo was taken"))
        // A refused Undo says what to do next, and an unfinished write does not blame the disk when it may be a card that is out.
        assertTrue(EditorCopy.replaceFailed(ReplaceProblem.CHANGED_SINCE).contains("then try Undo again within the hour"))
        val unsettled = EditorCopy.replaceFailed(ReplaceProblem.UNSETTLED)
        assertTrue(unsettled.contains("card in, location access on"))
        assertTrue(unsettled.contains("free space"))
        assertTrue(EditorCopy.RESTORE_ORIGINAL_AS_COPY.contains("copy"))
        assertTrue("the editor's label says the location comes with it", EditorCopy.RESTORE_ORIGINAL_AS_COPY.contains("location"))
    }

    @Test
    fun theRestoreLabelSaysOnlyWhatTheTapWillDo() {
        assertEquals("Restore original", EditorCopy.restoreLabel(UndoPlan.PUTS_BACK))
        // Unknown (no location access, another write running, the photo already the original) cannot promise a copy.
        assertEquals("Restore original", EditorCopy.restoreLabel(UndoPlan.UNKNOWN))
        assertEquals("Save original as a copy, with its location", EditorCopy.restoreLabel(UndoPlan.SAVES_COPY_WITH_LOCATION))
        assertEquals("Save original as a copy", EditorCopy.restoreLabel(UndoPlan.SAVES_COPY))
        assertFalse(EditorCopy.restoreLabel(UndoPlan.SAVES_COPY).contains("location"))
    }
}
