package com.markfoundry.gallery.convert

import com.markfoundry.gallery.ui.viewer.convert.SingleSheetText
import org.junit.Assert.assertEquals
import org.junit.Test

class SingleTextTest {
    private fun tally(
        converted: Int = 1,
        before: Long = 3_100_000,
        after: Long = 1_400_000,
        name: String? = "IMG_1.heic",
        stays: Map<SkipReason, Int> = emptyMap(),
        declined: Int = 0,
        fate: JpgFate = JpgFate.KEEP,
    ) = SingleText.ConvertTally(converted, before, after, name, stays, declined, fate)

    @Test
    fun onePhotoSaysBothSizesAndTheNewName() {
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic", SingleText.convertResult(tally()))
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic", SingleText.convertResult(tally(fate = JpgFate.TRASH)))
    }

    @Test
    fun aDeclinedTrashSaysTheJpgStayed() {
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic. The JPG stayed.", SingleText.convertResult(tally(fate = JpgFate.TRASH, declined = 1)))
        assertEquals(
            "2 photos, 6.2 MB to 2.8 MB. The JPGs stayed.",
            SingleText.convertResult(tally(converted = 2, before = 6_200_000, after = 2_800_000, name = null, fate = JpgFate.TRASH, declined = 2)),
        )
    }

    @Test
    fun aPhotoThatStaysTellsWhyInTheWordsOfThatReason() {
        val one = tally(converted = 0, before = 0, after = 0, name = null, stays = mapOf(SkipReason.TOO_LITTLE_GAIN to 1))
        assertEquals("This photo would not get smaller, so it stays a JPG.", SingleText.convertResult(one))
        val oneBlock = tally(converted = 0, before = 0, after = 0, name = null, stays = mapOf(SkipReason.HEIC_EXISTS to 1))
        assertEquals("A HEIC with this name is already in the folder.", SingleText.convertResult(oneBlock))
    }

    @Test
    fun severalPhotosAddUpAndNameWhatStayed() {
        val t = tally(converted = 5, before = 12_400_000, after = 5_000_000, name = null, stays = mapOf(SkipReason.MOTION_PHOTO to 2, SkipReason.HEIC_EXISTS to 1))
        assertEquals("5 photos, 12 MB to 5.0 MB. 3 stayed: 2 Motion Photos, 1 already has a HEIC.", SingleText.convertResult(t))
        val none = tally(converted = 0, before = 0, after = 0, name = null, stays = mapOf(SkipReason.MOTION_PHOTO to 2, SkipReason.HEIC_EXISTS to 1))
        assertEquals("Nothing was converted. 3 stayed: 2 Motion Photos, 1 already has a HEIC.", SingleText.convertResult(none))
    }

    @Test
    fun compressSaysTheSizesOrWhyNothingWasSaved() {
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1_compressed.jpg", SingleText.compressResult(1, 3_100_000, 1_400_000, "IMG_1_compressed.jpg", 0))
        assertEquals("3.1 MB to 1.4 MB", SingleText.compressResult(1, 3_100_000, 1_400_000, null, 0))
        assertEquals(SingleSize.NOT_SMALLER_COMPRESS, SingleText.compressResult(0, 0, 0, null, 1))
        assertEquals("3 photos, 9.0 MB to 4.0 MB. 1 would not get smaller.", SingleText.compressResult(3, 9_000_000, 4_000_000, null, 1))
        assertEquals("Nothing was saved. 4 would not get smaller.", SingleText.compressResult(0, 0, 0, null, 4))
    }

    @Test
    fun progressLines() {
        assertEquals("Converting...", SingleText.progress(SingleText.Kind.CONVERT, 0, 1))
        assertEquals("Converting 3 of 8", SingleText.progress(SingleText.Kind.CONVERT, 3, 8))
        assertEquals("Compressing 1 of 4", SingleText.progress(SingleText.Kind.COMPRESS, 1, 4))
    }

    @Test
    fun theSheetCountsOnePhotoInTheSingular() {
        assertEquals("1 photo: Odd size.", SingleSheetText.counted(1, "Odd size."))
        assertEquals("3 photos: Odd size.", SingleSheetText.counted(3, "Odd size."))
    }
}
