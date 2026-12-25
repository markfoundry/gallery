package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.data.MediaItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsTest {
    private val ist: ZoneId = ZoneId.of("Asia/Kolkata")
    private val la: ZoneId = ZoneId.of("America/Los_Angeles")
    private val now = LocalDateTime.of(2026, 12, 24, 12, 0).atZone(ist).toInstant().toEpochMilli()

    private fun at(zone: ZoneId, y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private var next = 1L
    private fun item(
        takenMs: Long,
        source: DateSource = DateSource.TAKEN,
        video: Boolean = false,
        size: Long = 1_000,
        path: String = "DCIM/Camera/",
        bucket: String = "Camera",
        mime: String = if (video) "video/mp4" else "image/jpeg",
        name: String = "IMG_${next}.jpg",
    ) = MediaItem(
        id = next++, isVideo = video, mime = mime, name = name, takenMs = takenMs, dateSource = source, sizeBytes = size, width = 1, height = 1,
        durationMs = 0, bucket = bucket, relativePath = path, favorite = false,
    )

    private fun stats(items: List<MediaItem>, zone: ZoneId = ist) = StatsCompute.of(items, zone, now)

    @Test
    fun anEmptyLibraryHasZeroEverythingAndNothingCrashes() {
        val s = stats(emptyList())
        assertEquals(0, s.totals.photos)
        assertEquals(0, s.totals.videos)
        assertEquals(0L, s.totals.bytes)
        assertTrue(s.years.isEmpty() && s.days.isEmpty() && s.folders.isEmpty() && s.formats.isEmpty())
        assertNull(s.busiestDay)
        assertNull(s.longestStreak)
        assertEquals(0, s.currentStreak)
        assertEquals(24, s.hours.size)
        assertTrue(s.hours.all { it == 0 })
    }

    @Test
    fun totalsSplitPhotosAndVideosAndSumTheirBytes() {
        val s = stats(listOf(item(at(ist, 2026, 1, 1), size = 2_000), item(at(ist, 2026, 1, 2), size = 3_000), item(at(ist, 2026, 1, 3), video = true, size = 10_000)))
        assertEquals(2, s.totals.photos)
        assertEquals(1, s.totals.videos)
        assertEquals(5_000L, s.totals.photoBytes)
        assertEquals(10_000L, s.totals.videoBytes)
        assertEquals(15_000L, s.totals.bytes)
        assertEquals(3, s.totals.count)
    }

    @Test
    fun yearsCountDatedItemsAndTheRestAreUndated() {
        val s = stats(
            listOf(
                item(at(ist, 2024, 6, 1)), item(at(ist, 2024, 7, 1), video = true), item(at(ist, 2026, 5, 5)),
                item(at(ist, 2026, 5, 6), source = DateSource.FILENAME),
                item(at(ist, 2025, 1, 1), source = DateSource.MODIFIED), item(at(ist, 2025, 1, 2), source = DateSource.ADDED),
                item(0L, source = DateSource.UNKNOWN),
            ),
        )
        assertEquals(listOf(2024, 2026), s.years.map { it.year })
        assertEquals(listOf(1, 2), s.years.map { it.photos })
        assertEquals(listOf(1, 0), s.years.map { it.videos })
        assertEquals("a date only the file's times gave is not a capture date", 3, s.undated)
        assertEquals(7, s.totals.count)
    }

    @Test
    fun theDayIsTheDayOnTheClockOfTheZoneAskedFor() {
        // 18:30 UTC on 31 Dec is 00:00 on 1 Jan in India and still 10:30 on 31 Dec in Los Angeles.
        val instant = LocalDateTime.of(2026, 12, 31, 18, 30).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val later = at(ist, 2027, 6, 1) // the photo is not "after today" in either zone
        val inIndia = StatsCompute.of(listOf(item(instant)), ist, later)
        val inLa = StatsCompute.of(listOf(item(instant)), la, later)
        assertEquals(2027, inIndia.years.single().year)
        assertEquals(2026, inLa.years.single().year)
        assertEquals(LocalDate.of(2027, 1, 1).toEpochDay(), inIndia.days.single().epochDay)
        assertEquals(LocalDate.of(2026, 12, 31).toEpochDay(), inLa.days.single().epochDay)
        assertEquals(1, inIndia.hours[0])
        assertEquals(1, inLa.hours[10])
    }

    @Test
    fun theDayOfASpringForwardStaysOneDay() {
        // America/New_York skips 02:00 to 03:00 on 8 Mar 2026: 01:30 and 03:30 are the same calendar day, 23 hours long.
        val ny = ZoneId.of("America/New_York")
        val s = stats(listOf(item(at(ny, 2026, 3, 8, 1, 30)), item(at(ny, 2026, 3, 8, 3, 30)), item(at(ny, 2026, 3, 9, 0, 5))), ny)
        assertEquals(listOf(LocalDate.of(2026, 3, 8).toEpochDay(), LocalDate.of(2026, 3, 9).toEpochDay()), s.days.map { it.epochDay })
        assertEquals(listOf(2, 1), s.days.map { it.count })
    }

    @Test
    fun theLongestStreakIsRunsOfConsecutiveDaysWithAPhoto() {
        val days = listOf(1, 2, 3, 5, 6, 10, 11, 12, 13, 15)
        val s = stats(days.flatMap { d -> listOf(item(at(ist, 2026, 3, d)), item(at(ist, 2026, 3, d, 20))) })
        val streak = s.longestStreak!!
        assertEquals(LocalDate.of(2026, 3, 10).toEpochDay(), streak.startDay)
        assertEquals(4, streak.days)
        assertEquals(LocalDate.of(2026, 3, 13).toEpochDay(), streak.endDay)
    }

    @Test
    fun aStreakAcrossAMonthAndYearEndCountsAsOne() {
        val s = stats(listOf(item(at(ist, 2025, 12, 30)), item(at(ist, 2025, 12, 31)), item(at(ist, 2026, 1, 1)), item(at(ist, 2026, 1, 2))))
        assertEquals(4, s.longestStreak!!.days)
    }

    @Test
    fun theFirstOfEqualStreaksWins() {
        val s = stats(listOf(item(at(ist, 2026, 3, 1)), item(at(ist, 2026, 3, 2)), item(at(ist, 2026, 4, 1)), item(at(ist, 2026, 4, 2))))
        assertEquals(LocalDate.of(2026, 3, 1).toEpochDay(), s.longestStreak!!.startDay)
    }

    @Test
    fun theCurrentStreakEndsTodayOrYesterdayOrIsZero() {
        // now is 24 Dec 2026 at noon in India.
        val today = stats(listOf(item(at(ist, 2026, 12, 22)), item(at(ist, 2026, 12, 23)), item(at(ist, 2026, 12, 24))))
        assertEquals(3, today.currentStreak)
        val yesterday = stats(listOf(item(at(ist, 2026, 12, 22)), item(at(ist, 2026, 12, 23))))
        assertEquals("a streak is still alive until the end of the next day", 2, yesterday.currentStreak)
        val broken = stats(listOf(item(at(ist, 2026, 12, 21)), item(at(ist, 2026, 12, 22))))
        assertEquals(0, broken.currentStreak)
    }

    @Test
    fun aSavedResultCountsTheStreakAgainstTheDayItIsReadOn() {
        // Made on 24 Dec; read again on 25, 26 and 27 Dec without the library changing.
        val s = stats(listOf(item(at(ist, 2026, 12, 23)), item(at(ist, 2026, 12, 24))))
        val day = { d: Int -> LocalDate.of(2026, 12, d).toEpochDay() }
        assertEquals(2, s.currentStreakAt(day(24)))
        assertEquals(2, s.currentStreakAt(day(25)))
        assertEquals(0, s.currentStreakAt(day(26)))
        assertEquals(0, s.currentStreakAt(day(20) - 400))
    }

    @Test
    fun theBusiestDayHasTheMostItemsAndTheEarlierDayWinsATie() {
        val s = stats(
            listOf(
                item(at(ist, 2026, 5, 1)), item(at(ist, 2026, 5, 1, 13)), item(at(ist, 2026, 5, 1, 14)),
                item(at(ist, 2026, 6, 1)), item(at(ist, 2026, 6, 1, 13)), item(at(ist, 2026, 6, 1, 14)),
                item(at(ist, 2026, 7, 1)),
            ),
        )
        assertEquals(LocalDate.of(2026, 5, 1).toEpochDay(), s.busiestDay!!.epochDay)
        assertEquals(3, s.busiestDay!!.count)
    }

    @Test
    fun theDayListIsSortedAndKeepsOnlyDatedItems() {
        val s = stats(listOf(item(at(ist, 2026, 5, 3)), item(at(ist, 2026, 5, 1)), item(at(ist, 2026, 5, 2), source = DateSource.MODIFIED), item(0L, DateSource.UNKNOWN)))
        assertEquals(listOf(1, 3).map { LocalDate.of(2026, 5, it).toEpochDay() }, s.days.map { it.epochDay })
    }

    @Test
    fun theTimeOfDayCountsOnlyTimesTheCameraRecorded() {
        val s = stats(
            listOf(
                item(at(ist, 2026, 5, 1, 7, 15)), item(at(ist, 2026, 5, 1, 7, 45)), item(at(ist, 2026, 5, 1, 23, 59)),
                item(at(ist, 2026, 5, 2, 12, 0), source = DateSource.FILENAME), // a name with a date only: noon, not a time
                item(at(ist, 2026, 5, 3, 3, 0), source = DateSource.SET),
            ),
        )
        assertEquals(2, s.hours[7])
        assertEquals(1, s.hours[23])
        assertEquals(1, s.hours[3])
        assertEquals(0, s.hours[12])
        assertEquals(4, s.hours.sum())
    }

    @Test
    fun topFoldersAreBySizeWithTheirNames() {
        val s = stats(
            listOf(
                item(at(ist, 2026, 5, 1), size = 5_000, path = "DCIM/Camera/", bucket = "Camera"),
                item(at(ist, 2026, 5, 2), size = 8_000, path = "Pictures/Diary/", bucket = "Diary"),
                item(at(ist, 2026, 5, 3), size = 1_000, path = "Download/", bucket = "Download"),
                item(at(ist, 2026, 5, 4), size = 2_000, path = "DCIM/Camera/", bucket = "Camera"),
            ),
        )
        assertEquals(listOf("Pictures/Diary/", "DCIM/Camera/", "Download/"), s.folders.map { it.key })
        assertEquals(listOf("Diary", "Camera", "Download"), s.folders.map { it.name })
        assertEquals(7_000L, s.folders[1].bytes)
        assertEquals(2, s.folders[1].count)
    }

    @Test
    fun onlyTheLargestFoldersAreKept() {
        val items = (1..20).map { i -> item(at(ist, 2026, 5, 1), size = i * 1_000L, path = "A/$i/", bucket = "F$i") }
        assertEquals(StatsCompute.FOLDERS, StatsCompute.of(items, ist, now).folders.size)
        assertEquals("A/20/", StatsCompute.of(items, ist, now).folders.first().key)
    }

    @Test
    fun formatsAreCountedByTheirNameAndTheSmallOnesGatherUnderOther() {
        val items = List(5) { item(at(ist, 2026, 5, 1), mime = "image/jpeg") } +
            List(3) { item(at(ist, 2026, 5, 2), mime = "image/heic", name = "a.heic") } +
            List(2) { item(at(ist, 2026, 5, 3), mime = "video/mp4", video = true) } +
            (1..12).map { i -> item(at(ist, 2026, 5, 4), mime = "image/x-fmt$i", name = "a.f$i") }
        val s = stats(items)
        assertEquals("JPEG", s.formats.first().label)
        assertEquals(5, s.formats.first().count)
        assertEquals(StatsCompute.FORMATS + 1, s.formats.size)
        assertEquals("Other", s.formats.last().label)
        assertEquals(items.size, s.formats.sumOf { it.count })
    }

    @Test
    fun camerasAreGroupedByNameAndOnlyDetailsOfTheSameFileCount() {
        val a = item(at(ist, 2026, 5, 1), size = 100)
        val b = item(at(ist, 2026, 5, 2), size = 100)
        val c = item(at(ist, 2026, 5, 3), size = 100)
        val d = item(at(ist, 2026, 5, 4), size = 100)
        val e = item(at(ist, 2026, 5, 5), video = true)
        val details = mapOf(
            a.id to CameraDetail("Google", "Pixel 8", "Pixel 8 back camera 6.9mm f/1.68", a.modifiedSec, a.sizeBytes),
            b.id to CameraDetail("Google", "Pixel 8", "Pixel 8 front camera 2.0mm f/2.2", b.modifiedSec, b.sizeBytes),
            // The file changed since this was read: not counted.
            c.id to CameraDetail("Canon", "EOS R5", null, c.modifiedSec + 1, c.sizeBytes),
            // Read, and there was nothing in it.
            d.id to CameraDetail(null, null, null, d.modifiedSec, d.sizeBytes),
        )
        val s = StatsCompute.of(listOf(a, b, c, d, e), ist, now, details)
        assertEquals(3, s.cameras.read)
        assertEquals(4, s.cameras.eligible)
        assertEquals(listOf("Google Pixel 8" to 2), s.cameras.devices.map { it.name to it.count })
        assertEquals(listOf(1, 1), s.cameras.lenses.map { it.count })
        assertEquals(2, s.cameras.lenses.size)
    }

    @Test
    fun namesThatDifferOnlyInCaseOrSpacingAreOneCamera() {
        val items = (1..3).map { item(at(ist, 2026, 5, it)) }
        val details = items.zip(listOf("samsung" to "SM-S921B", "SAMSUNG" to "SM-S921B", "Samsung " to " SM-S921B")).associate { (i, mm) ->
            i.id to CameraDetail(mm.first, mm.second, null, i.modifiedSec, i.sizeBytes)
        }
        val s = StatsCompute.of(items, ist, now, details)
        assertEquals(1, s.cameras.devices.size)
        assertEquals(3, s.cameras.devices.single().count)
    }

    @Test
    fun theMakerIsNotRepeatedWhenTheModelStartsWithIt() {
        val i = item(at(ist, 2026, 5, 1))
        val s = StatsCompute.of(listOf(i), ist, now, mapOf(i.id to CameraDetail("Canon", "Canon EOS R5", null, i.modifiedSec, i.sizeBytes)))
        assertEquals("Canon EOS R5", s.cameras.devices.single().name)
    }

    @Test
    fun withNoDetailsYetTheCameraPartSaysSoAndCountsWhatCouldBeRead() {
        val s = stats(listOf(item(at(ist, 2026, 5, 1)), item(at(ist, 2026, 5, 2), video = true)))
        assertEquals(0, s.cameras.read)
        assertEquals(1, s.cameras.eligible)
        assertTrue(s.cameras.devices.isEmpty())
    }

    @Test
    fun heatLevelsSplitTheBusyDaysByTheirOwnSpread() {
        val counts = listOf(1, 1, 1, 2, 2, 3, 4, 6, 9, 20)
        val t = HeatLevels.of(counts)
        assertEquals(0, t.level(0))
        assertEquals(1, t.level(1))
        assertEquals(4, t.level(20))
        assertTrue(t.level(3) in 2..3)
        assertTrue("levels never go down as the count goes up", (0..25).map(t::level).zipWithNext().all { (a, b) -> b >= a })
        assertEquals("without data the steps are 1, 2, 3 and more", listOf(0, 1, 2, 3, 4, 4), listOf(0, 1, 2, 3, 4, 9).map(HeatLevels.of(emptyList())::level))
    }

    @Test
    fun theCamerasPartAloneIsTheSameAsTheOneInTheWholeCount() {
        val items = (1..12).map { item(at(ist, 2026, 5, it), mime = if (it % 5 == 0) "image/gif" else "image/jpeg") }
        val details = items.take(7).associate { it.id to CameraDetail("Google", "Pixel ${it.id % 2}", "Lens ${it.id % 3}", it.modifiedSec, it.sizeBytes) }
        assertEquals(StatsCompute.of(items, ist, now, details).cameras, StatsCompute.cameras(items, details))
    }

    @Test
    fun aPhotoDatedAfterTodayIsInTheTotalsAndNowhereByDate() {
        // now is 24 Dec 2026 noon in India. A camera with a wrong clock dated one photo 2031, and one tomorrow.
        val real = listOf(item(at(ist, 2026, 12, 22)), item(at(ist, 2026, 12, 23)), item(at(ist, 2026, 12, 24)))
        val s = stats(real + item(at(ist, 2031, 1, 12)) + item(at(ist, 2026, 12, 25, 1, 0)))
        assertEquals(5, s.totals.count)
        assertEquals("both are left out of the charts by date", 2, s.undated)
        assertEquals(listOf(2026), s.years.map { it.year })
        assertEquals(3, s.days.size)
        assertEquals("one wrong clock does not end the streak", 3, s.currentStreak)
        assertEquals(3, s.longestStreak!!.days)
        assertEquals(3, s.hours.sum())
        assertEquals(LocalDate.of(2026, 12, 22).toEpochDay(), s.busiestDay!!.epochDay)
    }

    @Test
    fun aPhotoLaterTodayThanItIsNowIsStillToday() {
        val s = stats(listOf(item(at(ist, 2026, 12, 24, 23, 30))))
        assertEquals(0, s.undated)
        assertEquals(1, s.currentStreak)
    }

    @Test
    fun theCurrentStreakSkipsDaysAfterToday() {
        val day = { d: Int -> LocalDate.of(2026, 12, d).toEpochDay() }
        val days = listOf(DayStat(day(22), 1), DayStat(day(23), 1), DayStat(day(24), 1), DayStat(day(31), 5))
        assertEquals(3, StatsCompute.currentStreak(days, day(24)))
        assertEquals(Streak(day(22), 3), StatsCompute.currentRun(days, day(24)))
        assertEquals("only days after today", 0, StatsCompute.currentStreak(listOf(DayStat(day(31), 1)), day(24)))
        assertNull(StatsCompute.currentRun(emptyList(), day(24)))
    }

    @Test
    fun aSavedResultWithAFutureDayStillReadsItsStreakRight() {
        val day = { d: Int -> LocalDate.of(2026, 12, d).toEpochDay() }
        val saved = stats(listOf(item(at(ist, 2026, 12, 23)), item(at(ist, 2026, 12, 24)))).copy(days = listOf(DayStat(day(23), 1), DayStat(day(24), 1), DayStat(day(30), 1)))
        assertEquals(2, saved.currentStreakAt(day(24)))
        assertEquals(Streak(day(23), 2), saved.currentRunAt(day(24)))
    }
}
