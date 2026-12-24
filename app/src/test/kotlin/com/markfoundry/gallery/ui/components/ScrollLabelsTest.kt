package com.markfoundry.gallery.ui.components

import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.testItem
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrollLabelsTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val labels = ScrollLabels(Locale.ENGLISH, zone)
    private fun ms(y: Int, mo: Int, d: Int, h: Int = 12) = LocalDateTime.of(y, mo, d, h, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun dateSortsShowTheMonthOfThatDate() {
        val item = testItem(1, takenMs = ms(2026, 12, 3), addedSec = ms(2025, 2, 1) / 1000, modifiedSec = ms(2024, 7, 9) / 1000)
        // Design 5.5: "Dec 2026" by day or month, "2026" when the headers are by year.
        assertEquals("Dec 2026", labels.bubble(item, SortKey.TAKEN))
        assertEquals("Feb 2025", labels.bubble(item, SortKey.ADDED))
        assertEquals("Jul 2024", labels.bubble(item, SortKey.MODIFIED, Granularity.MONTH))
        assertEquals("2026", labels.bubble(item, SortKey.TAKEN, Granularity.YEAR))
        assertEquals("December 2026", labels.spokenMonth(item, SortKey.TAKEN))
    }

    @Test
    fun localMidnightDecidesTheMonth() {
        // 00:30 IST on 1 Jan is 31 Dec in UTC.
        val item = testItem(1, takenMs = LocalDateTime.of(2027, 1, 1, 0, 30).atZone(zone).toInstant().toEpochMilli())
        assertEquals("Jan 2027", labels.bubble(item, SortKey.TAKEN))
    }

    @Test
    fun unknownDate() {
        val item = testItem(1, takenMs = 0)
        assertEquals("Unknown date", labels.bubble(item, SortKey.TAKEN))
        assertEquals("Unknown date", labels.bubble(item, SortKey.TAKEN, Granularity.YEAR))
    }

    @Test
    fun nameAndSizeSorts() {
        assertEquals("P", labels.bubble(testItem(1, name = "photo.jpg"), SortKey.NAME))
        assertEquals("#", labels.bubble(testItem(1, name = "2026-12-24.jpg"), SortKey.NAME))
        assertEquals("#", labels.bubble(testItem(1, name = ""), SortKey.NAME))
        assertEquals("É", labels.bubble(testItem(1, name = "été.png"), SortKey.NAME))
        assertEquals("4.2 MB", labels.bubble(testItem(1, sizeBytes = 4_200_000), SortKey.SIZE))
        assertNull(labels.spokenMonth(testItem(1), SortKey.NAME))
    }

    @Test
    fun sizesRoundIntoTheRightUnit() {
        assertEquals("0 B", ScrollLabels.formatSize(-5, Locale.ENGLISH))
        assertEquals("999 B", ScrollLabels.formatSize(999, Locale.ENGLISH))
        assertEquals("1 KB", ScrollLabels.formatSize(1_000, Locale.ENGLISH))
        assertEquals("820 KB", ScrollLabels.formatSize(820_000, Locale.ENGLISH))
        assertEquals("1.0 MB", ScrollLabels.formatSize(999_600, Locale.ENGLISH))
        assertEquals("1.0 GB", ScrollLabels.formatSize(999_960_000, Locale.ENGLISH))
        assertEquals("3.5 GB", ScrollLabels.formatSize(3_500_000_000, Locale.ENGLISH))
    }

    @Test
    fun monthStartsMarkTheFirstItemOfEachMonthAndOneForUndated() {
        val list = listOf(
            testItem(1, takenMs = ms(2026, 12, 20)), testItem(2, takenMs = ms(2026, 12, 2)),
            testItem(3, takenMs = ms(2026, 11, 30)), testItem(4, takenMs = ms(2025, 11, 30)),
            testItem(5, takenMs = 0), testItem(6, takenMs = 0),
        )
        assertEquals(listOf(0, 2, 3, 4), labels.monthStarts(list, SortKey.TAKEN).let { s -> List(s.size) { s[it] } })
        assertEquals(0, labels.monthStarts(list, SortKey.NAME).size)
        assertEquals(1, monthOf(labels.monthStarts(list, SortKey.TAKEN), 2))
        assertEquals(3, monthOf(labels.monthStarts(list, SortKey.TAKEN), 5))
    }

    @Test
    fun releasingLandsOnTheStartOfTheShownMonthOrYear() {
        val list = listOf(
            testItem(1, takenMs = ms(2026, 12, 20)), testItem(2, takenMs = ms(2026, 12, 2)),
            testItem(3, takenMs = ms(2026, 11, 30)), testItem(4, takenMs = ms(2026, 11, 1)),
        )
        assertEquals(0, labels.periodStart(list, SortKey.TAKEN, 1, Granularity.MONTH))
        assertEquals(2, labels.periodStart(list, SortKey.TAKEN, 3, Granularity.MONTH))
        assertEquals(0, labels.periodStart(list, SortKey.TAKEN, 3, Granularity.YEAR))
        // Names have no months: the item itself.
        assertEquals(3, labels.periodStart(list, SortKey.NAME, 3, Granularity.MONTH))
    }

    @Test
    fun aBottomUpGridLandsOnTheEndOfTheShownMonthOrYear() {
        // Shown oldest first (bottom to top): the period's last item is its newest, the one that goes to the bottom.
        val list = listOf(
            testItem(4, takenMs = ms(2026, 11, 1)), testItem(3, takenMs = ms(2026, 11, 30)),
            testItem(2, takenMs = ms(2026, 12, 2)), testItem(1, takenMs = ms(2026, 12, 20)),
        )
        assertEquals(1, labels.periodEnd(list, SortKey.TAKEN, 0, Granularity.MONTH))
        assertEquals(3, labels.periodEnd(list, SortKey.TAKEN, 2, Granularity.MONTH))
        assertEquals(3, labels.periodEnd(list, SortKey.TAKEN, 0, Granularity.YEAR))
        assertEquals(1, labels.periodEnd(list, SortKey.NAME, 1, Granularity.MONTH))
        // Out of range is clamped, an empty list gives 0.
        assertEquals(3, labels.periodEnd(list, SortKey.TAKEN, 9, Granularity.MONTH))
        assertEquals(0, labels.periodEnd(emptyList(), SortKey.TAKEN, 0, Granularity.MONTH))
    }

    @Test
    fun yearMarksMoveToWhereABottomProbeTurnsToTheirYear() {
        // One item per line (1 column, 100 px each), oldest first: 2024 at rows 0..2, 2025 at 3..5, 2026 at 6..9.
        val years = listOf(2024, 2024, 2024, 2025, 2025, 2025, 2026, 2026, 2026, 2026)
        val list = years.mapIndexed { i, y -> testItem(i + 1L, takenMs = ms(y, 1 + i % 12, 10)) }
        val g = GridGeometry.build(list.map { com.markfoundry.gallery.domain.Row.Tile(it) }, 1, 100, 0, 50)
        val viewport = 300
        // max scroll = 1000 - 300 = 700. Top probe: 2025 starts at 300 (0.43); bottom probe: 300 - 300 = 0.
        val top = labels.yearMarks(list, SortKey.TAKEN, g, viewport, minGap = 0f)
        assertEquals(listOf("2024", "2025", "2026"), top.map { it.label })
        assertEquals(300f / 700, top[1].fraction, 0.001f)
        val bottom = labels.yearMarks(list, SortKey.TAKEN, g, viewport, minGap = 0f, probePx = viewport)
        assertEquals(0f, bottom[1].fraction, 0.001f)
        assertEquals(300f / 700, bottom[2].fraction, 0.001f)
    }
}
