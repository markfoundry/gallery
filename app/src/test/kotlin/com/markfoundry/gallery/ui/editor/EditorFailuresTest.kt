package com.markfoundry.gallery.ui.editor

import com.markfoundry.gallery.edit.ImageTooLargeException
import com.markfoundry.gallery.edit.SaveFailedException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

/** Review P1 #8 (back while saving) and #9 (out of memory) as the editor decides them. */
class EditorFailuresTest {
    @Test
    fun backWhileSavingIsHeldSoTheSaveIsNeverCancelledSilently() {
        assertEquals(EditorBack.IGNORE, EditorBack.of(saving = true, edited = true))
        assertEquals(EditorBack.IGNORE, EditorBack.of(saving = true, edited = false))
        assertEquals(EditorBack.ASK_DISCARD, EditorBack.of(saving = false, edited = true))
        assertEquals(EditorBack.CLOSE, EditorBack.of(saving = false, edited = false))
    }

    @Test
    fun outOfMemoryAndTheBudgetSayTooLargeEverythingElseSaysFailed() {
        assertEquals(SaveResult.TooLarge, SaveResult.of(OutOfMemoryError()))
        assertEquals(SaveResult.TooLarge, SaveResult.of(SaveFailedException("x", tooLarge = true)))
        assertEquals(SaveResult.TooLarge, SaveResult.of(ImageTooLargeException(1, 1, 0)))
        assertEquals(SaveResult.Failed, SaveResult.of(SaveFailedException("disk full", IOException())))

        assertEquals(EditorLoad.TooLarge, loadFailure(OutOfMemoryError()))
        assertEquals(EditorLoad.TooLarge, loadFailure(ImageTooLargeException(20000, 20000, 1)))
        assertEquals(EditorLoad.TooLarge, loadFailure(IllegalStateException("decode", ImageTooLargeException(20000, 20000, 1))))
        assertEquals(EditorLoad.Failed, loadFailure(IOException("gone")))
    }

    @Test
    fun theTooLargeCopyIsHonestAboutWhyAndThatNothingChanged() {
        assertEquals("This photo is too large to edit on this phone", EditorCopy.TOO_LARGE)
        assertEquals(true, EditorCopy.TOO_LARGE_BODY.endsWith("Nothing was changed."))
        assertEquals(true, EditorCopy.SAVE_TOO_LARGE.startsWith("Could not save."))
    }
}
