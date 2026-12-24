package com.markfoundry.gallery.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultInboxTest {
    private var now = 1_000L
    private val inbox = VaultInbox { now }
    private fun item(id: Long) = ImportCandidate(id, "IMG_$id.jpg", "image/jpeg", false, 10)

    @Test
    fun aFreshRequestIsTakenOnceAndWithoutDuplicates() {
        inbox.offer(listOf(item(1), item(2), item(1)))
        assertEquals(2, inbox.count.value)
        assertEquals(listOf(1L, 2L), inbox.take().map { it.sourceId })
        assertTrue(inbox.take().isEmpty())
        assertEquals(0, inbox.count.value)
    }

    @Test
    fun aNewRequestReplacesTheOldOne() {
        inbox.offer(listOf(item(1)))
        inbox.offer(listOf(item(3)))
        assertEquals(listOf(3L), inbox.take().map { it.sourceId })
    }

    @Test
    fun aStaleRequestIsDroppedNotImported() {
        inbox.offer(listOf(item(1)))
        now += VaultInbox.MAX_AGE_MS + 1
        assertTrue(inbox.take().isEmpty())
        assertEquals(0, inbox.count.value)
    }

    @Test
    fun clearingOrOfferingNothingEmptiesIt() {
        inbox.offer(listOf(item(1)))
        inbox.clear()
        assertTrue(inbox.take().isEmpty())
        inbox.offer(listOf(item(1)))
        inbox.offer(emptyList())
        assertEquals(0, inbox.count.value)
        assertTrue(inbox.take().isEmpty())
    }
}
