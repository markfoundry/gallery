package com.markfoundry.gallery.ui.viewer

import com.markfoundry.gallery.data.Access
import java.io.FileNotFoundException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review P2: "Remove from library" is offered only for a file that is gone, and asks before deleting. */
class RemoveMissingTest {
    @Test
    fun onlyFileNotFoundCountsAsMissing() {
        assertTrue(MissingFile.isMissing(Access.FULL) { throw FileNotFoundException("gone") })
        assertFalse(MissingFile.isMissing(Access.FULL) { })
        // No permission or a busy provider is not "missing": nothing is offered for deletion.
        assertFalse(MissingFile.isMissing(Access.FULL) { throw SecurityException("no access") })
        assertFalse(MissingFile.isMissing(Access.FULL) { throw IllegalStateException("busy") })
    }

    /**
     * With access to chosen photos only, a photo the user stopped sharing opens with the same "not found" as a deleted one.
     * Offering Remove for it led to the system's delete dialog for a file that is still on the phone.
     */
    @Test
    fun aPhotoThatIsOnlyNoLongerSharedIsNeverMissing() {
        for (access in listOf(Access.PARTIAL, Access.NONE)) {
            var opened = false
            assertFalse(access.name, MissingFile.isMissing(access) {
                opened = true
                throw FileNotFoundException("No item at this address")
            })
            assertFalse("nothing is opened to find out", opened)
        }
    }

    @Test
    fun theConfirmSaysItCannotBeUndone() {
        assertTrue(MissingFile.TITLE.endsWith("?"))
        assertTrue(MissingFile.body(isVideo = true).startsWith("This video"))
        assertTrue(MissingFile.body(isVideo = false).endsWith("This cannot be undone."))
    }
}
