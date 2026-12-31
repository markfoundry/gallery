package com.markfoundry.gallery.ui.backup

import com.markfoundry.gallery.backup.cloud.removal.CloudDeleteFacts
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Stop using this cloud" drops the delete requests that were not sent and ends every later erase in that cloud. Its confirm says so whenever a
 * request waits or a deleted item may not be erased yet, and never promises that anything is erased afterwards.
 */
class StopLeavesTextTest {
    private val uk = Locale.UK

    private fun id(n: Int) = "%064x".format(n)

    @Test
    fun whatIsLeftIsCountedFromTheSavedRequestsTheBackupsListAndTheNotes() {
        // 1 and 2 wait to be sent; 3 is held in this phone's backup list; 4 is noted as deleted by this phone; 5 was deleted and is known erased.
        val left = CloudDeleteFacts.left(unsent = setOf(id(1), id(2)), removed = listOf(id(3), id(5)), noted = setOf(id(1), id(4), id(5)), erased = setOf(id(5)))
        assertEquals(CloudDeleteFacts.Left(unsent = 2, held = 2), left)
        assertFalse(left.nothing)
        assertTrue(CloudDeleteFacts.left(emptySet(), emptyList(), setOf(id(5)), setOf(id(5))).nothing)
        assertTrue(CloudDeleteFacts.Left().nothing)
    }

    @Test
    fun theConfirmWarnsWhenRequestsWaitOrDeletedItemsAreLeft() {
        assertNull("nothing waits and nothing is left: no warning", StopLeavesText.warning(CloudDeleteFacts.Left(), known = true, uk))
        assertEquals(
            "A request for 12 items (to delete, erase or put back) has not been sent to your cloud yet. It is dropped when you stop, and nothing of it is done. " +
                "To have the app erase them, keep using this cloud until they are erased.",
            StopLeavesText.warning(CloudDeleteFacts.Left(unsent = 12), known = true, uk),
        )
        assertEquals(
            "3 items you deleted from this cloud may not be erased yet. After you stop, this app erases nothing there: they stay stored until you remove them with your provider's own tools. " +
                "To have the app erase them, keep using this cloud until they are erased.",
            StopLeavesText.warning(CloudDeleteFacts.Left(held = 3), known = true, uk),
        )
        assertTrue(StopLeavesText.held(1, uk).startsWith("1 item you deleted from this cloud may not be erased yet. After you stop, this app erases nothing there: it stays stored until you remove it "))
        val both = StopLeavesText.warning(CloudDeleteFacts.Left(unsent = 1, held = 2), known = true, uk)!!
        assertTrue(both, both.startsWith("A request for 1 item ") && "2 items you deleted from this cloud" in both)
        // It could not be read: the general words, never silence (which would read as "nothing is left").
        assertEquals(StopLeavesText.UNKNOWN, StopLeavesText.warning(null, known = false, uk))
    }

    @Test
    fun noSentencePromisesAnEraseAfterStoppingOrNamesTheProvidersWord() {
        val all = listOf(StopLeavesText.unsent(2, uk), StopLeavesText.held(2, uk), StopLeavesText.UNKNOWN, StopLeavesText.KEEP_USING)
        for (s in all) {
            assertFalse(s, "bucket" in s.lowercase())
            assertFalse(s, "will be erased" in s || "are erased after" in s || '\u2014' in s)
        }
    }

    @Test
    fun theStopUsingConfirmReadsWhatIsLeftAndSaysItUnderItsOwnWords() {
        val page = File("src/main/kotlin/com/markfoundry/gallery/ui/backup/BackupEntry.kt").readText()
        assertTrue(page.contains("CloudDeleteFacts.left(context).let { StopLeavesText.warning(it, known = it != null) }"))
        assertTrue(page.contains("""CloudText.forgetDialog(config.destName.ifBlank { "this cloud" }) + (stopLeaves?.let { "\n\n${'$'}it" } ?: "")"""))
        // Read only: the facts name neither the writer of deletions nor its request (DeleteFromCloudEntryPointsTest holds the rest).
        val facts = File("src/main/kotlin/com/markfoundry/gallery/backup/cloud/removal/CloudDeleteFacts.kt").readText()
        assertTrue(facts.contains("repository.waiting() ?: return null"))
        for (write in listOf(".remember(", ".forget(", ".ran(", ".purged(", ".dismissResult(", ".cancel(", ".request(", "recordRemoved")) assertFalse(write, write in facts)
    }
}
