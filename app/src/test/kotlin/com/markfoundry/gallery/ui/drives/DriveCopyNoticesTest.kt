package com.markfoundry.gallery.ui.drives

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveCopyNoticesTest {
    @Test
    fun theNoticeCountsFilesAndNeverNamesOne() {
        val n = DriveCopyNotices.of(CopyState(done = 3, total = 12), Locale.US)
        assertEquals("3 of 12 files", n.text)
        assertEquals(12, n.total)
        assertEquals(3, n.done)
    }

    @Test
    fun beforeTheFirstCountItIsGettingReady() {
        val n = DriveCopyNotices.of(null, Locale.US)
        assertEquals("Getting ready", n.text)
        assertTrue(n.indeterminate)
        assertTrue(DriveCopyNotices.of(CopyState(0, 0), Locale.US).indeterminate)
    }

    @Test
    fun aCountPastTheTotalIsHeldAtTheTotal() {
        assertEquals(5, DriveCopyNotices.of(CopyState(9, 5), Locale.US).done)
    }
}
