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
        val left = CloudDeleteFacts.left(waiting = setOf(id(1), id(2)), removed = listOf(id(3), id(5)), noted = setOf(id(1), id(4), id(5)), erased = setOf(id(5)))
        assertEquals(CloudDeleteFacts.Left(unsent = 2, held = 2), left)
        assertFalse(left.nothing)
        // A run has started on 2 (its line may be stored): it is not "unsent", and it is counted once (not as held too, though it is noted).
        val begun = CloudDeleteFacts.left(waiting = setOf(id(1), id(2)), removed = listOf(id(3)), noted = setOf(id(2)), erased = emptySet(), begun = setOf(id(2), id(9)))
        assertEquals(CloudDeleteFacts.Left(unsent = 1, held = 1, begun = 1), begun)
        assertFalse(CloudDeleteFacts.Left(begun = 1).nothing)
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
            "3 items you deleted from this cloud may not be erased yet. After you stop, this app erases nothing there: they stay stored, " +
                "unless another phone or computer that uses this cloud erases them, until you remove them with your provider's own tools. " +
                "To have the app erase them, keep using this cloud until they are erased.",
            StopLeavesText.warning(CloudDeleteFacts.Left(held = 3), known = true, uk),
        )
        assertTrue(
            StopLeavesText.held(1, uk).startsWith(
                "1 item you deleted from this cloud may not be erased yet. After you stop, this app erases nothing there: it stays stored, " +
                    "unless another phone or computer that uses this cloud erases it, until you remove it ",
            ),
        )
        val both = StopLeavesText.warning(CloudDeleteFacts.Left(unsent = 1, held = 2), known = true, uk)!!
        assertTrue(both, both.startsWith("A request for 1 item ") && "2 items you deleted from this cloud" in both)
        // It could not be read: the general words, never silence (which would read as "nothing is left").
        assertEquals(StopLeavesText.UNKNOWN, StopLeavesText.warning(null, known = false, uk))
    }

    @Test
    fun aRequestARunHasStartedOnIsNeverSaidToBeDroppedWithNothingDone() {
        // The run stored the line, then lost the cloud: the item is deleted and hidden on every device while it still waits on this phone.
        val said = StopLeavesText.warning(CloudDeleteFacts.Left(begun = 2), known = true, uk)!!
        assertEquals(
            "A request for 2 items (to delete, erase or put back) was started and may be applied in your cloud already. Stopping does not take it back. " +
                "To have the app erase them, keep using this cloud until they are erased.",
            said,
        )
        assertFalse(said, "dropped" in said || "has not been sent" in said || "nothing of it is done" in said)
        val all = StopLeavesText.warning(CloudDeleteFacts.Left(unsent = 1, held = 3, begun = 2), known = true, uk)!!
        assertTrue(all, all.startsWith("A request for 1 item (to delete, erase or put back) has not been sent") && "A request for 2 items (to delete, erase or put back) was started" in all && "3 items you deleted" in all)
    }

    @Test
    fun deletedItemsAreNotPromisedToStayStoredWhenAnotherDeviceUsesTheCloud() {
        for (s in listOf(StopLeavesText.held(1, uk), StopLeavesText.held(4, uk), StopLeavesText.UNKNOWN)) {
            assertTrue(s, Regex("""stays? stored, unless another phone or computer that uses this cloud erases (it|them),""").containsMatchIn(s))
        }
    }

    @Test
    fun aFactThatCannotBeReadIsNotKnownWhateverWasThrown() {
        assertEquals(7, CloudDeleteFacts.readOrNull("t") { 7 })
        assertNull(CloudDeleteFacts.readOrNull<Int>("t") { throw java.io.IOException("x") })
        // Not only a file that cannot be opened: a damaged note or a full ledger must not take the Stop using dialog down.
        assertNull(CloudDeleteFacts.readOrNull<Int>("t") { throw IllegalStateException("x") })
        assertNull(CloudDeleteFacts.readOrNull<Int>("t") { throw com.markfoundry.sealedbucket.backup.LedgerFull() })
        assertNull("which the confirm says as not known", CloudDeleteFacts.readOrNull<CloudDeleteFacts.Left>("t") { throw IllegalArgumentException("x") }.also {
            assertEquals(StopLeavesText.UNKNOWN, StopLeavesText.warning(it, known = false, uk))
        })
    }

    @Test
    fun noSentencePromisesAnEraseAfterStoppingOrNamesTheProvidersWord() {
        val all = listOf(StopLeavesText.unsent(2, uk), StopLeavesText.begun(2, uk), StopLeavesText.held(2, uk), StopLeavesText.UNKNOWN, StopLeavesText.KEEP_USING)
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
        // Both readings go through the one catch of everything, and the dialog's button never waits for them.
        assertTrue(facts.contains("return readOrNull(\"left\") {") && facts.contains("readOrNull(\"cannotErase\") {"))
        for (write in listOf(".remember(", ".forget(", ".ran(", ".purged(", ".dismissResult(", ".cancel(", ".request(", "recordRemoved")) assertFalse(write, write in facts)
    }
}
