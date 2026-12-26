package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.SourceScan
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [TrashUndo] waits for the library to show a change with `snapshotFlow { library() }`, which wakes only when a Compose state it
 * read changes. A screen that passes `library = { vm.items.value }` (a plain StateFlow read) never wakes it: Memories moved
 * photos to Trash and showed no "Moved to Trash, Undo". Pass collected state (`val all by vm.items.collectAsStateWithLifecycle()`).
 */
class TrashUndoLibraryReadTest {
    @Test
    fun noScreenHandsTheUndoAPlainFlowRead() {
        val plainRead = Regex("""\blibrary\s*=\s*\{\s*[\w.]+\.value\s*\}""")
        val bad = SourceScan.files().filter { (_, f) -> plainRead.containsMatchIn(SourceScan.code(f)) }.map { it.first }
        assertEquals("Hand TrashUndo collected state, not `flow.value`:", emptyList<String>(), bad)
    }
}
