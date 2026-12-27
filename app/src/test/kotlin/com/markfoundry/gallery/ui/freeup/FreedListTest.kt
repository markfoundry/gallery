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
    fun eachSectionIsNamedByTheDriveItsOwnRecordsWereBackedUpToNotByTheDriveNow() {
        val a = record(1, destName = "Old card")
        val b = record(2, target = "saf:old", stamp = "vol:old", destName = "Work SSD")
        val (now, old) = FreedList.page(listOf(a, b), destination(), DRIVE, UTC, US).sections
        assertEquals("On Old card", now.title)
        assertTrue(now.onlyCopy.contains("Old card") && now.howToGetBack.contains("Old card"))
        assertEquals("On Work SSD", old.title)
        assertTrue(old.onlyCopy.contains("Work SSD") && old.howToGetBack.contains("Work SSD"))
        (everyLine(now) + everyLine(old)).forEach { assertFalse("a record's own name, never today's: $it", it.contains(DRIVE)) }
    }

    @Test
    fun theLatestNameInASectionWinsAndABlankOneNeverHidesIt() {
        val older = record(1, freedAt = jan15 - 40 * day, destName = "Card")
        val newer = record(2, freedAt = jan15, destName = "Card 2")
        val blank = record(3, freedAt = jan15 + day)
        assertEquals("On Card 2", FreedList.page(listOf(older, newer, blank), destination(), DRIVE, UTC, US).sections.single().title)
    }

    @Test
    fun recordsThatCarryNoNameAreNamedOnlyForTheDriveThatIsTheBackupDriveNowOtherwiseNeutral() {
        val page = FreedList.page(listOf(record(1), record(2, target = "saf:old", stamp = "vol:old")), destination(), DRIVE, UTC, US)
        assertEquals("On $DRIVE", page.sections[0].title)
        assertEquals("On the drive they were backed up to", page.sections[1].title)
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

    @Test
    fun everyRowShowsWhereItsCopyIsAndWhereToOpenTheDriveAtThatFolder() {
        val here = record(1).copy(destPath = "2026/12/IMG_1.jpg")
        val old = record(2, target = "saf:content://old/tree/x", stamp = "vol:old").copy(destPath = "IMG_2.jpg")
        val page = FreedList.page(listOf(here, old), destination(), DRIVE, UTC, US)
        val (now, before) = page.sections
        val row = now.months.single().rows.single()
        assertEquals("Copy: 2026/12/IMG_1.jpg", row.copy)
        assertEquals(FreedOpen("tree", "2026/12", "Open Backup SSD"), row.open)
        val other = before.months.single().rows.single()
        assertEquals("Copy: IMG_2.jpg", other.copy)
        assertEquals("a copy at the root of its drive opens the drive", FreedOpen("content://old/tree/x", "", "Open the drive"), other.open)
        assertFalse("the other drive's row never names the backup drive", other.open!!.label.contains(DRIVE))
    }

    @Test
    fun aTargetThatCannotBeOpenedFromHereHasNoOpenButStillShowsItsCopy() {
        val r = record(1, target = "bucket:photos").copy(destPath = "2026/IMG_1.jpg")
        val row = FreedList.months(listOf(r), UTC, US).single().rows.single()
        assertNull(row.open)
        assertEquals("Copy: 2026/IMG_1.jpg", row.copy)
        assertEquals("", FreedList.months(listOf(r.copy(destPath = "")), UTC, US).single().rows.single().copy)
    }

    @Test
    fun theScreenNeverSaysAPhotoCanBePutBackFromItsCopyAndSaysWhatACopyDoesNotBring() {
        val page = FreedList.page(listOf(record(1), record(2, target = "saf:old", stamp = "vol:old")), destination(), DRIVE, UTC, US)
        val said = (listOf(page.headline, page.whatIsLost) + page.sections.flatMap { listOf(it.title, it.line, it.onlyCopy, it.howToGetBack) }).joinToString(" ")
        assertFalse(said, Regex("""\b(restores?|restored|brings? it back|put back from)\b""", RegexOption.IGNORE_CASE).containsMatchIn(said.replace("Restore in Trash", "").replace("is not restored", "")))
        assertTrue(page.whatIsLost.contains("a new item"))
        assertTrue(page.whatIsLost.contains("not in its old folder or albums"))
        assertTrue(page.whatIsLost.contains("no tags") && page.whatIsLost.contains("not a favorite") && page.whatIsLost.contains("not restored"))
    }
}
