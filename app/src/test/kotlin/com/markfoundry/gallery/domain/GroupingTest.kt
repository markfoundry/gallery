package com.markfoundry.gallery.domain

import com.markfoundry.gallery.bestTimeMs
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import com.markfoundry.gallery.settings.Granularity
import com.markfoundry.gallery.settings.SortKey
import com.markfoundry.gallery.syntheticLibrary
import com.markfoundry.gallery.testItem
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupingTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 12, 24, 12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun ms(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0, z: ZoneId = zone) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(z).toInstant().toEpochMilli()

    private fun item(id: Long, takenMs: Long) = MediaItem(
        id = id, isVideo = false, mime = "image/jpeg", name = "$id.jpg", takenMs = takenMs,
        dateSource = if (takenMs > 0) DateSource.TAKEN else DateSource.UNKNOWN, sizeBytes = 1, width = 1, height = 1,
        durationMs = 0, bucket = "Camera", relativePath = "DCIM/Camera/", favorite = false,
    )

    private fun rows(items: List<MediaItem>, g: Granularity, z: ZoneId = zone) =
        Grouping.rows(items, g, z, Locale.ENGLISH, now)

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
    fun dayHeadersSayTodayAndYesterday() {
        val items = listOf(item(3, ms(2026, 12, 24, 9)), item(2, ms(2026, 12, 23, 23, 59)), item(1, ms(2026, 12, 22)))
        assertEquals(listOf("Today", "Yesterday", "Tue, 22 Dec"), headers(rows(items, Granularity.DAY)))
    }

    @Test
    fun midnightBoundaryUsesLocalTimeNotUtc() {
        // 00:30 IST on 1 Jan is still 31 Dec in UTC; it must land in January.
        val items = listOf(item(2, ms(2026, 1, 1, 0, 30)), item(1, ms(2025, 12, 31, 23, 30)))
        assertEquals(listOf("January 2026", "December 2025"), headers(rows(items, Granularity.MONTH)))
    }

    @Test
    fun daylightSavingZoneKeepsLocalDays() {
        // New York moves from UTC-5 to UTC-4 on 8 Mar 2026. Both evenings below are already the next day in UTC;
        // each must stay on its local day, with the offset that applied at that moment.
        val ny = ZoneId.of("America/New_York")
        val items = listOf(
            item(3, ms(2026, 3, 9, 0, 30, ny)),
            item(2, ms(2026, 3, 8, 20, 30, ny)),
            item(1, ms(2026, 3, 7, 23, 30, ny)),
        )
        assertEquals(listOf("Mon, 9 Mar", "Sun, 8 Mar", "Sat, 7 Mar"), headers(rows(items, Granularity.DAY, ny)))
    }

    @Test
    fun unknownDatesGoLastUnderOneHeader() {
        val items = listOf(item(3, ms(2026, 12, 20)), item(2, 0), item(1, 0))
        val r = rows(items, Granularity.YEAR)
        assertEquals(listOf("2026", "Unknown date"), headers(r))
        assertEquals(5, r.size)
    }

    @Test
    fun ascendingOrderPutsUnknownFirstWithUniqueKeys() {
        val items = listOf(item(1, 0), item(2, 0), item(3, ms(2025, 3, 1)), item(4, ms(2026, 12, 20)))
        val r = rows(items, Granularity.MONTH)
        assertEquals(listOf("Unknown date", "March 2025", "December 2026"), headers(r))
        assertEquals(r.size, r.map { it.key }.toSet().size)
    }

    @Test
    fun unsortedListStillHasUniqueKeys() {
        // Name order interleaves months; the grid would crash on a repeated key.
        val items = listOf(item(1, ms(2026, 1, 5)), item(2, ms(2026, 2, 5)), item(3, ms(2026, 1, 6)), item(4, 0), item(5, ms(2026, 1, 7)), item(6, 0))
        val r = rows(items, Granularity.MONTH)
        assertEquals(r.size, r.map { it.key }.toSet().size)
        assertEquals(listOf("January 2026", "February 2026", "January 2026", "Unknown date", "January 2026", "Unknown date"), headers(r))
    }

    @Test
    fun headersKnowTheirItemRange() {
        val items = listOf(item(5, ms(2026, 12, 20)), item(4, ms(2026, 12, 1)), item(3, ms(2026, 11, 30)), item(2, 0), item(1, 0))
        val h = rows(items, Granularity.MONTH).filterIsInstance<Row.Header>()
        assertEquals(listOf(0 to 2, 2 to 1, 3 to 2), h.map { it.first to it.count })
    }

    @Test
    fun singleItemGetsOneHeader() {
        val r = rows(listOf(item(1, ms(2020, 6, 1))), Granularity.YEAR)
        assertEquals(listOf("2020"), headers(r))
        assertEquals(2, r.size)
    }

    @Test
    fun groupsByTheSortedDate() {
        // Taken in 2020 but added in 2026: sorted by date added, the header is the added month.
        val added = ms(2026, 12, 2) / 1000
        val items = listOf(testItem(1, takenMs = ms(2020, 1, 1), addedSec = added))
        val r = Grouping.rows(items, Granularity.MONTH, zone, Locale.ENGLISH, now, date = Grouping.dateOf(SortKey.ADDED)!!)
        assertEquals(listOf("December 2026"), headers(r))
        assertNull(Grouping.dateOf(SortKey.NAME))
        assertNull(Grouping.dateOf(SortKey.SIZE))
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
    fun orderCheckAcceptsEitherDirectionAndRejectsAMix() {
        val date = Grouping.dateOf(SortKey.TAKEN)!!
        val newestFirst = listOf(item(3, ms(2026, 3, 1)), item(2, ms(2026, 2, 1)), item(1, 0))
        assertTrue(Grouping.isOrderedBy(newestFirst, date))
        assertTrue(Grouping.isOrderedBy(newestFirst.reversed(), date))
        assertTrue(Grouping.isOrderedBy(emptyList(), date))
        assertTrue(Grouping.isOrderedBy(listOf(item(1, 5), item(2, 5)), date))
        assertFalse(Grouping.isOrderedBy(listOf(item(1, ms(2026, 1, 1)), item(2, ms(2026, 3, 1)), item(3, ms(2026, 2, 1))), date))
    }

    @Test
    fun headerRangeCoversItsItems() {
        val items = listOf(item(5, ms(2026, 12, 20)), item(4, ms(2026, 12, 1)), item(3, ms(2026, 11, 30)))
        val h = rows(items, Granularity.MONTH).filterIsInstance<Row.Header>()
        assertEquals(listOf(0..1, 2..2), h.map { it.range })
    }

    @Test
    fun emptyLibraryHasNoRows() {
        assertEquals(emptyList<Row>(), rows(emptyList(), Granularity.MONTH))
    }

    @Test
    fun fiftyThousandItemsGroupFast() {
        val lib = syntheticLibrary(50_000)
        for (g in Granularity.entries) {
            val best = bestTimeMs { rows(lib, g, ZoneId.of("Europe/London")) }
            assertTrue("$g took $best ms", best < 400)
        }
        val r = rows(lib, Granularity.DAY)
        assertEquals(50_000, r.count { it is Row.Tile })
        assertEquals(r.size, r.map { it.key }.toSet().size)
    }
}
