package com.markfoundry.gallery.ui.albums

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Trash screen deletes from a list that can be older than the Trash: "Restore all" followed by "Empty trash" before the
 * list refreshes would delete the photos that were just restored. Every permanent delete there asks the engine to delete only
 * what is still in the Trash ([com.markfoundry.gallery.actions.ActionEngine.run] `onlyStillTrashed`).
 */
class TrashDeleteGuardTest {
    @Test
    fun everyPermanentDeleteOnTheTrashScreenChecksWhatIsStillInTheTrash() {
        val file = SourceScan.files().single { it.first == "ui/albums/TrashScreen.kt" }.second
        val calls = SourceScan.calls(SourceScan.code(file), "deletePermanently")
        assertTrue("the Trash screen must delete something", calls.isNotEmpty())
        val unchecked = calls.filter { (_, args) -> args.none { it.replace(" ", "") == "onlyStillTrashed=true" } }.map { it.first }
        assertEquals("deletePermanently(items, onlyStillTrashed = true) on lines:", emptyList<Int>(), unchecked)
    }
}
