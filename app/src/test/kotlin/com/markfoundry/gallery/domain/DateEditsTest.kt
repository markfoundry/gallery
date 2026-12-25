package com.markfoundry.gallery.domain

import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.testItem
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The arithmetic of "Change date and time" (design 5.10, 5.6), in fixed zones. */
class DateEditsTest {
    private val newYork = ZoneId.of("America/New_York")
    private val london = ZoneId.of("Europe/London")
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val la = ZoneId.of("America/Los_Angeles")
    private val kiritimati = ZoneId.of("Pacific/Kiritimati") // UTC+14: its date is a day ahead of UTC most of the day
    private val now = LocalDateTime.of(2026, 12, 25, 12, 0).atZone(kolkata).toInstant().toEpochMilli()

    private fun at(zone: ZoneId, y: Int, mo: Int, d: Int, h: Int = 0, mi: Int = 0, s: Int = 0) =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toInstant().toEpochMilli()

    private fun local(ms: Long, zone: ZoneId): ZonedDateTime = java.time.Instant.ofEpochMilli(ms).atZone(zone)

    @Test
    fun thePickerShowsTheLocalDayAndComposingItBackGivesTheSameInstant() {
        for (zone in listOf(la, kolkata, kiritimati, ZoneId.of("UTC"), newYork)) {
            for (ms in listOf(at(zone, 2024, 2, 29, 23, 59, 41), at(zone, 2026, 1, 1, 0, 0, 7), at(zone, 1975, 6, 1, 12, 30))) {
                val day = DateEdits.pickerDay(ms, zone)
                assertEquals("$zone", local(ms, zone).toLocalDate(), DateEdits.dayOf(day))
                val (h, m) = DateEdits.clock(ms, zone)
                assertEquals("$zone", ms, DateEdits.compose(day, h, m, keepFrom = ms, zone = zone))
            }
        }
    }

    @Test
    fun aLateEveningInKiritimatiIsTheNextDayInUtcAndThePickerShowsTheLocalOne() {
        val ms = at(kiritimati, 2026, 12, 25, 10, 0)
        assertEquals(LocalDate.of(2026, 12, 24), local(ms, ZoneId.of("UTC")).toLocalDate())
        assertEquals(LocalDate.of(2026, 12, 25), DateEdits.dayOf(DateEdits.pickerDay(ms, kiritimati)))
        val chosen = DateEdits.compose(LocalDate.of(2026, 12, 25).toEpochDay() * 86_400_000L, 9, 15, keepFrom = 0, zone = kiritimati)
        assertEquals(LocalDateTime.of(2026, 12, 25, 9, 15), local(chosen, kiritimati).toLocalDateTime())
    }

    @Test
    fun aNewTimeKeepsTheSecondsOfTheOldOneSoABurstKeepsItsOrder() {
        val ms = at(kolkata, 2024, 5, 1, 10, 20, 33) + 450
        val changed = DateEdits.compose(LocalDate.of(2023, 1, 9).toEpochDay() * 86_400_000L, 18, 42, keepFrom = ms, zone = kolkata)
        assertEquals(at(kolkata, 2023, 1, 9, 18, 42, 33) + 450, changed)
        assertEquals("no old date: on the minute", at(kolkata, 2023, 1, 9, 18, 42), DateEdits.compose(LocalDate.of(2023, 1, 9).toEpochDay() * 86_400_000L, 18, 42, keepFrom = 0, zone = kolkata))
    }

    @Test
    fun aTimeInTheSpringGapMovesForwardAndOneInTheAutumnOverlapTakesTheEarlierOffset() {
        val gapDay = LocalDate.of(2026, 3, 8).toEpochDay() * 86_400_000L
        assertEquals(LocalDateTime.of(2026, 3, 8, 3, 30), local(DateEdits.compose(gapDay, 2, 30, 0, newYork), newYork).toLocalDateTime())
        val overlapDay = LocalDate.of(2026, 11, 1).toEpochDay() * 86_400_000L
        val overlap = local(DateEdits.compose(overlapDay, 1, 30, 0, newYork), newYork)
        assertEquals(LocalDateTime.of(2026, 11, 1, 1, 30), overlap.toLocalDateTime())
        assertEquals(-4 * 3600, overlap.offset.totalSeconds)
    }

    @Test
    fun shiftingByDaysKeepsTheTimeOfDayAcrossDaylightSaving() {
        val before = at(newYork, 2026, 3, 7, 10, 0)
        val next = DateEdits.shift(before, days = 1, hours = 0, zone = newYork)
        assertEquals(LocalDateTime.of(2026, 3, 8, 10, 0), local(next, newYork).toLocalDateTime())
        assertEquals(23 * 3_600_000L, next - before)
        val autumn = at(newYork, 2026, 10, 31, 10, 0)
        val after = DateEdits.shift(autumn, days = 1, hours = 0, zone = newYork)
        assertEquals(LocalDateTime.of(2026, 11, 1, 10, 0), local(after, newYork).toLocalDateTime())
        assertEquals(25 * 3_600_000L, after - autumn)
        val uk = DateEdits.shift(at(london, 2026, 3, 28, 12, 0), days = 1, hours = 0, zone = london)
        assertEquals(LocalDateTime.of(2026, 3, 29, 12, 0), local(uk, london).toLocalDateTime())
        assertEquals("back over the change too", at(newYork, 2026, 3, 7, 10, 0), DateEdits.shift(next, days = -1, hours = 0, zone = newYork))
    }

    @Test
    fun shiftingByHoursIsExactTime() {
        val beforeGap = at(newYork, 2026, 3, 8, 1, 30)
        val shifted = DateEdits.shift(beforeGap, days = 0, hours = 1, zone = newYork)
        assertEquals(3_600_000L, shifted - beforeGap)
        assertEquals(LocalDateTime.of(2026, 3, 8, 3, 30), local(shifted, newYork).toLocalDateTime())
        val firstHalfPastOne = at(newYork, 2026, 11, 1, 1, 30) // EDT, the first of the two
        val again = local(DateEdits.shift(firstHalfPastOne, days = 0, hours = 1, zone = newYork), newYork)
        assertEquals(LocalDateTime.of(2026, 11, 1, 1, 30), again.toLocalDateTime())
        assertEquals(-5 * 3600, again.offset.totalSeconds)
    }

    @Test
    fun shiftingCrossesMonthsYearsAndLeapDays() {
        fun shifted(ms: Long, days: Int, hours: Int) = local(DateEdits.shift(ms, days, hours, kolkata), kolkata).toLocalDateTime()
        assertEquals(LocalDateTime.of(2026, 2, 1, 12, 0), shifted(at(kolkata, 2026, 1, 31, 12, 0), 1, 0))
        assertEquals(LocalDateTime.of(2026, 1, 1, 1, 0), shifted(at(kolkata, 2025, 12, 31, 23, 0), 0, 2))
        assertEquals(LocalDateTime.of(2024, 2, 29, 9, 0), shifted(at(kolkata, 2024, 2, 28, 9, 0), 1, 0))
        assertEquals(LocalDateTime.of(2026, 2, 28, 23, 30), shifted(at(kolkata, 2026, 3, 1, 0, 30), 0, -1))
        assertEquals(LocalDateTime.of(2025, 12, 24, 16, 42), shifted(at(kolkata, 2026, 12, 24, 18, 42), -365, -2))
    }

    @Test
    fun setAllGivesEveryItemTheDateAndKeepsEachItsSeconds() {
        val a = testItem(1, takenMs = at(kolkata, 2024, 5, 1, 10, 20, 33))
        val b = testItem(2, takenMs = 0)
        val day = LocalDate.of(2019, 7, 14).toEpochDay() * 86_400_000L
        val plan = DateEdits.setAll(listOf(a, b), day, 18, 42, now, kolkata)
        assertEquals(0, plan.skipped)
        assertEquals(listOf(at(kolkata, 2019, 7, 14, 18, 42, 33), at(kolkata, 2019, 7, 14, 18, 42)), plan.dates.map { it.second })
        val future = DateEdits.setAll(listOf(a), DateEdits.pickerDay(now, kolkata) + 3 * 86_400_000L, 9, 0, now, kolkata)
        assertEquals(1, future.skipped)
        assertTrue(future.dates.isEmpty())
    }

    @Test
    fun shiftSkipsItemsWithNoDateAndResultsOutsideTheAllowedRange() {
        val dated = testItem(1, takenMs = at(kolkata, 2024, 5, 1, 10, 0))
        val undated = testItem(2, takenMs = 0)
        val recent = testItem(3, takenMs = now - 3_600_000L)
        val plan = DateEdits.shiftAll(listOf(dated, undated, recent), days = 2, hours = 0, nowMs = now, zone = kolkata)
        assertEquals(listOf(1L), plan.dates.map { it.first.id })
        assertEquals(at(kolkata, 2024, 5, 3, 10, 0), plan.dates.single().second)
        assertEquals(2, plan.skipped)
        val unknown = testItem(4, takenMs = 1_600_000_000_000L).copy(dateSource = DateSource.UNKNOWN)
        assertEquals(1, DateEdits.shiftAll(listOf(unknown), 1, 0, now, kolkata).skipped)
        assertEquals("nothing to do", 0, DateEdits.shiftAll(listOf(dated), 0, 0, now, kolkata).dates.size)
    }

    @Test
    fun aShiftStartsFromTheExifDateWhenItWasReadAndElseKeepsAnEstimateFlagged() {
        // Review 1225b, P2 5: right after a first build these still show the copy time (MODIFIED).
        val copied = at(kolkata, 2026, 12, 20, 9, 0)
        val camera = at(kolkata, 2026, 11, 3, 18, 30, 12)
        val withExif = testItem(1, takenMs = copied).copy(dateSource = DateSource.MODIFIED)
        val screenshot = testItem(2, takenMs = copied).copy(dateSource = DateSource.MODIFIED)
        val named = testItem(3, takenMs = copied).copy(dateSource = DateSource.FILENAME)
        val real = testItem(4, takenMs = copied)
        val noDateShown = testItem(5, takenMs = 0)
        val plan = DateEdits.shiftAll(listOf(withExif, screenshot, named, real, noDateShown), 0, 2, now, kolkata, real = mapOf(1L to camera, 5L to camera))
        val byId = plan.dates.associate { it.first.id to it.second }
        assertEquals(camera + 7_200_000L, byId[1L])
        assertEquals(copied + 7_200_000L, byId[2L])
        assertEquals("no date shown, but EXIF had one", camera + 7_200_000L, byId[5L])
        assertEquals(0, plan.skipped)
        assertEquals("shifted from a guess: still shown as one", setOf(2L, 3L), plan.estimated)
        // Shifting an estimate again keeps it one; a set date stays a set date.
        val again = DateEdits.shiftAll(listOf(screenshot.copy(dateSource = DateSource.SET_ESTIMATE), real.copy(dateSource = DateSource.SET)), 1, 0, now, kolkata)
        assertEquals(setOf(2L), again.estimated)
    }

    @Test
    fun onlyPhotosWhoseExifTheLibraryHasNotUsedYetAreReadFirst() {
        val base = testItem(1, takenMs = now - 86_400_000L)
        for (s in listOf(DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN)) assertTrue(s.name, DateEdits.needsRealDate(base.copy(dateSource = s)))
        for (s in listOf(DateSource.TAKEN, DateSource.FILENAME, DateSource.SET, DateSource.SET_ESTIMATE)) assertFalse(s.name, DateEdits.needsRealDate(base.copy(dateSource = s)))
        assertFalse("video", DateEdits.needsRealDate(base.copy(dateSource = DateSource.MODIFIED, isVideo = true, mime = "video/mp4")))
        assertFalse("GIF has no capture date", DateEdits.needsRealDate(base.copy(dateSource = DateSource.MODIFIED, mime = "image/gif")))
    }

    @Test
    fun setAllKeepsTheSecondsOfTheExifDateWhenItWasRead() {
        val copied = at(kolkata, 2026, 12, 20, 9, 0, 0)
        val camera = at(kolkata, 2026, 11, 3, 18, 30, 12)
        val item = testItem(1, takenMs = copied).copy(dateSource = DateSource.MODIFIED)
        val day = LocalDate.of(2019, 7, 14).toEpochDay() * 86_400_000L
        val plan = DateEdits.setAll(listOf(item), day, 18, 42, now, kolkata, real = mapOf(1L to camera))
        assertEquals(at(kolkata, 2019, 7, 14, 18, 42, 12), plan.dates.single().second)
        assertTrue("a picked time is the user's own", plan.estimated.isEmpty())
    }

    @Test
    fun thePickerOffersDaysFromThe2ndOfJanuary1970ToToday() {
        val today = DateEdits.pickerDay(now, kolkata)
        assertTrue(DateEdits.isSelectableDay(today, now, kolkata))
        assertFalse(DateEdits.isSelectableDay(today + 86_400_000L, now, kolkata))
        assertTrue(DateEdits.isSelectableDay(86_400_000L, now, kolkata))
        assertFalse(DateEdits.isSelectableDay(0, now, kolkata))
        // The earliest day still gives a positive time in the zone furthest ahead of UTC.
        assertTrue(DateEdits.compose(86_400_000L, 0, 0, 0, kiritimati) > 0)
        assertEquals(1970..2026, DateEdits.years(now, kolkata))
    }
}
