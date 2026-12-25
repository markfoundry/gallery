package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class StatsSliceTest {
    private val ist: ZoneId = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0, zone: ZoneId = ist) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private var next = 1L
    private fun item(
        takenMs: Long, source: DateSource = DateSource.TAKEN, video: Boolean = false, path: String = "DCIM/Camera/", mime: String = "image/jpeg",
    ) = MediaItem(
        id = next++, isVideo = video, mime = if (video) "video/mp4" else mime, name = "x_$next", takenMs = takenMs, dateSource = source,
        sizeBytes = 1, width = 1, height = 1, durationMs = 0, bucket = "b", relativePath = path, favorite = false,
    )

    private val library = listOf(
        item(at(2026, 5, 1, 0, 0)), item(at(2026, 5, 1, 23, 59)), item(at(2026, 5, 2, 0, 0)),
        item(at(2025, 5, 1)), item(at(2026, 5, 1, 9), video = true, path = "Movies/"),
        item(at(2026, 5, 1), source = DateSource.MODIFIED), item(at(2026, 5, 1), mime = "image/png", path = "Pictures/"),
    )

    private fun ids(slice: StatsSlice) = slice.pick(library, ist).map { it.id }.toSet()

    @Test
    fun aDayIsFromItsFirstMinuteToItsLastAndTakesNothingOfTheNeighbours() {
        val day = LocalDate.of(2026, 5, 1).toEpochDay()
        assertEquals(setOf(1L, 2L, 5L, 7L), ids(StatsSlice.Day(day)))
    }

    @Test
    fun aYearTakesItsDatedItemsOnly() {
        assertEquals(setOf(1L, 2L, 3L, 5L, 7L), ids(StatsSlice.Year(2026)))
        assertEquals(setOf(4L), ids(StatsSlice.Year(2025)))
    }

    @Test
    fun aRangeOfDaysIsInclusiveAtBothEnds() {
        val a = LocalDate.of(2026, 5, 1).toEpochDay()
        assertEquals(setOf(1L, 2L, 3L, 5L, 7L), ids(StatsSlice.Days(a, a + 1)))
    }

    @Test
    fun aFolderIsItsAlbumKey() {
        assertEquals(setOf(5L), ids(StatsSlice.Folder("Movies/")))
        assertEquals(setOf(7L), ids(StatsSlice.Folder("Pictures/")))
    }

    @Test
    fun aFormatIsItsName() {
        assertEquals(setOf(7L), ids(StatsSlice.Format("PNG")))
    }

    @Test
    fun photosAndVideosSplitTheLibrary() {
        assertEquals(setOf(5L), ids(StatsSlice.Videos))
        assertEquals(setOf(1L, 2L, 3L, 4L, 6L, 7L), ids(StatsSlice.Photos))
    }

    @Test
    fun anHourIsTheCamerasOwnClockHour() {
        assertEquals(setOf(2L), ids(StatsSlice.Hour(23)))
        assertEquals(setOf(1L, 3L), ids(StatsSlice.Hour(0)))
    }

    @Test
    fun theTitleOfASliceIsPlain() {
        assertEquals("2026", StatsSlice.Year(2026).title(ist))
        assertEquals("Videos", StatsSlice.Videos.title(ist))
        assertEquals("Photos", StatsSlice.Photos.title(ist))
        assertEquals("PNG", StatsSlice.Format("PNG").title(ist))
        assertEquals("23:00", StatsSlice.Hour(23).title(ist))
    }

    @Test
    fun whatTheChartsLeaveOutAsAfterTodayIsLeftOutOfTheSlicesToo() {
        val today = LocalDate.of(2026, 12, 24).toEpochDay()
        val future = item(at(2026, 12, 30))
        val wrong = item(at(2031, 1, 12))
        val now = item(at(2026, 12, 24, 8))
        val all = library + future + wrong + now
        fun picked(slice: StatsSlice) = slice.pick(all, ist, today).map { it.id }.toSet()
        assertEquals(setOf(now.id), picked(StatsSlice.Day(today)).intersect(setOf(now.id, future.id)))
        assertEquals("a year counts what the year chart counts", setOf(1L, 2L, 3L, 5L, 7L, now.id), picked(StatsSlice.Year(2026)))
        assertEquals(emptySet<Long>(), picked(StatsSlice.Year(2031)))
        assertEquals(emptySet<Long>(), picked(StatsSlice.Day(LocalDate.of(2031, 1, 12).toEpochDay())))
        assertEquals("an hour counts what the hour chart counts", setOf(now.id), picked(StatsSlice.Hour(8)))
        assertEquals("without a today every dated item counts (as before)", setOf(wrong.id), StatsSlice.Year(2031).pick(all, ist).map { it.id }.toSet())
    }
}
