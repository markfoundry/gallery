package com.markfoundry.gallery.ui.albums

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrashPillTest {
    @Test
    fun thePillSaysDaysLeftSoTheNumberIsNotReadAsAnAge() {
        assertEquals("12 days left", pillLabel(12, 1f))
        assertEquals("1 day left", pillLabel(1, 1.3f))
        assertEquals("Last day", pillLabel(0, 1f))
        assertNull(pillLabel(null, 1f))
    }

    @Test
    fun atAVeryLargeFontThePillKeepsTheShortWordsThatFitATile() {
        assertEquals("12 days", pillLabel(12, 2f))
        assertEquals("Today", pillLabel(0, 2f))
    }
}
