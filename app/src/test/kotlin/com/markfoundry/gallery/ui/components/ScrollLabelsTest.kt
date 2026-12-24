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
}
