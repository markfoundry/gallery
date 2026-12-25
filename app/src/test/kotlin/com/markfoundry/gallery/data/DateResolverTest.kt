package com.markfoundry.gallery.data

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun aNameParsedOnceResolvesLikeTheNameItself() {
        val names = listOf(
            "IMG_20240115_123456.jpg", "PXL_20240115_123456789.jpg", "Screenshot_2024-01-15-12-34-56.png",
            "IMG-20240115-WA0001.jpg", "1705312345678.jpg", "IMG_20241315_123456.jpg", "IMG_20240230_101010.jpg",
            "IMG_20990101_000000.jpg", "holiday.jpg", "DSC01234.JPG", "",
        )
        val london = ZoneId.of("Europe/London")
        for (name in names) for (z in listOf(zone, london)) {
            assertEquals(name, DateResolver.resolve(0, name, 1_700_000_000L, 0, now, z), DateResolver.resolve(0, DateResolver.nameDate(name), null, 1_700_000_000L, 0, now, z))
            assertEquals(name, DateResolver.fromName(name, z), DateResolver.nameDate(name)?.at(z))
        }
    }

    @Test
    fun anExifDateComesAfterTheNameAndBeforeTheFileTime() {
        val exif = ExifDate(ExifState.FOUND, LocalDateTime.of(2019, 7, 14, 18, 42).toInstant(java.time.ZoneOffset.UTC).toEpochMilli())
        val modified = ms(2026, 12, 1) / 1000
        val fromExif = DateResolver.resolve(0, null, exif, modified, 0, now, zone)
        assertEquals(ResolvedDate(ms(2019, 7, 14, 18, 42), DateSource.TAKEN), fromExif)
        val named = DateResolver.nameDate("IMG_20240115_123456.jpg")
        assertEquals(DateSource.FILENAME, DateResolver.resolve(0, named, exif, modified, 0, now, zone).source)
        assertEquals(DateSource.MODIFIED, DateResolver.resolve(0, null, ExifDate.NONE, modified, 0, now, zone).source)
        // A camera clock set to 1980 is no better than the file time.
        val ancient = ExifDate(ExifState.FOUND, LocalDateTime.of(1980, 1, 1, 0, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli())
        assertEquals(DateSource.MODIFIED, DateResolver.resolve(0, null, ancient, modified, 0, now, zone).source)
    }

    @Test
    fun exifDatesParse() {
        val wall = LocalDateTime.of(2019, 7, 14, 18, 42, 5).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        assertEquals(ExifDate(ExifState.FOUND, wall), ExifDates.parse("2019:07:14 18:42:05", null, null))
        assertEquals(ExifDate(ExifState.FOUND, wall + 120, 330), ExifDates.parse("2019:07:14 18:42:05", "+05:30", "12"))
        assertEquals(ExifDate(ExifState.FOUND, wall, -480), ExifDates.parse("2019-07-14T18:42:05", "-0800", ""))
        assertEquals(ExifDate.NONE, ExifDates.parse("0000:00:00 00:00:00", null, null))
        assertEquals(ExifDate.NONE, ExifDates.parse("    :  :     :  :  ", null, null))
        assertEquals(ExifDate.NONE, ExifDates.parse("2019:02:30 10:00:00", null, null))
        assertEquals(ExifDate.NONE, ExifDates.parse(null, "+01:00", null))
        assertEquals(null, ExifDates.offsetMinutes("   :  "))
        assertEquals(null, ExifDates.offsetMinutes("+25:00"))
        assertTrue(ExifDates.canHold("image/jpeg") && ExifDates.canHold("image/heic") && ExifDates.canHold("image/x-sony-arw"))
        assertTrue(!ExifDates.canHold("image/gif") && !ExifDates.canHold("video/mp4") && !ExifDates.canHold("image/bmp"))
    }

    @Test
    fun aDateSetInPhotosRanksAboveEveryDateTheFileHas() {
        val set = ms(2019, 7, 14, 18, 42)
        val exif = ExifDate(ExifState.FOUND, LocalDateTime.of(2018, 1, 1, 9, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli())
        val r = DateResolver.resolve(ms(2024, 1, 15), DateResolver.nameDate("IMG_20200101_000000.jpg"), exif, ms(2023, 5, 1) / 1000, 1, now, zone, set)
        assertEquals(ResolvedDate(set, DateSource.SET), r)
        assertEquals(ResolvedDate(set, DateSource.SET), DateResolver.resolve(0, "x.jpg", 0, 0, now, zone, set))
        assertEquals("no date set: the file's own order", DateSource.TAKEN, DateResolver.resolve(ms(2024, 1, 15), "x.jpg", 0, 0, now, zone, null).source)
    }

    @Test
    fun aDateSetInPhotosMayBeOlderThanTheCameraFloorButNotBefore1970OrInTheFuture() {
        // A scanned print from 1975: the 1990 floor is for camera clocks, not for a date the user chose.
        val scanned = ms(1975, 6, 1, 12)
        assertEquals(ResolvedDate(scanned, DateSource.SET), DateResolver.resolve(0, "scan.jpg", 0, 0, now, zone, scanned))
        // Before 1970 every screen reads the date as missing, and next year is a mistake: the file's date stays.
        val taken = ms(2024, 1, 15)
        assertEquals(DateSource.TAKEN, DateResolver.resolve(taken, "x.jpg", 0, 0, now, zone, -1_000L).source)
        assertEquals(DateSource.TAKEN, DateResolver.resolve(taken, "x.jpg", 0, 0, now, zone, now + 2 * 86_400_000L).source)
        assertTrue(DateResolver.settable(now + 3_600_000L, now))
    }

    @Test
    fun nothingUsableIsUnknown() {
        assertEquals(ResolvedDate(0, DateSource.UNKNOWN), resolve())
        // Epoch zero from a broken file and a clock set to the future are both rejected.
        assertEquals(ResolvedDate(0, DateSource.UNKNOWN), resolve(taken = 1, modified = 5, added = 7))
        assertEquals(DateSource.UNKNOWN, resolve(taken = now + 10 * 86_400_000L).source)
    }

    @Test
    fun aPassingReadErrorIsTriedAgainAndAnythingElseIsNeverReadAgain() {
        // An I/O error (FUSE, a file still being written) or no access: nothing is saved, the next start reads again.
        assertEquals(null, ExifDates.afterFailure(java.io.IOException("EIO")))
        assertEquals(null, ExifDates.afterFailure(java.io.FileNotFoundException("gone")))
        assertEquals(null, ExifDates.afterFailure(SecurityException("revoked")))
        // Damaged metadata, and an Error on a bad file: "no date" for good, so it can never crash every start.
        assertEquals(ExifDate.NONE, ExifDates.afterFailure(IllegalArgumentException("bad tag")))
        assertEquals(ExifDate.NONE, ExifDates.afterFailure(OutOfMemoryError("huge")))
        assertEquals(ExifDate.NONE, ExifDates.afterFailure(StackOverflowError()))
    }
}
