package com.markfoundry.gallery.convert

import com.markfoundry.gallery.actions.ArraySource
import com.markfoundry.gallery.data.DateSource
import com.markfoundry.gallery.edit.MediaFeatures
import com.markfoundry.gallery.testItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleRulesTest {
    private val now = 1_800_000_000_000L
    private val taken = now - 30L * 86_400_000

    private fun item(
        id: Long = 1,
        name: String = "IMG_$id.jpg",
        size: Long = 4_500_000,
        w: Int = 4000,
        h: Int = 3000,
        source: DateSource = DateSource.TAKEN,
    ) = testItem(id, takenMs = taken, name = name, sizeBytes = size, width = w, height = h).copy(dateSource = source)

    private fun fileFacts(bytes: ByteArray, features: MediaFeatures = MediaFeatures()): SkipRules.FileFacts {
        val src = ArraySource(bytes)
        val info = JpegStructure.read(src)
        val block = info?.let { ExifBlock.extract(src, it) }
        return SkipRules.FileFacts(info, features, SamsungTrailer.read(src), block?.let(ExifBlock::facts), block != null)
    }

    private fun facts(
        item: com.markfoundry.gallery.data.MediaItem = item(),
        file: SkipRules.FileFacts? = fileFacts(Jpeg.camera()),
        canReadLocation: Boolean = true,
        keptBackups: Set<Long> = emptySet(),
        heicNames: Set<String> = emptySet(),
    ) = SingleRules.Facts(item, file, canReadLocation, pixelBudget = 40_000_000, keptBackups = keptBackups, heicNames = heicNames)

    private fun reasons(f: SingleRules.Facts, fate: JpgFate = JpgFate.KEEP) = SingleRules.findings(f, fate).map { it.reason }

    @Test
    fun everySkipReasonHasOneDecidedMeaningForAPhotoTheOwnerChose() {
        val expected = mapOf(
            // Warnings the owner can accept: something in the file is lost.
            SkipReason.MOTION_PHOTO to SingleRules.Kind.ACCEPT,
            SkipReason.ULTRA_HDR to SingleRules.Kind.ACCEPT,
            SkipReason.EXTRA_IMAGES to SingleRules.Kind.ACCEPT,
            SkipReason.PORTRAIT to SingleRules.Kind.ACCEPT,
            SkipReason.VIVID_COLOURS to SingleRules.Kind.ACCEPT,
            // The bulk tool's "Trim odd-size photos": a pixel row or column goes, so it is a warning (ticked from the start).
            SkipReason.ODD_SIZE to SingleRules.Kind.ACCEPT,
            // Said, nothing to tick: the file stays whole.
            SkipReason.ALREADY_SMALL to SingleRules.Kind.INFO,
            SkipReason.NO_OWN_DATE to SingleRules.Kind.INFO,
            // Hard blocks.
            SkipReason.NOT_JPEG to SingleRules.Kind.BLOCK,
            SkipReason.TOO_LARGE to SingleRules.Kind.BLOCK,
            SkipReason.HEIC_EXISTS to SingleRules.Kind.BLOCK,
            SkipReason.UNUSUAL_JPEG to SingleRules.Kind.BLOCK,
            SkipReason.SAMSUNG_EDITS to SingleRules.Kind.BLOCK,
            SkipReason.OTHER_SAMSUNG_DATA to SingleRules.Kind.BLOCK,
            SkipReason.EXTRA_DATA to SingleRules.Kind.BLOCK,
            SkipReason.LOCATION_HIDDEN to SingleRules.Kind.BLOCK,
            SkipReason.DAMAGED_DETAILS to SingleRules.Kind.BLOCK,
            SkipReason.UNREADABLE to SingleRules.Kind.BLOCK,
            SkipReason.FAILED_CHECK to SingleRules.Kind.BLOCK,
            SkipReason.TOO_LITTLE_GAIN to SingleRules.Kind.BLOCK,
            SkipReason.NOT_SAVED to SingleRules.Kind.BLOCK,
            SkipReason.DATA_NOT_MOVED to SingleRules.Kind.BLOCK,
            SkipReason.GONE to SingleRules.Kind.BLOCK,
        )
        for ((reason, kind) in expected) {
            assertEquals(reason.name, kind, SingleRules.decide(reason, JpgFate.KEEP)?.kind)
            assertEquals(reason.name, kind, SingleRules.decide(reason, JpgFate.TRASH)?.kind)
        }
        // Not about this photo at all: a week rule that was never chosen, and the editor's own names the owner picked on purpose.
        assertEquals(null, SingleRules.decide(SkipReason.TOO_RECENT, JpgFate.KEEP))
        assertEquals(null, SingleRules.decide(SkipReason.MADE_BY_EDITOR, JpgFate.TRASH))
        // A reason added later has no row above yet: this fails until it is named, and it is a block meanwhile (the else branch).
        val named = expected.keys + SkipReason.TOO_RECENT + SkipReason.MADE_BY_EDITOR + SkipReason.UNDO_PENDING
        assertEquals(SkipReason.entries.toSet(), named)
    }

    @Test
    fun theJpgOfAnUndoStillPendingOnlyMattersWhenItGoesToTrash() {
        assertEquals(null, SingleRules.decide(SkipReason.UNDO_PENDING, JpgFate.KEEP))
        assertEquals(SingleRules.Kind.BLOCK, SingleRules.decide(SkipReason.UNDO_PENDING, JpgFate.TRASH)?.kind)
    }

    @Test
    fun aWarningSaysWhatHappensToTheJpgToo() {
        for (reason in listOf(SkipReason.ULTRA_HDR, SkipReason.MOTION_PHOTO, SkipReason.EXTRA_IMAGES, SkipReason.PORTRAIT, SkipReason.VIVID_COLOURS)) {
            val keep = SingleRules.decide(reason, JpgFate.KEEP)!!.text
            val trash = SingleRules.decide(reason, JpgFate.TRASH)!!.text
            assertNotEquals(reason.name, keep, trash)
            assertTrue(reason.name, keep.contains("JPG keeps"))
            assertTrue(reason.name, trash.contains("Trash"))
        }
        assertEquals("The extra HDR brightness is not in the HEIC. The JPG keeps it.", SingleRules.decide(SkipReason.ULTRA_HDR, JpgFate.KEEP)!!.text)
        assertTrue(SingleRules.decide(SkipReason.PORTRAIT, JpgFate.KEEP)!!.text.contains("Samsung Gallery can no longer change the blur"))
        assertTrue(SingleRules.decide(SkipReason.EXTRA_IMAGES, JpgFate.KEEP)!!.text.contains("depth map"))
        assertTrue(SingleRules.decide(SkipReason.ODD_SIZE, JpgFate.KEEP)!!.text.contains("loses one pixel row or column"))
        assertTrue(SingleRules.decide(SkipReason.NO_OWN_DATE, JpgFate.KEEP)!!.text.contains("keeps the old file's date"))
    }

    @Test
    fun anOrdinaryCameraPhotoHasNothingToSay() {
        assertEquals(emptyList<SkipReason>(), reasons(facts()))
    }

    @Test
    fun quickFactsBecomeFindingsEvenWhenSeveralApplyAtOnce() {
        assertEquals(listOf(SkipReason.NOT_JPEG), reasons(facts(item().copy(mime = "image/png"))))
        // An odd size, a small file and a date from the file times: all three, not just the first.
        val f = facts(item(w = 1601, h = 1201, size = 90_000, source = DateSource.MODIFIED))
        assertEquals(setOf(SkipReason.ODD_SIZE, SkipReason.ALREADY_SMALL, SkipReason.NO_OWN_DATE), reasons(f).toSet())
        assertEquals(listOf(SkipReason.TOO_LARGE), reasons(facts(item(w = 8160, h = 6120, size = 20_000_000))))
        val heic = setOf(SkipRules.heicKey("DCIM/Camera/", "IMG_9.HEIC"))
        assertEquals(listOf(SkipReason.HEIC_EXISTS), reasons(facts(item(name = "IMG_9.jpg"), heicNames = heic)))
        assertEquals(listOf(SkipReason.UNDO_PENDING), reasons(facts(item(id = 7), keptBackups = setOf(7L)), JpgFate.TRASH))
        assertEquals(emptyList<SkipReason>(), reasons(facts(item(id = 7), keptBackups = setOf(7L)), JpgFate.KEEP))
        assertEquals(emptyList<SkipReason>(), reasons(facts(item(name = "IMG_1_edit.jpg"))))
        for (s in listOf(DateSource.MODIFIED, DateSource.ADDED, DateSource.UNKNOWN)) {
            assertEquals(s.name, listOf(SkipReason.NO_OWN_DATE), reasons(facts(item(source = s))))
        }
    }

    @Test
    fun fileFactsBecomeFindings() {
        val hdrAndPortrait = facts(file = fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(listOf("DualShot_DepthMap_1"))), MediaFeatures(ultraHdr = true)))
        assertEquals(setOf(SkipReason.ULTRA_HDR, SkipReason.PORTRAIT), reasons(hdrAndPortrait).toSet())
        assertEquals(listOf(SkipReason.MOTION_PHOTO), reasons(facts(file = fileFacts(Jpeg.camera(), MediaFeatures(motionPhoto = true)))))
        assertEquals(listOf(SkipReason.MOTION_PHOTO), reasons(facts(file = fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(listOf("MotionPhoto_Data")))))))
        val mpf = Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.mpf(listOf(4_000_000, 300_000)), Jpeg.sof(), Jpeg.scan())
        assertEquals(listOf(SkipReason.EXTRA_IMAGES), reasons(facts(file = fileFacts(mpf))))
        val cmyk = Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.sof(components = 4), Jpeg.scan())
        assertEquals(listOf(SkipReason.UNUSUAL_JPEG), reasons(facts(file = fileFacts(cmyk))))
        assertEquals(listOf(SkipReason.UNREADABLE), reasons(facts(file = fileFacts("nope".toByteArray()))))
        assertEquals(listOf(SkipReason.UNREADABLE), reasons(facts(file = null)))
        fun withTrailer(vararg names: String) = facts(file = fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(names.toList()))))
        assertEquals(listOf(SkipReason.SAMSUNG_EDITS), reasons(withTrailer("PhotoEditor_Re_Edit_Data")))
        assertEquals(listOf(SkipReason.OTHER_SAMSUNG_DATA), reasons(withTrailer("Interactive_Panorama_Info")))
        assertEquals(emptyList<SkipReason>(), reasons(withTrailer("Image_UTC_Data", "MCC_Data")))
        val gps = facts(file = fileFacts(Jpeg.camera(TiffBuilder(false).camera(gps = true))), canReadLocation = false)
        assertEquals(listOf(SkipReason.LOCATION_HIDDEN), reasons(gps))
        val broken = Jpeg.file(Jpeg.segment(0xE1, "Exif\u0000\u0000XX".toByteArray(Charsets.ISO_8859_1) + ByteArray(10)), Jpeg.sof(), Jpeg.scan())
        assertEquals(listOf(SkipReason.DAMAGED_DETAILS), reasons(facts(file = fileFacts(broken))))
    }

    @Test
    fun findingsListBlocksFirstThenWarningsThenNotes() {
        val f = facts(item(w = 1601, h = 1201, source = DateSource.MODIFIED), fileFacts(Jpeg.camera(), MediaFeatures(ultraHdr = true)))
        val kinds = SingleRules.findings(f, JpgFate.KEEP).map { it.kind }
        assertEquals(kinds.sortedBy { it.ordinal }, kinds)
        assertEquals(SingleRules.Kind.ACCEPT, kinds.first())
        val withBlock = SingleRules.findings(facts(item(w = 8160, h = 6120, source = DateSource.MODIFIED)), JpgFate.KEEP).map { it.kind }
        assertEquals(SingleRules.Kind.BLOCK, withBlock.first())
    }

    @Test
    fun theOwnerGoesAheadOnlyWithoutBlocksAndWithEveryWarningTicked() {
        val a = SingleRules.assess(facts(file = fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(listOf("DualShot_DepthMap_1"))), MediaFeatures(ultraHdr = true))), JpgFate.KEEP)
        assertFalse(a.ready(emptySet()))
        assertFalse(a.ready(setOf(SkipReason.ULTRA_HDR)))
        assertTrue(a.ready(setOf(SkipReason.ULTRA_HDR, SkipReason.PORTRAIT)))
        // A tick for something that was never asked changes nothing.
        assertTrue(a.ready(setOf(SkipReason.ULTRA_HDR, SkipReason.PORTRAIT, SkipReason.MOTION_PHOTO)))
        val blocked = SingleRules.assess(facts(item(w = 8160, h = 6120)), JpgFate.KEEP)
        assertFalse(blocked.ready(SkipReason.entries.toSet()))
        // Notes need no tick.
        assertTrue(SingleRules.assess(facts(item(source = DateSource.MODIFIED)), JpgFate.KEEP).ready(emptySet()))
    }

    @Test
    fun bytesAfterThePictureAreExplainedByWhatTheOwnerAccepted() {
        assertFalse(SingleRules.explainsTrailingData(emptySet()))
        assertFalse(SingleRules.explainsTrailingData(setOf(SkipReason.PORTRAIT, SkipReason.VIVID_COLOURS)))
        assertTrue(SingleRules.explainsTrailingData(setOf(SkipReason.MOTION_PHOTO)))
        // A gain map and extra images are explained by the multi-picture index (SkipRules.mpfBytes), not by the tick alone.
        assertFalse(SingleRules.explainsTrailingData(setOf(SkipReason.ULTRA_HDR, SkipReason.EXTRA_IMAGES)))
    }

    @Test
    fun anOddSizePhotoStartsTickedAndStaysWhenTheOwnerUnticksIt() {
        assertEquals(setOf(SkipReason.ODD_SIZE), SingleRules.DEFAULT_ACCEPTED)
        val a = SingleRules.assess(facts(item(w = 1601, h = 1201)), JpgFate.KEEP)
        assertEquals(listOf(SkipReason.ODD_SIZE), a.accepts.map { it.reason })
        assertTrue(a.ready(SingleRules.DEFAULT_ACCEPTED))
        assertFalse(a.ready(emptySet()))
    }

    /** The bulk rules and this table must not drift apart: whatever the bulk check would skip for, a finding is there. */
    @Test
    fun everythingTheBulkRulesSkipForIsAFindingHere() {
        val cases = listOf(
            fileFacts(Jpeg.camera()),
            fileFacts(Jpeg.camera(), MediaFeatures(motionPhoto = true)),
            fileFacts(Jpeg.camera(), MediaFeatures(ultraHdr = true)),
            fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(listOf("DualShot_DepthMap_1")))),
            fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(listOf("PhotoEditor_Re_Edit_Data")))),
            fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(listOf("Interactive_Panorama_Info")))),
            fileFacts(Jpeg.camera(trailer = Jpeg.samsungTrailer(listOf("MotionPhoto_Data")))),
            fileFacts(Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.mpf(listOf(4_000_000, 300_000)), Jpeg.sof(), Jpeg.scan())),
            fileFacts(Jpeg.file(Jpeg.exif(TiffBuilder(false).camera()), Jpeg.sof(components = 4), Jpeg.scan())),
            fileFacts(Jpeg.camera(TiffBuilder(false).camera(gps = true))),
            fileFacts("nope".toByteArray()),
        )
        for (c in cases) {
            for (canLocate in listOf(true, false)) {
                val mine = reasons(facts(file = c, canReadLocation = canLocate)).toSet()
                when (val v = SkipRules.fromFile(c, Allow.ALL, canLocate)) {
                    is SkipRules.Verdict.Skip -> assertTrue("${v.reason} in $mine", v.reason in mine)
                    is SkipRules.Verdict.Convert -> {
                        val flags = setOfNotNull(SkipReason.PORTRAIT.takeIf { v.portrait }, SkipReason.ULTRA_HDR.takeIf { v.ultraHdr }, SkipReason.EXTRA_IMAGES.takeIf { v.extraImages })
                        assertEquals(flags, mine)
                    }
                }
            }
        }
        val quickCtx = QuickContext(now, false, 40_000_000, setOf(7L), setOf(SkipRules.heicKey("DCIM/Camera/", "IMG_9.heic")))
        val items = listOf(
            item(), item().copy(mime = "image/png"), item(w = 4001), item(w = 8160, h = 6120), item(size = 90_000, w = 640, h = 480),
            item(source = DateSource.MODIFIED), item(id = 7), item(name = "IMG_1_edit.jpg"), item(name = "IMG_9.jpg"),
        )
        for (it in items) {
            val skip = SkipRules.quick(it, quickCtx) ?: continue
            val mine = reasons(facts(it, keptBackups = setOf(7L), heicNames = quickCtx.heicNames), JpgFate.TRASH).toSet()
            // The editor's own names are fine when the owner picks them.
            assertTrue("$skip for ${it.name} in $mine", skip == SkipReason.MADE_BY_EDITOR || skip in mine)
        }
    }

    @Test
    fun aGainMapOnlyTheDecoderFoundStopsARealRunUntilTheOwnerAccepts() {
        // The decoder says "gain map" although the file's XMP did not: the HEIC would silently lose it, so it is the Ultra HDR warning.
        assertEquals(SkipReason.ULTRA_HDR, SingleRules.gainMapVerdict(found = true, required = true, accepted = emptySet()))
        assertEquals(SkipReason.ULTRA_HDR, SingleRules.gainMapVerdict(found = true, required = true, accepted = setOf(SkipReason.ODD_SIZE)))
        assertEquals(null, SingleRules.gainMapVerdict(found = true, required = true, accepted = setOf(SkipReason.ULTRA_HDR)))
        // The estimate only reports it (the sheet then asks); no gain map is no stay.
        assertEquals(null, SingleRules.gainMapVerdict(found = true, required = false, accepted = emptySet()))
        assertEquals(null, SingleRules.gainMapVerdict(found = false, required = true, accepted = emptySet()))
    }

    @Test
    fun theMenuAndTheSheetAgreeOnWhatAJpgIs() {
        for (m in listOf("image/jpeg", "image/jpg", "IMAGE/JPEG", "Image/Jpg")) assertTrue(m, SingleRules.isJpeg(m))
        for (m in listOf("image/png", "image/heic", "image/jpeg2000", "")) assertFalse(m, SingleRules.isJpeg(m))
        // An "image/jpg" photo is judged as a JPG by the sheet, not blocked as "only JPGs".
        val f = facts(item = testItem(1, takenMs = taken, sizeBytes = 4_500_000, width = 4000, height = 3000).copy(mime = "image/jpg", dateSource = DateSource.TAKEN))
        assertFalse(SkipReason.NOT_JPEG in reasons(f))
    }
}
