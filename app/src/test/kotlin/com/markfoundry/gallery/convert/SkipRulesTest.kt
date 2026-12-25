package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ArraySource
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.edit.MediaFeatures
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SkipRulesTest {
    private val now = 1_800_000_000_000L
    private val ctx = QuickContext(nowMs = now, onlyOlderThanWeek = false, pixelBudget = 40_000_000, keptBackups = emptySet(), heicNames = emptySet())

    private fun jpg(id: Long = 1, name: String = "IMG_$id.jpg", size: Long = 4_500_000, w: Int = 4000, h: Int = 3000, takenMs: Long = now - 30L * 86_400_000) =
        testItem(id, takenMs = takenMs, name = name, sizeBytes = size, width = w, height = h)

    @Test
    fun anOrdinaryCameraJpegPassesTheQuickRules() {
        assertNull(SkipRules.quick(jpg(), ctx))
    }

    @Test
    fun quickRulesInOrder() {
        assertEquals(SkipReason.NOT_JPEG, SkipRules.quick(jpg().copy(mime = "image/png"), ctx))
        assertEquals(SkipReason.NOT_JPEG, SkipRules.quick(jpg().copy(isVideo = true, mime = "video/mp4"), ctx))
        assertEquals(SkipReason.ODD_SIZE, SkipRules.quick(jpg(w = 4001), ctx))
        assertEquals(SkipReason.TOO_LARGE, SkipRules.quick(jpg(w = 8160, h = 6120), ctx))
        assertEquals(SkipReason.TOO_LARGE, SkipRules.quick(jpg(w = 20_000, h = 1_000), ctx.copy(pixelBudget = 100_000_000)))
        assertEquals(SkipReason.ALREADY_SMALL, SkipRules.quick(jpg(size = 90_000, w = 640, h = 480), ctx))
        // 1600 x 1200 at 150 KB: 0.08 bytes a pixel, a messaging-app copy.
        assertEquals(SkipReason.ALREADY_SMALL, SkipRules.quick(jpg(size = 150_000, w = 1600, h = 1200), ctx))
        assertEquals(SkipReason.UNDO_PENDING, SkipRules.quick(jpg(id = 7), ctx.copy(keptBackups = setOf(7L))))
        assertEquals(SkipReason.MADE_BY_EDITOR, SkipRules.quick(jpg(name = "IMG_1_edit.jpg"), ctx))
        assertEquals(SkipReason.MADE_BY_EDITOR, SkipRules.quick(jpg(name = "IMG_1_edit3.jpg"), ctx))
        assertEquals(SkipReason.MADE_BY_EDITOR, SkipRules.quick(jpg(name = "IMG_1_original.JPG"), ctx))
        assertEquals(SkipReason.MADE_BY_EDITOR, SkipRules.quick(jpg(name = "IMG_1_rotated.jpg"), ctx))
        assertNull(SkipRules.quick(jpg(name = "IMG_1_editorial.jpg"), ctx))
        assertEquals(SkipReason.HEIC_EXISTS, SkipRules.quick(jpg(name = "IMG_9.jpg"), ctx.copy(heicNames = setOf(SkipRules.heicKey("DCIM/Camera/", "IMG_9.HEIC")))))
        assertNull(SkipRules.quick(jpg(name = "IMG_9.jpg"), ctx.copy(heicNames = setOf(SkipRules.heicKey("Pictures/", "IMG_9.heic")))))
    }

    @Test
    fun aPhotoDatedOnlyByItsFileTimesStays() {
        // The HEIC is a new file: a date from the JPG's file times would become today's.
        for (source in listOf(DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN)) {
            assertEquals(source.name, SkipReason.NO_OWN_DATE, SkipRules.quick(jpg().copy(dateSource = source), ctx))
        }
        // A camera date is in the EXIF the HEIC gets, a name date in the name it keeps, a date set in Photos moves to it.
        for (source in listOf(DateSource.TAKEN, DateSource.FILENAME, DateSource.SET, DateSource.SET_ESTIMATE)) {
            assertNull(source.name, SkipRules.quick(jpg().copy(dateSource = source), ctx))
        }
    }

    @Test
    fun theWeekRuleOnlyAppliesWhenAsked() {
        val fresh = jpg(takenMs = now - 2L * 86_400_000)
        assertNull(SkipRules.quick(fresh, ctx))
        assertEquals(SkipReason.TOO_RECENT, SkipRules.quick(fresh, ctx.copy(onlyOlderThanWeek = true)))
        assertNull(SkipRules.quick(jpg(takenMs = now - 8L * 86_400_000), ctx.copy(onlyOlderThanWeek = true)))
    }

    private fun facts(bytes: ByteArray, features: MediaFeatures = MediaFeatures()): SkipRules.FileFacts {
        val src = ArraySource(bytes)
        val info = JpegStructure.read(src)
        val block = info?.let { ExifBlock.extract(src, it) }
        return SkipRules.FileFacts(info, features, SamsungTrailer.read(src), block?.let(ExifBlock::facts), block != null)
    }

    @Test
    fun fileRules() {
        val plain = facts(Jpeg.camera())
        assertEquals(SkipRules.Verdict.Convert(portrait = false), SkipRules.fromFile(plain, includePortraits = true, canReadLocation = true))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.MOTION_PHOTO), SkipRules.fromFile(facts(Jpeg.camera(), MediaFeatures(motionPhoto = true)), true, true))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.ULTRA_HDR), SkipRules.fromFile(facts(Jpeg.camera(), MediaFeatures(ultraHdr = true)), true, true))
        val mpf = Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.mpf(listOf(4_000_000, 300_000)), Jpeg.sof(), Jpeg.scan())
        assertEquals(SkipRules.Verdict.Skip(SkipReason.EXTRA_IMAGES), SkipRules.fromFile(facts(mpf), true, true))
        // A tiny MPF thumbnail is not a reason.
        val smallMpf = Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.mpf(listOf(4_000_000, 20_000)), Jpeg.sof(), Jpeg.scan())
        assertEquals(SkipRules.Verdict.Convert(false), SkipRules.fromFile(facts(smallMpf), true, true))
        val cmyk = Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.sof(components = 4), Jpeg.scan())
        assertEquals(SkipRules.Verdict.Skip(SkipReason.UNUSUAL_JPEG), SkipRules.fromFile(facts(cmyk), true, true))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.UNREADABLE), SkipRules.fromFile(facts("nope".toByteArray()), true, true))
    }

    @Test
    fun samsungTrailerRules() {
        fun withTrailer(vararg names: String) = facts(Jpeg.camera(trailer = Jpeg.samsungTrailer(names.toList())))
        assertEquals(SkipRules.Verdict.Convert(false), SkipRules.fromFile(withTrailer("Image_UTC_Data", "MCC_Data"), true, true))
        assertEquals(SkipRules.Verdict.Convert(portrait = true), SkipRules.fromFile(withTrailer("Image_UTC_Data", "DualShot_DepthMap_1"), true, true))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.PORTRAIT), SkipRules.fromFile(withTrailer("DualShot_DepthMap_1"), includePortraits = false, canReadLocation = true))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.MOTION_PHOTO), SkipRules.fromFile(withTrailer("MotionPhoto_Data"), true, true))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.SAMSUNG_EDITS), SkipRules.fromFile(withTrailer("PhotoEditor_Re_Edit_Data"), true, true))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.OTHER_SAMSUNG_DATA), SkipRules.fromFile(withTrailer("Interactive_Panorama_Info"), true, true))
    }

    @Test
    fun locationAndDamagedDetails() {
        val withGps = facts(Jpeg.camera(TiffBuilder(false).camera(gps = true)))
        assertEquals(SkipRules.Verdict.Skip(SkipReason.LOCATION_HIDDEN), SkipRules.fromFile(withGps, true, canReadLocation = false))
        val noGps = facts(Jpeg.camera(TiffBuilder(false).camera(gps = false)))
        assertEquals(SkipRules.Verdict.Convert(false), SkipRules.fromFile(noGps, true, canReadLocation = false))
        // An APP1 Exif segment whose TIFF cannot be read.
        val broken = Jpeg.file(Jpeg.segment(0xE1, "Exif\u0000\u0000XX".toByteArray(Charsets.ISO_8859_1) + ByteArray(10)), Jpeg.sof(), Jpeg.scan())
        assertEquals(SkipRules.Verdict.Skip(SkipReason.DAMAGED_DETAILS), SkipRules.fromFile(facts(broken), true, true))
        // No EXIF at all is fine (a scan, an export).
        assertEquals(SkipRules.Verdict.Convert(false), SkipRules.fromFile(facts(Jpeg.file(Jpeg.sof(), Jpeg.scan())), true, true))
    }

    @Test
    fun dataAfterTheImageMustBeExplained() {
        assertNull(SkipRules.trailing(fileSize = 1000, imageEnd = 1000, trailer = null))
        assertNull(SkipRules.trailing(fileSize = 1500, imageEnd = 1000, trailer = null))
        assertEquals(SkipReason.EXTRA_DATA, SkipRules.trailing(fileSize = 9000, imageEnd = 1000, trailer = null))
        assertNull(SkipRules.trailing(fileSize = 9000, imageEnd = 1000, trailer = SamsungTrailer.Trailer(1000, listOf("Image_UTC_Data"), true)))
        // A trailer that starts long after the image leaves bytes nobody explained.
        assertEquals(SkipReason.EXTRA_DATA, SkipRules.trailing(fileSize = 90_000, imageEnd = 1000, trailer = SamsungTrailer.Trailer(80_000, listOf("Image_UTC_Data"), true)))
        // No end found at all.
        assertEquals(SkipReason.UNREADABLE, SkipRules.trailing(fileSize = 9000, imageEnd = null, trailer = null))
    }

    @Test
    fun everyReasonHasWordsForTheScreen() {
        for (r in SkipReason.entries) {
            assert(r.title.isNotBlank() && r.why.isNotBlank()) { r.name }
        }
        assertEquals("1 Motion Photo", SkipReason.MOTION_PHOTO.count(1))
        assertEquals("14 Motion Photos", SkipReason.MOTION_PHOTO.count(14))
    }
}
