package com.markfoundry.gallery.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFiltersTest {
    @Test
    fun photosAndVideosExcludeEachOtherButOtherKindsCombine() {
        val f = SearchFilters().toggle(MediaKind.PHOTO).toggle(MediaKind.FAVORITE).toggle(MediaKind.VIDEO)
        assertEquals(setOf(MediaKind.VIDEO, MediaKind.FAVORITE), f.kinds)
        assertEquals(setOf(MediaKind.FAVORITE), f.toggle(MediaKind.VIDEO).kinds)
    }

    @Test
    fun dateIsSingleChoiceAndTogglesOff() {
        val f = SearchFilters().toggle(DatePreset.TODAY).toggle(DatePreset.THIS_YEAR)
        assertEquals(DatePreset.THIS_YEAR, f.date)
        assertEquals(null, f.toggle(DatePreset.THIS_YEAR).date)
    }

    @Test
    fun termsInAStableOrder() {
        val f = SearchFilters(kinds = setOf(MediaKind.SCREENSHOT, MediaKind.PHOTO), date = DatePreset.THIS_MONTH, folder = "DCIM/Camera/")
        assertEquals(
            listOf(
                Term.Kind(MediaKind.PHOTO),
                Term.Kind(MediaKind.SCREENSHOT),
                Term.Range(DatePreset.THIS_MONTH),
                Term.Folder("DCIM/Camera/", "Camera"),
            ),
            f.terms { "Camera" },
        )
    }

    @Test
    fun activeOnlyWithSomethingChosen() {
        assertFalse(SearchFilters().active)
        assertTrue(SearchFilters(folder = "x").active)
        assertTrue(SearchFilters().toggle(DatePreset.TODAY).active)
    }
}
