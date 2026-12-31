package com.markfoundry.gallery.backup.cloud.removal

import com.markfoundry.sealedbucket.backup.cloud.CloudWhy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The phone's own notes of its deletes: sizes and counts for the words, bound to one destination, and nothing a delete depends on. */
class DeleteNotesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val file by lazy { File(tmp.newFolder(), DeleteNotes.FILE_NAME) }
    private val stamp = "a".repeat(32)
    private fun id(n: Int) = n.toString(16).padStart(64, '0')
    private fun notes(stamp: String = this.stamp) = DeleteNotes(file, stamp)

    @Test
    fun whatIsNotedIsReadBackAndHoldsNoName() {
        val n = notes()
        n.remember(listOf(DeleteItem(id(1), 1_000, isVideo = false, onPhone = true), DeleteItem(id(2), 2_000, isVideo = true, onPhone = false)))
        val result = DeleteResult(held = 2, heldBytes = 3_000, erasing = 1, erased = 4, erasedBytes = null, putBack = 1, tooLate = 2, cannotErase = true)
        n.ran(DeleteWait.CANNOT, CloudWhy.NEWER_FORMAT, result, lookedAtMs = 77)
        val again = notes()
        assertEquals(1_000L to false, again.sizeOf(id(1)))
        assertEquals(2_000L to true, again.sizeOf(id(2)))
        assertNull(again.sizeOf(id(3)))
        assertEquals(result, again.result())
        assertEquals(DeleteWait.CANNOT to CloudWhy.NEWER_FORMAT, again.wait())
        assertEquals(77L, again.lookedAtMs())
        val text = file.readText()
        for (word in listOf("IMG", "DCIM", "jpg", "image/", "name")) assertFalse(word, word in text)
    }

    @Test
    fun whatARunSaidOfThePurgeIsKeptForTheList() {
        val n = notes()
        n.purged(listOf(id(1)), mapOf(id(2) to (5L to 6L), id(3) to (7L to 8L)), cannotErase = false)
        n.purged(listOf(id(3)), emptyMap(), cannotErase = true)
        val again = notes()
        assertEquals(setOf(id(1), id(3)), again.erased())
        assertEquals("an id that is gone is no longer kept", mapOf(id(2) to (5L to 6L)), again.kept())
        assertEquals(true, again.cannotErase())
        assertEquals(emptySet<String>(), notes(stamp = "b".repeat(32)).erased())
    }

    @Test
    fun anotherDestinationReadsNothingOfIt() {
        notes().remember(listOf(DeleteItem(id(1), 1_000, isVideo = false, onPhone = true)))
        notes().ran(DeleteWait.BUSY, null, DeleteResult(held = 1), 5)
        val other = notes(stamp = "b".repeat(32))
        assertNull(other.sizeOf(id(1)))
        assertNull(other.result())
        assertEquals(DeleteWait.NETWORK to null, other.wait())
        assertEquals(0L, other.lookedAtMs())
    }

    @Test
    fun aRunThatDidNothingKeepsTheLastResultAndTheLastLook() {
        val n = notes()
        n.ran(DeleteWait.NETWORK, null, DeleteResult(held = 3), 10)
        n.ran(DeleteWait.BUSY, CloudWhy.NEWER_FORMAT, DeleteResult(), null)
        assertEquals(DeleteResult(held = 3), notes().result())
        assertEquals("a reason is kept only for a refusal", DeleteWait.BUSY to null, notes().wait())
        assertEquals(10L, notes().lookedAtMs())
        n.dismissResult()
        assertNull(notes().result())
    }

    @Test
    fun aDamagedFileIsNoNotesAndForgottenIdsGo() {
        val n = notes()
        n.remember(listOf(DeleteItem(id(1), 1, false, true), DeleteItem(id(2), 2, false, true)))
        n.forget(listOf(id(1)))
        assertNull(notes().sizeOf(id(1)))
        assertEquals(2L to false, notes().sizeOf(id(2)))
        file.writeText("{not json")
        assertNull(notes().sizeOf(id(2)))
        assertNull(notes().result())
    }
}
