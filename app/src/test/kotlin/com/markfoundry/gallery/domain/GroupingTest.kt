package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.Granularity
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupingTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 12, 24, 12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun ms(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun item(id: Long, takenMs: Long) = MediaItem(
        id = id, isVideo = false, mime = "image/jpeg", name = "$id.jpg", takenMs = takenMs,
        dateSource = if (takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = 1, width = 1, height = 1,
        durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = false,
    )

    private fun rows(items: List<MediaItem>, g: Granularity) =
        Grouping.rows(items, g, zone, Locale.ENGLISH, now)

    private fun headers(rows: List<Row>) = rows.filterIsInstance<Row.Header>().map { it.label }

    @Test
    fun monthHeadersAppearOncePerMonth() {
        val items = listOf(item(5, ms(2026, 12, 20)), item(4, ms(2026, 12, 1)), item(3, ms(2026, 11, 30)), item(2, ms(2025, 1, 5)))
        assertEquals(listOf("December 2026", "November 2026", "January 2025"), headers(rows(items, Granularity.MONTH)))
    }

    @Test
    fun dayHeadersOmitTheYearOnlyForThisYear() {
        val items = listOf(item(2, ms(2026, 12, 20)), item(1, ms(2025, 12, 20)))
        assertEquals(listOf("Sun, 20 Dec", "Sat, 20 Dec 2025"), headers(rows(items, Granularity.DAY)))
    }

    @Test
    fun midnightBoundaryUsesLocalTimeNotUtc() {
        // 00:30 IST on 1 Jan is still 31 Dec in UTC; it must land in January.
        val items = listOf(item(2, ms(2026, 1, 1, 0, 30)), item(1, ms(2025, 12, 31, 23, 30)))
        assertEquals(listOf("January 2026", "December 2025"), headers(rows(items, Granularity.MONTH)))
    }

    @Test
    fun unknownDatesGoLastUnderOneHeader() {
        val items = listOf(item(3, ms(2026, 12, 20)), item(2, 0), item(1, 0))
        val r = rows(items, Granularity.YEAR)
        assertEquals(listOf("2026", "Unknown date"), headers(r))
        assertEquals(5, r.size)
    }

    @Test
    fun everyItemAppearsExactlyOnceWithStableKeys() {
        val items = (1L..50L).map { item(it, ms(2026, 1 + (it % 12).toInt(), 1 + (it % 27).toInt())) }
            .sortedByDescending { it.takenMs }
        val r = rows(items, Granularity.MONTH)
        assertEquals(50, r.filterIsInstance<Row.Tile>().size)
        assertEquals(r.size, r.map { it.key }.toSet().size)
    }

    @Test
    fun emptyLibraryHasNoRows() {
        assertEquals(emptyList<Row>(), rows(emptyList(), Granularity.MONTH))
    }
}
