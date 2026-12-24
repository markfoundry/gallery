package com.markfoundry.gallery.ui.viewer

import java.io.FileNotFoundException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P2: "Remove from library" is offered only for a file that is gone, and asks before deleting. */
class RemoveMissingTest {
    @Test
    fun onlyFileNotFoundCountsAsMissing() {
        assertTrue(MissingFile.isMissing { throw FileNotFoundException("gone") })
        assertFalse(MissingFile.isMissing { })
        // No permission or a busy provider is not "missing": nothing is offered for deletion.
        assertFalse(MissingFile.isMissing { throw SecurityException("no access") })
        assertFalse(MissingFile.isMissing { throw IllegalStateException("busy") })
    }

    @Test
    fun theConfirmSaysItCannotBeUndone() {
        assertTrue(MissingFile.TITLE.endsWith("?"))
        assertTrue(MissingFile.body(isVideo = true).startsWith("This video"))
        assertTrue(MissingFile.body(isVideo = false).endsWith("This cannot be undone."))
    }
}
