package com.markfoundry.gallery.ui.search

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.SearchOrder
import com.markfoundry.gallery.ml.smart.SmartHit
import com.markfoundry.gallery.ml.smart.SmartPhase
import com.markfoundry.gallery.ml.smart.SmartProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartInSearchTest {
    private fun item(id: Long, takenMs: Long, size: Long = 1) =
        MediaItem(id, false, "image/jpeg", "IMG_$id.jpg", takenMs, DateSource.TAKEN, size, 100, 100, 0, "Camera", "DCIM/Camera/", false)

    @Test
    fun theRowIsOfferedForWordsThatDescribeAPhotoOnceSmartSearchCanRun() {
        assertTrue(SmartInSearch.offered(usable = true, "bike"))
        assertTrue(SmartInSearch.offered(usable = true, "christmas tree"))
        assertFalse(SmartInSearch.offered(usable = false, "bike"))
        // File names and dates are the normal search's.
        assertFalse(SmartInSearch.offered(usable = true, "IMG_2041"))
        assertFalse(SmartInSearch.offered(usable = true, "december 2023"))
        assertFalse(SmartInSearch.offered(usable = true, "b"))
        assertEquals("Photos that look like “bike”", SmartInSearch.rowLabel(" bike "))
    }

    @Test
    fun pressingSearchFallsBackToSmartSearchOnlyWhenNothingIsNamedLikeIt() {
        assertTrue(SmartInSearch.runsSmart(offered = true, chosen = false, normalFound = 0))
        assertFalse(SmartInSearch.runsSmart(offered = true, chosen = false, normalFound = 3))
        // Chosen from the row: Smart search even when some file names match.
        assertTrue(SmartInSearch.runsSmart(offered = true, chosen = true, normalFound = 3))
        assertFalse(SmartInSearch.runsSmart(offered = false, chosen = true, normalFound = 0))
    }

    @Test
    fun resultsStartBestFirstAndTheUsualOrdersStillWork() {
        val items = listOf(item(1, 3000, size = 5), item(2, 1000, size = 9), item(3, 2000, size = 1), item(4, 0, size = 2))
        val visible = items.associateBy { it.id }
        // 9 is not visible (a hidden album, Trash, the Vault): it never shows.
        val hits = listOf(SmartHit(2, 0.31f), SmartHit(9, 0.30f), SmartHit(4, 0.29f), SmartHit(1, 0.28f), SmartHit(3, 0.27f))
        assertEquals(listOf(2L, 4L, 1L, 3L), SmartInSearch.arrange(hits, visible, null).map { it.id })
        assertEquals(listOf(1L, 3L, 2L, 4L), SmartInSearch.arrange(hits, visible, SearchOrder.NEWEST).map { it.id })
        assertEquals(listOf(2L, 3L, 1L, 4L), SmartInSearch.arrange(hits, visible, SearchOrder.OLDEST).map { it.id })
        assertEquals(listOf(2L, 1L, 4L, 3L), SmartInSearch.arrange(hits, visible, SearchOrder.LARGEST).map { it.id })
    }

    @Test
    fun noResultsSaysEnglishOnlyForOtherScripts() {
        assertEquals("No photos look like “juice”", SmartInSearch.noResultsTitle("juice"))
        assertEquals(SmartInSearch.SCOPE_TEXT, SmartInSearch.noResultsBody("juice"))
        assertEquals(SmartInSearch.ENGLISH_ONLY, SmartInSearch.noResultsBody("साइकिल"))
        assertTrue(SmartInSearch.ENGLISH_ONLY.contains("Search in English"))
    }

    @Test
    fun theHintShowsOnlyWhileThereIsSomethingToSay() {
        val behind = SmartProgress(SmartPhase.IDLE, done = 1240, total = 6252)
        val done = SmartProgress(SmartPhase.DONE, done = 6252, total = 6252)
        assertEquals("Set up", SmartInSearch.hint(enabled = false, ready = false, progress = SmartProgress.IDLE, dismissed = false)?.action)
        assertEquals("Add files", SmartInSearch.hint(enabled = true, ready = false, progress = SmartProgress.IDLE, dismissed = false)?.action)
        assertEquals("Smart search: indexed 1,240 of 6,252", SmartInSearch.hint(enabled = true, ready = true, progress = behind, dismissed = false)?.text)
        assertNull(SmartInSearch.hint(enabled = true, ready = true, progress = done, dismissed = false))
        assertNull(SmartInSearch.hint(enabled = false, ready = false, progress = SmartProgress.IDLE, dismissed = true))
        assertEquals("settings/smartsearch", SmartInSearch.ROUTE)
    }
}
