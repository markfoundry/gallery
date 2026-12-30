package com.markfoundry.sealedbucket.backup

import org.junit.Assert.assertEquals
import org.junit.Test

/** The fake phone's own contract the engine tests lean on: its opens can be counted while a run's other threads open files. */
class MemoryPhoneTest {
    @Test
    fun itsOpensCanBeReadWhileAFileIsOpened() {
        val phone = MemoryPhone()
        val a = phone.add(1)
        val b = phone.add(2)
        phone.open(a)?.close()
        phone.open(b)?.close()
        // A count from a reader's callback walks the list while an upload thread opens the next file: here the open falls between two steps.
        val walk = phone.opens.iterator()
        val seen = mutableListOf(walk.next())
        phone.open(a)?.close()
        while (walk.hasNext()) seen += walk.next()
        assertEquals("the walk sees the list as it was when it began", listOf(1L, 2L), seen)
        assertEquals(listOf(1L, 2L, 1L), phone.opens)
    }
}
