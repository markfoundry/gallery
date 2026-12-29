package com.markfoundry.gallery.ui.tags

import com.markfoundry.gallery.domain.Holds
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagTextTest {
    private val uk = Locale.UK

    @Test
    fun countsReadAsPhotos() {
        assertEquals("No photos", TagText.photos(0, uk))
        assertEquals("1 photo", TagText.photos(1, uk))
        assertEquals("1,204 photos", TagText.photos(1204, uk))
    }

    @Test
    fun theTwoTargetsOfATagChipAreNamedForTalkBack() {
        assertEquals("Tag Goa", TagText.tagLabel("Goa"))
        assertEquals("Remove tag Goa", TagText.removeLabel("Goa"))
        assertEquals("Open photos", TagText.OPEN_PHOTOS)
        assertEquals("Tag “Goa” removed", TagText.removedFromPhoto("Goa"))
    }

    @Test
    fun theLibraryCardSaysHowManyTags() {
        assertEquals("No tags yet", TagText.libraryStatus(0, uk))
        assertEquals("1 tag", TagText.libraryStatus(1, uk))
        assertEquals("12 tags", TagText.libraryStatus(12, uk))
    }

    @Test
    fun theSheetTitleCountsWhatIsTagged() {
        assertEquals("1 item", TagText.sheetCount(1, uk))
        assertEquals("12 items", TagText.sheetCount(12, uk))
    }

    @Test
    fun aRowSaysWhetherAllSomeOrNoneHaveTheTag() {
        assertNull(TagText.holdsLine(Holds.NONE, many = true))
        assertEquals("On some of these photos", TagText.holdsLine(Holds.SOME, many = true))
        assertEquals("On all of these photos", TagText.holdsLine(Holds.ALL, many = true))
        // One photo needs no such line: the check says it.
        assertNull(TagText.holdsLine(Holds.ALL, many = false))
        assertEquals("on all", TagText.holdsState(Holds.ALL))
        assertEquals("on some", TagText.holdsState(Holds.SOME))
        assertEquals("off", TagText.holdsState(Holds.NONE))
    }

    @Test
    fun ratingAndLabelsAreSpokenPlainly() {
        assertEquals("Not rated", TagText.ratingSpoken(0))
        assertEquals("Rated 1 star", TagText.ratingSpoken(1))
        assertEquals("Rated 4 stars", TagText.ratingSpoken(4))
        assertEquals("1 star", TagText.starLabel(1))
        assertEquals("5 stars", TagText.starLabel(5))
        assertEquals("Label: Red", TagText.labelSpoken(1))
        assertEquals("No label", TagText.labelSpoken(0))
        assertEquals("Mixed", TagText.MIXED)
    }

    @Test
    fun theDialogsNameTheTagAndPromiseThePhotosStay() {
        assertEquals("Delete “beach”?", TagText.deleteTitle("beach"))
        assertTrue(TagText.deleteBody(3, uk).contains("3 photos"))
        assertTrue(TagText.deleteBody(3, uk).contains("stay"))
        assertEquals("Merge “beach” into “sea”?", TagText.mergeTitle("beach", "sea"))
        assertTrue(TagText.mergeBody("beach", "sea").contains("“sea”"))
        assertEquals("Create “road trip”", TagText.createRow("road trip"))
    }
}
