package com.markfoundry.gallery.convert

import com.markfoundry.gallery.settings.SaveEditMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleSizeTest {
    @Test
    fun theEstimateReadsLikeTheOwnersExample() {
        assertEquals("about 3.1 MB to 1.4 MB", SingleSize.estimate(3_100_000, 1_400_000))
        assertEquals("about 980 KB to 410 KB", SingleSize.estimate(980_000, 410_000))
    }

    @Test
    fun aHeicMustBeAtLeastTenPercentSmallerOrThePhotoStaysAJpg() {
        val smaller = SingleSize.convertVerdict(jpgBytes = 3_000_000, heicBytes = 1_400_000) as SingleSize.Verdict.Smaller
        assertEquals(1_600_000L, smaller.saved)
        assertEquals(53, smaller.percent)
        // Exactly 90 % is allowed (the bulk rule: more than 90 % is not), one byte more is not.
        assertTrue(SingleSize.convertVerdict(3_000_000, 2_700_000) is SingleSize.Verdict.Smaller)
        assertTrue(SingleSize.convertVerdict(3_000_000, 2_700_001) is SingleSize.Verdict.NotSmaller)
        assertTrue(SingleSize.convertVerdict(3_000_000, 3_500_000) is SingleSize.Verdict.NotSmaller)
        assertEquals("This photo would not get smaller, so it stays a JPG.", SingleSize.NOT_SMALLER_CONVERT)
    }

    @Test
    fun aCompressedFileIsNeverBigger() {
        assertTrue(SingleSize.compressVerdict(3_000_000, 2_999_999) is SingleSize.Verdict.Smaller)
        assertTrue(SingleSize.compressVerdict(3_000_000, 3_000_000) is SingleSize.Verdict.NotSmaller)
        assertTrue(SingleSize.compressVerdict(3_000_000, 4_000_000) is SingleSize.Verdict.NotSmaller)
        assertEquals(0, (SingleSize.compressVerdict(1_000_000, 999_999) as SingleSize.Verdict.Smaller).percent)
        assertEquals(1, (SingleSize.compressVerdict(1_000_000, 990_000) as SingleSize.Verdict.Smaller).percent)
    }

    @Test
    fun theResultLineNamesBothSizesAndTheNewFile() {
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic", SingleSize.result(3_100_000, 1_400_000, "IMG_1.heic"))
        assertEquals("3.1 MB to 1.4 MB", SingleSize.result(3_100_000, 1_400_000, null))
    }

    @Test
    fun severalPhotosAddUp() {
        assertEquals("5 photos, 12 MB to 5.0 MB", SingleSize.total(5, 12_400_000, 5_000_000))
        assertEquals("1 photo, 12 MB to 5.0 MB", SingleSize.total(1, 12_400_000, 5_000_000))
    }

    @Test
    fun theHeicNeedsRoomForItselfAndAMargin() {
        assertFalse(SingleSize.hasRoom(freeBytes = 10_000_000, needBytes = 9_000_000))
        assertTrue(SingleSize.hasRoom(freeBytes = 100_000_000, needBytes = 9_000_000))
        assertTrue(SingleSize.hasRoom(freeBytes = 59_000_000, needBytes = 9_000_000))
        assertFalse(SingleSize.hasRoom(freeBytes = 58_999_999, needBytes = 9_000_000))
    }

    @Test
    fun theRunAsksForTheSameRoomAsTheSheetShows() {
        // The bulk loop keeps its own 500 MB free besides each JPG: a single photo is told the free space plus the difference,
        // so the loop refuses exactly when the sheet's check would have. Before, the sheet said yes and the run said "Android didn't take the HEIC".
        val jpg = 3_100_000L
        for (free in listOf(0L, 40_000_000L, 52_000_000L, 53_099_999L, 53_100_000L, 60_000_000L, 600_000_000L, 5_000_000_000L)) {
            val runRefuses = SingleSize.runFree(free) < jpg + SpaceEstimate.FREE_MARGIN
            assertEquals("free=$free", !SingleSize.hasRoom(free, jpg), runRefuses)
        }
        assertEquals(60_000_000L + SpaceEstimate.FREE_MARGIN - SingleSize.FREE_MARGIN, SingleSize.runFree(60_000_000))
        assertTrue(SingleSize.NO_ROOM.contains("free space"))
    }

    @Test
    fun saveChoiceFollowsTheEditorsSetting() {
        // Ask: both, a copy first. Copy: a copy only. Replace: both with replace first, unless the photo cannot be replaced.
        assertEquals(CompressPlan.SaveChoice(CompressSave.COPY, replaceAllowed = true, replaceReason = null), CompressPlan.saveChoice(SaveEditMode.ASK, null))
        assertEquals(CompressPlan.SaveChoice(CompressSave.COPY, replaceAllowed = false, replaceReason = null), CompressPlan.saveChoice(SaveEditMode.COPY, null))
        assertEquals(CompressPlan.SaveChoice(CompressSave.REPLACE, replaceAllowed = true, replaceReason = null), CompressPlan.saveChoice(SaveEditMode.REPLACE, null))
        val blocked = CompressPlan.saveChoice(SaveEditMode.REPLACE, com.markfoundry.gallery.edit.ReplaceBlock.ULTRA_HDR)
        assertEquals(CompressSave.COPY, blocked.start)
        assertFalse(blocked.replaceAllowed)
        assertEquals(com.markfoundry.gallery.edit.ReplaceBlock.ULTRA_HDR.text, blocked.replaceReason)
        assertNull(CompressPlan.saveChoice(SaveEditMode.ASK, null).replaceReason)
    }
}
