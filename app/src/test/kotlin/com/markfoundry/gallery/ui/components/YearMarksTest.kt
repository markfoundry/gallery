package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.domain.Row
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.syntheticLibrary
import com.markfoundry.gallery.testItem
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YearMarksTest {
    private val zone = ZoneId.of("UTC")
    private val labels = ScrollLabels(Locale.ENGLISH, zone)

    private fun geometry(items: List<MediaItem>) = GridGeometry.build(items.map { Row.Tile(it) }, 4, 400, 0, 50, justified = false)

    @Test
    fun oneMarkPerYearInScrollOrder() {
        val lib = syntheticLibrary(20_000)
        val marks = labels.yearMarks(lib, SortKey.TAKEN, geometry(lib), viewport = 2000, minGap = 0f)
        val years = lib.map { Instant.ofEpochMilli(it.takenMs).atZone(zone).year }.distinct()
        assertEquals(years.map { it.toString() }, marks.map { it.label })
        assertEquals(0f, marks.first().fraction)
        for (i in 1 until marks.size) assertTrue(marks[i].fraction > marks[i - 1].fraction)
    }

    @Test
    fun closeMarksAreThinned() {
        val lib = syntheticLibrary(20_000)
        val g = geometry(lib)
        val all = labels.yearMarks(lib, SortKey.TAKEN, g, 2000, 0f)
        val thin = labels.yearMarks(lib, SortKey.TAKEN, g, 2000, 0.2f)
        assertTrue(thin.size < all.size)
        for (i in 1 until thin.size) assertTrue(thin[i].fraction - thin[i - 1].fraction >= 0.2f)
    }

    @Test
    fun noMarksWithoutADateSortOrRoomToScroll() {
        val lib = syntheticLibrary(200)
        assertEquals(emptyList<TrackMark>(), labels.yearMarks(lib, SortKey.NAME, geometry(lib), 2000, 0f))
        assertEquals(emptyList<TrackMark>(), labels.yearMarks(lib, SortKey.TAKEN, geometry(lib), 1_000_000, 0f))
        val undated = (1L..400L).map { testItem(it, takenMs = 0) }
        assertEquals(emptyList<TrackMark>(), labels.yearMarks(undated, SortKey.TAKEN, geometry(undated), 100, 0f))
    }
}
