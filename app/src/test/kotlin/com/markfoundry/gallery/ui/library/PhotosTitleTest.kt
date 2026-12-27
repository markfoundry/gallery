package com.markfoundry.gallery.ui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotosTitleTest {
    @Test
    fun aPhoneInLandscapeStartsWithTheTitleCollapsed() {
        // core-12: 411 dp tall (1080 x 2400 at 420 dpi, turned) left a quarter of one row under the large title and the memory strip.
        assertTrue(shortWindow(411))
        assertTrue(shortWindow(479))
        assertFalse(shortWindow(480))
        assertFalse(shortWindow(891)) // the same phone upright
    }
}
