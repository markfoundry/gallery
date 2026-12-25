package com.markfoundry.gallery.convert

import com.markfoundry.gallery.ui.viewer.convert.SingleSheetText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleTextTest {
    private fun tally(
        converted: Int = 1,
        before: Long = 3_100_000,
        after: Long = 1_400_000,
        name: String? = "IMG_1.heic",
        stays: Map<SkipReason, Int> = emptyMap(),
        fate: JpgFate = JpgFate.KEEP,
        trashed: Int = 0,
        declined: Int = 0,
        pending: Int = 0,
        stuck: Int = 0,
        cancelled: Boolean = false,
        noSpace: Boolean = false,
        notReady: Boolean = false,
    ) = SingleText.ConvertTally(converted, before, after, name, stays, fate, trashed, declined, pending, stuck, cancelled, noSpace, notReady)

    private fun nothing(stays: Map<SkipReason, Int> = emptyMap(), cancelled: Boolean = false, noSpace: Boolean = false, notReady: Boolean = false, fate: JpgFate = JpgFate.KEEP) =
        tally(converted = 0, before = 0, after = 0, name = null, stays = stays, fate = fate, cancelled = cancelled, noSpace = noSpace, notReady = notReady)

    @Test
    fun onePhotoSaysBothSizesAndTheNewName() {
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic", SingleText.convertResult(tally()))
    }

    @Test
    fun aTrashSuccessSaysTheJpgIsInTrash() {
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic. The JPG is in Trash.", SingleText.convertResult(tally(fate = JpgFate.TRASH, trashed = 1)))
        assertEquals(
            "2 photos, 6.2 MB to 2.8 MB. The JPGs are in Trash.",
            SingleText.convertResult(tally(converted = 2, before = 6_200_000, after = 2_800_000, name = null, fate = JpgFate.TRASH, trashed = 2)),
        )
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
    fun aTrashRequestNobodyAnsweredYetSaysSo() {
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic. The JPG moves to Trash when you allow it.", SingleText.convertResult(tally(fate = JpgFate.TRASH, pending = 1)))
    }

    @Test
    fun storesThatCouldNotGiveAPhotoBackAreSaid() {
        val one = SingleText.convertResult(tally(fate = JpgFate.TRASH, declined = 1, stuck = 1))
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic. The JPG stayed. 1 photo's tags or albums could not move back to its JPG yet.", one)
    }

    @Test
    fun aPhotoThatStaysTellsWhyInTheWordsOfThatReason() {
        val one = nothing(mapOf(SkipReason.TOO_LITTLE_GAIN to 1))
        assertEquals("This photo would not get smaller, so it stays a JPG.", SingleText.convertResult(one))
        assertEquals("A HEIC with this name is already in the folder.", SingleText.convertResult(nothing(mapOf(SkipReason.HEIC_EXISTS to 1))))
    }

    @Test
    fun severalPhotosAddUpAndNameWhatStayed() {
        val t = tally(converted = 5, before = 12_400_000, after = 5_000_000, name = null, stays = mapOf(SkipReason.MOTION_PHOTO to 2, SkipReason.HEIC_EXISTS to 1))
        assertEquals("5 photos, 12 MB to 5.0 MB. 3 stayed: 2 Motion Photos, 1 already has a HEIC.", SingleText.convertResult(t))
        assertEquals("Nothing was converted. 3 stayed: 2 Motion Photos, 1 already has a HEIC.", SingleText.convertResult(nothing(mapOf(SkipReason.MOTION_PHOTO to 2, SkipReason.HEIC_EXISTS to 1))))
    }

    @Test
    fun nothingConvertedIsNeverSaidWithAnEmptyList() {
        // The run stopped before it made anything and nothing stayed for a reason: no "0 stayed: ." line.
        assertEquals("Nothing was converted.", SingleText.convertResult(nothing()))
        assertEquals("Cancelled. Nothing was converted.", SingleText.convertResult(nothing(cancelled = true)))
        assertEquals("Cancelled. Nothing was converted. 2 stayed: 2 Motion Photos.", SingleText.convertResult(nothing(mapOf(SkipReason.MOTION_PHOTO to 2), cancelled = true)))
    }

    @Test
    fun aRunThatStoppedSaysWhyItStopped() {
        assertEquals(SingleText.NO_ROOM, SingleText.convertResult(nothing(noSpace = true)))
        assertEquals(SingleText.NOT_READY, SingleText.convertResult(nothing(notReady = true)))
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic. It stopped: not enough free space.", SingleText.convertResult(tally(noSpace = true)))
        assertEquals("3.1 MB to 1.4 MB, saved as IMG_1.heic. Cancelled.", SingleText.convertResult(tally(cancelled = true)))
        assertTrue(SingleText.NO_ROOM.contains("free space"))
        assertFalse(SingleText.NO_ROOM.contains("Android didn't take"))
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
    fun compressNamesWhatStayedFailedOrWasCancelled() {
        // A cancel never reads "Nothing was saved. 0 would not get smaller."
        assertEquals("Cancelled. Nothing was saved.", SingleText.compressResult(0, 0, 0, null, 0, cancelled = true))
        assertEquals(SingleText.COMPRESS_FAILED, SingleText.compressResult(0, 0, 0, null, 0, failed = 1))
        assertEquals("Nothing was saved. 2 stayed as they were.", SingleText.compressResult(0, 0, 0, null, 0, stayed = 2))
        // Photos that failed are said when the others were saved.
        assertEquals("2 photos, 6.0 MB to 3.0 MB. 1 could not be compressed.", SingleText.compressResult(2, 6_000_000, 3_000_000, null, 0, failed = 1))
        assertEquals("1 photo, 3.0 MB to 1.0 MB. 1 stayed as they were. Cancelled.", SingleText.compressResult(1, 3_000_000, 1_000_000, null, 0, stayed = 1, cancelled = true))
    }

    @Test
    fun aStartAfterACrashSaysWhatWasLeft() {
        assertEquals("A conversion stopped part way. 3 photos were converted. 2 were not reached and stay as they were.", SingleText.interrupted(3, 2, 0))
        assertEquals("A conversion stopped part way. 1 photo was converted. 1 JPG was not moved to Trash, so it has a HEIC beside it.", SingleText.interrupted(1, 0, 1))
        assertEquals("A conversion stopped part way. 4 photos were converted. 3 JPGs were not moved to Trash, so they have a HEIC beside them.", SingleText.interrupted(4, 0, 3))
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
