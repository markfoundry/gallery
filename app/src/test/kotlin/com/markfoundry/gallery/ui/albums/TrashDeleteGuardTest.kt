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

    @Test
    fun theScreensOwnDeletedCountGivesWayToTheEnginesXOfY() {
        // Some left out (restored meanwhile), a Trash that could not be read part way, or Cancel: the engine says "X of Y", so the
        // screen's "Deleted N" from its first look is not said as well.
        val file = SourceScan.files().single { it.first == "ui/albums/TrashScreen.kt" }.second.readText()
        assertTrue(file.contains("val job = actions.deletePermanently(items, onlyStillTrashed = true, onStopped = { told = true })"))
        // Read after the engine's job ended: a refresh of the list during a long delete can come before its end.
        assertTrue(Regex("""afterLeaving\(items\) \{\s*(//[^\n]*\s*)?job\?\.join\(\)\s*val count = deleting\s*if \(told \|\| count == null \|\| count == 0\) return@afterLeaving""").containsMatchIn(file))
        val actions = SourceScan.files().single { it.first == "actions/MediaActions.kt" }.second.readText()
        assertTrue(actions.contains("engine.run(BulkKind.DELETE, items, onlyStillTrashed = onlyStillTrashed, onStopped = onStopped)"))
        assertTrue(actions.contains("override fun trashUnreadable(done: List<MediaItem>, total: Int) = say(ActionText.trashUnreadableAfter(done.size, total))"))
    }

    @Test
    fun theViewersDeletePermanentlyTakesThePhotoOnlyWhileItIsStillInTheTrash() {
        val file = SourceScan.files().single { it.first == "ui/viewer/ViewerScreen.kt" }.second
        val calls = SourceScan.calls(SourceScan.code(file), "deletePermanently")
        val checked = calls.filter { (_, args) -> args.any { it.replace(" ", "") == "onlyStillTrashed=true" } }
        // Delete permanently, without and after its confirm; Remove from library (a photo whose file is gone, not in the Trash) is the third.
        assertEquals(2, checked.size)
        assertEquals(3, calls.size)
        val text = file.readText()
        val remove = text.substring(text.indexOf("confirmRemove?.let { item ->"))
        assertTrue(remove.substring(0, remove.indexOf("onDismiss")).contains("actions.deletePermanently(listOf(item))\n"))
    }

    @Test
    fun theTrashIsReadByIdsAndADirectDeleteTakesOnlyWhatIsStillInIt() {
        val actions = SourceScan.files().single { it.first == "actions/MediaActions.kt" }.second.readText()
        // One small query per chunk of ids, in the Trash only, never the whole Trash per chunk of a long delete.
        val read = actions.substring(actions.indexOf("override fun stillTrashed("), actions.indexOf("private fun update(item: MediaItem"))
        assertTrue(read.contains("putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)"))
        assertTrue(read.contains("\"${'$'}{MediaStore.MediaColumns._ID} IN (${'$'}{chunk.joinToString(\",\") { \"?\" }})\""))
        assertTrue(read.contains("for (chunk in items.map { it.id }.distinct().chunked(TRASH_READ_CHUNK))"))
        // The delete is conditional on the row being in the Trash, in MediaStore's own write.
        assertTrue(actions.contains("override fun deleteIfTrashed(item: MediaItem): Boolean = resolver.delete(item.uri, \"${'$'}{MediaStore.MediaColumns.IS_TRASHED} = 1\", null) > 0"))
    }
}
