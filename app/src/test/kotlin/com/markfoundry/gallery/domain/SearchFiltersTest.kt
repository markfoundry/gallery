package com.markfoundry.gallery.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchFiltersTest {
    @Test
    fun typeChipsAreAMultiSelect() {
        // Design 5.21 changed this: Photos and Videos no longer exclude each other (both together mean both).
        val f = SearchFilters().toggle(MediaKind.PHOTO).toggle(MediaKind.FAVORITE).toggle(MediaKind.VIDEO)
        assertEquals(setOf(MediaKind.PHOTO, MediaKind.VIDEO, MediaKind.FAVORITE), f.kinds)
        assertEquals(setOf(MediaKind.PHOTO, MediaKind.FAVORITE), f.toggle(MediaKind.VIDEO).kinds)
    }

    @Test
    fun dateIsSingleChoiceAndTogglesOff() {
        val today = DateFilter.Preset(DatePreset.TODAY)
        val year = DateFilter.Preset(DatePreset.THIS_YEAR)
        val f = SearchFilters().toggle(today).toggle(year)
        assertEquals(year, f.date)
        assertEquals(null, f.toggle(year).date)
    }

    @Test
    fun termsInAStableOrder() {
        val f = SearchFilters(
            kinds = setOf(MediaKind.SCREENSHOT, MediaKind.PHOTO),
            date = DateFilter.Preset(DatePreset.THIS_MONTH),
            folder = "DCIM/Camera/",
            fileSize = SizeFilter.OVER_10_MB,
        )
        assertEquals(
            listOf(
                Term.Kind(MediaKind.PHOTO),
                Term.Kind(MediaKind.SCREENSHOT),
                Term.Date(DateFilter.Preset(DatePreset.THIS_MONTH)),
                Term.Folder("DCIM/Camera/", "Camera"),
                Term.MinSize(10_000_000),
            ),
            f.terms { "Camera" },
        )
    }

    @Test
    fun activeOnlyWithSomethingChosen() {
        assertFalse(SearchFilters().active)
        assertTrue(SearchFilters(folder = "x").active)
        assertTrue(SearchFilters(fileSize = SizeFilter.OVER_100_MB).active)
        assertTrue(SearchFilters().toggle(DateFilter.OnThisDay).active)
    }

    @Test
    fun eachChipRemovesOnlyItself() {
        val f = SearchFilters(kinds = setOf(MediaKind.VIDEO), date = DateFilter.Year(2025), folder = "DCIM/Camera/", fileSize = SizeFilter.OVER_10_MB)
        val chips = f.chips { "Camera" }
        assertEquals(listOf("Videos", "2025", "Camera", "> 10 MB"), chips.map { it.label })
        assertEquals(listOf("Videos, type", "2025, date", "Camera, folder", "Larger than 10 MB"), chips.map { it.description })
        assertEquals(f.copy(folder = null), chips[2].without)
        assertEquals(f.copy(kinds = emptySet()), chips[0].without)
        assertEquals(chips.size, chips.map { it.key }.toSet().size)
    }

    @Test
    fun savedStateRoundTrips() {
        val samples = listOf(
            SearchFilters(),
            SearchFilters(kinds = setOf(MediaKind.FAVORITE, MediaKind.PHOTO)),
            SearchFilters(date = DateFilter.InMonth(2025, 3), folder = "Pictures/WhatsApp Images/"),
            SearchFilters(date = DateFilter.Between(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 3, 9)), fileSize = SizeFilter.OVER_100_MB),
            SearchFilters(date = DateFilter.OnThisDay),
        )
        for (f in samples) assertEquals(f, SearchFilters.decode(f.encode()))
        assertEquals(SearchFilters(), SearchFilters.decode(null))
        assertEquals(SearchFilters(), SearchFilters.decode("garbage"))
    }

    @Test
    fun searchPrefsRoundTripAndSurviveJunk() {
        assertTrue(SearchPrefs.fromJson(SearchPrefs(peopleCardDismissed = true).toJson()).peopleCardDismissed)
        assertEquals(SearchPrefs(), SearchPrefs.fromJson(null))
        assertEquals(SearchPrefs(), SearchPrefs.fromJson("{not json"))
    }

    @Test
    fun theSmartSearchHintFlagIsAdditive() {
        val both = SearchPrefs(peopleCardDismissed = true, smartHintDismissed = true)
        assertEquals(both, SearchPrefs.fromJson(both.toJson()))
        // A file written before the key existed keeps its People choice and shows the hint.
        assertEquals(SearchPrefs(peopleCardDismissed = true), SearchPrefs.fromJson("""{"version":1,"peopleCardDismissed":true}"""))
    }
}
