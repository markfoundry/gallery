package com.markfoundry.gallery.ui.freeup

import com.markfoundry.gallery.freeup.FreeUpState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreedListTest {
    private val day = 24L * 60 * 60 * 1000
    private val jan15 = 1_800_000_000_000L

    @Test
    fun theFreedItemsAreGroupedByMonthNewestFirst() {
        val items = listOf(
            record(1, size = 1_000_000, freedAt = jan15 - 40 * day),
            record(2, size = 2_000_000, freedAt = jan15),
            record(3, size = 3_000_000, freedAt = jan15 - day),
        )
        val months = FreedList.months(items, UTC, US)
        assertEquals(listOf("January 2027", "December 2026"), months.map { it.title })
        assertEquals("2 items, 5.0 MB", months[0].line)
        assertEquals("1 item, 1.0 MB", months[1].line)
        assertEquals(listOf("IMG_2.jpg", "IMG_3.jpg"), months[0].rows.map { it.name })
        assertEquals("2.0 MB, noticed gone on 15 Jan", months[0].rows[0].detail)
    }

    @Test
    fun aListWithNothingFreedHasNoMonths() {
        assertEquals(emptyList<FreedMonth>(), FreedList.months(emptyList(), UTC, US))
    }

    @Test
    fun sameMonthOfAnotherYearIsAnotherGroup() {
        val a = record(1, freedAt = jan15)
        val b = record(2, freedAt = jan15 - 365 * day)
        assertEquals(2, FreedList.months(listOf(a, b), UTC, US).size)
        assertTrue(FreedList.months(listOf(a, b), UTC, US).map { it.title }.containsAll(listOf("January 2027", "January 2026")))
    }

    @Test
    fun onlyTheRecordsGivenAreListed() {
        // The engine hands over freed records only; the list does not look at anything else.
        assertEquals(FreeUpState.FREED, record(1).state)
        assertEquals(1, FreedList.months(listOf(record(1)), UTC, US).sumOf { it.rows.size })
    }

    @Test
    fun theDaysTheirCopiesWereCheckedAreTheFirstAndTheLastThatSayAnything() {
        val items = listOf(record(1, verifiedAt = 1_799_000_000_000L), record(2, verifiedAt = 0), record(3, verifiedAt = 1_800_000_000_000L), record(4, verifiedAt = 1_799_500_000_000L))
        assertEquals(1_799_000_000_000L..1_800_000_000_000L, FreedList.checked(items))
        assertNull("records with no check say nothing", FreedList.checked(listOf(record(1), record(2))))
        assertNull(FreedList.checked(emptyList()))
    }

    private fun everyLine(s: FreedSection) = listOf(s.title, s.line, s.onlyCopy, s.howToGetBack)

    @Test
    fun photosFreedAgainstAnotherDriveNeverNameTheBackupDriveAsTheirOnlyCopy() {
        val here = record(1, size = 1_000, verifiedAt = 1_799_000_000_000L)
        val before = record(2, size = 2_000, target = "saf:old", stamp = "vol:old", verifiedAt = 1_700_000_000_000L)
        val page = FreedList.page(listOf(before, here), destination(), DRIVE, UTC, US)
        assertEquals(2, page.sections.size)
        val (now, old) = page.sections
        assertTrue(now.current)
        assertTrue("the current drive is named: ${now.onlyCopy}", now.onlyCopy.contains(DRIVE) && now.howToGetBack.contains(DRIVE) && now.title.contains(DRIVE))
        assertFalse(old.current)
        everyLine(old).forEach { assertFalse("another drive's photos name $DRIVE: $it", it.contains(DRIVE)) }
        assertTrue(old.onlyCopy.contains("the drive they were backed up to"))
        assertTrue(old.howToGetBack.contains("the drive they were backed up to"))
        assertEquals("the days each drive's copies were checked, not the other's", true, now.onlyCopy.contains("3 Jan 2027") && old.onlyCopy.contains("Nov 2023"))
        assertEquals(listOf("IMG_1.jpg"), now.months.flatMap { m -> m.rows.map { it.name } })
        assertEquals(listOf("IMG_2.jpg"), old.months.flatMap { m -> m.rows.map { it.name } })
        assertEquals("2 items, 3.0 KB, left this phone.", page.headline)
    }

    @Test
    fun theSameFolderOnAnotherVolumeIsAnotherDrive() {
        // A card swapped for another one at the same folder: the target is the same, the volume is not.
        val page = FreedList.page(listOf(record(1), record(2, stamp = "vol:other")), destination(), DRIVE, UTC, US)
        assertEquals(listOf(true, false), page.sections.map { it.current })
        assertFalse(everyLine(page.sections[1]).any { it.contains(DRIVE) })
    }

    @Test
    fun withNoBackupDriveSetNoSectionNamesOne() {
        val page = FreedList.page(listOf(record(1), record(2, target = "saf:old", stamp = "vol:old")), null, DRIVE, UTC, US)
        assertEquals(listOf(false, false), page.sections.map { it.current })
        page.sections.forEach { s -> everyLine(s).forEach { assertFalse(it.contains(DRIVE)) } }
    }

    @Test
    fun oneDriveIsOneSectionWithItsNameAndItsMonths() {
        val page = FreedList.page(listOf(record(1), record(2, freedAt = jan15 - 40 * day)), destination(), DRIVE, UTC, US)
        assertEquals(1, page.sections.size)
        assertEquals(listOf("January 2027", "December 2026"), page.sections[0].months.map { it.title })
        assertTrue(FreedList.page(emptyList(), destination(), DRIVE, UTC, US).sections.isEmpty())
    }

    @Test
    fun aCheckStretchOverNewYearSaysItsYears() {
        val text = FreeUpText.freedOnlyCopy(DRIVE, 1_797_000_000_000L..1_799_000_000_000L, UTC, US)
        assertEquals("Their only copy is the one on Backup SSD, checked between 11 Dec 2026 and 3 Jan 2027. Keep it safe.", text)
    }
}
