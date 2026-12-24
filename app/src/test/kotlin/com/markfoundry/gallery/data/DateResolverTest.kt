package com.markfoundry.gallery.data

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class DateResolverTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val now = LocalDateTime.of(2026, 12, 24, 12, 0).atZone(zone).toInstant().toEpochMilli()

    private fun ms(y: Int, mo: Int, d: Int, h: Int = 0, mi: Int = 0, s: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()

    private fun resolve(taken: Long = 0, name: String = "x.jpg", modified: Long = 0, added: Long = 0) =
        DateResolver.resolve(taken, name, modified, added, now, zone)

    @Test
    fun dateTakenWins() {
        val taken = ms(2024, 1, 15, 10)
        val r = resolve(taken = taken, name = "IMG_20200101_000000.jpg", modified = 1)
        assertEquals(ResolvedDate(taken, DateSource.TAKEN), r)
    }

    @Test
    fun fileNamePatterns() {
        assertEquals(ms(2024, 1, 15, 12, 34, 56), resolve(name = "IMG_20240115_123456.jpg").millis)
        assertEquals(ms(2024, 1, 15, 12, 34, 56), resolve(name = "PXL_20240115_123456789.jpg").millis)
        assertEquals(ms(2024, 1, 15, 12, 34, 56), resolve(name = "Screenshot_20240115-123456.png").millis)
        assertEquals(ms(2024, 1, 15, 12, 34, 56), resolve(name = "Screenshot_2024-01-15-12-34-56.png").millis)
        assertEquals(DateSource.FILENAME, resolve(name = "VID_20240115_123456.mp4").source)
    }

    @Test
    fun dateOnlyNameUsesMidday() {
        val r = resolve(name = "IMG-20240115-WA0001.jpg")
        assertEquals(ms(2024, 1, 15, 12), r.millis)
        assertEquals(DateSource.FILENAME, r.source)
    }

    @Test
    fun epochMillisecondsInName() {
        val r = resolve(name = "1705312345678.jpg")
        assertEquals(1705312345678L, r.millis)
        assertEquals(DateSource.FILENAME, r.source)
    }

    @Test
    fun impossibleNameDatesAreIgnored() {
        // Month 13 and a far-future year must not parse.
        assertEquals(DateSource.UNKNOWN, resolve(name = "IMG_20241315_123456.jpg").source)
        assertEquals(DateSource.UNKNOWN, resolve(name = "IMG_20990101_000000.jpg").source)
    }

    @Test
    fun fallsBackToModifiedThenAdded() {
        val modified = ms(2023, 5, 1) / 1000
        val added = ms(2023, 6, 1) / 1000
        assertEquals(ResolvedDate(modified * 1000, DateSource.MODIFIED), resolve(modified = modified, added = added))
        assertEquals(ResolvedDate(added * 1000, DateSource.ADDED), resolve(added = added))
    }

    @Test
    fun nothingUsableIsUnknown() {
        assertEquals(ResolvedDate(0, DateSource.UNKNOWN), resolve())
        // Epoch zero from a broken file and a clock set to the future are both rejected.
        assertEquals(ResolvedDate(0, DateSource.UNKNOWN), resolve(taken = 1, modified = 5, added = 7))
        assertEquals(DateSource.UNKNOWN, resolve(taken = now + 10 * 86_400_000L).source)
    }
}
